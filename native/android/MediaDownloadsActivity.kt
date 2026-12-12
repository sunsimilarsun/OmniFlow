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
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.AdapterView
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
    private var engineReady = false
    private var pendingExportId: String? = null
    private var pendingAdaptiveExport = false
    private var retentionInfo: TextView? = null
    private var exportDialog: AlertDialog? = null
    private var exportDialogFinished = false
    private val exportRefresh = object : Runnable {
        override fun run() {
            if (!resumed) return
            updateExportUi()
            handler.postDelayed(this, 500)
        }
    }
    private var requestHeaders: Map<String, Map<String, String>> = emptyMap()
    private var requestTitles: Map<String, String> = emptyMap()
    private var waitingRequirements = 0
    private var downloadsPaused = true
    private val speedSamples = HashMap<String, Pair<Long, Long>>()
    private val downloadRows = LinkedHashMap<String, DownloadRow>()
    private var listMessage: TextView? = null
    private var allDownloads: List<Download> = emptyList()
    private var query = MediaDownloadListPolicy.Query()
    private var page = MediaDownloadListPolicy.Page(emptyList(), 0, 0, 1)
    private val selectedIds = LinkedHashSet<String>()
    private lateinit var pageInfo: TextView
    private lateinit var batchInfo: TextView
    private var replacing = false
    private var batchBusy = false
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
        pendingAdaptiveExport = savedInstanceState?.getBoolean("adaptiveExport") ?: false
        query = MediaDownloadListPolicy.Query(savedInstanceState?.getString("query").orEmpty(),
            savedInstanceState?.getString("filter") ?: "all", savedInstanceState?.getString("sort") ?: "recent",
            savedInstanceState?.getInt("page") ?: 0)
        selectedIds.addAll(savedInstanceState?.getStringArrayList("selected").orEmpty())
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
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        root.addView(label("存储、流量与链接工具 ▾") {
            details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        root.addView(details)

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
        details.addView(urlField)
        details.addView(TextView(this).apply {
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
        details.addView(storageInfo)
        details.addView(label(retentionSummary(MediaAutoCache.retentionDays(this))) {
            chooseCacheRetention()
        }.also { retentionInfo = it })
        details.addView(TextView(this).apply {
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
        details.addView(TextView(this).apply {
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
        details.addView(TextView(this).apply {
            text = "缓存完成后可离线播放。点击保存可提前安排：缓存完整后自动生成视频文件；支持的 HLS/DASH 将合并为 MP4，原缓存继续保留。"
            textSize = 13f
            setTextColor(palette.secondary)
            setPadding(dp(16), dp(8), dp(16), dp(12))
        })
        addListControls(root)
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
        retentionInfo?.text = retentionSummary(MediaAutoCache.retentionDays(this))
        handler.removeCallbacks(exportRefresh)
        exportRefresh.run()
        MediaOfflineDownloads.initialize(this) { result ->
            if (!resumed || isDestroyed || isFinishing) return@initialize
            engineReady = result.isSuccess
            if (!engineReady) { storageInfo.text = "保存缓存暂不可用，请检查存储"; return@initialize }
            MediaAutoSave.recover(this, foreground = true)
            // Opening a list only reads the persistent state. A visible user
            // resumes unpaused records explicitly using the button above.
            handler.removeCallbacks(refresh)
            refresh.run()
        }
    }

    override fun onPause() {
        resumed = false
        scanGeneration++
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(exportRefresh)
        exportDialog?.dismiss(); exportDialog = null
        super.onPause()
    }

    override fun onDestroy() {
        scanGeneration++
        scanExecutor.shutdownNow()
        MediaDownloadSelectionUi.cancel(this)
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

    private fun addListControls(root: LinearLayout) {
        val search = EditText(this).apply {
            hint = "搜索下载地址、文件名或格式"
            isSingleLine = true; setText(query.text); setTextColor(palette.text); setHintTextColor(palette.muted)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = query.copy(text = s?.toString().orEmpty(), page = 0); renderPage()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        root.addView(search)
        val filters = LinearLayout(this)
        fun spinner(options: List<Pair<String, String>>, value: String, changed: (String) -> Unit): Spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MediaDownloadsActivity, android.R.layout.simple_spinner_dropdown_item, options.map { it.second })
            setSelection(options.indexOfFirst { it.first == value }.coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = changed(options[position].first)
            }
        }
        filters.addView(spinner(MediaDownloadListPolicy.states, query.state) {
            if (it != query.state) { query = query.copy(state = it, page = 0); renderPage() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        filters.addView(spinner(MediaDownloadListPolicy.sorts, query.sort) {
            if (it != query.sort) { query = query.copy(sort = it, page = 0); renderPage() }
        }, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(filters)
        val paging = LinearLayout(this)
        paging.addView(label("上一页") { query = query.copy(page = (page.index - 1).coerceAtLeast(0)); renderPage() })
        pageInfo = label("")
        paging.addView(pageInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        paging.addView(label("下一页") { query = query.copy(page = (page.index + 1).coerceAtMost(page.pages - 1)); renderPage() })
        root.addView(paging)
        val selection = LinearLayout(this)
        batchInfo = label("已选 0 项")
        selection.addView(batchInfo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        selection.addView(label("选择本页") { selectedIds.addAll(page.items.map { it.request.id }); renderPage() })
        selection.addView(label("清除选择") { selectedIds.clear(); renderPage() })
        root.addView(selection)
        val actions = LinearLayout(this)
        listOf("暂停" to "pause", "继续/重试" to "resume", "删除" to "delete").forEach { (title, action) ->
            actions.addView(label(title) { batch(action) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(actions)
    }

    private fun renderPage() {
        if (!::pageInfo.isInitialized || !::list.isInitialized) return
        page = MediaDownloadListPolicy.page(allDownloads, query, requestTitles)
        query = query.copy(page = page.index)
        pageInfo.text = "${page.index + 1}/${page.pages} 页 · ${page.total} 项"
        batchInfo.text = "已选 ${selectedIds.size} 项"
        displayDownloads(page.items)
        if (page.total == 0 && allDownloads.isNotEmpty()) showListMessage("没有符合当前搜索和筛选的记录。")
    }

    private fun batch(action: String) {
        if (batchBusy) { toast("批量请求正在提交，请稍候"); return }
        val chosen = allDownloads.filter { it.request.id in selectedIds }
        if (chosen.isEmpty()) { toast("请先勾选任务"); return }
        fun execute() {
            if (batchBusy) { toast("批量请求正在提交，请稍候"); return }
            batchBusy = true
            val app = applicationContext
            var accepted = 0; var failed = 0; var skipped = 0
            var next = 0
            val dispatch = object : Runnable {
                override fun run() {
                    repeat(minOf(8, chosen.size - next)) {
                        val item = chosen[next++]
                        val needed = when (action) {
                            "delete" -> true
                            "pause" -> item.state in setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)
                            else -> item.state in setOf(Download.STATE_FAILED, Download.STATE_STOPPED)
                        }
                        if (!needed) skipped++
                        else runCatching {
                            when (action) {
                                "delete" -> MediaOfflineDownloads.remove(app, item.request.id)
                                "pause" -> MediaOfflineDownloads.pause(app, item.request.id)
                                else -> if (item.state == Download.STATE_FAILED) MediaOfflineDownloads.retry(app, item.request)
                                    else MediaOfflineDownloads.resume(app, item.request.id)
                            }
                        }.onSuccess { accepted++ }.onFailure { failed++ }
                    }
                    // These requests were explicitly confirmed. Finish dispatching if the
                    // Activity closes, while leaving a frame between bounded main-thread work.
                    if (next < chosen.size) handler.postDelayed(this, 16)
                    else {
                        batchBusy = false
                        if (!isDestroyed && !isFinishing) {
                            toast("请求已提交 $accepted 项；失败 $failed 项；无需操作 $skipped 项。实际状态以刷新结果为准。")
                            redraw()
                        }
                    }
                }
            }
            dispatch.run()
        }
        if (action == "delete") AlertDialog.Builder(this).setTitle("删除选中的 ${chosen.size} 项？")
            .setMessage("仅删除勾选任务及其已保存数据，无法撤销。正在播放的任务会被拒绝删除。")
            .setNegativeButton("取消", null).setPositiveButton("确认删除") { _, _ -> execute() }.show()
        else execute()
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
                } catch (error: Exception) { toast(MediaUiErrors.describe(error)) }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun retentionLabel(days: Int): String = if (days == 0) "不自动清理" else "$days 天"
    private fun retentionSummary(days: Int): String = String.format(java.util.Locale.getDefault(),
        "自动缓存保留期限：%s", retentionLabel(days))

    private fun chooseCacheRetention() {
        val choices = listOf(1, 3, 7, 30, 0)
        AlertDialog.Builder(this).setTitle("自动缓存保留期限")
            .setSingleChoiceItems(choices.map(::retentionLabel).toTypedArray(),
                choices.indexOf(MediaAutoCache.retentionDays(this))) { dialog, index ->
                runCatching { MediaAutoCache.setRetentionDays(this, choices[index]) }
                    .onSuccess {
                        dialog.dismiss()
                        retentionInfo?.text = retentionSummary(choices[index])
                        toast("自动缓存保留期限：${retentionLabel(choices[index])}；待保存内容和导出文件保留")
                    }.onFailure { toast(MediaUiErrors.describe(it)) }
            }.setNegativeButton("返回", null).show()
    }


    private data class LibrarySnapshot(val downloads: List<Download>, val storage: String, val headers: Map<String, Map<String, String>>,
                                       val titles: Map<String, String>)

    private fun redraw() {
        if (!resumed || scanRunning || !engineReady) return
        // Media3 DownloadManager is Looper-confined; capture live state here.
        val source = try { MediaOfflineDownloads.listSource(this) }
            catch (error: Exception) {
                showListMessage("读取下载索引失败，原任务已保留")
                return
            }
        scanRunning = true
        waitingRequirements = MediaOfflineDownloads.getManager(this).notMetRequirements
        downloadsPaused = MediaOfflineDownloads.getManager(this).downloadsPaused
        val generation = ++scanGeneration
        val appContext = applicationContext
        scanExecutor.execute {
            val result = runCatching {
                val downloads = MediaOfflineDownloads.scanAllDownloads(source)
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
                LibrarySnapshot(downloads, storage, downloads.associate { it.request.id to MediaOfflineDownloads.requestHeaders(appContext, it.request.id) },
                    downloads.associate { it.request.id to MediaOfflineDownloads.savedTitle(appContext, it.request.id) })
            }
            runOnUiThread {
                scanRunning = false
                if (!resumed || isFinishing || isDestroyed || generation != scanGeneration)
                    return@runOnUiThread
                result.onSuccess { snapshot ->
                    storageInfo.text = snapshot.storage
                    requestHeaders = snapshot.headers
                    requestTitles = snapshot.titles
                    allDownloads = snapshot.downloads
                    selectedIds.retainAll(allDownloads.map { it.request.id }.toSet())
                    renderPage()
                }.onFailure {
                    storageInfo.text = "无法读取媒体库容量或下载记录"
                    toast("刷新失败，请稍后重试")
                }
            }
        }
    }

    private fun displayDownloads(downloads: List<Download>) {
        val now = SystemClock.elapsedRealtime()
        val visible = downloads.mapNotNull { item ->
            MediaSourcePolicy.safeHttpUrl(item.request.uri.toString())?.let { item to it }
        }.distinctBy { it.first.request.id }
        val retainedIds = visible.mapTo(HashSet()) { it.first.request.id }
        downloadRows.keys.retainAll(retainedIds)
        speedSamples.keys.retainAll(retainedIds)
        if (downloads.isEmpty()) {
            showListMessage("暂无持久下载。请在 Media 播放器入口选择「仅下载」或「边下边播」。")
            return
        }
        if (visible.isEmpty()) {
            showListMessage("暂无可显示的下载记录，原任务已保留。")
            return
        }
        val roots = visible.map { (item, safe) ->
            val row = downloadRows.getOrPut(item.request.id) { DownloadRow(item, safe) }
            // Always replace the action model, even when no display text changed.
            // Headers are read at click time from the latest library snapshot.
            row.current = item
            row.safeUrl = safe
            row.bind(now)
            row.root
        }
        val retainedViews = roots.toHashSet()
        for (index in list.childCount - 1 downTo 0) {
            if (list.getChildAt(index) !in retainedViews) list.removeViewAt(index)
        }
        roots.forEachIndexed { index, root ->
            if (list.getChildAt(index) !== root) {
                if (root.parent === list) list.removeView(root)
                list.addView(root, index)
            }
        }
    }

    private fun showListMessage(message: String) {
        downloadRows.clear()
        speedSamples.clear()
        val view = listMessage ?: label(message).also { listMessage = it }
        if (view.text.toString() != message) view.text = message
        if (list.childCount != 1 || list.getChildAt(0) !== view) {
            list.removeAllViews()
            list.addView(view)
        }
    }

    private data class DetailKey(
        val url: String, val state: Int, val stopReason: Int,
        val percent: Float, val bytes: Long, val total: Long,
        val samplingTick: Long, val waiting: Int, val paused: Boolean, val title: String
    )

    /** One row owns its views and mutable action model for the lifetime of an id. */
    private inner class DownloadRow(var current: Download, var safeUrl: String) {
        val root = LinearLayout(this@MediaDownloadsActivity).apply { orientation = LinearLayout.VERTICAL }
        private val detail = label("")
        private val saveStatus = label("").apply { visibility = View.GONE }
        private val selected = CheckBox(this@MediaDownloadsActivity).apply {
            text = "选择此任务"; setTextColor(palette.secondary)
            setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(current.request.id) else selectedIds.remove(current.request.id)
                if (::batchInfo.isInitialized) batchInfo.text = "已选 ${selectedIds.size} 项"
            }
        }
        private val actions = LinearLayout(this@MediaDownloadsActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        private val control = label("暂停") { changeDownloadState(current) }
        private val save = label("保存视频") {
            try {
                val state = MediaAutoSave.request(this@MediaDownloadsActivity, current.request.id,
                    MediaDownloadListPolicy.displayName(current, requestTitles[current.request.id].orEmpty()))
                MediaAutoSave.ensureDestination(this@MediaDownloadsActivity)
                toast(state.message)
                redraw()
            } catch (error: Exception) { toast(MediaAutoSave.describe((error as? MediaTransferException)?.detail)) }
        }
        private val export = label("导出") {
            if (current.state == Download.STATE_COMPLETED) requestExport(current)
        }
        private val remove = label("取消") { confirmRemove(current.request.id) }
        private var detailKey: DetailKey? = null
        private var actionState: Int? = null

        init {
            root.addView(selected)
            root.addView(detail)
            root.addView(saveStatus)
            actions.addView(label("播放") { playDownload(current, safeUrl) })
            actions.addView(control)
            actions.addView(save)
            actions.addView(export)
            actions.addView(remove)
            for (index in 0 until actions.childCount) actions.getChildAt(index).layoutParams =
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            root.addView(actions)
            root.addView(label("诊断/重新保存") { explainAndResave(current) })
            root.addView(View(this@MediaDownloadsActivity).apply { setBackgroundColor(palette.line) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }

        fun bind(now: Long) {
            val item = current
            selected.isChecked = item.request.id in selectedIds
            val automaticSave = runCatching { MediaAutoSave.snapshot(this@MediaDownloadsActivity, item.request.id) }.getOrNull()
            val statusText = automaticSave?.message.orEmpty() +
                (automaticSave?.percent?.takeIf { !automaticSave.saved }?.let { " · $it%" } ?: "")
            saveStatus.visibility = if (automaticSave != null) View.VISIBLE else View.GONE
            if (saveStatus.text.toString() != statusText) saveStatus.text = statusText
            val saveText = when {
                automaticSave?.saved == true -> "已保存"
                automaticSave?.failed == true -> "重试保存"
                automaticSave?.pending == true -> "已安排保存"
                else -> "保存视频"
            }
            if (save.text.toString() != saveText) save.text = saveText
            save.isEnabled = item.state != Download.STATE_REMOVING
            if (actionState != item.state) {
                actionState = item.state
                val completed = item.state == Download.STATE_COMPLETED
                control.visibility = if (completed || item.state == Download.STATE_REMOVING) View.GONE else View.VISIBLE
                val controlText = when (item.state) {
                    Download.STATE_FAILED -> "重试"
                    Download.STATE_STOPPED -> "继续"
                    else -> "暂停"
                }
                if (control.text.toString() != controlText) control.text = controlText
                export.visibility = if (completed) View.VISIBLE else View.GONE
                export.text = if (MediaAdaptiveExport.isAdaptive(item)) "合并导出" else "导出"
                val removeText = if (completed) "删除" else "取消"
                if (remove.text.toString() != removeText) remove.text = removeText
            }
            val downloading = item.state == Download.STATE_DOWNLOADING
            val queued = item.state == Download.STATE_QUEUED
            val key = DetailKey(safeUrl, item.state, item.stopReason, item.percentDownloaded,
                item.bytesDownloaded, item.contentLength, if (downloading) now / 2500 else 0L,
                if (queued) waitingRequirements else 0, queued && downloadsPaused, requestTitles[item.request.id].orEmpty())
            if (key == detailKey) return
            detailKey = key
            val status = when (item.state) {
                Download.STATE_COMPLETED -> "下载完成记录 · 离线播放时核验"
                Download.STATE_DOWNLOADING -> "正在下载"
                Download.STATE_STOPPED -> MediaStoragePolicy.label(item.stopReason)
                Download.STATE_QUEUED -> when {
                    downloadsPaused -> "等待你恢复下载"
                    waitingRequirements != 0 -> "等待网络条件（含仅 Wi-Fi）"
                    else -> "等待下载队列"
                }
                Download.STATE_FAILED -> "可重试失败 · 请检查链接与网络"
                Download.STATE_REMOVING, Download.STATE_RESTARTING -> "正在更新"
                else -> "准备中"
            }
            val previous = if (downloading) speedSamples.put(item.request.id, now to key.bytes)
                else { speedSamples.remove(item.request.id); null }
            val speed = if (previous != null && now > previous.first)
                ((key.bytes - previous.second).coerceAtLeast(0) * 1000 / (now - previous.first)) else 0L
            val total = key.total.takeIf { it > 0L }
            val eta = if (speed > 0 && total != null) ((total - key.bytes).coerceAtLeast(0) / speed) else null
            val saved = "已保存 " + MediaDownloadPresentation.humanBytes(key.bytes) +
                (total?.let { " / " + MediaDownloadPresentation.humanBytes(it) } ?: " · 总大小未知") +
                (MediaDownloadPresentation.speedLabel(speed)?.let { " · $it" } ?: "") +
                (eta?.let { " · 约剩余 ${PlaybackMath.time(it * 1000)}" } ?: "")
            val percentText = if (key.percent >= 0) " · %.1f%%".format(key.percent) else ""
            val text = MediaDownloadListPolicy.displayName(item, key.title) + "\n" + status + percentText + "\n" + saved
            if (detail.text.toString() != text) detail.text = text
        }
    }

    private fun playDownload(item: Download, safe: String) {
        startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
            putExtra(MediaPlayerActivity.EXTRA_URL, safe)
            putExtra(MediaPlayerActivity.EXTRA_RESOURCE_ID, item.request.id)
            putExtra(MediaPlayerActivity.EXTRA_KIND,
                item.request.data.toString(Charsets.UTF_8).ifBlank { MediaSourcePolicy.detectKind(safe).orEmpty() })
            putExtra(MediaPlayerActivity.EXTRA_TITLE, "已保存媒体")
            putExtra(MediaPlayerActivity.EXTRA_REFERER, requestHeaders[item.request.id]?.get("Referer"))
            putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, requestHeaders[item.request.id]?.get("User-Agent"))
            putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, true)
            // A completed index record permits cache-only playback; a partial save never does.
            putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, MediaOfflinePolicy.canPlayCacheOnly(item.state))
        })
    }

    private fun changeDownloadState(item: Download) {
        if (item.state == Download.STATE_COMPLETED || item.state == Download.STATE_REMOVING) return
        try {
            when (item.state) {
                Download.STATE_FAILED -> MediaOfflineDownloads.retry(this, item.request)
                Download.STATE_STOPPED -> MediaOfflineDownloads.resume(this, item.request.id)
                else -> MediaOfflineDownloads.pause(this, item.request.id)
            }
            redraw()
            if (item.state != Download.STATE_STOPPED && item.state != Download.STATE_FAILED)
                toast("下载已暂停；播放器若继续播放，仍可能按需联网")
        } catch (error: Exception) { toast(MediaUiErrors.describe(error)) }
    }

    private fun confirmRemove(id: String) {
        AlertDialog.Builder(this)
            .setTitle("删除下载和已保存数据？")
            .setMessage("该操作会清除此任务保存的媒体数据，无法撤销。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                try {
                    MediaOfflineDownloads.remove(this, id)
                    redraw()
                } catch (error: Exception) { toast(MediaUiErrors.describe(error)) }
            }.show()
    }

    private fun explainAndResave(item: Download) {
        val issue = MediaOfflineDownloads.lastFailure(this, item.request.id)
        val explanation = issue?.let { MediaUiErrors.describe(MediaTransferException(it)) }
            ?: if (item.state == Download.STATE_STOPPED) MediaStoragePolicy.label(item.stopReason)
            else "此记录没有持久保存的校验错误。重新保存会重新下载，不会绕过源站格式、网络或授权要求。"
        AlertDialog.Builder(this).setTitle("资源校验与重新保存")
            .setMessage(explanation + "\n\n" + MediaUiErrors.VALIDATION_HELP +
                "\n\n需要保留旧文件时，请先尝试导出。已完成且完整的旧缓存仍可严格离线播放。")
            .setNegativeButton("保留旧任务", null)
            .setPositiveButton("重新保存…") { _, _ ->
                if (replacing) { toast("已有重新保存操作进行中"); return@setPositiveButton }
                AlertDialog.Builder(this).setTitle("确认清除此任务并重新下载？")
                    .setMessage(MediaDownloadListPolicy.displayName(item) +
                        "\n将删除此任务及其已缓存字节，无法撤销；其他任务不受影响。删除确认完成后才会重新准备并选择轨道。" +
                        "\n请保持此页打开；关闭页面后已提交的删除仍可能完成，需要从入口重新提交保存。")
                    .setNegativeButton("取消", null).setPositiveButton("确认删除并重新保存") { _, _ ->
                        replacing = true
                        val headers = requestHeaders[item.request.id].orEmpty()
                        val kind = item.request.data.toString(Charsets.UTF_8)
                            .ifBlank { MediaSourcePolicy.detectKind(item.request.uri.toString()) ?: "VIDEO" }
                        val chosen = MediaPlaylistStore.item(item.request.uri.toString(), kind, item.request.uri.host.orEmpty(), headers)
                        if (chosen == null) { replacing = false; toast("原资源地址不可用"); return@setPositiveButton }
                        MediaOfflineDownloads.removeAndWait(this, item.request.id) { removed ->
                            replacing = false
                            if (isDestroyed || isFinishing) return@removeAndWait
                            removed.onSuccess {
                                redraw()
                                MediaDownloadSelectionUi.enqueue(this, chosen) { result ->
                                    if (isDestroyed || isFinishing) return@enqueue
                                    result.onSuccess {
                                        toast(when (it) {
                                            MediaOfflineDownloads.AddResult.STARTED -> "已建立新的保存任务"
                                            MediaOfflineDownloads.AddResult.ALREADY_COMPLETE -> "已有完整保存记录"
                                            MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING -> "任务已在下载队列中"
                                            MediaOfflineDownloads.AddResult.PAUSED -> "任务已暂停，请在列表继续"
                                            MediaOfflineDownloads.AddResult.FAILED -> "已有失败记录，请在列表重试"
                                            MediaOfflineDownloads.AddResult.BUSY -> "资源正在处理，请稍后查看"
                                            MediaOfflineDownloads.AddResult.THROTTLED -> "准备中的请求较多，请稍后再试"
                                        }); redraw()
                                    }
                                        .onFailure { toast(MediaUiErrors.describe(it)) }
                                }
                            }.onFailure { toast(MediaUiErrors.describe(it)) }
                        }
                    }.show()
            }.show()
    }

    private fun toast(text: String) =
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun requestExport(download: Download) {
        if (MediaAdaptiveExport.snapshot()?.finished == false) {
            toast("已有合并导出任务，请等待完成或取消"); updateExportUi()
            return
        }
        if (MediaAdaptiveExport.isAdaptive(download)) {
            AlertDialog.Builder(this).setTitle("合并导出 MP4")
                .setMessage("将已保存的分片和音视频轨道合并为一个文件。使用最高已存清晰度与默认（或首条）已存音轨，不含字幕，不重新编码。\n\n仅读取本地缓存；缺失分片或格式不支持时会明确失败。请保持 Media 打开直到导出完成。")
                .setPositiveButton("选择保存位置") { _, _ -> chooseExportDestination(download, true) }
                .setNegativeButton("取消", null).show()
            return
        }
        chooseExportDestination(download, false)
    }

    private fun chooseExportDestination(download: Download, adaptive: Boolean) {
        val pathExtension = download.request.uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        val extension = if (adaptive) "mp4" else pathExtension.takeIf { it in setOf("mp4", "m4v", "webm", "mp3", "m4a", "aac", "ogg", "wav", "flac", "opus") } ?: "bin"
        pendingExportId = download.request.id
        pendingAdaptiveExport = adaptive
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, MediaDownloadListPolicy.exportFilename(
                requestTitles[download.request.id].orEmpty(), download.request.id, extension))
        }, EXPORT_DOCUMENT)
    }
    @Deprecated("Activity result kept dependency-free")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_DOCUMENT) return
        val id = pendingExportId; pendingExportId = null
        val adaptive = pendingAdaptiveExport; pendingAdaptiveExport = false
        if (resultCode != RESULT_OK || id == null) return
        val destination = data?.data ?: return
        val app = applicationContext
        toast(if (adaptive) "正在核验并合并已保存分片…" else "正在从已保存数据重建普通文件…")
        MediaOfflineDownloads.initialize(app) { initialized ->
            if (initialized.isFailure) {
                MediaAdaptiveExport.discardNewDestination(app, destination)
                Toast.makeText(app, "保存缓存暂不可用，未导出", Toast.LENGTH_LONG).show()
                return@initialize
            }
            if (adaptive) {
                runCatching { MediaAdaptiveExport.start(app, id, destination) }
                    .onSuccess {
                        if (!it) MediaAdaptiveExport.discardNewDestination(app, destination)
                        if (!it) Toast.makeText(app, "已有合并任务，请等待或取消", Toast.LENGTH_LONG).show()
                        else if (!isDestroyed && !isFinishing) updateExportUi()
                    }
                    .onFailure { error ->
                        MediaAdaptiveExport.discardNewDestination(app, destination)
                        Toast.makeText(app, MediaUiErrors.describe(error), Toast.LENGTH_LONG).show()
                    }
                return@initialize
            }
            MediaOfflineDownloads.exportProgressive(app, id, destination) { result ->
                if (isDestroyed || isFinishing) return@exportProgressive
                result.onSuccess { toast("已导出 ${MediaDownloadPresentation.humanBytes(it)}，可在所选目录中打开") }
                    .onFailure { toast(MediaUiErrors.describe(it)) }
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("exportId", pendingExportId)
        outState.putBoolean("adaptiveExport", pendingAdaptiveExport)
        outState.putString("query", query.text); outState.putString("filter", query.state)
        outState.putString("sort", query.sort); outState.putInt("page", query.page)
        outState.putStringArrayList("selected", ArrayList(selectedIds))
        super.onSaveInstanceState(outState)
    }

    private fun updateExportUi() {
        val state = MediaAdaptiveExport.snapshot() ?: return
        if (!resumed || isDestroyed || isFinishing) return
        if (exportDialog == null || exportDialogFinished != state.finished) {
            exportDialog?.dismiss()
            exportDialogFinished = state.finished
            val builder = AlertDialog.Builder(this).setTitle("合并导出 MP4").setCancelable(false)
            if (state.finished) builder.setPositiveButton("完成") { _, _ -> MediaAdaptiveExport.dismiss(); exportDialog = null }
            else builder.setNegativeButton("取消导出", null)
            exportDialog = builder.setMessage(state.stage).show()
            if (!state.finished) exportDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener { MediaAdaptiveExport.cancel() }
        }
        exportDialog?.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !state.cancelling
        exportDialog?.setMessage(buildString {
            append(state.stage)
            state.percent?.let { append(" · ").append(it).append('%') }
            if (state.details.isNotBlank()) append("\n\n").append(state.details)
            state.error?.let { append("\n\n").append(MediaUiErrors.describe(MediaTransferException(it))) }
            if (state.finished && state.error == null) append("\n\n").append(MediaDownloadPresentation.humanBytes(state.bytes)).append("，可在所选位置打开或分享。")
        })
    }
}
