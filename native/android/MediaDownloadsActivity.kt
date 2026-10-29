package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var scanRunning = false
    private var scanGeneration = 0
    private var renderFingerprint: String? = null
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val heading = TextView(this).apply {
            text = "← 返回 · 媒体库"
            textSize = 20f
            setTextColor(Color.rgb(22, 79, 77))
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
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        root.addView(urlField)
        root.addView(TextView(this).apply {
            text = "播放链接（不自动下载）"
            textSize = 15f
            setTextColor(Color.rgb(22, 79, 77))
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
            setTextColor(Color.rgb(22, 79, 77))
            setPadding(dp(16), dp(9), dp(16), dp(11))
            setOnClickListener { chooseStorageLimit() }
        }
        root.addView(storageInfo)
        root.addView(TextView(this).apply {
            text = "重置本次流量统计（不影响下载任务和缓存）"
            textSize = 12f
            setTextColor(Color.rgb(22, 79, 77))
            setPadding(dp(16), dp(5), dp(16), dp(7))
            setOnClickListener {
                MediaNetworkStats.resetCounters()
                Toast.makeText(this@MediaDownloadsActivity,
                    "已清零本次进程流量统计", Toast.LENGTH_SHORT).show()
                redraw()
            }
        })
        root.addView(TextView(this).apply {
            text = "已下载资源保存在应用私有目录，暂不自动清理。移除任务会删除相关媒体数据；无法离线使用登录限制、DRM 或过期授权资源。"
            textSize = 13f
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
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // A foreground user reopening Downloads may restart unfinished jobs.
        // Per-task stopReason (user pause/quota) remains authoritative.
        if (android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            runCatching {
                androidx.media3.exoplayer.offline.DownloadService.startForeground(
                    this, MediaDownloadService::class.java)
            }
        }
        refresh.run()
    }

    override fun onPause() {
        resumed = false
        scanGeneration++
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onDestroy() {
        scanGeneration++
        scanExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun label(text: String, click: (() -> Unit)? = null): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.rgb(23, 68, 68))
            setPadding(dp(11), dp(12), dp(11), dp(12))
            if (click != null) setOnClickListener { click() }
        }

    private fun chooseStorageLimit() {
        val options = MediaStoragePolicy.allowedGiB
        val labels = options.map { "${it} GiB" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("媒体下载库容量上限")
            .setSingleChoiceItems(labels,
                options.indexOf((MediaOfflineDownloads.maxLibraryBytes(this) /
                    MediaStoragePolicy.GIB).toInt())) { dialog, index ->
                try {
                    MediaOfflineDownloads.setMaxLibraryBytes(
                        this, options[index] * MediaStoragePolicy.GIB)
                    dialog.dismiss()
                    redraw()
                } catch (error: Exception) { toast(error.message ?: "无法修改容量") }
            }
            .setNegativeButton("取消", null).show()
    }


    private data class LibrarySnapshot(val downloads: List<Download>, val storage: String)

    private fun redraw() {
        if (!resumed || scanRunning) return
        // Media3 DownloadManager is Looper-confined; capture live state here.
        val source = try { MediaOfflineDownloads.listSource(this) }
            catch (error: Exception) {
                list.removeAllViews()
                list.addView(label("读取下载索引失败：" + (error.message ?: "未知错误")))
                return
            }
        scanRunning = true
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
                LibrarySnapshot(downloads, storage)
            }
            runOnUiThread {
                scanRunning = false
                if (!resumed || isFinishing || isDestroyed || generation != scanGeneration)
                    return@runOnUiThread
                result.onSuccess { snapshot ->
                    storageInfo.text = snapshot.storage
                    displayDownloads(snapshot.downloads)
                }.onFailure {
                    storageInfo.text = "无法读取媒体库容量或下载记录"
                    toast("刷新失败，请稍后重试")
                }
            }
        }
    }

    private fun displayDownloads(downloads: List<Download>) {
        val fingerprint = downloads.joinToString("|") {
            "${it.request.id}:${it.state}:${it.stopReason}:" +
                "${it.percentDownloaded}:${it.bytesDownloaded}:${it.updateTimeMs}"
        }
        if (fingerprint == renderFingerprint) return
        renderFingerprint = fingerprint
        list.removeAllViews()
        if (downloads.isEmpty()) {
            list.addView(label("暂无离线下载。请在浏览器媒体资源面板中选择「保存并播放」。"))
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
                Download.STATE_QUEUED -> "等待网络或任务队列"
                Download.STATE_FAILED -> "下载失败"
                Download.STATE_REMOVING, Download.STATE_RESTARTING -> "正在更新"
                else -> "准备中"
            }
            val percent = item.percentDownloaded
            val percentText = if (percent >= 0) " · %.1f%%".format(percent) else ""
            list.addView(label(
                (android.net.Uri.parse(url).let { it.host.orEmpty() + it.encodedPath.orEmpty() }.take(85)) + "\n" + status + percentText
            ))
            val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            actions.addView(label("播放") {
                startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
                    putExtra(MediaPlayerActivity.EXTRA_URL, safe)
                    putExtra(MediaPlayerActivity.EXTRA_KIND,
                        item.request.data.toString(Charsets.UTF_8).ifBlank { MediaSourcePolicy.detectKind(safe).orEmpty() })
                    putExtra(MediaPlayerActivity.EXTRA_TITLE, "已保存媒体")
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
                            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                toast("请先授予媒体下载通知权限，再重试")
                                return@label
                            }
                            MediaOfflineDownloads.retry(this, item.request)
                        } else if (paused) {
                            MediaOfflineDownloads.resume(this, item.request.id)
                        } else {
                            MediaOfflineDownloads.pause(this, item.request.id)
                        }
                        redraw()
                    } catch (error: Exception) { toast(error.message ?: "操作失败") }
                })
            }
            actions.addView(label("删除") {
                AlertDialog.Builder(this)
                    .setTitle("删除下载和已保存数据？")
                    .setMessage("该操作会清除此任务保存的媒体数据，无法撤销。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        try {
                            MediaOfflineDownloads.remove(this, item.request.id)
                            redraw()
                        } catch (error: Exception) { toast(error.message ?: "删除失败") }
                    }.show()
            })
            list.addView(actions)
            list.addView(android.view.View(this).apply {
                setBackgroundColor(Color.rgb(225, 231, 229))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
