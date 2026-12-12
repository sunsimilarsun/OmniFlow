package dev.omniflow.omniflow

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID
import java.util.concurrent.Executors

/** B03: private playback Activity. No independent downloader, WebView, or AI runtime. */
@OptIn(UnstableApi::class)
class MediaPlayerActivity : Activity() {
    companion object {
        const val EXTRA_URL = "omniflow.media.url"
        const val EXTRA_KIND = "omniflow.media.kind"
        const val EXTRA_TITLE = "omniflow.media.title"
        const val EXTRA_REFERER = "omniflow.media.safeReferer"
        const val EXTRA_USER_AGENT = "omniflow.media.safeUserAgent"
        const val EXTRA_USE_OFFLINE = "omniflow.media.useOffline"
        const val EXTRA_CACHE_ONLY = "omniflow.media.cacheOnly"
        const val EXTRA_MEDIA_ERROR = "omniflow.media.error"
        const val EXTRA_PLAYLIST_TOKEN = "omniflow.media.playlistToken"
        const val EXTRA_RESUME_SESSION = "omniflow.media.resumeSession"
        const val EXTRA_BROWSER_SESSION = "omniflow.media.browserSession"
        const val EXTRA_RESOURCE_ID = "omniflow.media.resourceId"
        const val RESULT_TRY_OTHER = Activity.RESULT_FIRST_USER
        private const val STATE_POSITION = "omniflow.media.position"
        private const val STATE_SPEED = "omniflow.media.speed"
        private const val STATE_WANTS = "omniflow.media.wantsPlay"
        private const val STATE_ORIENTATION = "omniflow.media.normalOrientation"
        private const val STATE_MODE = "omniflow.media.mode"
        private const val NOTIFICATION_REQUEST = 5301
        private const val STATE_AUDIO_MINI = "omniflow.audio.mini"
        private const val STATE_AUDIO_REPEAT = "omniflow.audio.repeat"
        private const val STATE_AUDIO_SLEEP = "omniflow.audio.sleepDeadline"
        private const val STATE_AUDIO_STOP_END = "omniflow.audio.stopAtEnd"
        private const val STATE_FRESH_NETWORK = "omniflow.media.freshNetwork"
        private const val STATE_SAVE_OPERATION = "omniflow.media.saveOperation"
        private const val STATE_BROWSER_SAVE_REQUESTED = "omniflow.media.browserSaveRequested"
    }
    private class Retained(val owner: PlaybackSessionClient?, val controlToken: String, val normalOrientation: Int,
                           val deferredRestore: SelectionRequest?, val saveOperation: MediaEntryState)
    private data class SelectionRequest(val item: MediaPlaylistStore.Item, val offline: Boolean, val strict: Boolean, val position: Long, val speed: Float, val freshNetwork: Boolean = false)
    private lateinit var owner: PlaybackSessionClient
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var resumeExistingSession = false
    private var coldProcessRestore = false
    private lateinit var panel: MediaPlayerPanel
    private lateinit var modes: PlayerModeController
    private lateinit var modeState: PlayerModeState
    private lateinit var downloads: DownloadTaskProjection
    private var controlToken = ""
    private var playlistToken: String? = null
    private var browserToken: String? = null
    private var browserSaveRequested = false
    private var browserSelectionPending = false
    private var playlist = emptyList<MediaPlaylistStore.Item>()
    private var playlistRestored = false
    private var playlistLoading = false
    private var playlistLoadGeneration = 0L
    private val audioQueue = AudioQueueState()
    private var audioMini = false
    private var current: MediaPlaylistStore.Item? = null
    private var uiReady = false
    private var normalOrientation = -1
    private var retryRequest: SelectionRequest? = null
    private var deferredRestore: SelectionRequest? = null
    private var adoptSavedCacheFor: String? = null
    private var sampleId = ""
    private var sampleBytes = 0L
    private var sampleAt = 0L
    private var started = false
    private var everStarted = false
    private var pendingBrowserSelection: (() -> Unit)? = null
    private var selectionGeneration = 0L
    private var activityError = ""
    private var lastError = ""
    private var sheet: Dialog? = null
    private var saveOperation = MediaEntryState()
    private var saveObserver: (() -> Unit)? = null
    private var saveVisible = false
    private var saveBusy = false
    // Keep the field API-neutral so Android 24–32 can load/inspect this class.
    private var backCallback: Any? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r,"omniflow-player-state").apply { isDaemon=true } }
    private val tick = object : Runnable {
        override fun run() {
            if (started && !isFinishing && !isDestroyed) {
                checkAudioTimer()
                render()
                main.postDelayed(this, 1000)
            }
        }
    }
    private fun actuallyPip() = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerBackCallback()
        window.statusBarColor = Color.rgb(16,24,23); window.navigationBarColor = Color.rgb(16,24,23)
        window.decorView.systemUiVisibility = 0
        // A standalone Media component may receive only a URL from an external
        // ACTION_VIEW/ACTION_SEND. Never interpret caller-supplied internal
        // cache/authorization/headers as trusted media capabilities.
        val incoming = intent
        val external = savedInstanceState == null &&
            (incoming?.action == Intent.ACTION_VIEW || incoming?.action == Intent.ACTION_SEND)
        val source = if (savedInstanceState != null) savedInstanceState else if (external) {
            val raw = if (incoming?.action == Intent.ACTION_VIEW) incoming.dataString
                else incoming?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            val safe = raw?.let(MediaSourcePolicy::safeHttpUrl)
            if (safe == null) {
                Toast.makeText(this, "不支持的媒体分享链接；仅接受 HTTP/HTTPS URL",
                    Toast.LENGTH_LONG).show()
                setResult(RESULT_CANCELED)
                finish()
                return
            }
            Bundle().apply {
                putString(EXTRA_URL, safe)
                putString(EXTRA_KIND, MediaSourcePolicy.detectKind(safe) ?: "VIDEO")
                putString(EXTRA_TITLE,
                    runCatching { android.net.Uri.parse(safe).host }.getOrNull().orEmpty())
            }
        } else incoming?.extras ?: Bundle()
        resumeExistingSession = source.getBoolean(EXTRA_RESUME_SESSION, false)
        browserToken = source.getString(EXTRA_BROWSER_SESSION)
            ?: if (resumeExistingSession) MediaPlaybackRuntime.currentState()?.browserSessionToken else null
        browserSelectionPending = browserToken != null
        browserSaveRequested = source.getBoolean(STATE_BROWSER_SAVE_REQUESTED, false)
        val browserSession = browserToken?.let(MediaBrowserSessions::peek)
        if (browserToken != null && browserSession == null) {
            notify("网页播放会话已结束，请返回网页重新选择资源；已开始的缓存和保存任务保留。")
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val runtimeItem = if (resumeExistingSession) MediaPlaybackRuntime.currentItem() else null
        val intentItem = MediaPlaylistStore.item(
            source.getString(EXTRA_URL).orEmpty(),
            source.getString(EXTRA_KIND).orEmpty(),
            source.getString(EXTRA_TITLE).orEmpty(),
            mapOf(
                "Referer" to source.getString(EXTRA_REFERER).orEmpty(),
                "User-Agent" to source.getString(EXTRA_USER_AGENT).orEmpty(),
            ),
        )?.let { item ->
            val savedId = source.getString(EXTRA_RESOURCE_ID)
            if (!external && (source.getBoolean(EXTRA_USE_OFFLINE, false) || source.getBoolean(EXTRA_CACHE_ONLY, false)) &&
                savedId?.matches(Regex("[a-f0-9]{64}")) == true) item.copy(id = savedId) else item
        }
        val initial = browserSession?.candidate?.item ?: runtimeItem ?: intentItem
        if (initial == null) {
            setResult(RESULT_CANCELED)
            if (!resumeExistingSession && !external &&
                source.getString(EXTRA_URL).isNullOrEmpty()) {
                // Opening the Media module alone should lead to a useful
                // library/input surface, not immediately close the app.
                startActivity(Intent(this, MediaDownloadsActivity::class.java))
            } else {
                Toast.makeText(this, "媒体链接或播放会话已失效", Toast.LENGTH_LONG).show()
            }
            finish()
            return
        }

        @Suppress("DEPRECATION")
        val retained = lastNonConfigurationInstance as? Retained
        saveOperation = retained?.saveOperation ?: MediaEntryState.restore(savedInstanceState?.getBundle(STATE_SAVE_OPERATION))
        deferredRestore = retained?.deferredRestore
        // A saved Bundle after process death is history, not user authorization
        // to resume network playback automatically.
        coldProcessRestore = savedInstanceState != null &&
            retained?.owner == null && MediaPlaybackRuntime.currentItem() == null
        controlToken = retained?.controlToken ?: UUID.randomUUID().toString()
        modeState = PlayerModeState(
            runCatching { PlayerDisplayMode.valueOf(source.getString(STATE_MODE).orEmpty()) }
                .getOrDefault(PlayerDisplayMode.NORMAL),
        )
        if (actuallyPip()) modeState.pipConfirmed()
        normalOrientation = retained?.normalOrientation ?: source.getInt(STATE_ORIENTATION, requestedOrientation)
        modes = PlayerModeController(this, controlToken, normalOrientation)
        current = retained?.owner?.selection ?: runtimeItem ?: initial
        playlist = listOfNotNull(current)
        audioQueue.replace(playlist.filter { it.isAudio() }.map { it.id }, current?.id.orEmpty())
        audioMini = source.getBoolean(STATE_AUDIO_MINI, false)
        playlistToken = source.getString(EXTRA_PLAYLIST_TOKEN)
            ?: if (resumeExistingSession) MediaPlaybackRuntime.currentPlaylistToken() else null

        panel = MediaPlayerPanel(this, ::action) {
            if (this::owner.isInitialized) owner.seekFraction(it)
        }
        panel.setItem(current!!)
        panel.setBrowserEntry(browserToken != null)
        panel.setAudioMini(audioMini)
        setContentView(panel)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            panel.setOnApplyWindowInsetsListener { _, insets ->
                val pip = modeState.mode == PlayerDisplayMode.PIP
                val types = if (modeState.mode == PlayerDisplayMode.NORMAL)
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                else WindowInsets.Type.displayCutout()
                val safe = insets.getInsets(types)
                panel.setPadding(
                    if (pip) 0 else safe.left,
                    if (pip) 0 else safe.top,
                    if (pip) 0 else safe.right,
                    if (pip) 0 else safe.bottom,
                )
                panel.setMode(modeState.mode)
                insets
            }
            panel.requestApplyInsets()
        }

        downloads = DownloadTaskProjection(applicationContext) { task, error, loading ->
            renderDownload(task, error, loading)
        }
        saveObserver = { if (saveVisible && !isDestroyed && !isFinishing) consumeSaveCompletion() }
        saveOperation.observer = saveObserver
        applyMode()

        val retainedClient = retained?.owner
        if (retainedClient != null) {
            attachController(retainedClient, initial, source, selectInitial = false)
        } else {
            controllerFuture = PlaybackSessionClient.connect(applicationContext) { outcome ->
                controllerFuture = null
                if (isDestroyed || isFinishing) {
                    outcome.getOrNull()?.close()
                    return@connect
                }
                outcome.onSuccess { client ->
                    if (resumeExistingSession && client.selection == null) {
                        client.close()
                        activityError = "原播放会话已经结束；未自动重新请求媒体"
                        notify(activityError)
                        finish()
                    } else {
                        val live = client.selection
                        val requestedOffline = source.getBoolean(EXTRA_USE_OFFLINE, false)
                        val requestedStrict = source.getBoolean(EXTRA_CACHE_ONLY, false)
                        // Activity recreation and re-opening the same already active item
                        // must not prepare/re-request it a second time.
                        val canReuse = live?.id == initial.id && client.browserSessionToken == browserToken &&
                            (!requestedOffline || client.requestedOffline) &&
                            (!requestedStrict || client.strictOffline)
                        attachController(
                            client,
                            initial,
                            source,
                            selectInitial = !resumeExistingSession && !canReuse,
                        )
                    }
                }.onFailure {
                    activityError = "无法连接系统媒体会话；未启动隐藏播放器"
                    notify(activityError)
                    finish()
                }
            }
        }
    }

    private fun attachController(
        client: PlaybackSessionClient,
        initial: MediaPlaylistStore.Item,
        source: Bundle,
        selectInitial: Boolean,
    ) {
        if (isDestroyed || isFinishing) { client.close(); return }
        owner = client
        owner.onChanged = { if (!isDestroyed && !isFinishing) render() }
        panel.videoView.player = owner.player
        PlayerPipActionReceiver.register(controlToken, owner)

        val live = owner.selection
        if (live != null && (!selectInitial || browserToken == null)) {
            current = live
            panel.setItem(live)
            if (browserToken == null && !live.isLocal()) downloads.watch(live.url, live.headers(), live.id)
        } else {
            current = initial
            panel.setItem(initial)
            if (browserToken == null && !initial.isLocal()) downloads.watch(initial.url, initial.headers(), initial.id)
        }
        uiReady = true
        downloads.setVisible(started && browserToken == null && current?.isLocal() != true)

        val token = browserToken
        if (token != null) {
            val session = MediaBrowserSessions.peek(token)
            if (session == null) { notify("网页会话已结束，请返回网页重新选择"); finish(); return }
            fun browserReady() {
                if (isDestroyed || isFinishing) return
                browserSelectionPending = false
                if (session.saveOnly && !browserSaveRequested && session.consumeInitialSaveRequest()) {
                    browserSaveRequested = true
                    saveCurrentMedia()
                }
                render()
            }
            if (selectInitial) {
                val begin = {
                    val receipt = owner.selectBrowser(token, !session.saveOnly && started && source.getBoolean(STATE_WANTS, true))
                    receipt.addListener({
                        if (!isDestroyed && !isFinishing) {
                            if (runCatching { receipt.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS) {
                                browserSelectionPending = false
                                activityError = "无法接入网页播放会话，请返回网页重新选择资源"
                                render()
                            } else browserReady()
                        }
                    }, { task -> main.post(task) })
                }
                if (!started && !everStarted) pendingBrowserSelection = begin else begin()
            } else browserReady()
            if (started) { main.removeCallbacks(tick); tick.run() }
            return
        }

        if (selectInitial) {
            val requested = SelectionRequest(initial,
                source.getBoolean(EXTRA_USE_OFFLINE, false),
                source.getBoolean(EXTRA_CACHE_ONLY, false),
                source.getLong(STATE_POSITION, -1L), source.getFloat(STATE_SPEED, 1f), source.getBoolean(STATE_FRESH_NETWORK, false))
            if (coldProcessRestore) {
                // prepare() also buffers when playWhenReady=false. Restoring a
                // paused Activity must not silently probe or read the network.
                deferredRestore = requested
            } else select(requested.item, requested.offline, requested.strict,
                requested.position, requested.speed, source.getBoolean(STATE_WANTS, true), requested.freshNetwork)
        }
        loadPlaylist(applyToSession = !selectInitial && !resumeExistingSession && playlistToken != MediaPlaybackRuntime.currentPlaylistToken())
        render()
        if (started) { main.removeCallbacks(tick); tick.run() }
    }

    private fun loadPlaylist(applyToSession: Boolean = false){
        val token=playlistToken
        val expectedSessionToken = MediaPlaybackRuntime.currentPlaylistToken()
        val expectedItemId = current?.id
        val ticket = ++playlistLoadGeneration
        playlistLoading = true
        io.execute {
            val found=MediaPlaylistUi.loadQueue(applicationContext, token, expectedItemId)
            main.post {
                if(isDestroyed||isFinishing || ticket != playlistLoadGeneration)return@post
                playlistLoading = applyToSession && token != null && found != null && current != null
                val selected=current
                playlist=if(found.isNullOrEmpty()) listOfNotNull(selected) else {
                    val restored=found.distinctBy { it.id }.take(MediaPlaylistStore.MAX_ITEMS)
                    if (selected==null || restored.any { it.id==selected.id }) restored
                    else restored.take(MediaPlaylistStore.MAX_ITEMS-1)+selected
                }
                playlistRestored=found!=null
                if (selected?.isAudio() == true) {
                    audioQueue.replace(playlist.filter { it.isAudio() }.map { it.id }, selected.id)
                }
                if (applyToSession && token != null && found != null && selected != null) {
                    val receipt = owner.updateQueue(token, selected.id, expectedSessionToken)
                    receipt.addListener({
                        if (isDestroyed || isFinishing || ticket != playlistLoadGeneration) return@addListener
                        playlistLoading = false
                        if (runCatching { receipt.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS) {
                            notify("当前播放已变化，未替换队列")
                            playlistToken = MediaPlaybackRuntime.currentPlaylistToken(); loadPlaylist()
                        } else updateAudioQueueUi()
                    }, { task -> main.post(task) })
                }
                // This is a read-only UI list. The service attaches the queue
                // atomically with SELECT, so UI restoration cannot reset playback.
                updateAudioQueueUi()
            }
        }
    }
    private fun select(item: MediaPlaylistStore.Item, requestedOffline: Boolean = false,
                       requestedStrict: Boolean = false, position: Long = 0L,
                       speed: Float = owner.snapshot().speed, wantsPlay: Boolean? = null,
                       freshNetwork: Boolean = false) {
        retryRequest = SelectionRequest(item, requestedOffline, requestedStrict, position, speed, freshNetwork)
        val requestedPlaylistToken = playlistToken
        val ticket = ++selectionGeneration
        fun complete(task: Download?, resumeAt: Long) {
            if (isDestroyed || isFinishing || ticket != selectionGeneration) return
            if (requestedStrict && task?.state != Download.STATE_COMPLETED) {
                activityError = "严格离线资源不再处于已完成状态；未回退网络"; render(); return
            }
            val reuse = MediaOfflineDownloads.reuseModeForState(task?.state)
            if (reuse == MediaOfflineDownloads.ReuseMode.BUSY) {
                activityError = "该资源正在移除或重建，请稍后重试"; render(); return
            }
            val offline = !freshNetwork && !item.isLocal() && (requestedOffline || requestedStrict || reuse != MediaOfflineDownloads.ReuseMode.NONE)
            val strict = !freshNetwork && !item.isLocal() && (requestedStrict || reuse == MediaOfflineDownloads.ReuseMode.COMPLETED)
            activityError = ""; lastError = ""
            // History/index reads may finish after onStop has already paused
            // the prior session. Do not let their late SELECT restart hidden
            // video; audio and confirmed PiP retain their background behavior.
            val playbackIntent = if (!item.isAudio() && !started && !actuallyPip()) false else wantsPlay
            val receipt = owner.select(item, offline, strict, resumeAt, speed, playbackIntent, requestedPlaylistToken, freshNetwork)
            receipt.addListener({
                if (isDestroyed || isFinishing || ticket != selectionGeneration) return@addListener
                if (runCatching { receipt.get() }.getOrNull()?.resultCode != SessionResult.RESULT_SUCCESS) {
                    activityError = "媒体会话没有接受本次选源"; render(); return@addListener
                }
                retryRequest = null; current = item
                if (playlist.none { it.id == item.id }) playlist = (playlist + item).take(MediaPlaylistStore.MAX_ITEMS)
                if (item.isAudio()) {
                    if (!audioQueue.select(item.id)) audioQueue.replace(playlist.filter { it.isAudio() }.map { it.id }, item.id)
                } else audioMini = false
                panel.setItem(item); panel.setAudioMini(audioMini); updateAudioQueueUi()
                if (!item.isLocal()) downloads.watch(item.url, item.headers(), item.id)
                loadPlaylist(); render()
            }, java.util.concurrent.Executor { main.post(it) })
        }
        fun resumeAt() = if (position < 0) MediaPlaybackHistoryStore.position(applicationContext, item.id) else position
        if (item.isLocal() || freshNetwork) {
            io.execute { val restored = resumeAt(); main.post { complete(null, restored) } }
            return
        }
        MediaOfflineDownloads.initialize(this) { initialized ->
            if (isDestroyed || isFinishing || ticket != selectionGeneration) return@initialize
            if (initialized.isFailure) { activityError = "无法核对保存资源，请检查存储"; render(); return@initialize }
            val source = runCatching { MediaOfflineDownloads.listSource(this) }.getOrElse {
                activityError = "保存索引暂不可用"; render(); return@initialize
            }
            io.execute {
                val state = runCatching {
                    source.activeDownloads.firstOrNull { it.request.id == item.id } ?: source.index.getDownload(item.id)
                }
                val restored = resumeAt()
                main.post {
                    if (isDestroyed || isFinishing || ticket != selectionGeneration) return@post
                    if (state.isFailure) { activityError = "保存索引暂不可读；未自动重新下载"; render() }
                    else complete(state.getOrNull(), restored)
                }
            }
        }
    }
    private fun action(name:String){
        if (name == "back") { handleBackNavigation(); return }
        if (name == "copy") { copyCurrentLink(); return }
        if (name == "return_web") {
            if (this::owner.isInitialized && owner.browserSessionToken == browserToken) owner.pause()
            finish(); return
        }
        if(!this::owner.isInitialized)return
        if (browserToken != null && owner.browserSessionToken != browserToken) {
            notify("当前网页播放会话已被替换，请返回网页重新选择资源")
            return
        }
        when(name){
            "play"->{
                val state=owner.snapshot()
                val restored = deferredRestore
                if (browserToken != null && state.error.isNotEmpty()) owner.retryBrowser()
                else if (restored != null) {
                    deferredRestore = null
                    select(restored.item, restored.offline, restored.strict, restored.position, restored.speed, wantsPlay = true, freshNetwork = restored.freshNetwork)
                }
                else if(activityError.isNotEmpty()&&retryRequest!=null){val retry=retryRequest!!;select(retry.item,retry.offline,retry.strict,retry.position,retry.speed,wantsPlay=true,freshNetwork=retry.freshNetwork)}
                else if(state.error.isNotEmpty())current?.let{select(it,owner.requestedOffline,owner.strictOffline,state.positionMs,state.speed,wantsPlay=true,freshNetwork=owner.freshNetwork)}
                else owner.toggle()
            }
            "back"->handleBackNavigation()
            "audio_prev"->stepAudio(-1)
            "audio_next"->stepAudio(1)
            "audio_seek_back"->owner.seek(-15000)
            "audio_seek_forward"->owner.seek(15000)
            "audio_collapse"->{audioMini=true;panel.setAudioMini(true)}
            "audio_expand"->{audioMini=false;panel.setAudioMini(false)}
            "audio_more"->showSheet("音频选项","音频控制由系统媒体会话执行；离开页面后仍使用同一播放会话。",listOf(
                "播放队列" to {showPlaylist()},
                "音频来源与下载" to {showDownload()},
                "播放速度" to {action("speed")},
                "音轨与字幕" to {showTrackTypes()},
                "用其他播放器打开" to {openExternalPlayer()},
                "停止播放会话" to {stopPlaybackSession()}
            ))
            "audio_timer"->showAudioTimer()
            "audio_repeat"->{owner.cycleRepeat();main.postDelayed({updateAudioQueueUi();showPlaylist()},100)}
            "seek_back"->owner.seek(-10000)
            "seek_forward"->owner.seek(10000)
            "speed"->showSheet("播放速度","只影响当前播放，不影响保存任务",listOf(.75f,1f,1.25f,1.5f,1.75f,2f).map{value->("${value}×" to {owner.setSpeed(value)})})
            "tracks"->showTrackTypes()
            "external"->openExternalPlayer()
            "copy"->copyCurrentLink()
            "save"->saveCurrentMedia()
            "cache"->toggleWholeCache()
            "playlist"->showPlaylist()
            "download"->showDownload()
            "landscape"->{modeState.fullScreen(false);applyMode()}
            "portrait"->{modeState.fullScreen(true);applyMode()}
            "pip"->enterPip()
        }
    }
    private fun showPlaylist(){
        if (browserToken != null) {
            val session = browserToken?.let(MediaBrowserSessions::peek) ?: return
            val token = session.token
            val rows = session.resources.mapIndexed { index, resource ->
                val item = if (resource.id == session.resource.id) session.candidate.item else resource.candidates.first().item
                val caption = (if (resource.id == session.resource.id) "✓ " else "") + "${index + 1}. " +
                    item.displayTitle() + " · " + (if (item.isAudio()) "音频" else "视频")
                caption to {
                    if (resource.id != session.resource.id && this::owner.isInitialized) {
                        val receipt = owner.selectBrowserResource(token, resource.id)
                        receipt.addListener({
                            if (!isDestroyed && !isFinishing) {
                                if (runCatching { receipt.get().resultCode }.getOrNull() != SessionResult.RESULT_SUCCESS)
                                    notify("网页播放会话已变化，请返回网页重新选择")
                                else activityError = ""
                                render()
                            }
                        }, { task -> main.post(task) })
                    }
                }
            }.toMutableList()
            rows.add("复制当前播放链接" to { copyCurrentLink() })
            rows.add("返回网页更新资源列表" to { action("return_web") })
            showSheet("本页资源（${session.resources.size}）",
                "打开播放器时的资源快照；点选后切换资源，其他缓存和保存继续。当前资源有 ${session.candidates.size} 个候选，只在本资源内自动换源。网页新增资源请返回网页重新打开。", rows)
            return
        }
        val selected=current
        val note=if(playlistRestored)"只切换你选择的资源。排序不改变当前播放位置；原下载不受影响。" else
            if (MediaPlaybackRuntime.currentPlaylistToken() != null) "队列快照已过期或不可读。当前项仍可播放；请从永久歌单重新载入，原后台队列未改动。"
            else "当前只有一项媒体；可从媒体库多选加入队列。"
        val options=playlist
        val rows=options.mapIndexed{index,item->
            val prefix=if(item.id==selected?.id)"✓ " else ""
            val caption=prefix + (index+1).toString() + ". " + item.displayTitle() +
                " · " + item.originLabel()
            caption to {if(item.id!=current?.id)select(item)}
        }.toMutableList()
        if (selected?.isAudio()==true) {
            val mode = when(owner.snapshot().repeatMode) {
                AudioRepeatMode.ORDER -> "顺序播放"
                AudioRepeatMode.ALL -> "列表循环"
                AudioRepeatMode.ONE -> "单曲循环"
            }
            rows.add("播放方式：" + mode + "（点击切换）" to {action("audio_repeat")})
        }
        rows.add("编辑顺序与移除" to {
            if (!playlistRestored && MediaPlaybackRuntime.currentPlaylistToken() != null) notify("队列快照不可读，未修改后台队列")
            else {
                val expectedToken = playlistToken
                MediaPlaylistUi.editItems(this, "编辑当前队列", playlist, current?.id) { applyQueue(it, expectedToken) }
            }
        })
        rows.add("保存当前队列为永久歌单" to { MediaPlaylistUi.saveAs(this, playlist) })
        rows.add("打开永久歌单" to { MediaPlaylistUi.showLibrary(this) })
        rows.add("返回媒体入口选择其他资源" to {
            setResult(RESULT_TRY_OTHER,Intent().putExtra(EXTRA_MEDIA_ERROR,lastError));finish()
        })
        showSheet("播放列表与线路",note,rows)
    }
    private fun applyQueue(items: List<MediaPlaylistStore.Item>, expectedToken: String?) {
        val expected = current?.id ?: return
        io.execute {
            val prepared = runCatching { MediaPlaylistStore.publishOrdered(applicationContext, items) }
            main.post {
                if (isDestroyed || isFinishing) return@post
                val token = prepared.getOrElse { notify("队列无效或超过上限，未修改播放"); return@post }
                val receipt = owner.updateQueue(token, expected, expectedToken)
                receipt.addListener({
                    if (isDestroyed || isFinishing) return@addListener
                    if (runCatching { receipt.get().resultCode }.getOrNull() == SessionResult.RESULT_SUCCESS) {
                        playlistLoadGeneration++; playlistLoading = false
                        playlist = items; playlistToken = token; playlistRestored = true
                        updateAudioQueueUi(); notify("队列已更新，播放位置保持不变")
                    } else notify("当前播放已变化，未修改队列；请重新打开编辑")
                }, { task -> main.post(task) })
            }
        }
    }
    private fun updateAudioQueueUi() {
        if (!this::panel.isInitialized || !this::owner.isInitialized || current?.isAudio() != true) return
        val state = owner.snapshot()
        panel.setAudioQueue(
            state.queuePosition,
            state.queueCount,
            state.canPrevious,
            state.canNext,
            state.repeatMode,
        )
    }

    private fun stepAudio(direction: Int, automatic: Boolean = false) {
        if (current?.isAudio() != true || !this::owner.isInitialized) return
        val state = owner.snapshot()
        val allowed = if (direction < 0) state.canPrevious else state.canNext
        if (!allowed && !automatic) {
            notify("队列已到边界，没有可切换的音频")
            return
        }
        owner.stepQueue(direction, automatic)
        main.postDelayed({ render() }, 100)
    }

    private fun stopPlaybackSession() {
        val receipt = owner.stopSession()
        receipt.addListener(
            {
                val outcome = runCatching { receipt.get() }
                val code = outcome.getOrNull()?.resultCode
                if (!isDestroyed && !isFinishing) {
                    if (code == SessionResult.RESULT_SUCCESS) {
                        finish()
                    } else {
                        notify("停止播放未完成；当前会话保持原状态")
                    }
                }
            },
            java.util.concurrent.Executor { runnable -> main.post(runnable) },
        )
    }

    private fun showAudioTimer() {
        if (current?.isAudio() != true || !this::owner.isInitialized) return
        val rows = listOf(15,30,60).map { minutes ->
            (minutes.toString() + " 分钟后暂停") to {
                owner.sleepMinutes(minutes)
                notify("已设置 " + minutes + " 分钟定时；后台由媒体会话执行")
            }
        } + listOf(
            "本集结束后暂停" to {
                owner.sleepAtEnd()
                notify("本集结束后将暂停")
            },
            "取消定时" to {
                owner.cancelSleep()
                notify("已取消定时关闭")
            },
        )
        showSheet("定时关闭","计时与本集结束动作由同一媒体会话执行，关闭播放器页面不会取消。",rows)
    }

    private fun checkAudioTimer() = Unit

    private fun showDownload(){
        val item=current?:return
        if (browserToken != null) {
            showSheet("缓存与保存", "暂停播放或返回网页后，完整缓存和已安排的保存继续。", listOf(
                "保存文件" to { saveCurrentMedia() },
                "打开缓存与下载管理" to { startActivity(Intent(this, MediaDownloadsActivity::class.java)) },
                "返回网页" to { action("return_web") },
            ))
            return
        }
        if (item.isLocal()) {
            showSheet("本地文件", "此文件通过系统授予的 URI 读取，不创建网络下载。", listOf(
                "用其他播放器打开" to { openExternalPlayer() },
                "返回媒体库" to { startActivity(Intent(this, MediaMainActivity::class.java).putExtra(MediaMainActivity.EXTRA_SECTION, "library")) }
            ))
            return
        }
        val task=downloads.current?.takeIf{it.request.id==item.id}
        val rows=mutableListOf<Pair<String,()->Unit>>()
        when(task?.state){
            null->rows.add("保存当前资源" to {confirmSave(item)})
            Download.STATE_STOPPED->rows.add("继续原下载任务" to {downloadOperation(item,"resume")})
            Download.STATE_FAILED->rows.add("重试原下载任务" to {downloadOperation(item,"retry")})
            Download.STATE_DOWNLOADING,Download.STATE_QUEUED,Download.STATE_RESTARTING->rows.add("暂停当前下载" to {downloadOperation(item,"pause")})
            Download.STATE_COMPLETED->rows.add("使用现有缓存离线播放" to {select(item,true,true,owner.snapshot().positionMs)})
        }
        rows.add("打开下载管理" to {startActivity(Intent(this,MediaDownloadsActivity::class.java))})
        rows.add("不使用旧缓存重新在线播放" to { confirmFreshPlayback(item) })
        rows.add("停止播放会话（保留下载）" to {stopPlaybackSession()})
        rows.add((if(item.isAudio()) "关闭播放器页面，继续后台音频与下载" else "退出播放，保留下载任务") to {finish()})
        val pending = saveOperation.pending
        val progress = when (pending?.phase) {
            MediaEntryState.Phase.PERMISSION -> "正在等待通知授权结果；原保存请求已保留。"
            MediaEntryState.Phase.READY -> "上次选择尚未提交，可以再次确认保存。"
            MediaEntryState.Phase.CHOOSING -> "正在准备或选择保存轨道。"
            MediaEntryState.Phase.SUBMITTED, MediaEntryState.Phase.COMPLETE -> "保存已提交，等待确认；请勿重复操作。"
            MediaEntryState.Phase.REVIEW -> "上次保存结果尚未确认，请先打开下载管理核对；不会自动重复提交。"
            null -> ""
        }
        if (pending?.phase in setOf(MediaEntryState.Phase.PERMISSION, MediaEntryState.Phase.READY)) {
            rows.add("继续原保存请求" to {
                if (pending?.phase == MediaEntryState.Phase.PERMISSION) saveOperation.permissionReturned()
                saveOperation.pending?.let(::enqueue)
            })
        }
        if (pending?.phase in setOf(MediaEntryState.Phase.PERMISSION, MediaEntryState.Phase.READY, MediaEntryState.Phase.REVIEW)) {
            rows.add((if (pending?.phase == MediaEntryState.Phase.REVIEW) "已核对下载记录，关闭待确认提示" else "取消尚未提交的保存请求") to {
                saveOperation.discardUnsubmitted(); showDownload()
            })
        }
        showSheet("下载当前资源",progress + "\n暂停播放和退出页面不会取消持久下载。暂停下载后，播放器仍可能按需联网；选择已保存媒体的严格离线播放可禁止回源。",rows)
    }
    private fun confirmFreshPlayback(item: MediaPlaylistStore.Item) {
        showSheet("重新在线播放？", "这次播放会联网，并完全绕过旧缓存。原下载与缓存保留，不自动删除或重新下载；严格离线模式将为这次播放解除。", listOf(
            "确认联网播放" to {
                if (current?.id == item.id) {
                    adoptSavedCacheFor = null
                    val state = owner.snapshot()
                    select(item, false, false, state.positionMs, state.speed, wantsPlay = true, freshNetwork = true)
                }
            }
        ))
    }
    private fun confirmSave(item:MediaPlaylistStore.Item){
        if(saveBusy||saveOperation.pending!=null||current?.id!=item.id)return
        // Signed-query rotation is only a *hint* about possible prior saves.
        // Scan the original DownloadIndex on the worker; never alias its keys,
        // overwrite its cache or silently restart a different signed request.
        val source=runCatching{MediaOfflineDownloads.listSource(this)}.getOrElse{
            notify("无法读取原下载索引；未启动新任务，保留现有媒体")
            return
        }
        saveBusy=true
        val expectedId=item.id
        io.execute {
            val matches=runCatching {
                MediaOfflineDownloads.suggestCompletedByLocation(
                    source.index,item.url,item.kind)
            }
            main.post {
                saveBusy=false
                if(isFinishing||isDestroyed||current?.id!=expectedId)return@post
                matches.onFailure{
                    notify("无法核对已存签名版本；本次未提交下载")
                }.onSuccess{found->
                    if(found.isNotEmpty()){
                        showSheet("可能已保存过此媒体",
                            "发现同网站、同路径但签名不同的完成记录。" +
                                "它不一定是相同资源。请先人工检查旧版本，" +
                                "或明确选择保存当前 URL；不会自动合并缓存。",
                            listOf(
                                "打开媒体库查看已保存版本" to {
                                    startActivity(Intent(this,MediaDownloadsActivity::class.java))
                                },
                                "仍要保存当前链接" to {confirmNewSave(item)}
                            ))
                    }else confirmNewSave(item)
                }
            }
        }
    }
    private fun confirmNewSave(item:MediaPlaylistStore.Item){
        if(saveBusy||saveOperation.pending!=null||current?.id!=item.id)return
        showSheet("保存当前资源？","来源：" + item.originLabel() +
            "\n格式：" + item.kind +
            "\n仅保存你有权使用的内容。系统可能限制后台下载；不绕过 DRM。",
            listOf("确认保存" to {if(current?.id==item.id)requestSave(item)}))
    }
    private fun requestSave(item:MediaPlaylistStore.Item){
        if(saveBusy||saveOperation.pending!=null||current?.id!=item.id)return
        val permission = Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
        val pending = saveOperation.request(item, false, permission) ?: return
        if(permission){
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),NOTIFICATION_REQUEST);return
        }
        enqueue(pending)
    }
    private fun enqueue(pending: MediaEntryState.Pending){
        val operation = saveOperation
        val accepted = operation.begin(pending.token) ?: return
        MediaDownloadSelectionUi.enqueue(this, accepted.item, requireConcurrent = true,
            onSubmitted = { operation.submitted(accepted.token) },
            callback = { outcome -> operation.complete(accepted.token, outcome) })
    }
    private fun consumeSaveCompletion() {
        val (pending, outcome) = saveOperation.takeCompletion() ?: return
        val item = pending.item
        outcome.onSuccess { result ->
            notify(when(result){
                MediaOfflineDownloads.AddResult.STARTED->"持久保存任务已写入"
                MediaOfflineDownloads.AddResult.ALREADY_COMPLETE->"已存在完成记录，未重新下载"
                MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING->"复用现有保存任务"
                MediaOfflineDownloads.AddResult.PAUSED->"已有任务暂停；请在下载菜单继续"
                MediaOfflineDownloads.AddResult.FAILED->"已有任务失败；请明确选择重试"
                MediaOfflineDownloads.AddResult.BUSY->"任务正在移除或重建"
                MediaOfflineDownloads.AddResult.THROTTLED->"当前保存请求较多，请稍后重试"
            })
            if(current?.id == item.id && result in listOf(MediaOfflineDownloads.AddResult.STARTED,MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING,MediaOfflineDownloads.AddResult.ALREADY_COMPLETE))adoptSavedCacheFor=item.id
            if (this::downloads.isInitialized) downloads.refresh()
        }.onFailure { if ((it as? MediaTransferException)?.reason != "SELECTION_CANCELLED") notify(MediaUiErrors.describe(it)) }
    }
    private fun downloadOperation(item:MediaPlaylistStore.Item, operation:String){
        if(current?.id!=item.id||saveBusy)return
        val task=downloads.current?.takeIf{it.request.id==item.id}?:return
        // Enforce actual state again, rather than executing a stale sheet action.
        saveBusy=true
        try{
            when(operation){
                "pause"->if(task.state in listOf(Download.STATE_DOWNLOADING,Download.STATE_QUEUED,Download.STATE_RESTARTING))MediaOfflineDownloads.pause(this,task.request.id)
                "resume"->if(task.state==Download.STATE_STOPPED)MediaOfflineDownloads.resume(this,task.request.id)
                "retry"->if(task.state==Download.STATE_FAILED)MediaOfflineDownloads.retry(this,task.request)
            }
            downloads.refresh()
        }catch(_:Exception){notify("下载操作未完成，原任务保持独立；请在下载管理核对")}
        finally{saveBusy=false}
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode!=NOTIFICATION_REQUEST)return
        val pending = saveOperation.permissionReturned() ?: return
        if(grantResults.firstOrNull()!=PackageManager.PERMISSION_GRANTED)
            notify("通知栏权限未开启；请在下载列表查看任务，后台执行仍受系统限制")
        enqueue(pending)
    }
    private fun renderDownload(task:Download?,error:String?,loading:Boolean){
        if(!this::panel.isInitialized)return
        if (browserToken != null || current?.let { MediaAutoSave.snapshot(this, it.id) } != null) {
            renderWholeCache(); return
        }
        if(loading){panel.renderDownload("读取保存状态…","正在核对原任务，不创建新下载",null,true);return}
        if(error!=null){panel.renderDownload("保存状态暂不可读",error,null,false);return}
        if(task==null){panel.renderDownload("尚无保存记录","点击「下载」保存；播放缓存不等于离线下载",null,false);return}
        val title=if(task.state==Download.STATE_COMPLETED)"已保存 · 播放时校验缓存" else if(task.state==Download.STATE_STOPPED)
            MediaStoragePolicy.label(task.stopReason) else MediaDownloadPresentation.stateLabel(task.state)
        val percent=task.percentDownloaded.takeIf{it.isFinite()&&it>=0}?.toInt()?.coerceIn(0,100)
        val now=SystemClock.elapsedRealtime()
        val speed=if(sampleId==task.request.id&&sampleAt>0&&now>sampleAt&&task.state==Download.STATE_DOWNLOADING&&task.bytesDownloaded>=sampleBytes)
            (task.bytesDownloaded-sampleBytes)*1000/(now-sampleAt) else 0L
        sampleId=task.request.id;sampleBytes=task.bytesDownloaded;sampleAt=now
        val detail="已保存 ${MediaDownloadPresentation.humanBytes(task.bytesDownloaded)}"+
            (MediaDownloadPresentation.percentLabel(task.percentDownloaded)?.let{" · $it"}?:" · 总量未知")+
            (MediaDownloadPresentation.speedLabel(speed)?.let{" · $it"}?:"")
        panel.renderDownload(title,detail,percent,percent==null&&task.state in listOf(Download.STATE_DOWNLOADING,Download.STATE_QUEUED))
        val item=current
        if(item!=null&&adoptSavedCacheFor==item.id&&task.request.id==item.id&&
            task.state in listOf(Download.STATE_QUEUED,Download.STATE_DOWNLOADING,Download.STATE_COMPLETED)){
            adoptSavedCacheFor=null
            if(this::owner.isInitialized&&!owner.requestedOffline&&!owner.freshNetwork&&owner.selection?.id==item.id){
                val state=owner.snapshot();select(item,true,task.state==Download.STATE_COMPLETED,state.positionMs,state.speed)
            }
        }
    }
    private fun showSheet(title:String,message:String,rows:List<Pair<String,()->Unit>>){
        if(actuallyPip())return
        sheet?.dismiss();sheet=panel.sheet(title,message,rows)
    }
    private fun showTrackTypes() {
        showSheet("音轨与字幕", "仅列出当前媒体提供且设备支持的轨道。离线播放只暴露已经保存的轨道。", listOf(
            "音轨" to { showTracks(C.TRACK_TYPE_AUDIO) },
            "字幕" to { showTracks(C.TRACK_TYPE_TEXT) },
            "视频清晰度" to { showTracks(C.TRACK_TYPE_VIDEO) }
        ))
    }
    private fun showTracks(type: Int) {
        val player = owner.player
        if (!player.isCommandAvailable(androidx.media3.common.Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
            notify("当前媒体会话未开放轨道切换"); return
        }
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        rows.add("自动选择当前可用轨道" to {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type, false).build()
        })
        if (type == C.TRACK_TYPE_TEXT) rows.add("关闭字幕" to {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(type).setTrackTypeDisabled(type, true).build()
        })
        player.currentTracks.groups.filter { it.type == type }.forEach { group ->
            for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                val caption = listOfNotNull(
                    format.language?.take(30),
                    if (format.height > 0) "${format.height}p" else null,
                    if (format.channelCount > 0) "${format.channelCount}声道" else null,
                    format.codecs?.take(60),
                    if (format.bitrate > 0) "${format.bitrate / 1000} kbps" else null,
                ).joinToString(" · ").ifBlank { "轨道 ${index + 1}" }
                rows.add((if (group.isTrackSelected(index)) "✓ $caption" else caption) to {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(index))).build()
                })
            }
        }
        showSheet("选择轨道", if (rows.size <= (if (type == C.TRACK_TYPE_TEXT) 2 else 1))
            "当前未发现可选择的轨道，请等待资源就绪。" else "切换轨道不会创建新的持久下载任务。", rows)
    }
    private fun openExternalPlayer() {
        val item = current ?: return
        val mime = when {
            item.isAudio() -> "audio/*"
            item.kind == "HLS" -> "application/vnd.apple.mpegurl"
            item.kind == "DASH" -> "application/dash+xml"
            else -> "video/*"
        }
        showSheet("用其他播放器打开", "将当前媒体地址交给你选择的应用。不会导出 Media3 缓存，也不会传递 Cookie 或 Authorization。", listOf(
            "选择外部播放器" to {
                val chooser = MediaExternalPlayer.chooser(this, item.url, mime, item.isLocal())
                if (chooser == null) notify("没有可用的外部播放器")
                else runCatching { startActivity(chooser) }.onFailure { notify("没有可用的外部播放器") }
            }
        ))
    }
    private fun browserCandidate(): MediaBrowserSessions.Candidate? =
        browserToken?.let(MediaBrowserSessions::peek)?.candidate

    private fun copyCurrentLink() {
        val item = current ?: return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("播放链接", item.url)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) notify("已复制播放链接")
    }

    /** One click records durable export intent; playback pause never changes it. */
    private fun saveCurrentMedia() {
        val item = current ?: return
        if (item.isLocal()) { notify("这是本地文件，无需再次缓存"); return }
        val token = browserToken
        val candidate = browserCandidate()
        if (token != null && (candidate == null || candidate.item.id != item.id ||
                !this::owner.isInitialized || owner.browserSessionToken != token || owner.selection?.id != item.id)) {
            render(); notify("资源正在切换，请稍后再保存"); return
        }
        fun submit(headers: Map<String, String>) {
            if (isFinishing || isDestroyed || current?.id != item.id || token != browserToken) return
            if (token != null && (owner.browserSessionToken != token || owner.selection?.id != item.id)) return
            try {
                val cache = MediaAutoCache.snapshot(this, item.id)
                if (MediaAutoCache.identity(item.url, headers) != item.id) {
                    notify("当前资源请求信息已失效，请返回来源重新打开"); return
                }
                MediaAutoCache.start(this, item.url, item.kind, headers, item.displayTitle(), retry = cache.state == "FAILED")
                val saved = MediaAutoSave.snapshot(this, item.id)
                if (saved?.failed == true) MediaAutoSave.retry(this, item.id)
                else MediaAutoSave.request(this, item.id, item.displayTitle())
                MediaAutoSave.ensureDestination(this)
                renderWholeCache()
            } catch (error: Exception) { notify(MediaUiErrors.describe(error)) }
        }
        if (candidate != null) submit(candidate.headers)
        else io.execute {
            // Reopened saved items can have a full-context identity. Never silently
            // downgrade it to the two safe display headers on a playlist item.
            val headers = runCatching {
                MediaPrivateRequestContext.load(applicationContext, item.id)?.headers ?: item.headers()
            }
            main.post {
                headers.onSuccess(::submit).onFailure { notify("无法读取保存所需的请求信息，请重新打开来源") }
            }
        }
    }

    private fun toggleWholeCache() {
        val candidate = browserCandidate() ?: run { showDownload(); return }
        try {
            val cache = MediaAutoCache.snapshot(this, candidate.item.id)
            when {
                cache.state == "FAILED" -> MediaAutoCache.start(this, candidate.item.url, candidate.item.kind,
                    candidate.headers, candidate.item.displayTitle(), retry = true)
                cache.paused -> MediaAutoCache.resume(this, candidate.item.id)
                cache.canPause -> MediaAutoCache.pause(this, candidate.item.id)
            }
            renderWholeCache()
        } catch (error: Exception) { notify(MediaUiErrors.describe(error)) }
    }

    private fun renderWholeCache() {
        if (!this::panel.isInitialized) return
        val item = current ?: return
        if (item.isLocal()) return
        val saved = MediaAutoSave.snapshot(this, item.id)
        if (browserToken == null && saved == null) return
        val cache = MediaAutoCache.snapshot(this, item.id)
        val progress = cache.percent?.toInt()?.coerceIn(0, 100)
        val detail = listOfNotNull(
            "已缓存 ${MediaDownloadPresentation.humanBytes(cache.bytes)}" + (progress?.let { " · $it%" } ?: ""),
            saved?.message,
        ).joinToString("\n")
        panel.renderDownload(cache.message, detail, progress, progress == null && cache.state in setOf("CACHING", "PREPARING"))
        panel.setCacheActions(
            when { cache.state == "FAILED" -> "重试缓存"; cache.paused -> "继续缓存"; else -> "暂停缓存" },
            browserToken != null && cache.canPause,
        )
    }
    private fun notify(message:String){Toast.makeText(this,message,Toast.LENGTH_LONG).show()}
    private fun render(){
        if(!this::owner.isInitialized||!this::panel.isInitialized)return
        if (browserToken != null && owner.browserSessionToken != browserToken) {
            panel.render(PlayerUiSnapshot(message = if (browserSelectionPending) "正在接入网页资源…" else "网页播放会话已切换",
                preparing = browserSelectionPending,
                error = activityError.ifEmpty { if (browserSelectionPending) "" else "请返回网页重新选择资源；缓存和保存任务继续" }))
            return
        }
        val runtimeToken = MediaPlaybackRuntime.currentPlaylistToken()
        if (!playlistLoading && retryRequest == null && runtimeToken != null && runtimeToken != playlistToken) {
            playlistToken = runtimeToken; loadPlaylist()
        }
        val live = owner.selection
        if (live != null && live.id != current?.id) {
            current = live
            panel.setItem(live)
            if (browserToken == null && !live.isLocal()) downloads.watch(live.url, live.headers(), live.id)
        }
        var s=owner.snapshot()
        deferredRestore?.let { restored ->
            s = s.copy(preparing = false, buffering = false, playing = false, wantsPlay = false,
                positionMs = restored.position.coerceAtLeast(0), speed = restored.speed,
                message = "已恢复播放记录，点击播放继续", error = "", cacheLabel = "尚未重新请求媒体")
        }
        if(activityError.isNotEmpty())s=s.copy(error=activityError,message="操作未完成",preparing=false)
        lastError=s.error
        panel.render(s)
        renderWholeCache()
        if (current?.isLocal() == true) panel.renderDownload("本地文件", "使用系统文件权限读取，无需创建网络保存任务", null, false)
        if (current?.isAudio() == true) updateAudioQueueUi()
        if(actuallyPip())modes.update(panel.sourceRect(),s.videoWidth,s.videoHeight,s.wantsPlay)
    }

    private fun applyMode(){
        sheet?.dismiss();sheet=null
        modes.apply(modeState.mode);panel.setMode(modeState.mode)
        if(Build.VERSION.SDK_INT>=30)panel.requestApplyInsets()
    }
    private fun enterPip(){
        val s=owner.snapshot()
        if(!modes.supported()){notify("此系统或设备不支持系统画中画");return}
        if(s.preparing||s.videoWidth<=0||s.videoHeight<=0||s.error.isNotEmpty()){notify("请等待视频画面就绪；纯音频不进入画中画");return}
        if(!modeState.requestPip())return
        sheet?.dismiss();sheet=null
        if(!modes.request(panel.sourceRect(),s.videoWidth,s.videoHeight,s.wantsPlay)){
            modeState.pipRejected();applyMode();notify("系统未允许进入画中画，仍保留当前播放界面")
        }
    }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode:Boolean,newConfig:Configuration){
        super.onPictureInPictureModeChanged(isInPictureInPictureMode,newConfig)
        if(!this::owner.isInitialized)return
        if(isInPictureInPictureMode)modeState.pipConfirmed() else modeState.pipExited()
        applyMode();render()
    }
    override fun onConfigurationChanged(newConfig:Configuration){super.onConfigurationChanged(newConfig);if(this::panel.isInitialized){panel.setMode(modeState.mode);panel.requestLayout();render()}}
    override fun onStart(){
        super.onStart();started=true;everStarted=true
        pendingBrowserSelection?.let { pendingBrowserSelection = null; if (!isFinishing) it() }
        if(!this::owner.isInitialized)return
        if(uiReady)downloads.setVisible(browserToken == null && current?.isLocal() != true)
        main.removeCallbacks(tick);tick.run()
    }
    override fun onResume(){
        super.onResume()
        saveVisible = true
        MediaAutoSave.recover(this, foreground = true)
        MediaAutoCache.recover(this)
        consumeSaveCompletion()
        if(this::modeState.isInitialized&&modeState.mode==PlayerDisplayMode.PIP_REQUESTED&&!actuallyPip()){
            modeState.pipRejected();applyMode()
        }
    }
    override fun onPause() {
        saveVisible = false
        super.onPause()
    }
    override fun onStop(){
        started=false;main.removeCallbacks(tick);sheet?.dismiss();sheet=null
        if(this::owner.isInitialized){
            val ownsVisibleSession = owner.browserSessionToken == browserToken &&
                (browserToken != null || owner.selection?.id == current?.id)
            if(ownsVisibleSession && current?.isAudio()!=true && !actuallyPip() && !isChangingConfigurations) owner.pause()
            downloads.setVisible(false)
        }
        super.onStop()
    }
    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { handleBackNavigation() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
    }
    private fun handleBackNavigation() {
        if (this::modeState.isInitialized && modeState.back()) applyMode() else finish()
    }
    // API 24–32 still dispatch through this override; API 33+ uses the callback above.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Compatibility callback for Android 12L and earlier")
    override fun onBackPressed() = handleBackNavigation()
    override fun onSaveInstanceState(outState:Bundle){
        outState.putBundle(STATE_SAVE_OPERATION, Bundle().also(saveOperation::save))
        outState.putString(EXTRA_BROWSER_SESSION, browserToken)
        outState.putBoolean(STATE_BROWSER_SAVE_REQUESTED, browserSaveRequested)
        current?.takeIf { browserToken == null }?.let{item->
            outState.putString(EXTRA_URL,item.url);outState.putString(EXTRA_KIND,item.kind);outState.putString(EXTRA_TITLE,item.title)
            outState.putString(EXTRA_REFERER,item.referer);outState.putString(EXTRA_USER_AGENT,item.userAgent)
            outState.putString(EXTRA_RESOURCE_ID, item.id)
        }
        if(this::owner.isInitialized){
            val s=owner.snapshot();outState.putLong(STATE_POSITION,deferredRestore?.position ?: s.positionMs);outState.putFloat(STATE_SPEED,deferredRestore?.speed ?: s.speed);outState.putBoolean(STATE_WANTS,deferredRestore == null && s.wantsPlay)
            outState.putBoolean(EXTRA_USE_OFFLINE,deferredRestore?.offline ?: owner.requestedOffline);outState.putBoolean(EXTRA_CACHE_ONLY,deferredRestore?.strict ?: owner.strictOffline)
            outState.putBoolean(STATE_FRESH_NETWORK, deferredRestore?.freshNetwork ?: owner.freshNetwork)
            outState.putInt(STATE_ORIENTATION,normalOrientation)
            outState.putBoolean(STATE_AUDIO_MINI,audioMini)
            outState.putString(STATE_AUDIO_REPEAT,s.repeatMode.name)
            outState.putLong(STATE_AUDIO_SLEEP,s.sleepDeadlineElapsed)
            outState.putString(STATE_AUDIO_STOP_END,if(s.stopAtEnd) current?.id else null)
            outState.putString(STATE_MODE,modeState.mode.name);outState.putString(EXTRA_PLAYLIST_TOKEN,playlistToken)
        }
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Retains only the UI MediaController across configuration changes")
    override fun onRetainNonConfigurationInstance():Any=Retained(if(this::owner.isInitialized) owner else null,controlToken,normalOrientation,deferredRestore,saveOperation)
    override fun onDestroy(){
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it as android.window.OnBackInvokedCallback)
        }
        backCallback = null
        if (saveOperation.observer === saveObserver) saveOperation.observer = null
        saveObserver = null; saveVisible = false
        MediaDownloadSelectionUi.cancel(this)
        playlistLoadGeneration++
        selectionGeneration++
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture=null
        io.shutdownNow();main.removeCallbacksAndMessages(null);sheet?.dismiss()
        if(this::downloads.isInitialized) downloads.close()
        if(this::panel.isInitialized) panel.videoView.player=null
        if(this::owner.isInitialized){
            owner.onChanged=null
            if(!isChangingConfigurations){
                PlayerPipActionReceiver.unregister(controlToken)
                owner.close()
            }
        }
        if(this::modes.isInitialized&&!isChangingConfigurations)modes.restore()
        super.onDestroy()
    }
}


