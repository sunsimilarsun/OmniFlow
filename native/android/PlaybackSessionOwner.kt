package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.Executors

/** Sole application-context Player owned by MediaPlaybackService. Caching has an independent lifetime. */
@OptIn(UnstableApi::class)
internal class PlaybackSessionOwner(context: Context, wantsPlay: Boolean = true) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "omniflow-player-prepare").apply { isDaemon = true } }
    private val generation = PlaybackGeneration()
    private var wantsPlay = wantsPlay
    private var closed = false
    private var preparing = false
    private var syncingTransport = false
    private var failure = ""
    private var cacheLabel = ""
    private var prepareMessage = "准备播放…"
    private var bufferingSince = 0L
    private var bufferedAtStart = 0L
    private var selectionStartedAt = 0L
    private var firstFrameReported = false
    private var playbackReference: java.io.Closeable? = null
    private var browserSession: MediaBrowserSessions.Session? = null
    private var browserSource: MediaBrowserSessions.Prepared? = null
    private var browserHasPlayed = false
    private var browserDeferred = false
    private var browserSuspended = false
    private var browserResumePositionMs = 0L
    private var browserPausedUi: PlayerUiSnapshot? = null
    private var normalCacheSuspended = false
    private var normalPausedUi: PlayerUiSnapshot? = null
    private var browserTimeout: Runnable? = null
    private val browserCacheStarted = mutableSetOf<String>()
    val browserSessionToken: String? get() = browserSession?.token
    private val bufferingWatchdog = object : Runnable {
        override fun run() {
            if (closed) return
            // Save may be requested after the user already paused this source.
            if (!this@PlaybackSessionOwner.wantsPlay && !normalCacheSuspended && shouldYieldNormalCacheWriter()) suspendNormalCachePlayback()
            if (engine.playbackState == Player.STATE_BUFFERING && this@PlaybackSessionOwner.wantsPlay) {
                val now = SystemClock.elapsedRealtime()
                if (bufferingSince == 0L || engine.bufferedPosition > bufferedAtStart) {
                    bufferingSince = now; bufferedAtStart = engine.bufferedPosition
                } else if (now - bufferingSince >= 45_000L) {
                    failure = "此位置持续未取得可播放数据；源站 Range、封装索引或网络可能不支持本次跳转。请重试或选择外部播放器。"
                    this@PlaybackSessionOwner.wantsPlay = false; syncTransport(); onChanged?.invoke()
                }
            } else bufferingSince = 0L
            main.postDelayed(this, 5000L)
        }
    }
    var selection: MediaPlaylistStore.Item? = null
        private set
    var requestedOffline = false
        private set
    var strictOffline = false
        private set
    var freshNetwork = false
        private set
    var onChanged: (() -> Unit)? = null
    private val engine: ExoPlayer = ExoPlayer.Builder(app).setUsePlatformDiagnostics(false).build().apply {
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_LOCAL)
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    }
    // A pause command is intent even when preparation already made the engine's
    // playWhenReady false. Route session commands before ExoPlayer deduplicates
    // equal values; internal transport gating must continue to use engine.
    val player: Player = object : ForwardingPlayer(engine) {
        override fun play() = this@PlaybackSessionOwner.setWantsPlay(true)
        override fun pause() = this@PlaybackSessionOwner.pause()
        override fun setPlayWhenReady(playWhenReady: Boolean) =
            this@PlaybackSessionOwner.setWantsPlay(playWhenReady)
    }
    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!firstFrameReported && selectionStartedAt > 0) {
                firstFrameReported = true
                android.util.Log.i("OmniFlowMediaPerf", "first_frame_ms=" + (SystemClock.elapsedRealtime() - selectionStartedAt))
            }
        }
        override fun onEvents(player: Player, events: Player.Events) { onChanged?.invoke() }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val session = browserSession ?: return
            if (!isPlaying || browserSuspended || engine.currentMediaItem?.mediaId != session.candidate.item.id) return
            browserHasPlayed = true
            cancelBrowserTimeout()
            val candidate = session.candidate
            if (browserCacheStarted.add(candidate.item.id)) {
                runCatching {
                    MediaAutoCache.start(app, candidate.item.url, candidate.item.kind, candidate.headers, candidate.item.displayTitle())
                }.onFailure {
                    cacheLabel = "完整缓存未开始，可在缓存状态中重试；当前播放继续"
                }
            }
            onChanged?.invoke()
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // System/MediaController pause (including becoming-noisy) must win
            // even while a media source is preparing asynchronously. Ignoring
            // this event would start playing again as soon as prepare completes.
            if (!syncingTransport) {
                this@PlaybackSessionOwner.wantsPlay = playWhenReady
                if (!playWhenReady) {
                    cancelBrowserTimeout()
                    val session = browserSession
                    if (session != null && !browserSuspended) main.post {
                        // Becoming-noisy/system pauses also release an unfinished
                        // cache hole, but a subsequent user play/new session wins.
                        if (!closed && browserSession === session && !this@PlaybackSessionOwner.wantsPlay && !browserSuspended)
                            suspendBrowserPlayback()
                    }
                    val selectedId = selection?.id
                    if (session == null && selectedId != null) main.post {
                        if (!closed && browserSession == null && selection?.id == selectedId && !this@PlaybackSessionOwner.wantsPlay &&
                            !normalCacheSuspended && shouldYieldNormalCacheWriter()) suspendNormalCachePlayback()
                    }
                }
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            if (normalCacheSuspended) return
            if (browserSession != null && browserSuspended) return
            // Media3 replaces every UnknownHost cause with "no network". Retain the safe category,
            // without logging exception text, URLs, query signatures or request headers.
            android.util.Log.w("OmniFlowMediaNetwork", "playback_error code=${error.errorCode} dns=" +
                (MediaPlaybackAddressPolicy.reason(error)?.code ?: "NONE"))
            if (browserSession != null) {
                val currentId = engine.currentMediaItem?.mediaId
                if (currentId == null || currentId == selection?.id) browserFailed(browserError(error))
                return
            }
            val code = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            val transfer = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<MediaTransferException>().firstOrNull()
            // Do not expose exception messages containing signed URLs or headers.
            failure = MediaPlaybackAddressPolicy.describe(error) ?: if (transfer != null) MediaUiErrors.describe(transfer)
            else if (strictOffline && error.errorCode in setOf(
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    PlaybackException.ERROR_CODE_IO_NO_PERMISSION))
                "严格离线读取失败，保存数据可能缺失或不可读；未联网补全，请在下载列表核对"
            else when (error.errorCode) {
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "设备解码器无法初始化；可尝试外部播放器或其他编码 · " + error.errorCodeName
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "容器或内部音视频编码不受当前引擎/设备支持；可尝试外部播放器 · " + error.errorCodeName
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接失败 · " + error.errorCodeName
                else -> when (code) {
                    401, 403, 410 -> "链接或授权已失效，请更新来源；未无限重试 · HTTP $code"
                    416 -> "服务端拒绝此字节范围；资源可能变化或不支持当前跳转 · HTTP 416"
                    404 -> "媒体或所选分片不存在 · HTTP 404"
                    else -> (if (code == null) "" else "HTTP $code · ") + error.errorCodeName
                }
            }
            onChanged?.invoke()
        }
    }
    init { check(Looper.myLooper() == Looper.getMainLooper()); engine.addListener(listener); main.post(bufferingWatchdog) }

    /** Activity visibility no longer owns playback lifetime; MediaSessionService does. */
    @Deprecated("MEDIA-A2 service owns playback lifetime")
    fun setVisible(visible: Boolean) = Unit
    @Deprecated("MEDIA-A2 service owns playback lifetime")
    fun setPip(active: Boolean) = Unit
    fun setWantsPlay(value: Boolean) {
        if (closed) return
        wantsPlay = value
        if (browserSession != null) {
            if (!value) { suspendBrowserPlayback(); return }
            else if (browserDeferred || browserSuspended || failure.isNotEmpty()) {
                retryBrowser()
                return
            } else if (!browserHasPlayed) scheduleBrowserTimeout()
        } else if (!value && shouldYieldNormalCacheWriter()) {
            suspendNormalCachePlayback(); return
        } else if (value && normalCacheSuspended) {
            normalCacheSuspended = false
            try { engine.prepare() }
            catch (_: Exception) { failure = "无法恢复当前播放，请重试；缓存和保存任务保留" }
        }
        syncTransport()
        onChanged?.invoke()
    }
    private fun syncTransport() {
        if (closed) return
        syncingTransport = true
        try { engine.playWhenReady = wantsPlay && !preparing && failure.isEmpty() }
        finally { syncingTransport = false }
    }
    fun select(item: MediaPlaylistStore.Item, offline: Boolean, cacheOnly: Boolean, positionMs: Long = 0L,
               speed: Float = 1f, freshNetwork: Boolean = false) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed) return
        require(!freshNetwork || (!item.isLocal() && !offline && !cacheOnly))
        val ticket = generation.next()
        rememberPosition(force = true)
        releaseBrowserSession()
        normalCacheSuspended = false; normalPausedUi = null
        selection = item; requestedOffline = offline || cacheOnly; strictOffline = cacheOnly
        this.freshNetwork = freshNetwork
        selectionStartedAt = SystemClock.elapsedRealtime(); firstFrameReported = false
        bufferingSince = 0L
        preparing = true; failure = ""; prepareMessage = "正在准备播放资源…"; cacheLabel = ""
        syncingTransport = true
        try {
            engine.stop(); engine.clearMediaItems()
            engine.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(if (item.isAudio()) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            engine.setPlaybackSpeed(PlaybackMath.speed(speed))
        }
        finally { syncingTransport = false }
        playbackReference?.close(); playbackReference = null
        if (!item.isLocal()) {
            try { playbackReference = MediaOfflineDownloads.acquirePlaybackReference(item.id) }
            catch (error: Exception) {
                preparing = false
                failure = if (error is MediaTransferException) MediaUiErrors.describe(error)
                    else "无法读取媒体引用状态，请检查存储后重试"
                syncTransport(); onChanged?.invoke(); return
            }
        }
        onChanged?.invoke()
        worker.execute {
            val result = runCatching {
                val factory = if (item.isLocal()) {
                    // Grants may disappear after a provider update or reboot.
                    // Never fall through to network or raw filesystem access.
                    app.contentResolver.openAssetFileDescriptor(Uri.parse(item.url), "r")?.use { }
                        ?: error("LOCAL_URI_UNREADABLE")
                    DefaultMediaSourceFactory(app).setDataSourceFactory(DefaultDataSource.Factory(app))
                } else if (freshNetwork) {
                    // Explicit online recovery starts a new source without reading or
                    // modifying saved bytes. It never weakens cache version checks.
                    DefaultMediaSourceFactory(app).setDataSourceFactory(
                        MediaHttpDataSources.factory(item.url).setDefaultRequestProperties(item.headers()))
                } else if (requestedOfflineFor(offline, cacheOnly))
                    MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly, item.url, item.headers(), item.kind, item.id)
                else MediaPlaybackCache.mediaSourceFactory(app, item.headers(), item.url, item.kind)
                val media = if (item.isLocal() || freshNetwork) MediaItem.fromUri(item.url) else
                    MediaOfflineDownloads.playbackItem(app, item.url, item.kind, item.headers(), item.id)
                factory to media
            }
            main.post {
                if (!generation.accepts(ticket) || closed) return@post
                if (result.isFailure) {
                    preparing = false
                    failure = when {
                        item.isLocal() -> "本地文件权限失效或文件不可读，请重新从系统文件选择器打开"
                        cacheOnly -> "严格离线缓存不可用；未回退网络"
                        result.exceptionOrNull() is MediaTransferException -> MediaUiErrors.describe(result.exceptionOrNull()!!)
                        else -> "无法准备播放缓存或资源上下文，请检查存储并重试"
                    }
                    syncTransport(); onChanged?.invoke(); return@post
                }
                val (factory, selectedMedia) = result.getOrThrow()
                cacheLabel = when {
                    item.isLocal() -> "本地文件 · 使用已授予的读取权限"
                    freshNetwork -> "重新在线播放 · 不读取或写入旧缓存，原下载保留"
                    cacheOnly -> "严格离线 · 缺片将报错"
                    offline -> "复用保存缓存 · 缺失片段可能联网"
                    else -> "临时播放缓存"
                }
                val media = selectedMedia.buildUpon()
                    .setMediaId(item.id)
                    .setUri(item.url)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(item.displayTitle())
                            .setArtist(item.originLabel().take(160))
                            .build(),
                    )
                    .apply {
                        when (item.kind) {
                            "HLS" -> setMimeType(MimeTypes.APPLICATION_M3U8)
                            "DASH" -> setMimeType(MimeTypes.APPLICATION_MPD)
                        }
                    }.build()
                try {
                    engine.setMediaSource(factory.createMediaSource(media), positionMs.coerceAtLeast(0L))
                    engine.prepare(); preparing = false; syncTransport()
                } catch (_: Exception) {
                    preparing = false; failure = "无法准备所选资源；未自动切换线路"; syncTransport()
                }
                onChanged?.invoke()
            }
        }
    }
    /** Browser context enters through an already validated in-process capability. */
    fun selectBrowser(session: MediaBrowserSessions.Session, wantsPlay: Boolean = true) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed || browserSession === session) return
        rememberPosition(force = true)
        releaseBrowserSession()
        normalCacheSuspended = false; normalPausedUi = null
        browserSession = session
        browserHasPlayed = false
        browserCacheStarted.clear()
        session.currentIndex = 0
        this.wantsPlay = wantsPlay
        loadBrowserCandidate(prepare = wantsPlay)
    }

    /** Explicit retry stays on the current resource once playback has begun. */
    fun retryBrowser(wantsPlay: Boolean = true): Boolean {
        if (closed || browserSession == null) return false
        this.wantsPlay = wantsPlay
        val position = if (browserHasPlayed || browserSuspended) browserPosition() else 0L
        loadBrowserCandidate(prepare = wantsPlay, positionMs = position)
        return true
    }

    /** An explicit page-list choice changes resource groups; failures never cross this boundary. */
    fun selectBrowserResource(resourceId: String, wantsPlay: Boolean = true): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val session = browserSession ?: return false
        if (closed) return false
        val index = session.resources.indexOfFirst { it.id == resourceId }
        if (index < 0) return false
        if (index == session.resourceIndex) return true // Opening/clicking the current row does not restart it.
        rememberPosition(force = true)
        cancelBrowserTimeout()
        session.resourceIndex = index
        session.currentIndex = 0
        browserHasPlayed = false
        this.wantsPlay = wantsPlay
        loadBrowserCandidate(prepare = wantsPlay)
        return true
    }

    private fun browserPosition(): Long = if (engine.currentMediaItem?.mediaId == selection?.id)
        engine.currentPosition.coerceAtLeast(0L) else browserResumePositionMs

    /**
     * Pausing rendering alone can leave a CacheDataSource writable hole open.
     * Stop the browser media period so its loader closes/commits that hole and
     * the independent full downloader can continue. Keep the same Player and
     * media item/timeline, selection, speed and track parameters for resumption.
     */
    private fun suspendBrowserPlayback() {
        if (closed || browserSession == null) return
        wantsPlay = false
        cancelBrowserTimeout()
        if (!browserSuspended) {
            val previous = snapshot()
            val retained = browserPausedUi
            browserResumePositionMs = browserPosition()
            browserPausedUi = previous.copy(positionMs = browserResumePositionMs,
                durationMs = previous.durationMs.takeIf { it > 0 } ?: retained?.durationMs ?: previous.durationMs,
                seekable = previous.seekable || retained?.seekable == true,
                videoWidth = previous.videoWidth.takeIf { it > 0 } ?: retained?.videoWidth ?: 0,
                videoHeight = previous.videoHeight.takeIf { it > 0 } ?: retained?.videoHeight ?: 0)
            generation.next() // A source being constructed must not start after this pause.
            browserSuspended = true
            browserDeferred = false
            preparing = false
            syncingTransport = true
            try {
                engine.playWhenReady = false
                engine.stop() // Deliberately keep media items and their timeline.
            } finally { syncingTransport = false }
            releaseBrowserSource()
        }
        onChanged?.invoke()
    }

    private fun shouldYieldNormalCacheWriter(): Boolean {
        val item = selection ?: return false
        if (browserSession != null || item.isLocal() || freshNetwork || preparing ||
            engine.currentMediaItem?.mediaId != item.id) return false
        val task = runCatching { MediaOfflineDownloads.task(app, item.id) }.getOrNull()
        if (task != null && task.state !in setOf(Download.STATE_COMPLETED, Download.STATE_REMOVING)) return true
        return runCatching { MediaAutoSave.snapshot(app, item.id)?.pending == true }.getOrDefault(false)
    }

    /** Existing normal media stays on the same MediaSource; only active save work needs this yield. */
    private fun suspendNormalCachePlayback() {
        if (normalCacheSuspended || !shouldYieldNormalCacheWriter()) return
        normalPausedUi = snapshot()
        normalCacheSuspended = true
        wantsPlay = false
        syncingTransport = true
        try {
            engine.playWhenReady = false
            engine.stop()
        } finally { syncingTransport = false }
        onChanged?.invoke()
    }

    private fun loadBrowserCandidate(prepare: Boolean, positionMs: Long = 0L) {
        val session = browserSession ?: return
        val candidate = session.candidate
        val item = candidate.item
        val ticket = generation.next()
        cancelBrowserTimeout()
        preparing = prepare
        browserDeferred = !prepare
        browserSuspended = false
        browserResumePositionMs = positionMs
        failure = ""
        if (selection?.id != item.id) browserPausedUi = null
        selection = item
        requestedOffline = false; strictOffline = false; freshNetwork = false
        selectionStartedAt = SystemClock.elapsedRealtime(); firstFrameReported = false
        bufferingSince = 0L
        prepareMessage = "候选 ${session.currentIndex + 1}/${session.candidates.size} · 正在准备播放…"
        cacheLabel = "播放后完整缓存；暂停播放不会暂停缓存"
        syncingTransport = true
        try {
            engine.playWhenReady = false
            engine.stop(); engine.clearMediaItems()
            engine.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(if (item.isAudio()) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        } finally { syncingTransport = false }
        releaseBrowserSource()
        playbackReference?.close(); playbackReference = null
        onChanged?.invoke()
        if (!prepare) return
        scheduleBrowserTimeout()
        worker.execute {
            val result = runCatching { candidate.prepare(app) }
            main.post {
                if (!generation.accepts(ticket) || closed || browserSession !== session) {
                    result.getOrNull()?.let { runCatching(it.close) }
                    return@post
                }
                if (result.isFailure) {
                    browserFailed("无法准备当前媒体，可重试或返回网页刷新来源")
                    return@post
                }
                val prepared = result.getOrThrow()
                browserSource = prepared
                try {
                    // Reference accounting is independent of the download preflight.
                    // Source factories still allow compatible immediate streaming.
                    playbackReference = MediaOfflineDownloads.acquirePlaybackReference(item.id)
                    val media = prepared.media.buildUpon().setMediaId(item.id)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.displayTitle())
                            .setArtist(item.originLabel().take(160)).build()).build()
                    engine.setMediaSource(prepared.factory.createMediaSource(media), positionMs)
                    engine.prepare()
                    preparing = false
                    syncTransport()
                } catch (_: Exception) {
                    browserFailed("无法准备当前媒体，可重试或返回网页刷新来源")
                    return@post
                }
                onChanged?.invoke()
            }
        }
    }

    private fun scheduleBrowserTimeout() {
        val session = browserSession ?: return
        cancelBrowserTimeout()
        if (!wantsPlay || browserHasPlayed || browserDeferred || failure.isNotEmpty()) return
        val index = session.currentIndex
        val resourceId = session.resource.id
        browserTimeout = Runnable {
            browserTimeout = null
            if (!closed && browserSession === session && session.resource.id == resourceId &&
                session.currentIndex == index && !browserHasPlayed && wantsPlay)
                browserFailed("准备播放超时，可重试或返回网页刷新来源")
        }.also { main.postDelayed(it, BROWSER_PREPARE_TIMEOUT_MS) }
    }

    private fun cancelBrowserTimeout() {
        browserTimeout?.let(main::removeCallbacks)
        browserTimeout = null
    }

    private fun browserFailed(message: String) {
        val session = browserSession ?: return
        if (browserSuspended) return
        generation.next() // Late source construction cannot undo a timeout/failure.
        cancelBrowserTimeout()
        preparing = false
        failure = message + if (browserHasPlayed) "；已开始播放，未切换到其他视频" else ""
        syncTransport()
        onChanged?.invoke()
        if (browserHasPlayed || !wantsPlay || session.currentIndex + 1 >= session.candidates.size) return
        val failedIndex = session.currentIndex
        val failedResourceId = session.resource.id
        // Do not replace a source from inside ExoPlayer's listener dispatch.
        // A user pause or new session before this runnable wins over fallback.
        main.post {
            if (!closed && browserSession === session && session.resource.id == failedResourceId && session.currentIndex == failedIndex &&
                !browserHasPlayed && wantsPlay && failure.isNotEmpty()) {
                session.currentIndex += 1
                loadBrowserCandidate(prepare = true)
            }
        }
    }

    private fun browserError(error: PlaybackException): String = MediaPlaybackAddressPolicy.describe(error) ?: when {
        error.errorCode in 6000..6999 -> "此媒体需要播放器授权许可，当前会话未配置"
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接超时"
        error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "服务器拒绝请求或链接已失效"
        error.errorCode in 2000..2999 -> "网络或网页请求上下文暂不可用"
        error.errorCode in 3000..3999 -> "未能识别返回的媒体内容"
        error.errorCode in 4000..4999 -> "媒体格式或设备解码不支持"
        else -> "当前媒体播放失败"
    }

    private fun releaseBrowserSource() {
        browserSource?.let { runCatching(it.close) }
        browserSource = null
    }

    private fun releaseBrowserSession() {
        cancelBrowserTimeout()
        releaseBrowserSource()
        browserSession?.let { MediaBrowserSessions.release(it.token) }
        browserSession = null
        browserDeferred = false
        browserSuspended = false
        browserResumePositionMs = 0L
        browserPausedUi = null
        browserHasPlayed = false
        browserCacheStarted.clear()
    }

    private fun requestedOfflineFor(offline: Boolean, cacheOnly: Boolean) = offline || cacheOnly
    fun toggleFromPip() { if (!closed) toggle() }
    fun toggle() {
        if (!closed && browserSession != null) { setWantsPlay(!wantsPlay); return }
        if (!closed && normalCacheSuspended) { setWantsPlay(!wantsPlay); return }
        if (closed || preparing || failure.isNotEmpty()) return
        if (engine.playbackState == Player.STATE_ENDED) {
            engine.seekToDefaultPosition(); wantsPlay = true
        } else wantsPlay = !wantsPlay
        syncTransport(); onChanged?.invoke()
    }
    fun pause() {
        if (closed) return
        if (browserSession != null) { suspendBrowserPlayback(); return }
        if (shouldYieldNormalCacheWriter()) { suspendNormalCachePlayback(); return }
        wantsPlay = false
        cancelBrowserTimeout()
        syncTransport(); onChanged?.invoke()
    }
    fun stopSelection() {
        if (closed) return
        rememberPosition(force = true)
        generation.next()
        normalCacheSuspended = false; normalPausedUi = null
        wantsPlay = false
        preparing = false
        failure = ""
        cacheLabel = ""
        prepareMessage = "播放会话已停止"
        selection = null
        requestedOffline = false
        strictOffline = false
        freshNetwork = false
        syncingTransport = true
        try {
            engine.playWhenReady = false
            engine.stop()
            engine.clearMediaItems()
        } finally {
            syncingTransport = false
        }
        playbackReference?.close(); playbackReference = null
        releaseBrowserSession()
        onChanged?.invoke()
    }
    fun seek(delta: Long) { PlaybackMath.seek(engine.currentPosition, delta, engine.duration, engine.isCurrentMediaItemSeekable)?.let(engine::seekTo) }
    fun seekFraction(value: Int) {
        if (PlaybackMath.canSeek(engine.duration, engine.isCurrentMediaItemSeekable))
            PlaybackMath.fromSlider(value, engine.duration)?.let(engine::seekTo)
    }
    fun setSpeed(value: Float) { engine.setPlaybackSpeed(PlaybackMath.speed(value)); onChanged?.invoke() }
    fun snapshot(): PlayerUiSnapshot {
        val size = engine.videoSize
        if (browserSuspended || normalCacheSuspended) {
            val paused = (if (browserSuspended) browserPausedUi else normalPausedUi) ?: PlayerUiSnapshot()
            val position = if (browserSuspended) browserPosition() else engine.currentPosition.coerceAtLeast(0L)
            return paused.copy(preparing = false, buffering = false, playing = false,
                wantsPlay = false, ended = false, positionMs = position,
                speed = engine.playbackParameters.speed,
                message = if (failure.isEmpty()) "已暂停" else "播放未完成", error = failure,
                cacheLabel = cacheLabel, bufferedPositionMs = position)
        }
        return PlayerUiSnapshot(preparing, engine.playbackState == Player.STATE_BUFFERING,
            engine.isPlaying, wantsPlay, engine.playbackState == Player.STATE_ENDED,
            engine.currentPosition.coerceAtLeast(0), engine.duration, engine.isCurrentMediaItemSeekable,
            engine.playbackParameters.speed,
            when {
                failure.isNotEmpty() -> "播放未完成"
                browserDeferred -> "已安排缓存和保存；点击播放可开始观看"
                preparing -> prepareMessage
                engine.playbackState == Player.STATE_BUFFERING -> "正在缓冲…"
                engine.playbackState == Player.STATE_ENDED -> "播放结束"
                engine.isPlaying -> "正在播放"
                engine.playbackState == Player.STATE_READY -> if (wantsPlay) "等待播放条件／音频焦点" else "已暂停"
                else -> "准备播放…"
            }, failure, cacheLabel, size.width, size.height,
            engine.mediaMetadata.title?.toString()?.take(160).orEmpty(),
            bufferedPositionMs = engine.bufferedPosition.coerceAtLeast(0L))
    }
    fun rememberPosition(force: Boolean = false) {
        // Browser authorization capabilities must never enter normal history.
        if (browserSession != null) return
        val item = selection ?: return
        if (preparing || engine.mediaItemCount == 0) return
        MediaPlaybackHistoryStore.record(app, item, engine.currentPosition,
            engine.duration, force)
    }
    fun close() {
        if (closed) return
        rememberPosition(force = true)
        closed = true; generation.close(); onChanged = null
        worker.shutdownNow(); main.removeCallbacksAndMessages(null)
        engine.removeListener(listener); engine.release()
        playbackReference?.close(); playbackReference = null
        releaseBrowserSession()
    }

    companion object { internal const val BROWSER_PREPARE_TIMEOUT_MS = 12_000L }
}
