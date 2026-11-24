package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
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
    private var cancellation = CancellationSignal()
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
    private var permissionRefreshPending = false
    private var initialPermissionState: SearchAssistantAccess.State? = null
    private var inputPrompt: Dialog? = null
    private var latestData: SearchAppShortcuts.Data? = null
    private var loadProblem: String? = null
    private var detailsShown = false
    private val detailsText = style.label("", 12f, style.sub).apply { setTextIsSelectable(true) }
    private val copyDiagnostics = Button(activity).apply {
        text = "复制诊断"
        setOnClickListener {
            if (current() && !opening && !saving) {
                (activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(
                    ClipData.newPlainText("快捷入口读取诊断", SearchShortcutDiagnostics.text(owner, latestData, loadProblem)))
                onMessage("已复制当前应用的读取诊断")
            }
        }
    }
    private val details = ScrollView(activity).apply {
        visibility = View.GONE
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(copyDiagnostics)
            addView(detailsText)
        })
    }
    private val body = FrameLayout(activity).apply {
        visibility = View.GONE
        addView(list, FrameLayout.LayoutParams(-1, -1))
        addView(details, FrameLayout.LayoutParams(-1, -1))
    }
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
            addView(body, LinearLayout.LayoutParams(-1, minOf(style.dp(360), available), 1f))
        }).setNegativeButton("关闭", null).setNeutralButton("读取诊断", null)
        .setPositiveButton("重新读取", null).create()
    private val timedOut = Runnable {
        if (current()) {
            loader.cancel(); cancellation.cancel()
            loadProblem = "整体读取超时"
            updateDetails()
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
            opening = true; list.isEnabled = false; updateButtons()
            SearchAppShortcuts.openAsync(activity, row, ::current, onPrompt = { prompt ->
                if (!current()) prompt.dismiss() else {
                    inputPrompt?.dismiss()
                    inputPrompt = prompt
                    prompt.setOnDismissListener { if (inputPrompt === prompt) inputPrompt = null }
                }
            }) { result ->
                if (!current()) return@openAsync
                opening = false; list.isEnabled = true; updateButtons()
                result.onSuccess { dialog.dismiss() }
                    .onFailure { status.text = it.message ?: "快捷入口未能打开，请重新读取" }
                if (permissionRefreshPending) refreshPermissions()
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            if (current() && !opening && !saving) rows.getOrNull(position)?.let(::save)
            true // A long press must never also execute the shortcut.
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            if (current() && !opening && !saving) {
                detailsShown = !detailsShown
                updateDetails()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (current() && !opening && !saving) reload()
        }
        reload()
    }

    private fun reload() {
        initialPermissionState = null
        permissionRefreshPending = false
        cancellation.cancel()
        val requestCancellation = CancellationSignal().also { cancellation = it }
        ui.removeCallbacks(timedOut)
        NativeShortcutSearch.invalidate()
        latestData = null; loadProblem = null
        rows = emptyList(); adapter.notifyDataSetChanged()
        status.text = "正在读取此应用的快捷入口…"
        updateDetails()
        ui.postDelayed(timedOut, 1800L)
        val accepted = loader.submit { latest ->
            val result = runCatching {
                SearchAppShortcuts.load(activity.applicationContext, owner, requestCancellation, onPreview = { data ->
                    ui.post { if (latest() && current()) showData(data) }
                })
            }
            ui.post {
                if (!latest() || !current()) return@post
                ui.removeCallbacks(timedOut)
                result.onSuccess(::showData).onFailure {
                    // A late privacy or configuration failure must not leave an old preview usable.
                    rows = emptyList(); latestData = null
                    loadProblem = "读取失败，未保留过期快照"
                    adapter.notifyDataSetChanged(); updateDetails()
                    if (!opening && !saving) status.text = "读取失败：" + (it.message ?: "请关闭后重试")
                }
            }
        }
        if (!accepted) {
            ui.removeCallbacks(timedOut)
            loadProblem = "读取繁忙，本次未查询"
            updateDetails()
            status.text = "入口读取繁忙，请关闭后重试。"
        }
    }

    private fun showData(data: SearchAppShortcuts.Data) {
        latestData = data
        rows = data.rows
        adapter.notifyDataSetChanged()
        updateDetails()
        if (!opening && !saving) status.text = SearchShortcutDiagnostics.summary(data)
        initialPermissionState?.let(::reconcilePermissions)
    }

    private fun updateDetails() {
        detailsText.text = SearchShortcutDiagnostics.text(owner, latestData, loadProblem)
        body.visibility = if (detailsShown || rows.isNotEmpty()) View.VISIBLE else View.GONE
        details.visibility = if (detailsShown) View.VISIBLE else View.GONE
        list.visibility = if (!detailsShown && rows.isNotEmpty()) View.VISIBLE else View.GONE
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.text = if (detailsShown) "返回入口" else "读取诊断"
        updateButtons()
    }

    private fun updateButtons() {
        val enabled = !opening && !saving
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = enabled
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = enabled
        copyDiagnostics.isEnabled = enabled
    }

    /** Main's foreground monitor owns observation; the menu never starts a second poller. */
    fun reconcilePermissions(state: SearchAssistantAccess.State) {
        val source = latestData?.diagnostics?.system
        if (source == null || source.status == "pending") {
            initialPermissionState = state
            return // Compare once evidence arrives, instead of duplicating the initial load.
        }
        initialPermissionState = null
        refreshPermissions(state)
    }

    fun refreshPermissions(state: SearchAssistantAccess.State? = null) {
        if (!current()) return
        if (state != null) initialPermissionState = null
        val data = latestData
        val evidence = data?.diagnostics?.system?.diagnostics
        val host = when (state?.hostStatus) {
            "available" -> "granted"
            "host_permission_required" -> "denied"
            else -> null
        }
        // An explicit reread may already have observed this grant before the monitor did.
        if (data?.standardPending == false && host != null && evidence?.hostPermission == host &&
            state?.voiceQueryFailed == false && evidence.activeAssistant == state.voiceActive) return
        if (opening || saving) { permissionRefreshPending = true; return }
        reload()
    }

    private fun save(row: SearchAppShortcuts.Row) {
        if (row.saved) { status.text = "已添加到快捷入口，可直接搜索"; return }
        saving = true; list.isEnabled = false; updateButtons()
        status.text = "正在添加：${row.title}"
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                check(active.get()) { "页面已改变，未添加旧入口" }
                SearchAppShortcuts.save(activity.applicationContext, row) { active.get() }
            }
            ui.post {
                if (!current()) return@post
                saving = false; list.isEnabled = true; updateButtons()
                result.onSuccess {
                    rows = rows.map { if (it.key == row.key) it.copy(saved = true) else it }
                    adapter.notifyDataSetChanged()
                    onSaved()
                    onMessage("已添加到快捷入口，可直接搜索")
                }.onFailure { status.text = it.message ?: "添加失败，原有入口未覆盖" }
                if (permissionRefreshPending) refreshPermissions()
            }
        }
        if (job == null) {
            saving = false; list.isEnabled = true; updateButtons()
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
