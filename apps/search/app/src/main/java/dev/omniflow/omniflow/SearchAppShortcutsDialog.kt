package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import java.util.concurrent.atomic.AtomicBoolean

/** An on-demand, package-scoped menu. Loading has its own bounded lane and never joins typing. */
internal class SearchAppShortcutsDialog(
    private val activity: Activity,
    private val owner: String,
    label: String,
    private val loader: SearchLoadCoordinator,
    private val currentSelection: () -> Boolean,
    private val onSaved: () -> Unit,
    private val onMessage: (String) -> Unit
) {
    private val ui = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(true)
    private val cancellation = CancellationSignal()
    private val style = SearchProductStyle(activity, OmniPalette.current(activity).dark)
    private val status = style.label("正在读取此应用的快捷入口…", 12f, style.sub)
    private val list = ListView(activity).apply {
        divider = null
        contentDescription = "应用快捷入口列表"
        visibility = View.GONE
    }
    private var rows = emptyList<SearchAppShortcuts.Row>()
    private var saving = false
    private var opening = false
    private var inputPrompt: Dialog? = null
    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = rows[position]
            val subtitle = row.source + if (row.saved) " · 已添加" else " · 长按添加"
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = style.dp(64)
                setPadding(style.dp(12), style.dp(9), style.dp(12), style.dp(9))
                background = style.glass(13)
                contentDescription = "${row.title}，$subtitle"
                addView(style.label(row.title, 14f, bold = true))
                addView(style.label(subtitle, 11f, style.sub))
            }
        }
    }
    val dialog: AlertDialog = AlertDialog.Builder(activity).setTitle("$label · 快捷入口")
        .setView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(16), style.dp(8), style.dp(16), style.dp(8))
            addView(style.label("点击打开，长按添加到快捷入口", 12f, style.sub))
            addView(status.apply { setPadding(0, style.dp(8), 0, style.dp(8)) })
            val available = (activity.resources.displayMetrics.heightPixels * .48f).toInt()
            // Let AlertDialog shrink the scrollable area when the current window is short.
            addView(list, LinearLayout.LayoutParams(-1, minOf(style.dp(360), available), 1f))
        }).setNegativeButton("关闭", null).create()
    private val timedOut = Runnable {
        if (current()) {
            loader.cancel(); cancellation.cancel()
            if (!opening && !saving) status.text = if (rows.isEmpty())
                "读取超时，请关闭后重试；不能据此判断应用没有快捷入口。"
            else "系统入口读取超时，已列出的入口仍可尝试打开。"
        }
    }

    private fun current(): Boolean = active.get() && dialog.isShowing && currentSelection()

    fun show() {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (!current() || opening || saving) return@setOnItemClickListener
            val row = rows.getOrNull(position) ?: return@setOnItemClickListener
            opening = true; list.isEnabled = false
            SearchAppShortcuts.openAsync(activity, row, ::current, onPrompt = { prompt ->
                if (!current()) prompt.dismiss() else {
                    inputPrompt?.dismiss()
                    inputPrompt = prompt
                    prompt.setOnDismissListener { if (inputPrompt === prompt) inputPrompt = null }
                }
            }) { result ->
                if (!current()) return@openAsync
                opening = false; list.isEnabled = true
                result.onSuccess { dialog.dismiss() }
                    .onFailure { status.text = it.message ?: "快捷入口未能打开，请重新读取" }
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            if (current() && !opening && !saving) rows.getOrNull(position)?.let(::save)
            true // A long press must never also execute the shortcut.
        }
        dialog.show()
        ui.postDelayed(timedOut, 1800L)
        val accepted = loader.submit { latest ->
            val result = runCatching {
                SearchAppShortcuts.load(activity.applicationContext, owner, cancellation, onPreview = { data ->
                    ui.post { if (latest() && current()) showData(data) }
                })
            }
            ui.post {
                if (!latest() || !current()) return@post
                ui.removeCallbacks(timedOut)
                result.onSuccess(::showData).onFailure {
                    // A late privacy or configuration failure must not leave an old preview usable.
                    rows = emptyList(); adapter.notifyDataSetChanged(); list.visibility = View.GONE
                    if (!opening && !saving) status.text = "读取失败：" + (it.message ?: "请关闭后重试")
                }
            }
        }
        if (!accepted) {
            ui.removeCallbacks(timedOut)
            status.text = "入口读取繁忙，请关闭后重试。"
        }
    }

    private fun showData(data: SearchAppShortcuts.Data) {
        rows = data.rows
        adapter.notifyDataSetChanged()
        list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        if (opening || saving) return
        val availability = when (data.systemStatus) {
            "pending" -> null
            "available", "empty", "not_searched", "disabled" -> null
            "host_permission_required", "permission_denied", "permission_required" ->
                "系统快捷方式当前不可读取，其他可用入口仍会显示。"
            else -> "系统快捷方式读取未完整返回。"
        }
        val count = if (rows.isNotEmpty()) "共 ${rows.size} 个入口"
            else if (data.standardPending || data.systemStatus == "pending") "正在读取此应用的快捷入口…"
            else "尚未找到可用的标准快捷入口；特殊入口可导入 JSON 方案。"
        status.text = (listOfNotNull(count, availability,
            if (data.standardPending || data.systemStatus == "pending") "正在补充系统与应用公开的入口…" else null,
            if (data.truncated) "入口数量达到上限，当前列表可能不完整。" else null
        ) + data.warnings).distinct().joinToString("\n")
    }

    private fun save(row: SearchAppShortcuts.Row) {
        if (row.saved) { status.text = "已添加到快捷入口，可直接搜索"; return }
        saving = true; list.isEnabled = false
        status.text = "正在添加：${row.title}"
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                check(active.get()) { "页面已改变，未添加旧入口" }
                SearchAppShortcuts.save(activity.applicationContext, row) { active.get() }
            }
            ui.post {
                if (!current()) return@post
                saving = false; list.isEnabled = true
                result.onSuccess {
                    rows = rows.map { if (it.key == row.key) it.copy(saved = true) else it }
                    adapter.notifyDataSetChanged()
                    onSaved()
                    onMessage("已添加到快捷入口，可直接搜索")
                }.onFailure { status.text = it.message ?: "添加失败，原有入口未覆盖" }
            }
        }
        if (job == null) {
            saving = false; list.isEnabled = true
            status.text = "正在处理其他入口，请稍后再试。"
        }
    }

    /** Main owns the dismissal listener so all transient dialogs share one lifecycle. */
    fun dismissed() {
        if (!active.getAndSet(false)) return
        inputPrompt?.dismiss(); inputPrompt = null
        ui.removeCallbacks(timedOut)
        cancellation.cancel()
        loader.cancel()
    }

    fun cancel() { dismissed(); dialog.dismiss() }
}
