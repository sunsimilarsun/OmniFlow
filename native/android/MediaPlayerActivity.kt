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
        const val RESULT_TRY_OTHER = Activity.RESULT_FIRST_USER
        private const val STATE_POSITION = "omniflow.media.position"
        private const val STATE_SPEED = "omniflow.media.speed"
        private const val STATE_WANTS = "omniflow.media.wantsPlay"
        private const val STATE_ORIENTATION = "omniflow.media.normalOrientation"
        private const val STATE_MODE = "omniflow.media.mode"
        private const val NOTIFICATION_REQUEST = 5301
    }
    private class Retained(val owner: PlaybackSessionOwner, val controlToken: String, val normalOrientation: Int)
    private data class SelectionRequest(val item: MediaPlaylistStore.Item, val offline: Boolean, val strict: Boolean, val position: Long, val speed: Float)
    private lateinit var owner: PlaybackSessionOwner
    private lateinit var panel: MediaPlayerPanel
    private lateinit var modes: PlayerModeController
    private lateinit var modeState: PlayerModeState
    private lateinit var downloads: DownloadTaskProjection
    private var controlToken = ""
    private var playlistToken: String? = null
    private var playlist = emptyList<MediaPlaylistStore.Item>()
    private var playlistRestored = false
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
        override fun run() { if(started && !isFinishing && !isDestroyed){render();main.postDelayed(this,1000)} }
    }
    private fun actuallyPip() = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(16,24,23); window.navigationBarColor = Color.rgb(16,24,23)
        window.decorView.systemUiVisibility = 0
        val source = savedInstanceState ?: intent?.extras ?: Bundle()
        val initial = MediaPlaylistStore.item(source.getString(EXTRA_URL).orEmpty(), source.getString(EXTRA_KIND).orEmpty(),
            source.getString(EXTRA_TITLE).orEmpty(),mapOf("Referer" to source.getString(EXTRA_REFERER).orEmpty(),"User-Agent" to source.getString(EXTRA_USER_AGENT).orEmpty()))
        if(initial==null){setResult(RESULT_CANCELED);finish();return}
        @Suppress("DEPRECATION")
        val retained = lastNonConfigurationInstance as? Retained
        owner = retained?.owner ?: PlaybackSessionOwner(applicationContext,source.getBoolean(STATE_WANTS,true))
        controlToken = retained?.controlToken ?: UUID.randomUUID().toString()
        modeState=PlayerModeState(runCatching{PlayerDisplayMode.valueOf(source.getString(STATE_MODE).orEmpty())}.getOrDefault(PlayerDisplayMode.NORMAL))
        if(actuallyPip())modeState.pipConfirmed()
        normalOrientation=retained?.normalOrientation ?: source.getInt(STATE_ORIENTATION,requestedOrientation)
        modes=PlayerModeController(this,controlToken,normalOrientation)
        current=owner.selection?:initial; playlist=listOfNotNull(current)
        playlistToken=source.getString(EXTRA_PLAYLIST_TOKEN)
        panel=MediaPlayerPanel(this,::action){owner.seekFraction(it)}
        panel.setItem(current!!);panel.videoView.player=owner.player
        setContentView(panel)
        if(Build.VERSION.SDK_INT>=30){
            window.setDecorFitsSystemWindows(false)
            panel.setOnApplyWindowInsetsListener { _, insets ->
                val pip=modeState.mode==PlayerDisplayMode.PIP
                val types=if(modeState.mode==PlayerDisplayMode.NORMAL) WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() else WindowInsets.Type.displayCutout()
                val safe=insets.getInsets(types)
                panel.setPadding(if(pip)0 else safe.left,if(pip)0 else safe.top,if(pip)0 else safe.right,if(pip)0 else safe.bottom)
                panel.setMode(modeState.mode); insets
            }
            panel.requestApplyInsets()
        }
        downloads=DownloadTaskProjection(applicationContext){task,error,loading->renderDownload(task,error,loading)}
        owner.onChanged={if(!isDestroyed && !isFinishing)render()}
        PlayerPipActionReceiver.register(controlToken,owner)
        applyMode()
        panel.post {
            if(isFinishing||isDestroyed)return@post
            uiReady=true
            downloads.watch(current!!.url);downloads.setVisible(started)
            if(retained?.owner?.selection==null) select(initial,source.getBoolean(EXTRA_USE_OFFLINE,false),source.getBoolean(EXTRA_CACHE_ONLY,false),source.getLong(STATE_POSITION,0),source.getFloat(STATE_SPEED,1f))
            loadPlaylist()
        }
    }
    private fun loadPlaylist(){
        val token=playlistToken
        io.execute {
            val found=MediaPlaylistStore.load(applicationContext,token)
            main.post {
                if(isDestroyed||isFinishing)return@post
                val selected=current
                playlist=if(found.isNullOrEmpty()) listOfNotNull(selected) else
                    (listOfNotNull(selected)+found).distinctBy{it.id}.take(MediaPlaylistStore.MAX_ITEMS)
                playlistRestored=found!=null
            }
        }
    }
    private fun select(item: MediaPlaylistStore.Item, requestedOffline: Boolean=false, requestedStrict: Boolean=false,
                       position: Long=0L, speed: Float=owner.snapshot().speed){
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
                activityError="";lastError="";retryRequest=null;current=item
                panel.setItem(item);downloads.watch(item.url)
                owner.select(item,offline,strict,position,speed)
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
            "seek_back"->owner.seek(-10000)
            "seek_forward"->owner.seek(10000)
            "speed"->showSheet("播放速度","只影响当前播放，不影响保存任务",listOf(.5f,.75f,1f,1.25f,1.5f,2f).map{value->("${value}×" to {owner.setSpeed(value)})})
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
        val rows=playlist.mapIndexed{index,item->
            val caption=(if(item.id==selected?.id)"✓ " else "")+"${index+1}. ${item.kind.ifBlank{"媒体"}} · ${item.originLabel()}"
            caption to {if(item.id!=current?.id)select(item)}
        }.toMutableList()
        rows.add("返回网页选择其他资源" to {
            setResult(RESULT_TRY_OTHER,Intent().putExtra(EXTRA_MEDIA_ERROR,lastError));finish()
        })
        showSheet("播放列表与线路",note,rows)
    }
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
        rows.add("退出播放，保留下载任务" to {finish()})
        showSheet("下载当前资源","保存仅使用原任务身份；暂停播放和退出播放器不会主动暂停下载。",rows)
    }
    private fun confirmSave(item:MediaPlaylistStore.Item){
        if(saveBusy||pendingSave!=null)return
        showSheet("保存当前资源？","来源：${item.originLabel()}\n格式：${item.kind}\n仅保存你有权使用的内容。系统可能限制后台下载；不绕过 DRM。",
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
        var s=owner.snapshot()
        if(activityError.isNotEmpty())s=s.copy(error=activityError,message="操作未完成",preparing=false)
        lastError=s.error;panel.render(s)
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
        owner.setPip(isInPictureInPictureMode);applyMode();render()
    }
    override fun onConfigurationChanged(newConfig:Configuration){super.onConfigurationChanged(newConfig);if(this::panel.isInitialized){panel.setMode(modeState.mode);panel.requestLayout();render()}}
    override fun onStart(){
        super.onStart();started=true
        if(!this::owner.isInitialized)return
        owner.setPip(actuallyPip());owner.setVisible(true)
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
        if(this::owner.isInitialized){owner.setVisible(false);owner.setPip(false);downloads.setVisible(false)}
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
            outState.putString(STATE_MODE,modeState.mode.name);outState.putString(EXTRA_PLAYLIST_TOKEN,playlistToken)
        }
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Activity-scoped non-configuration owner; no background service")
    override fun onRetainNonConfigurationInstance():Any?=if(this::owner.isInitialized)Retained(owner,controlToken,normalOrientation) else null
    override fun onDestroy(){
        selectionGeneration++;io.shutdownNow();main.removeCallbacksAndMessages(null);sheet?.dismiss()
        if(this::owner.isInitialized){
            downloads.close();panel.videoView.player=null;owner.onChanged=null
            if(!isChangingConfigurations){PlayerPipActionReceiver.unregister(controlToken);owner.close()}
        }
        if(this::modes.isInitialized&&!isChangingConfigurations)modes.restore()
        super.onDestroy()
    }
}
