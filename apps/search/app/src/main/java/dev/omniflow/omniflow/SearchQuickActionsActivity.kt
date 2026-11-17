package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.*
import java.util.UUID

/** Management page; it stores references and deliberately has no execution path. */
class SearchQuickActionsActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-action-editor")
    private lateinit var body: LinearLayout
    private var rows: List<SearchQuickActionStore.Entry>? = null
    private var busy = false
    private var resumed = false
    private var message = ""
    private var activeDialog: AlertDialog? = null
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 28) }
        val scroll = ScrollView(this).apply { addView(body) }
        setContentView(scroll)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                android.view.WindowInsets.CONSUMED
            }
        }
        SearchGlassPageWindow(this) { OmniPalette.current(this) }.attach()
    }
    override fun onResume() { super.onResume(); resumed = true; load() }
    override fun onPause() {
        resumed = false; busy = false; loader.cancel()
        activeDialog?.dismiss(); activeDialog = null
        super.onPause()
    }
    override fun onDestroy() { loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    private fun load() = read({ SearchQuickActionStore.read(applicationContext) }) { rows = it }
    private fun label(text: String) { body.addView(TextView(this).apply { this.text = text; textSize = 16f; setPadding(8, 14, 8, 8)
        setTextColor(OmniPalette.current(this@SearchQuickActionsActivity).text) }) }
    private fun button(text: String, action: () -> Unit) { body.addView(Button(this).apply {
        this.text = text; isEnabled = !busy; OmniNativeUi.styleGlassButton(this@SearchQuickActionsActivity, this, OmniPalette.current(this@SearchQuickActionsActivity))
        setOnClickListener { action() }
    }) }
    private fun render() {
        body.removeAllViews(); body.setBackgroundColor(OmniPalette.current(this).screen)
        label("自定义快捷动作区")
        label("空搜索时显示，可添加工具、应用和已保存入口。长按动作可回到这里编辑。最多24项。")
        if (message.isNotBlank()) label(message)
        button("添加工具") { choose(SearchQuickActionStore.tools.map { (kind, name) -> draft(name, kind) }) }
        button("添加应用") { read({
            val apps = getSystemService(LauncherApps::class.java)
            apps.getActivityList(null, Process.myUserHandle()).map { draft(it.label.toString(), "app", it.componentName.packageName) }
                .distinctBy { it.target }.sortedBy { it.name }
        }, ::choose) }
        button("添加已保存入口或搜索来源") { read({
            NativeRouteStore.loadAll(applicationContext).map { draft(it.name, "rule", it.id) } +
                NativeSystemShortcutStore.load(applicationContext).map { draft(it.label, "system", it.id, it.owner) } +
                NativeStaticShortcutStore.load(applicationContext).map { draft(it.label, "static", it.key, it.owner) } +
                NativePickedShortcutStore.load(applicationContext).map { draft(it.label, "picked", it.id, it.owner) }
        }, ::choose) }
        button("创建高级 Intent 或 Shell 入口") { startActivity(Intent(this, SearchAdvancedActionsActivity::class.java)) }
        button("刷新") { load() }
        rows?.forEachIndexed { index, row ->
            label("${index + 1}. ${row.name} · ${if (row.enabled) "显示" else "已隐藏"}")
            button("编辑 ${row.name}") { edit(row) }
            button(if (row.enabled) "隐藏" else "显示") { change { it.map { item -> if (item.id == row.id) item.copy(enabled = !item.enabled) else item } } }
            button("图标：${row.name}") { SearchSettingsNavigation.editAppearance(this, row.iconKey, row.name,
                row.owner.ifBlank { if (row.kind == "app") row.target else "" }.ifBlank { null }, row.fallback) }
            if (index > 0) button("上移") { change { it.toMutableList().apply { add(index - 1, removeAt(index)) } } }
            if (index < (rows?.lastIndex ?: -1)) button("下移") { change { it.toMutableList().apply { add(index + 1, removeAt(index)) } } }
            button("移除") { change { it.filterNot { item -> item.id == row.id } } }
        }
    }
    private fun draft(name: String, kind: String, target: String = "", owner: String = "") =
        SearchQuickActionStore.Entry(UUID.randomUUID().toString(), name.take(80), kind, target, owner)
    private fun choose(values: List<SearchQuickActionStore.Entry>) {
        if (values.isEmpty()) { message = "暂无可添加入口，请先在来源管理中保存。"; render(); return }
        // Searchable picker avoids constructing hundreds of individual Views on the main page.
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val filter = EditText(this).apply { hint = "筛选名称或包名"; setSingleLine() }
        val list = ListView(this); var visible = values
        fun refresh() { val query = filter.text.toString().trim(); visible = values.filter { query.isEmpty() ||
            it.name.contains(query, true) || it.target.contains(query, true) || it.owner.contains(query, true) }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, visible.map { "${it.name}\n${it.owner.ifBlank { it.target }}" }) }
        filter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        layout.addView(filter); layout.addView(list, LinearLayout.LayoutParams(-1, OmniNativeUi.dp(this, 330))); refresh()
        val dialog = AlertDialog.Builder(this).setTitle("选择动作").setView(layout).setNegativeButton("取消", null).create()
        list.setOnItemClickListener { _, _, position, _ -> val selected = visible[position]; dialog.dismiss(); change { it + selected } }
        showDialog(dialog)
    }
    private fun edit(row: SearchQuickActionStore.Entry) {
        val input = EditText(this).apply { setText(row.name); setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(80)) }
        val dialog = AlertDialog.Builder(this).setTitle("动作名称").setView(input).setNegativeButton("取消", null).setPositiveButton("保存", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isBlank()) { input.error = "名称不能为空"; return@setOnClickListener }
            dialog.dismiss(); change {
                require(it.firstOrNull { item -> item.id == row.id } == row) { "动作已变化，请重新编辑" }
                it.map { item -> if (item.id == row.id) item.copy(name = name) else item }
            }
        } }; showDialog(dialog)
    }
    private fun showDialog(dialog: AlertDialog) {
        if (!resumed || isFinishing || isDestroyed) return
        activeDialog?.dismiss(); activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog === dialog) activeDialog = null }
        dialog.show()
    }
    private fun change(transform: (List<SearchQuickActionStore.Entry>) -> List<SearchQuickActionStore.Entry>) {
        val before = rows ?: return
        read({ val next = transform(before); SearchQuickActionStore.replace(applicationContext, before, next); next }) { rows = it; message = "已保存" }
    }
    private fun <T> read(work: () -> T, apply: (T) -> Unit) {
        if (busy || !resumed) return
        busy = true; render()
        loader.submit { current -> val result = runCatching(work); ui.post {
            if (!current() || !resumed || isFinishing || isDestroyed) return@post
            busy = false
            result.onSuccess(apply).onFailure { message = it.message ?: "读取失败" }; render()
        } }
    }
}
