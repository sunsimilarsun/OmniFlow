package dev.omniflow.omniflow

import android.Manifest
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
    }
    private class Retained(val owner: PlaybackSessionClient, val controlToken: String, val normalOrientation: Int)
    private data class SelectionRequest(val item: MediaPlaylistStore.Item, val offline: Boolean, val strict: Boolean, val position: Long, val speed: Float)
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
    private var playlist = emptyList<MediaPlaylistStore.Item>()
    private var playlistRestored = false
    private val audioQueue = AudioQueueState()
    private var audioMini = false
    private var current: MediaPlaylistStore.Item? = null
    private var uiReady = false
    private var normalOrientation = -1
    private var retryRequest: SelectionRequest? = null
    private var adoptSavedCacheFor: String? = null
    private var sampleId = ""
    private var sampleBytes = 0L
    private var sampleAt = 0L
    private var started = false
    private var selectionGeneration = 0L
    private var activityError = ""
    private var lastError = ""
    private var sheet: Dialog? = null
    private var pendingSave: String? = null
    private var saveBusy = false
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
        val runtimeItem = if (resumeExistingSession) MediaPlaybackRuntime.currentItem() else null
        val intentItem = MediaPlaylistStore.item(
            source.getString(EXTRA_URL).orEmpty(),
            source.getString(EXTRA_KIND).orEmpty(),
            source.getString(EXTRA_TITLE).orEmpty(),
            mapOf(
                "Referer" to source.getString(EXTRA_REFERER).orEmpty(),
                "User-Agent" to source.getString(EXTRA_USER_AGENT).orEmpty(),
            ),
        )
        val initial = runtimeItem ?: intentItem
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
                        val canReuse = live?.id == initial.id &&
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
        if (live != null) {
            current = live
            panel.setItem(live)
            downloads.watch(live.url)
        } else {
            current = initial
            panel.setItem(initial)
            downloads.watch(initial.url)
        }
        uiReady = true
        downloads.setVisible(started)

        if (selectInitial) {
            select(
                initial,
                source.getBoolean(EXTRA_USE_OFFLINE, false),
                source.getBoolean(EXTRA_CACHE_ONLY, false),
                source.getLong(STATE_POSITION, 0L),
                source.getFloat(STATE_SPEED, 1f),
                if (coldProcessRestore) false else source.getBoolean(STATE_WANTS, true),
            )
        }
        loadPlaylist()
        render()
    }

    private fun loadPlaylist(){
        val token=playlistToken
        io.execute {
            val found=MediaPlaylistStore.load(applicationContext,token)
            main.post {
                if(isDestroyed||isFinishing)return@post
                val selected=current
                playlist=if(found.isNullOrEmpty()) listOfNotNull(selected) else {
                    val restored=found.distinctBy { it.id }.take(MediaPlaylistStore.MAX_ITEMS)
                    if (selected==null || restored.any { it.id==selected.id }) restored
                    else restored.take(MediaPlaylistStore.MAX_ITEMS-1)+selected
                }
                playlistRestored=found!=null
                if (selected?.isAudio() == true) {
                    playlist = playlist.filter { it.isAudio() }
                    audioQueue.replace(playlist.map { it.id }, selected.id)
                }
                // This is a read-only UI list. The service attaches the queue
                // atomically with SELECT, so UI restoration cannot reset playback.
                updateAudioQueueUi()
            }
        }
    }
    private fun select(item: MediaPlaylistStore.Item, requestedOffline: Boolean=false, requestedStrict: Boolean=false,
                       position: Long=0L, speed: Float=owner.snapshot().speed,
                       wantsPlay: Boolean?=null){
        retryRequest=SelectionRequest(item,requestedOffline,requestedStrict,position,speed)
        val ticket=++selectionGeneration
        val source=try{MediaOfflineDownloads.listSource(this)}catch(_:Exception){activityError="无法核对已存资源；未新建下载或偷偷回源";render();return}
        io.execute {
            val state=runCatching{source.activeDownloads.firstOrNull{it.request.id==MediaOfflineDownloads.stableId(item.url)}
                ?:source.index.getDownload(MediaOfflineDownloads.stableId(item.url))}
            main.post {
                if(isDestroyed||isFinishing||ticket!=selectionGeneration)return@post
                if(state.isFailure){activityError="无法读取保存索引，请重试；未自动重新下载";render();return@post}
                val task=state.getOrNull()
                if(requestedStrict && task?.state!=Download.STATE_COMPLETED){
                    activityError="严格离线资源不再处于已完成状态；未回退网络";render();return@post
                }
                val reuse=MediaOfflineDownloads.reuseModeForState(task?.state)
                if(reuse==MediaOfflineDownloads.ReuseMode.BUSY){activityError="该资源正在移除或重建，请稍后重试";render();return@post}
                val offline=requestedOffline||requestedStrict||reuse!=MediaOfflineDownloads.ReuseMode.NONE
                val strict=requestedStrict||reuse==MediaOfflineDownloads.ReuseMode.COMPLETED
                activityError="";lastError=""
                // A validated download index does not mean the media service has
                // accepted the request. Only commit UI selection after its receipt.
                val receipt = owner.select(item,offline,strict,position,speed,wantsPlay,playlistToken)
                receipt.addListener(
                    {
                        if (isDestroyed || isFinishing || ticket != selectionGeneration) return@addListener
                        val accepted = runCatching { receipt.get() }.getOrNull()
                            ?.resultCode == SessionResult.RESULT_SUCCESS
                        if (!accepted) {
                            activityError = "媒体会话没有接受本次选源；未切换下载或播放器状态"
                            render()
                            return@addListener
                        }
                        retryRequest=null
                        current=item
                        if (playlist.none { it.id == item.id }) playlist =
                            (playlist + item).take(MediaPlaylistStore.MAX_ITEMS)
                        if (item.isAudio()) {
                            if (!audioQueue.select(item.id)) audioQueue.replace(
                                playlist.filter { it.isAudio() }.map { it.id }, item.id,
                            )
                        } else {
                            audioMini=false
                        }
                        panel.setItem(item);panel.setAudioMini(audioMini);updateAudioQueueUi()
                        downloads.watch(item.url)
                        render()
                    },
                    java.util.concurrent.Executor { runnable -> main.post(runnable) },
                )
            }
        }
    }
    private fun action(name:String){
        if(!this::owner.isInitialized)return
        when(name){
            "play"->{
                val state=owner.snapshot()
                if(activityError.isNotEmpty()&&retryRequest!=null){val retry=retryRequest!!;select(retry.item,retry.offline,retry.strict,retry.position,retry.speed)}
                else if(state.error.isNotEmpty())current?.let{select(it,owner.requestedOffline,owner.strictOffline,state.positionMs,state.speed)}
                else owner.toggle()
            }
            "back"->onBackPressed()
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
                "停止播放会话" to {stopPlaybackSession()}
            ))
            "audio_timer"->showAudioTimer()
            "audio_repeat"->{owner.cycleRepeat();main.postDelayed({updateAudioQueueUi();showPlaylist()},100)}
            "seek_back"->owner.seek(-10000)
            "seek_forward"->owner.seek(10000)
            "speed"->showSheet("播放速度","只影响当前播放，不影响保存任务",listOf(.75f,1f,1.25f,1.5f,1.75f,2f).map{value->("${value}×" to {owner.setSpeed(value)})})
            "playlist"->showPlaylist()
            "download"->showDownload()
            "landscape"->{modeState.fullScreen(false);applyMode()}
            "portrait"->{modeState.fullScreen(true);applyMode()}
            "pip"->enterPip()
        }
    }
    private fun showPlaylist(){
        val selected=current
        val note=if(playlistRestored)"只切换你选择的资源。不同地址默认从头播放；原下载不受影响。" else
            "仅保留当前资源，原网页列表未传入或已过期。可返回网页重新选择。"
        val options=if(selected?.isAudio()==true) playlist.filter { it.isAudio() } else playlist
        val rows=options.mapIndexed{index,item->
            val prefix=if(item.id==selected?.id)"✓ " else ""
            val caption=prefix + (index+1).toString() + ". " + item.title.ifBlank{"音频资源"} +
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
        rows.add("返回网页选择其他资源" to {
            setResult(RESULT_TRY_OTHER,Intent().putExtra(EXTRA_MEDIA_ERROR,lastError));finish()
        })
        showSheet("播放列表与线路",note,rows)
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
        val task=downloads.current?.takeIf{it.request.id==MediaOfflineDownloads.stableId(item.url)}
        val rows=mutableListOf<Pair<String,()->Unit>>()
        when(task?.state){
            null->rows.add("保存当前资源" to {confirmSave(item)})
            Download.STATE_STOPPED->rows.add("继续原下载任务" to {downloadOperation(item,"resume")})
            Download.STATE_FAILED->rows.add("重试原下载任务" to {downloadOperation(item,"retry")})
            Download.STATE_DOWNLOADING,Download.STATE_QUEUED,Download.STATE_RESTARTING->rows.add("暂停当前下载" to {downloadOperation(item,"pause")})
            Download.STATE_COMPLETED->rows.add("使用现有缓存离线播放" to {select(item,true,true,owner.snapshot().positionMs)})
        }
        rows.add("打开下载管理" to {startActivity(Intent(this,MediaDownloadsActivity::class.java))})
        rows.add((if(item.isAudio()) "关闭播放器页面，继续后台音频与下载" else "退出播放，保留下载任务") to {finish()})
        showSheet("下载当前资源","保存仅使用原任务身份；暂停播放和退出播放器不会主动暂停下载。",rows)
    }
    private fun confirmSave(item:MediaPlaylistStore.Item){
        if(saveBusy||pendingSave!=null||current?.id!=item.id)return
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
                                "它不一定是相同视频。请先人工检查旧版本，" +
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
        if(saveBusy||pendingSave!=null||current?.id!=item.id)return
        showSheet("保存当前资源？","来源：" + item.originLabel() +
            "\n格式：" + item.kind +
            "\n仅保存你有权使用的内容。系统可能限制后台下载；不绕过 DRM。",
            listOf("确认保存" to {if(current?.id==item.id)requestSave(item)}))
    }
    private fun requestSave(item:MediaPlaylistStore.Item){
        if(saveBusy||pendingSave!=null||current?.id!=item.id)return
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            pendingSave=item.id;requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),NOTIFICATION_REQUEST);return
        }
        enqueue(item)
    }
    private fun enqueue(item:MediaPlaylistStore.Item){
        if(saveBusy||current?.id!=item.id)return
        saveBusy=true
        try{
            val result=MediaOfflineDownloads.enqueue(this,item.url,item.kind,item.headers())
            notify(when(result){
                MediaOfflineDownloads.AddResult.STARTED->"已请求保存，等待任务状态确认"
                MediaOfflineDownloads.AddResult.ALREADY_COMPLETE->"已存在完成记录，未重新下载"
                MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING->"复用现有保存任务"
                MediaOfflineDownloads.AddResult.PAUSED->"已有任务暂停；请在下载菜单继续"
                MediaOfflineDownloads.AddResult.FAILED->"已有任务失败；请明确选择重试"
                MediaOfflineDownloads.AddResult.BUSY->"任务正在移除或重建"
                MediaOfflineDownloads.AddResult.THROTTLED->"当前保存请求较多，请稍后重试"
            })
            if(result in listOf(MediaOfflineDownloads.AddResult.STARTED,MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING,MediaOfflineDownloads.AddResult.ALREADY_COMPLETE))adoptSavedCacheFor=item.id
            downloads.refresh()
        }catch(_:Exception){notify("保存请求未完成，请检查空间与下载管理；未自动重试")}
        finally{saveBusy=false}
    }
    private fun downloadOperation(item:MediaPlaylistStore.Item, operation:String){
        if(current?.id!=item.id||saveBusy)return
        val task=downloads.current?.takeIf{it.request.id==MediaOfflineDownloads.stableId(item.url)}?:return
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
        val expected=pendingSave;pendingSave=null
        val item=current
        if(expected==null||item?.id!=expected)return
        if(grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED)enqueue(item)
        else notify("通知权限未授予，本次未启动保存；仍可继续播放")
    }
    private fun renderDownload(task:Download?,error:String?,loading:Boolean){
        if(!this::panel.isInitialized)return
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
        if(item!=null&&adoptSavedCacheFor==item.id&&task.request.id==MediaOfflineDownloads.stableId(item.url)&&
            task.state in listOf(Download.STATE_QUEUED,Download.STATE_DOWNLOADING,Download.STATE_COMPLETED)){
            adoptSavedCacheFor=null
            if(!owner.requestedOffline&&owner.selection?.id==item.id){
                val state=owner.snapshot();select(item,true,task.state==Download.STATE_COMPLETED,state.positionMs,state.speed)
            }
        }
    }
    private fun showSheet(title:String,message:String,rows:List<Pair<String,()->Unit>>){
        if(actuallyPip())return
        sheet?.dismiss();sheet=panel.sheet(title,message,rows)
    }
    private fun notify(message:String){Toast.makeText(this,message,Toast.LENGTH_LONG).show()}
    private fun render(){
        if(!this::owner.isInitialized||!this::panel.isInitialized)return
        val live = owner.selection
        if (live != null && live.id != current?.id) {
            current = live
            panel.setItem(live)
            downloads.watch(live.url)
        }
        var s=owner.snapshot()
        if(activityError.isNotEmpty())s=s.copy(error=activityError,message="操作未完成",preparing=false)
        lastError=s.error
        panel.render(s)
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
        super.onStart();started=true
        if(!this::owner.isInitialized)return
        if(uiReady)downloads.setVisible(true)
        main.removeCallbacks(tick);tick.run()
    }
    override fun onResume(){
        super.onResume()
        if(this::modeState.isInitialized&&modeState.mode==PlayerDisplayMode.PIP_REQUESTED&&!actuallyPip()){
            modeState.pipRejected();applyMode()
        }
    }
    override fun onStop(){
        started=false;main.removeCallbacks(tick);sheet?.dismiss();sheet=null
        if(this::owner.isInitialized){
            if(current?.isAudio()!=true && !actuallyPip() && !isChangingConfigurations) owner.pause()
            downloads.setVisible(false)
        }
        super.onStop()
    }
    @Deprecated("Legacy Activity back routes through display state")
    override fun onBackPressed(){if(this::modeState.isInitialized&&modeState.back())applyMode() else super.onBackPressed()}
    override fun onSaveInstanceState(outState:Bundle){
        current?.let{item->
            outState.putString(EXTRA_URL,item.url);outState.putString(EXTRA_KIND,item.kind);outState.putString(EXTRA_TITLE,item.title)
            outState.putString(EXTRA_REFERER,item.referer);outState.putString(EXTRA_USER_AGENT,item.userAgent)
        }
        if(this::owner.isInitialized){
            val s=owner.snapshot();outState.putLong(STATE_POSITION,s.positionMs);outState.putFloat(STATE_SPEED,s.speed);outState.putBoolean(STATE_WANTS,s.wantsPlay)
            outState.putBoolean(EXTRA_USE_OFFLINE,owner.requestedOffline);outState.putBoolean(EXTRA_CACHE_ONLY,owner.strictOffline)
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
    override fun onRetainNonConfigurationInstance():Any?=if(this::owner.isInitialized)Retained(owner,controlToken,normalOrientation) else null
    override fun onDestroy(){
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
