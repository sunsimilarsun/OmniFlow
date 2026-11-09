package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Sole application-context Player owned by MediaPlaybackService. No download mutation here. */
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
    private var preparation: Preparation? = null
    /** Owns a worker's result until the main thread claims it or cancels it. */
    private class Preparation {
        val cancellation = CancellationSignal()
        var future: Future<*>? = null
        private var cancelled = false
        private var readyReference: java.io.Closeable? = null

        fun offerReference(reference: java.io.Closeable?): Boolean {
            val accepted = synchronized(this) {
                if (cancelled) false else { readyReference = reference; true }
            }
            if (!accepted) reference?.close()
            return accepted
        }

        @Synchronized
        fun takeReference(): java.io.Closeable? = readyReference.also { readyReference = null }

        fun cancel() {
            val reference = synchronized(this) {
                cancelled = true
                readyReference.also { readyReference = null }
            }
            try { future?.cancel(true); cancellation.cancel() }
            finally { reference?.close() }
        }
    }
    private val bufferingWatchdog = object : Runnable {
        override fun run() {
            if (closed) return
            if (player.playbackState == Player.STATE_BUFFERING && this@PlaybackSessionOwner.wantsPlay) {
                val now = SystemClock.elapsedRealtime()
                if (bufferingSince == 0L || player.bufferedPosition > bufferedAtStart) {
                    bufferingSince = now; bufferedAtStart = player.bufferedPosition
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
    var onChanged: (() -> Unit)? = null
    val player: ExoPlayer = ExoPlayer.Builder(app).build().apply {
        setHandleAudioBecomingNoisy(true)
        setWakeMode(C.WAKE_MODE_LOCAL)
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    }
    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!firstFrameReported && selectionStartedAt > 0) {
                firstFrameReported = true
                android.util.Log.i("OmniFlowMediaPerf", "first_frame_ms=" + (SystemClock.elapsedRealtime() - selectionStartedAt))
            }
        }
        override fun onEvents(player: Player, events: Player.Events) { onChanged?.invoke() }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // System/MediaController pause (including becoming-noisy) must win
            // even while a media source is preparing asynchronously. Ignoring
            // this event would start playing again as soon as prepare completes.
            if (!syncingTransport) this@PlaybackSessionOwner.wantsPlay = playWhenReady
        }
        override fun onPlayerError(error: PlaybackException) {
            val code = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            val transfer = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<MediaTransferException>().firstOrNull()
            // Do not expose exception messages containing signed URLs or headers.
            failure = if (transfer != null) MediaUiErrors.describe(transfer)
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
    init { check(Looper.myLooper() == Looper.getMainLooper()); player.addListener(listener); main.post(bufferingWatchdog) }

    /** Activity visibility no longer owns playback lifetime; MediaSessionService does. */
    @Deprecated("MEDIA-A2 service owns playback lifetime")
    fun setVisible(visible: Boolean) = Unit
    @Deprecated("MEDIA-A2 service owns playback lifetime")
    fun setPip(active: Boolean) = Unit
    fun setWantsPlay(value: Boolean) {
        if (closed) return
        wantsPlay = value
        syncTransport()
        onChanged?.invoke()
    }
    private fun syncTransport() {
        if (closed) return
        syncingTransport = true
        // Keep the intended transport state observable while a source is being
        // prepared off-thread. Forcing false here would make a controller's
        // false -> false pause invisible and let preparation restart playback.
        try { player.playWhenReady = wantsPlay && failure.isEmpty() }
        finally { syncingTransport = false }
    }
    fun select(item: MediaPlaylistStore.Item, offline: Boolean, cacheOnly: Boolean, positionMs: Long = 0L, speed: Float = 1f) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed) return
        val ticket = generation.next()
        cancelPreparation()
        rememberPosition(force = true)
        selection = item; requestedOffline = offline || cacheOnly; strictOffline = cacheOnly
        selectionStartedAt = SystemClock.elapsedRealtime(); firstFrameReported = false
        bufferingSince = 0L
        preparing = true; failure = ""; prepareMessage = "正在准备播放资源…"; cacheLabel = ""
        syncingTransport = true
        try {
            player.stop(); player.clearMediaItems()
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(if (item.isAudio()) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            player.setPlaybackSpeed(PlaybackMath.speed(speed))
        }
        finally { syncingTransport = false }
        playbackReference?.close(); playbackReference = null
        onChanged?.invoke()
        val pending = Preparation().also { preparation = it }
        pending.future = worker.submit {
            var reference: java.io.Closeable? = null
            val result = runCatching {
                pending.cancellation.throwIfCanceled()
                // Acquiring a session reference may inspect the persistent
                // DownloadIndex; it must not run on the player's main Looper.
                if (!item.isLocal()) reference = MediaOfflineDownloads.acquirePlaybackReference(item.id)
                pending.cancellation.throwIfCanceled()
                val factory = if (item.isLocal()) {
                    // Grants may disappear after a provider update or reboot.
                    // Never fall through to network or raw filesystem access.
                    app.contentResolver.openAssetFileDescriptor(Uri.parse(item.url), "r", pending.cancellation)?.use { }
                        ?: error("LOCAL_URI_UNREADABLE")
                    DefaultMediaSourceFactory(app).setDataSourceFactory(DefaultDataSource.Factory(app))
                } else if (requestedOfflineFor(offline, cacheOnly))
                    MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly, item.url, item.headers(), item.kind)
                else MediaPlaybackCache.mediaSourceFactory(app, item.headers(), item.url, item.kind)
                pending.cancellation.throwIfCanceled()
                val media = if (item.isLocal()) MediaItem.fromUri(item.url) else
                    MediaOfflineDownloads.playbackItem(app, item.url, item.kind, item.headers())
                factory to media
            }
            if (result.isFailure) reference?.close()
            else if (!pending.offerReference(reference)) return@submit
            if (pending.cancellation.isCanceled) return@submit
            main.post {
                if (!generation.accepts(ticket) || closed) { pending.cancel(); return@post }
                preparation = null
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
                playbackReference = pending.takeReference()
                cacheLabel = when {
                    item.isLocal() -> "本地文件 · 使用已授予的读取权限"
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
                    player.setMediaSource(factory.createMediaSource(media), positionMs.coerceAtLeast(0L))
                    player.prepare(); preparing = false; syncTransport()
                } catch (_: Exception) {
                    playbackReference?.close(); playbackReference = null
                    preparing = false; failure = "无法准备所选资源；未自动切换线路"; syncTransport()
                }
                onChanged?.invoke()
            }
        }
    }
    private fun cancelPreparation() {
        preparation?.cancel()
        preparation = null
    }
    private fun requestedOfflineFor(offline: Boolean, cacheOnly: Boolean) = offline || cacheOnly
    fun toggleFromPip() { if (!closed) toggle() }
    fun toggle() {
        if (closed || preparing || failure.isNotEmpty()) return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekToDefaultPosition(); wantsPlay = true
        } else wantsPlay = !wantsPlay
        syncTransport(); onChanged?.invoke()
    }
    fun pause() {
        if (closed) return
        wantsPlay = false
        syncTransport(); onChanged?.invoke()
    }
    fun stopSelection() {
        if (closed) return
        rememberPosition(force = true)
        generation.next()
        cancelPreparation()
        wantsPlay = false
        preparing = false
        failure = ""
        cacheLabel = ""
        prepareMessage = "播放会话已停止"
        selection = null
        requestedOffline = false
        strictOffline = false
        syncingTransport = true
        try {
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        } finally {
            syncingTransport = false
        }
        playbackReference?.close(); playbackReference = null
        onChanged?.invoke()
    }
    fun seek(delta: Long) { PlaybackMath.seek(player.currentPosition, delta, player.duration, player.isCurrentMediaItemSeekable)?.let(player::seekTo) }
    fun seekFraction(value: Int) {
        if (PlaybackMath.canSeek(player.duration, player.isCurrentMediaItemSeekable))
            PlaybackMath.fromSlider(value, player.duration)?.let(player::seekTo)
    }
    fun setSpeed(value: Float) { player.setPlaybackSpeed(PlaybackMath.speed(value)); onChanged?.invoke() }
    fun snapshot(): PlayerUiSnapshot {
        val size = player.videoSize
        return PlayerUiSnapshot(preparing, player.playbackState == Player.STATE_BUFFERING,
            player.isPlaying, wantsPlay, player.playbackState == Player.STATE_ENDED,
            player.currentPosition.coerceAtLeast(0), player.duration, player.isCurrentMediaItemSeekable,
            player.playbackParameters.speed,
            when {
                failure.isNotEmpty() -> "播放未完成"
                preparing -> prepareMessage
                player.playbackState == Player.STATE_BUFFERING -> "正在缓冲…"
                player.playbackState == Player.STATE_ENDED -> "播放结束"
                player.isPlaying -> "正在播放"
                player.playbackState == Player.STATE_READY -> if (wantsPlay) "等待播放条件／音频焦点" else "已暂停"
                else -> "准备播放…"
            }, failure, cacheLabel, size.width, size.height,
            player.mediaMetadata.title?.toString()?.take(160).orEmpty(),
            bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L))
    }
    fun rememberPosition(force: Boolean = false) {
        val item = selection ?: return
        if (preparing || player.mediaItemCount == 0) return
        MediaPlaybackHistoryStore.record(app, item, player.currentPosition,
            player.duration, force)
    }
    fun close() {
        if (closed) return
        rememberPosition(force = true)
        closed = true; generation.close(); onChanged = null
        cancelPreparation()
        worker.shutdownNow(); main.removeCallbacksAndMessages(null)
        player.removeListener(listener); player.release()
        playbackReference?.close(); playbackReference = null
    }
}
