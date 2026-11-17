package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import java.util.concurrent.Executors

/** One loaded snapshot, filtered/paged in memory; row actions recheck the live task. */
@OptIn(UnstableApi::class)
internal class MediaLibraryPanel(
    private val activity: Activity,
    private val state: MediaLibraryState,
    private val play: (MediaPlaylistStore.Item, Boolean, Boolean) -> Unit,
    private val chooseLocal: () -> Unit,
) : LinearLayout(activity) {
    private val main = Handler(Looper.getMainLooper())
    // A confirmed batch remains authorized when its page closes; UI callbacks use main instead.
    private val batch = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "media-library-query").apply { isDaemon = true } }
    private val palette = MediaPalette.current(activity)
    private var generation = 0
    private var closed = false
    private var working = false
    private var allRows = emptyList<MediaLibraryRow>()
    private var displayed = emptyList<MediaLibraryRow>()
    private val rows = LinearLayout(activity).apply { orientation = VERTICAL }
    private val selectedLabel = label("")
    private val pageLabel = label("")
    private val filters = LinearLayout(activity).apply { orientation = HORIZONTAL }

    init {
        orientation = VERTICAL
        addView(label("媒体库", 24f))
        val tabs = LinearLayout(activity)
        listOf("最近" to "recent", "下载任务" to "tasks", "已保存" to "saved", "本地文件" to "local").forEach { (name, key) ->
            tabs.addView(button(name) {
                if (state.tab != key) {
                    state.tab = key; state.page = 0; state.status = "all"; state.selected.clear(); reload()
                }
            }, LayoutParams(0, dp(48), 1f))
        }
        addView(tabs)
        addView(button("永久歌单") { MediaPlaylistUi.showLibrary(activity) })
        addView(EditText(activity).apply {
            hint = "搜索名称、来源或格式"; setSingleLine(true); filters = arrayOf(InputFilter.LengthFilter(256))
            setTextColor(palette.text); setHintTextColor(palette.muted); setText(state.query)
            contentDescription = "媒体库搜索"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    state.query = s?.toString().orEmpty(); resetFilter()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }, LayoutParams(-1, dp(52)))
        addView(filters)
        addView(selectedLabel)
        val selectionTools = LinearLayout(activity)
        selectionTools.addView(button("选择本页") {
            val next = displayed.map { it.id }
            if (next.all { it in state.selected }) state.selected.removeAll(next.toSet())
            else if ((state.selected + next).size > 500) toast("一次最多选择 500 项，请分批操作")
            else state.selected.addAll(next)
            renderRows()
        }, LayoutParams(0, dp(48), 1f))
        selectionTools.addView(button("清空选择") { state.selected.clear(); renderRows() }, LayoutParams(0, dp(48), 1f))
        selectionTools.addView(button("所选操作") { selectedActions() }, LayoutParams(0, dp(48), 1f))
        addView(selectionTools)
        addView(rows)
        val pager = LinearLayout(activity)
        pager.addView(button("上一页") { if (state.page > 0) { state.page--; renderRows() } }, LayoutParams(0, dp(48), 1f))
        pager.addView(pageLabel, LayoutParams(0, dp(48), 1f))
        pager.addView(button("下一页") {
            val page = MediaLibraryModel.page(allRows, state)
            if (page.index + 1 < page.pages) { state.page++; renderRows() }
        }, LayoutParams(0, dp(48), 1f))
        addView(pager)
        addView(button("刷新记录") { reload() })
        reload()
    }

    private fun resetFilter() { state.page = 0; state.selected.clear(); renderRows() }

    private fun renderFilters() {
        filters.removeAllViews()
        fun choice(title: String, pairs: List<Pair<String, String>>, current: String, changed: (String) -> Unit) {
            AlertDialog.Builder(activity).setTitle(title).setSingleChoiceItems(pairs.map { it.first }.toTypedArray(),
                pairs.indexOfFirst { it.second == current }) { dialog, index ->
                changed(pairs[index].second); dialog.dismiss(); resetFilter()
            }.setNegativeButton("取消", null).show()
        }
        val types = listOf("全部类型" to "all", "音频" to "audio", "视频" to "video")
        val statuses = listOf("全部状态" to "all", "下载中" to "downloading", "等待中" to "waiting",
            "已暂停" to "paused", "失败" to "failed", "已完成" to "complete", "移除中" to "removing")
        val sorts = listOf("最近更新" to "newest", "最早更新" to "oldest", "名称" to "title", "保存大小" to "size")
        filters.addView(button(types.first { it.second == state.type }.first) {
            choice("按类型筛选", types, state.type) { state.type = it }
        }, LayoutParams(0, dp(48), 1f))
        if (state.tab in setOf("tasks", "saved")) filters.addView(button(statuses.first { it.second == state.status }.first) {
            choice("按状态筛选", statuses, state.status) { state.status = it }
        }, LayoutParams(0, dp(48), 1f))
        filters.addView(button(sorts.first { it.second == state.sort }.first) {
            choice("排序", sorts, state.sort) { state.sort = it }
        }, LayoutParams(0, dp(48), 1f))
    }

    fun reload() {
        if (closed || working) return
        val ticket = ++generation
        val tab = state.tab
        rows.removeAllViews(); rows.addView(label("正在读取记录…"))
        renderFilters()
        if (tab in setOf("recent", "local")) {
            io.execute {
                val result = runCatching { MediaPlaybackHistoryStore.all(activity.applicationContext)
                    .filter { tab != "local" || it.item.isLocal() }.map {
                        MediaLibraryRow(it.item, it.updatedAt,
                            "${it.item.originLabel()} · 上次 ${PlaybackMath.time(it.positionMs)}" +
                                if (it.item.isLocal() && !it.persistedGrant) " · 临时授权，失效后需重新选择" else "",
                            positionMs = it.positionMs)
                    } }
                main.post { accept(ticket, result) }
            }
        } else MediaOfflineDownloads.initialize(activity) { initialized ->
            if (!alive(ticket)) return@initialize
            if (initialized.isFailure) { accept(ticket, Result.failure(checkNotNull(initialized.exceptionOrNull()))); return@initialize }
            val source = runCatching { MediaOfflineDownloads.listSource(activity) }.getOrElse {
                accept(ticket, Result.failure(it)); return@initialize
            }
            io.execute {
                val result = runCatching { MediaOfflineDownloads.scanAllDownloads(source)
                    .filter { tab != "saved" || it.state == Download.STATE_COMPLETED }.mapNotNull { task ->
                        val url = task.request.uri.toString()
                        val headers = MediaOfflineDownloads.requestHeaders(activity.applicationContext, task.request.id)
                        val item = MediaPlaylistStore.item(url, task.request.data.toString(Charsets.UTF_8)
                            .ifBlank { MediaSourcePolicy.detectKind(url) ?: "VIDEO" }, Uri.parse(url).host.orEmpty(), headers)
                            ?.copy(id = task.request.id)
                            ?: return@mapNotNull null
                        MediaLibraryRow(item, task.updateTimeMs, MediaDownloadPresentation.stateLabel(task.state) + " · " +
                            MediaDownloadPresentation.humanBytes(task.bytesDownloaded), task)
                    } }
                main.post { accept(ticket, result) }
            }
        }
    }

    private fun accept(ticket: Int, result: Result<List<MediaLibraryRow>>) {
        if (!alive(ticket)) return
        result.onSuccess {
            allRows = it
            state.selected.retainAll(it.map { row -> row.id }.toSet())
            renderRows()
        }.onFailure {
            allRows = emptyList(); displayed = emptyList(); state.selected.clear()
            rows.removeAllViews(); rows.addView(label("记录暂不可读，请稍后刷新；原数据未修改"))
            selectedLabel.text = "未选择项目"; pageLabel.text = "—"
        }
    }

    private fun renderRows() {
        if (closed) return
        renderFilters()
        val page = MediaLibraryModel.page(allRows, state)
        state.page = page.index; displayed = page.items
        rows.removeAllViews()
        selectedLabel.text = "${page.total} 项 · 已选择 ${state.selected.size} 项"
        pageLabel.text = "${page.index + 1} / ${page.pages}"
        if (state.tab == "local") rows.addView(button("选择本地媒体") { chooseLocal() })
        if (page.items.isEmpty()) rows.addView(label("没有符合条件的记录"))
        page.items.forEach { row ->
            val line = LinearLayout(activity)
            line.addView(CheckBox(activity).apply {
                contentDescription = "选择 ${row.item.displayTitle()}"; isChecked = row.id in state.selected
                setOnCheckedChangeListener { button, checked ->
                    if (checked && state.selected.size >= 500) { button.isChecked = false; toast("一次最多选择 500 项") }
                    else if (checked) state.selected.add(row.id) else state.selected.remove(row.id)
                    selectedLabel.text = "${page.total} 项 · 已选择 ${state.selected.size} 项"
                }
            }, LayoutParams(dp(48), dp(52)))
            line.addView(button(row.item.displayTitle()) {
                play(row.item, row.download != null, row.download?.state == Download.STATE_COMPLETED)
            }, LayoutParams(0, -2, 1f))
            rows.addView(line)
            rows.addView(label(row.detail, 12f))
        }
        if (state.tab in setOf("tasks", "saved")) rows.addView(button("下载管理、清晰度与导出") {
            activity.startActivity(Intent(activity, MediaDownloadsActivity::class.java))
        })
    }

    private fun selectedActions() {
        val selection = MediaLibraryModel.ordered(allRows, state).filter { it.id in state.selected }
        if (selection.isEmpty()) { toast("请先选择媒体"); return }
        val downloads = selection.all { it.download != null }
        val labels = if (downloads) arrayOf("播放队列与歌单", "暂停所选下载", "继续所选下载", "删除所选下载")
            else arrayOf("播放队列与歌单", "移除所选历史")
        AlertDialog.Builder(activity).setTitle("已选择 ${selection.size} 项").setItems(labels) { _, index ->
            if (index == 0) MediaPlaylistUi.showSelection(activity, selection.map { it.item })
            else if (!downloads) confirmHistoryRemoval(selection.map { it.id }.toSet())
            else confirmDownloadOperation(selection.map { it.id }.toSet(), listOf("", "pause", "resume", "remove")[index])
        }.show()
    }

    private fun confirmHistoryRemoval(ids: Set<String>) {
        AlertDialog.Builder(activity).setTitle("移除 ${ids.size} 条历史？")
            .setMessage("只移除播放记录，不删除本地文件、下载或歌单。")
            .setNegativeButton("取消", null).setPositiveButton("移除") { _, _ ->
                if (working || closed) return@setPositiveButton
                working = true
                MediaPlaybackHistoryStore.forgetMany(activity, ids) { result ->
                    working = false
                    if (closed || activity.isDestroyed) return@forgetMany
                    result.onSuccess { toast("已移除 $it 条历史"); state.selected.clear() }
                        .onFailure { toast("历史移除失败，原记录未覆盖") }
                    reload()
                }
            }.show()
    }

    private fun confirmDownloadOperation(ids: Set<String>, operation: String) {
        val verb = when (operation) { "pause" -> "暂停"; "resume" -> "继续"; else -> "删除" }
        AlertDialog.Builder(activity).setTitle("$verb ${ids.size} 个下载任务？")
            .setMessage(if (operation == "remove") "删除会移除对应保存数据。正在播放或读取的资源仍受保护，不能强制删除。"
                else "逐项核对当前状态；网络、存储及资源版本限制仍然有效。")
            .setNegativeButton("取消", null).setPositiveButton("确认$verb") { _, _ ->
                if (closed || working) return@setPositiveButton
                working = true
                val app = activity.applicationContext
                val source = runCatching { MediaOfflineDownloads.listSource(activity) }.getOrElse {
                    working = false; toast("任务暂不可读，操作未提交"); return@setPositiveButton
                }
                io.execute {
                    val result = runCatching { MediaOfflineDownloads.scanAllDownloads(source).associateBy { it.request.id } }
                    batch.post {
                        result.onFailure {
                            working = false
                            if (!closed && !activity.isDestroyed) toast("无法核对任务，操作未提交")
                        }.onSuccess { current ->
                            var requested = 0
                            val remaining = ids.iterator()
                            fun dispatchFrame() {
                                repeat(8) {
                                    if (!remaining.hasNext()) return@repeat
                                    val id = remaining.next()
                                    val task = current[id] ?: return@repeat
                                    val eligible = when (operation) {
                                        "pause" -> task.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED, Download.STATE_RESTARTING)
                                        "resume" -> task.state == Download.STATE_STOPPED
                                        else -> task.state != Download.STATE_REMOVING
                                    }
                                    if (eligible && runCatching {
                                        when (operation) {
                                            "pause" -> MediaOfflineDownloads.pause(app, id)
                                            "resume" -> MediaOfflineDownloads.resume(app, id)
                                            else -> MediaOfflineDownloads.remove(app, id)
                                        }
                                    }.isSuccess) requested++
                                }
                                if (remaining.hasNext()) batch.postDelayed({ dispatchFrame() }, 16)
                                else {
                                    working = false
                                    if (!closed && !activity.isDestroyed && !activity.isFinishing) {
                                        toast("已请求$verb $requested 项；${ids.size - requested} 项因状态变化或保护未提交。异步结果请刷新核对。")
                                        state.selected.clear(); reload()
                                    }
                                }
                            }
                            dispatchFrame()
                        }
                    }
                }
            }.show()
    }

    fun close() { closed = true; generation++; main.removeCallbacksAndMessages(null); io.shutdown() }
    private fun alive(ticket: Int) = !closed && !activity.isFinishing && !activity.isDestroyed && ticket == generation
    private fun dp(value: Int) = MediaNativeUi.dp(activity, value)
    private fun label(value: String, size: Float = 14f) = TextView(activity).apply {
        text = value; textSize = size; setTextColor(palette.text); setPadding(dp(6), dp(8), dp(6), dp(10))
    }
    private fun button(value: String, action: () -> Unit) = label(value).apply {
        minimumHeight = dp(48); isFocusable = true; setOnClickListener { action() }
    }
    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