/**
 * Public, minimal share gateway for an eventual Media split. Unlike the
 * private player, it accepts only ACTION_VIEW and text/plain ACTION_SEND
 * URLs; no private cache flags, headers, services or user-supplied component
 * names can cross the exported entry.
 *
 * The integration owner must register this Activity in the Media manifest
 * before Android's external share sheet can discover it.
 */
class MediaShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = when (intent?.action) {
            Intent.ACTION_VIEW -> intent?.dataString
            Intent.ACTION_SEND ->
                intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            else -> null
        }
        val safe = raw?.let(MediaSourcePolicy::safeHttpUrl)
        if (safe == null) {
            Toast.makeText(this, "媒体分享只支持有效的 HTTP/HTTPS URL",
                Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val target = Intent(this, MediaPlayerActivity::class.java).apply {
            putExtra(MediaPlayerActivity.EXTRA_URL, safe)
            putExtra(MediaPlayerActivity.EXTRA_KIND,
                MediaSourcePolicy.detectKind(safe) ?: "VIDEO")
            putExtra(MediaPlayerActivity.EXTRA_TITLE,
                runCatching { android.net.Uri.parse(safe).host }.getOrNull().orEmpty())
        }
        runCatching { startActivity(target) }.onFailure {
            Toast.makeText(this, "媒体播放器不可用，未启动播放",
                Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
