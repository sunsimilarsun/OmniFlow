package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import java.util.concurrent.Executors

/**
 * Download index UI; launched explicitly by the browser or player.
 * No global file access, filesystem browsing or indiscriminate deletion.
 */
@OptIn(UnstableApi::class)
class MediaDownloadsActivity : Activity() {
    companion object { private const val EXPORT_DOCUMENT = 6201 }
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var scanRunning = false
    private var scanGeneration = 0
    private var resumeGeneration = 0L
    private var renderFingerprint: String? = null
    private var engineReady = false
    private var pendingExportId: String? = null
    private var requestHeaders: Map<String, Map<String, String>> = emptyMap()
    private var waitingRequirements = 0
    private var downloadsPaused = true
    private var configuredMaxBytes: Long? = null
    private var storageUpdateRunning = false
    private val speedSamples = HashMap<String, Pair<Long, Long>>()
    private val palette by lazy { MediaPalette.current(this) }
    private val scanExecutor = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-downloads-scan").apply { isDaemon = true }
    }
    private lateinit var list: LinearLayout
    private lateinit var storageInfo: TextView
    private val refresh = object : Runnable {
        override fun run() {
            if (!resumed) return
            redraw()
            handler.postDelayed(this, 3000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingExportId = savedInstanceState?.getString("exportId")
        window.statusBarColor = palette.screen
        window.navigationBarColor = palette.screen
        @Suppress("DEPRECATION")
        val lightBars = if (palette.dark) 0 else android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            (if (android.os.Build.VERSION.SDK_INT >= 26) android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = lightBars
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(palette.screen, palette.wash))
        }
        val heading = TextView(this).apply {
            text = "← 返回 · 下载管理"
            textSize = 20f
            setTextColor(palette.text)
            setPadding(dp(16), dp(18), dp(16), dp(16))
            setOnClickListener { finish() }
        }
        root.addView(heading)

        // This is the standalone Media entry: the user can play a media URL
        // without installing or opening the optional web browsing feature.
        val urlField = EditText(this).apply {
            hint = "输入 MP4 / HLS / 音频 URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            setTextColor(palette.text); setHintTextColor(palette.muted)
            background = MediaNativeUi.glassBackground(this@MediaDownloadsActivity, palette, 14, false)
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        root.addView(urlField)
        root.addView(TextView(this).apply {
            text = "播放链接（不自动下载）"
            textSize = 15f
            setTextColor(palette.text)
            setPadding(dp(16), dp(10), dp(16), dp(14))
            setOnClickListener {
                val safe = MediaSourcePolicy.safeHttpUrl(urlField.text.toString().trim())
                if (safe == null) {
                    Toast.makeText(this@MediaDownloadsActivity,
                        "只接受有效的 HTTP/HTTPS 媒体链接", Toast.LENGTH_LONG).show()
                } else {
                    val type = MediaSourcePolicy.detectKind(safe) ?: "VIDEO"
                    startActivity(Intent(this@MediaDownloadsActivity,
                        MediaPlayerActivity::class.java).apply {
                        putExtra(MediaPlayerActivity.EXTRA_URL, safe)
                        putExtra(MediaPlayerActivity.EXTRA_KIND, type)
                        putExtra(MediaPlayerActivity.EXTRA_TITLE,
                            runCatching { android.net.Uri.parse(safe).host }
                                .getOrNull().orEmpty().take(120))
                    })
                }
            }
        })
        storageInfo = TextView(this).apply {
            text = "正在读取媒体库容量…"
            textSize = 13f
            setTextColor(palette.text)
            setPadding(dp(16), dp(9), dp(16), dp(11))
            setOnClickListener { chooseStorageLimit() }
        }
        root.addView(storageInfo)
        root.addView(TextView(this).apply {
            text = "恢复未暂停任务"
            textSize = 15f
            setTextColor(palette.text)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = MediaNativeUi.glassBackground(this@MediaDownloadsActivity, palette, 14, false)
            setOnClickListener {
                if (!engineReady) { toast("正在读取任务，请稍后再试"); return@setOnClickListener }
                runCatching { MediaOfflineDownloads.resumePending(this@MediaDownloadsActivity) }
                    .onSuccess { toast("已请求恢复符合网络条件的任务；用户暂停的任务保持暂停"); redraw() }
                    .onFailure { toast(MediaUiErrors.describe(it)) }
            }
        })
        root.addView(TextView(this).apply {
            text = "重置本次流量统计（不影响下载任务和缓存）"
            textSize = 12f
            setTextColor(palette.text)
            setPadding(dp(16), dp(5), dp(16), dp(7))
            setOnClickListener {
                MediaNetworkStats.resetCounters()
                Toast.makeText(this@MediaDownloadsActivity,
                    "已清零本次进程流量统计", Toast.LENGTH_SHORT).show()
                redraw()
            }
        })
        root.addView(TextView(this).apply {
            text = "持久下载与临时缓存分别管理。已保存内容在 App 内离线播放；渐进式媒体可导出普通文件，HLS/DASH 尚不支持合并导出。"
            textSize = 13f
            setTextColor(palette.secondary)
            setPadding(dp(16), dp(8), dp(16), dp(12))
        })
        val scroll = ScrollView(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(24))
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            root.requestApplyInsets()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val ticket = ++resumeGeneration
        MediaOfflineDownloads.initialize(this) { result ->
            if (!resumed || isDestroyed || isFinishing || ticket != resumeGeneration) return@initialize
            engineReady = result.isSuccess
            if (!engineReady) { storageInfo.text = "保存缓存暂不可用，请检查存储"; return@initialize }
            // Opening a list only reads the persistent state. A visible user
            // resumes unpaused records explicitly using the button above.
            handler.removeCallbacks(refresh)
            refresh.run()
        }
    }

    override fun onPause() {
        resumed = false
        resumeGeneration++
        scanGeneration++
        speedSamples.clear()
        renderFingerprint = null
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        resumed = false
        resumeGeneration++
        scanGeneration++
        handler.removeCallbacksAndMessages(null)
        scanExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun label(text: String, click: (() -> Unit)? = null): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(palette.text)
            setPadding(dp(11), dp(12), dp(11), dp(12))
            if (click != null) setOnClickListener { click() }
        }

    private fun chooseStorageLimit() {
        if (storageUpdateRunning) return
        val current = configuredMaxBytes ?: run { toast("正在读取容量设置，请稍后再试"); return }
        val options = MediaStoragePolicy.allowedGiB
        val labels = options.map { "${it} GiB" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("媒体下载库容量上限")
            .setSingleChoiceItems(labels,
                options.indexOf((current /
                    MediaStoragePolicy.GIB).toInt())) { dialog, index ->
                val selected = options[index] * MediaStoragePolicy.GIB
                storageUpdateRunning = true
                dialog.dismiss()
                val app = applicationContext
                scanExecutor.execute {
                    val result = runCatching { MediaOfflineDownloads.setMaxLibraryBytes(app, selected) }
                    handler.post {
                        storageUpdateRunning = false
                        if (isDestroyed || isFinishing) return@post
                        result.onSuccess { configuredMaxBytes = selected; redraw() }
                            .onFailure { toast(MediaUiErrors.describe(it)) }
                    }
                }
            }
            .setNegativeButton("取消", null).show()
    }


    private data class LibrarySnapshot(val downloads: List<Download>, val storage: String,
        val headers: Map<String, Map<String, String>>, val maxBytes: Long)

    private fun redraw() {
        if (!resumed || scanRunning || !engineReady) return
        // Media3 DownloadManager is Looper-confined; capture live state here.
        val source = try { MediaOfflineDownloads.listSource(this) }
            catch (error: Exception) {
                list.removeAllViews()
                list.addView(label("读取下载索引失败，原任务已保留"))
                return
            }
        scanRunning = true
        waitingRequirements = MediaOfflineDownloads.getManager(this).notMetRequirements
        downloadsPaused = MediaOfflineDownloads.getManager(this).downloadsPaused
        val generation = ++scanGeneration
        val appContext = applicationContext
        scanExecutor.execute {
            val result = runCatching {
                val downloads = MediaOfflineDownloads.scanList(source)
                val maxBytes = MediaOfflineDownloads.maxLibraryBytes(appContext)
                val savedBytes = MediaOfflineDownloads.libraryBytes(appContext)
                val free = MediaOfflineDownloads.freeBytes(appContext)
                val stats = MediaNetworkStats.snapshot()
                val storage = "媒体库 " +
                    MediaDownloadPresentation.humanBytes(savedBytes) + " / " +
                    MediaDownloadPresentation.humanBytes(maxBytes) +
                    " · 剩余 " + MediaDownloadPresentation.humanBytes(free) +
                    "  （点此设置上限）\n" +
                    "本次进程流量：播放联网 " +
                    MediaDownloadPresentation.humanBytes(stats.playerNetwork) +
                    " · 下载联网 " +
                    MediaDownloadPresentation.humanBytes(stats.downloadNetwork) +
                    " · 播放缓存读取 " +
                    MediaDownloadPresentation.humanBytes(stats.playerCacheRead) +
                    "\n疑似播放/下载重复联网 " +
                    MediaDownloadPresentation.humanBytes(stats.suspectedOverlap) +
                    " · 网络请求 " + stats.trackedNetworkRequests +
                    " 次（仅当前进程、有限窗口估算）"
                LibrarySnapshot(downloads, storage,
                    downloads.associate { it.request.id to MediaOfflineDownloads.requestHeaders(appContext, it.request.id) }, maxBytes)
            }
            runOnUiThread {
                scanRunning = false
                if (!resumed || isFinishing || isDestroyed || generation != scanGeneration)
                    return@runOnUiThread
                result.onSuccess { snapshot ->
                    storageInfo.text = snapshot.storage
                    configuredMaxBytes = snapshot.maxBytes
                    requestHeaders = snapshot.headers
                    displayDownloads(snapshot.downloads)
                }.onFailure {
                    storageInfo.text = "无法读取媒体库容量或下载记录"
                    toast("刷新失败，请稍后重试")
                }
            }
        }
    }

    private fun displayDownloads(downloads: List<Download>) {
        speedSamples.keys.retainAll(downloads.map { it.request.id }.toSet())
        val samplingTick = if (downloads.any { it.state == Download.STATE_DOWNLOADING }) SystemClock.elapsedRealtime() / 2500 else 0L
        val fingerprint = "$waitingRequirements:$downloadsPaused:$samplingTick:" + downloads.joinToString("|") {
            "${it.request.id}:${it.state}:${it.stopReason}:" +
                "${it.percentDownloaded}:${it.bytesDownloaded}:${it.updateTimeMs}"
        }
        if (fingerprint == renderFingerprint) return
        renderFingerprint = fingerprint
        list.removeAllViews()
        if (downloads.isEmpty()) {
            list.addView(label("暂无持久下载。请在 Media 播放器入口选择「仅下载」或「边下边播」。"))
            return
        }
        downloads.forEach { item ->
            val url = item.request.uri.toString()
            val safe = MediaSourcePolicy.safeHttpUrl(url) ?: return@forEach
            val status = when (item.state) {
                Download.STATE_COMPLETED -> "下载完成记录 · 离线播放时核验"
                Download.STATE_DOWNLOADING -> "正在下载"
                Download.STATE_STOPPED ->
                    MediaStoragePolicy.label(item.stopReason)
                Download.STATE_QUEUED -> when {
                    downloadsPaused -> "等待你恢复下载"
                    waitingRequirements != 0 -> "等待网络条件（含仅 Wi-Fi）"
                    else -> "等待下载队列"
                }
                Download.STATE_FAILED -> "可重试失败 · 请检查链接与网络"
                Download.STATE_REMOVING, Download.STATE_RESTARTING -> "正在更新"
                else -> "准备中"
            }
            val percent = item.percentDownloaded
            val percentText = if (percent >= 0) " · %.1f%%".format(percent) else ""
            val now = SystemClock.elapsedRealtime()
            val previous = speedSamples.put(item.request.id, now to item.bytesDownloaded)
            val speed = if (item.state == Download.STATE_DOWNLOADING && previous != null && now > previous.first)
                ((item.bytesDownloaded - previous.second).coerceAtLeast(0) * 1000 / (now - previous.first)) else 0L
            val total = item.contentLength.takeIf { it > 0L }
            val eta = if (speed > 0 && total != null) ((total - item.bytesDownloaded).coerceAtLeast(0) / speed) else null
            val detail = "已保存 " + MediaDownloadPresentation.humanBytes(item.bytesDownloaded) +
                (total?.let { " / " + MediaDownloadPresentation.humanBytes(it) } ?: " · 总大小未知") +
                (MediaDownloadPresentation.speedLabel(speed)?.let { " · $it" } ?: "") +
                (eta?.let { " · 约剩余 ${PlaybackMath.time(it * 1000)}" } ?: "")
            list.addView(label(android.net.Uri.parse(url).host.orEmpty().take(85) + "\n" + status + percentText + "\n" + detail))
            val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            actions.addView(label("播放") {
                startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
                    putExtra(MediaPlayerActivity.EXTRA_URL, safe)
                    putExtra(MediaPlayerActivity.EXTRA_KIND,
                        item.request.data.toString(Charsets.UTF_8).ifBlank { MediaSourcePolicy.detectKind(safe).orEmpty() })
                    putExtra(MediaPlayerActivity.EXTRA_TITLE, "已保存媒体")
                    putExtra(MediaPlayerActivity.EXTRA_REFERER, requestHeaders[item.request.id]?.get("Referer"))
                    putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, requestHeaders[item.request.id]?.get("User-Agent"))
                    putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, true)
                    // Cache-only means a completed DownloadIndex record, never
                    // an in-progress partial save.
                    putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY,
                        MediaOfflinePolicy.canPlayCacheOnly(item.state))
                })
            })
            if (item.state != Download.STATE_COMPLETED &&
                item.state != Download.STATE_REMOVING) {
                val paused = item.state == Download.STATE_STOPPED
                val failed = item.state == Download.STATE_FAILED
                actions.addView(label(if (failed) "重试" else if (paused) "继续" else "暂停") {
                    try {
                        if (failed) {
                            MediaOfflineDownloads.retry(this, item.request)
                        } else if (paused) {
                            MediaOfflineDownloads.resume(this, item.request.id)
                        } else {
                            MediaOfflineDownloads.pause(this, item.request.id)
                        }
                        redraw()
                        if (!paused && !failed) toast("下载已暂停；播放器若继续播放，仍可能按需联网")
                    } catch (error: Exception) { toast(MediaUiErrors.describe(error)) }
                })
            }
            if (item.state == Download.STATE_COMPLETED) actions.addView(label("导出") { requestExport(item) })
            actions.addView(label(if (item.state == Download.STATE_COMPLETED) "删除" else "取消") {
                AlertDialog.Builder(this)
                    .setTitle("删除下载和已保存数据？")
                    .setMessage("该操作会清除此任务保存的媒体数据，无法撤销。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        try {
                            MediaOfflineDownloads.remove(this, item.request.id)
                            redraw()
                        } catch (error: Exception) { toast(MediaUiErrors.describe(error)) }
                    }.show()
            })
            list.addView(actions)
            list.addView(android.view.View(this).apply {
                setBackgroundColor(palette.line)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun requestExport(download: Download) {
        if (download.request.mimeType in setOf("application/x-mpegURL", "application/vnd.apple.mpegurl", "application/dash+xml") ||
            download.request.data.toString(Charsets.UTF_8).uppercase() in setOf("HLS", "DASH")) {
            toast("HLS/DASH 支持 App 内离线播放，尚不支持合并导出 MP4")
            return
        }
        val pathExtension = download.request.uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        val extension = pathExtension.takeIf { it in setOf("mp4", "m4v", "webm", "mp3", "m4a", "aac", "ogg", "wav", "flac", "opus") } ?: "bin"
        pendingExportId = download.request.id
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "OmniFlow_${download.request.id.take(8)}.$extension")
        }, EXPORT_DOCUMENT)
    }
    @Deprecated("Activity result kept dependency-free")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_DOCUMENT) return
        val id = pendingExportId; pendingExportId = null
        if (resultCode != RESULT_OK || id == null) return
        val destination = data?.data ?: return
        toast("正在从已保存数据重建普通文件…")
        MediaOfflineDownloads.initialize(this) { initialized ->
            if (isDestroyed || isFinishing) return@initialize
            if (initialized.isFailure) { toast("保存缓存暂不可用，未导出"); return@initialize }
            MediaOfflineDownloads.exportProgressive(this, id, destination) { result ->
                if (isDestroyed || isFinishing) return@exportProgressive
                result.onSuccess { toast("已导出 ${MediaDownloadPresentation.humanBytes(it)}，可在所选目录中打开") }
                    .onFailure { toast(MediaUiErrors.describe(it)) }
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("exportId", pendingExportId)
        super.onSaveInstanceState(outState)
    }
}
