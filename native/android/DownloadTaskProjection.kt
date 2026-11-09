package dev.omniflow.omniflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import java.util.concurrent.Executors

/** Listener + bounded visible polling for bytes. DownloadManager is MAIN-thread only. */
@OptIn(UnstableApi::class)
internal class DownloadTaskProjection(context: Context, private val onChanged: (Download?, String?, Boolean) -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "omniflow-download-projection").apply { isDaemon = true } }
    private var manager: DownloadManager? = null
    private var url = ""
    private var id = ""
    private var generation = 0L
    private var visibilityGeneration = 0L
    private var visible = false
    private var closed = false
    private var lookupRunning = false
    private var lastRead = 0L
    var current: Download? = null
        private set
    private val listener = object : DownloadManager.Listener {
        override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
            if (download.request.id == id && visible && !closed) {
                generation++; current = download; onChanged(download, null, false)
            }
        }
        override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
            if (download.request.id == id && visible && !closed) {
                generation++; current = null; onChanged(null, null, false)
            }
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!visible || closed) return
            refresh(false); main.postDelayed(this, 1500)
        }
    }
    fun watch(next: String, headers: Map<String, String> = emptyMap()) {
        if (closed) return
        val nextId = MediaOfflineDownloads.stableId(next, headers)
        if (next == url && nextId == id) return
        url = next; id = nextId; generation++; current = null; lastRead = 0
        onChanged(null, null, true)
        if (visible) refresh(true)
    }
    fun setVisible(value: Boolean) {
        if (closed || visible == value) return
        visible = value; main.removeCallbacks(tick)
        val visibilityTicket = ++visibilityGeneration
        if (value) {
            MediaOfflineDownloads.initialize(app) { result ->
                // A callback from a previous visible interval must not attach
                // another polling loop after a rapid stop/start transition.
                if (closed || !visible || visibilityTicket != visibilityGeneration) return@initialize
                if (result.isFailure) { onChanged(null, "无法读取保存任务；请从下载管理核对", false); return@initialize }
                manager = MediaOfflineDownloads.getManager(app)
                manager?.addListener(listener)
                lastRead = 0L
                main.removeCallbacks(tick)
                tick.run()
            }
        } else { manager?.removeListener(listener); generation++ }
    }
    fun refresh(force: Boolean = true) {
        if (!visible || closed || url.isEmpty()) return
        val m = manager ?: return
        val active = m.currentDownloads.firstOrNull { it.request.id == id }
        if (active != null) { generation++; current = active; onChanged(active, null, false); return }
        if (lookupRunning || !force && SystemClock.elapsedRealtime() - lastRead < 5000) return
        val ticket = generation; val requested = id; val index = m.downloadIndex
        lookupRunning = true; lastRead = SystemClock.elapsedRealtime()
        io.execute {
            val found = runCatching { index.getDownload(requested) }
            main.post {
                lookupRunning = false
                if (closed || !visible || ticket != generation || requested != id) return@post
                if (found.isSuccess) { current = found.getOrNull(); onChanged(current, null, false) }
                else onChanged(current, "读取保存进度失败，原任务未被修改", false)
            }
        }
    }
    fun close() {
        if (closed) return
        closed = true; generation++; visibilityGeneration++; main.removeCallbacksAndMessages(null)
        manager?.removeListener(listener); io.shutdownNow()
    }
}
