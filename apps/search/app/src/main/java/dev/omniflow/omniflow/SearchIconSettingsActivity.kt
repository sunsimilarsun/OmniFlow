package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*
import java.util.Locale

/** One icon picker, two existing authorities: source overrides and fixed control presentation.
 * No target/Intent edits and no imported image bytes; app resources are loaded by the existing resolver.
 */
class SearchIconSettingsActivity : Activity() {
    private data class Target(val key: String, val label: String, val detail: String,
        val expected: String?, val rule: NativeRouteStore.Rule? = null)
    private data class AppIcon(val value: String, val label: String, val owner: String)
    private val ui = Handler(Looper.getMainLooper())
    private val loader = SearchLoadCoordinator("search-icon-picker")
    private lateinit var body: LinearLayout
    private lateinit var filter: EditText
    private lateinit var rows: LinearLayout
    private lateinit var status: TextView
    private lateinit var binder: SearchButtonIconBinder
    private var pickerBinder: SearchButtonIconBinder? = null
    private var dialog: AlertDialog? = null
    private var resumed = false
    private var epoch = 0L
    private var busy = false
    private var loaded = false
    private var targets = emptyList<Target>()
    private var page = 0
    private var notice = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val p = OmniPalette.current(this)
        binder = SearchButtonIconBinder(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(p.screen)
        }
        body.addView(label("按钮与来源图标", 21f))
        body.addView(label("每项独立设置。左侧默认图标跟随默认来源；更换图标不更换目标或权限。", 12f))
        filter = EditText(this).apply {
            hint = "筛选按钮、来源名称或包名"; setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            OmniNativeUi.styleGlassInput(this@SearchIconSettingsActivity, this, p)
            setText(state?.getString("filter").orEmpty())
        }
        body.addView(filter)
        status = label("正在读取图标设置…", 12f); body.addView(status)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(button("返回") { finish() })
        setContentView(body); OmniNativeUi.applySystemBarContrast(window, p.dark)
        page = (state?.getInt("page", 0) ?: 0).coerceAtLeast(0)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            body.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(dp(14) + bars.left, dp(12) + bars.top, dp(14) + bars.right,
                    dp(12) + maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
        filter.addTextChangedListener(watcher { page = 0; render() })
    }
    override fun onResume() { super.onResume(); resumed = true; reload() }
    override fun onPause() {
        resumed = false; epoch++; loader.cancel(); binder.cancel(); closeDialog(); super.onPause()
    }
    override fun onDestroy() { loader.close(); ui.removeCallbacksAndMessages(null); super.onDestroy() }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("filter", filter.text.toString()); out.putInt("page", page)
        super.onSaveInstanceState(out)
    }
    private fun reload() {
        if (!resumed || busy) return
        val token = ++epoch
        loaded = false
        loader.submit { current ->
            // Keep fixed buttons editable even when a separate source store is broken, and vice versa.
            val source = runCatching {
                synchronized(NativeRouteStore) {
                    val rules = NativeRouteStore.loadAll(applicationContext)
                    val prefs = OmniUiPreferences.read(applicationContext)
                    rules.map { rule -> Target(rule.id, rule.name,
                        "来源 / 快捷入口 · " + rule.packageName.orEmpty() + if (prefs.defaultRuleId == rule.id) " · 默认" else "",
                        prefs.sourceIcons[rule.id], rule) }
                }
            }
            val controls = runCatching {
                val icons = SearchButtonIconStore.read(applicationContext)
                SearchButtonIconPolicy.targets.map { (id, title) -> Target(id, title,
                    if (id.startsWith("category:")) "搜索结果分类" else "首页功能按钮", icons[id]) }
            }
            if (!current()) return@submit
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                targets = source.getOrDefault(emptyList()) + controls.getOrDefault(emptyList())
                loaded = true
                notice = listOfNotNull(source.exceptionOrNull()?.message, controls.exceptionOrNull()?.message)
                    .joinToString("\n").let { if (it.isBlank()) "" else "$it\n原数据未覆盖；其他图标仍可编辑。" }
                render()
            }
        }
    }
    private fun render() {
        binder.cancel(); rows.removeAllViews()
        val q = filter.text.toString().trim().lowercase(Locale.ROOT)
        val visible = targets.filter { q.isEmpty() || (it.label + " " + it.detail + " " + it.key).lowercase(Locale.ROOT).contains(q) }
        page = page.coerceIn(0, ((visible.size - 1).coerceAtLeast(0) / 24))
        status.text = if (!loaded) "正在读取图标设置…" else buildString {
            append("${visible.size} 项 · 第 ${page + 1} 页")
            if (busy) append(" · 正在保存")
            if (notice.isNotBlank()) append("\n$notice")
        }
        visible.drop(page * 24).take(24).forEach { target ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(64); setPadding(dp(10), dp(8), dp(10), dp(8))
                background = OmniNativeUi.glassBackground(this@SearchIconSettingsActivity, OmniPalette.current(this@SearchIconSettingsActivity), 14, false)
                isClickable = true; isFocusable = true; isEnabled = !busy
                contentDescription = "${target.label}，${target.detail}，更换图标"
                setOnClickListener { if (resumed && !busy) choose(target) }
            }
            val icon = ImageView(this)
            row.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)))
            val value = target.expected ?: target.rule?.let { if (it.packageName != null) "app:" + it.packageName else it.iconKey }
            binder.image(icon, value, "search", OmniPalette.current(this).text, 32)
            val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
            copy.addView(label(target.label, 14f)); copy.addView(label(target.detail, 11f))
            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        val nav = LinearLayout(this)
        nav.addView(button("上一页") { if (page > 0) { page--; render() } }.apply { isEnabled = !busy && page > 0 }, LinearLayout.LayoutParams(0,-2,1f))
        nav.addView(button("下一页") { page++; render() }.apply { isEnabled = !busy && (page + 1) * 24 < visible.size }, LinearLayout.LayoutParams(0,-2,1f))
        rows.addView(nav)
        if (loaded && visible.isEmpty()) rows.addView(label("没有匹配的可编辑项目。", 13f))
    }
    private fun choose(target: Target) {
        show(AlertDialog.Builder(this).setTitle(target.label)
            .setItems(arrayOf("选择内置图标", "选择已安装应用的图标", "恢复原图标")) { _, index ->
                when (index) { 0 -> builtin(target); 1 -> applications(target); 2 -> confirm(target, null) }
            }.setNegativeButton("取消", null).create())
    }
    private fun builtin(target: Target) {
        val glyphs = SearchUiPreferences.iconNames.sorted()
        show(AlertDialog.Builder(this).setTitle("内置图标 · ${target.label}")
            .setItems(glyphs.toTypedArray()) { _, index -> confirm(target, glyphs[index]) }
            .setNegativeButton("取消", null).create())
    }
    private fun applications(target: Target) {
        val token = ++epoch
        closeDialog()
        notice = "正在读取可见应用；没有扫描应用私有数据…"; render()
        loader.submit { current ->
            val result = runCatching {
                val meta = NativeSearchIconResolver.listSources(applicationContext)
                val list = (meta["apps"] as? List<*>) ?: error("应用图标目录不可用")
                val values = list.map { row ->
                    val value = row as? Map<*, *> ?: error("图标目录格式无效")
                    AppIcon(value["value"] as? String ?: error("缺少图标引用"),
                        value["label"] as? String ?: error("缺少应用名称"),
                        value["packageName"] as? String ?: error("缺少包名"))
                }
                values to (meta["appsTruncated"] == true)
            }
            if (!current()) return@submit
            ui.post {
                if (!resumed || isFinishing || isDestroyed || token != epoch) return@post
                notice = ""; render()
                result.onSuccess { (apps, truncated) -> applicationPicker(target, apps, truncated) }
                    .onFailure { notice = it.message ?: "应用目录读取失败"; render() }
            }
        }
    }
    private fun applicationPicker(target: Target, apps: List<AppIcon>, truncated: Boolean) {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12),0,dp(12),0) }
        val query = EditText(this).apply {
            hint = "搜索应用名称或包名"; setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(160))
            OmniNativeUi.styleGlassInput(this@SearchIconSettingsActivity, this, OmniPalette.current(this@SearchIconSettingsActivity))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(query)
        container.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, dp(280)))
        var offset = 0
        val icons = SearchButtonIconBinder(this)
        fun paint() {
            icons.cancel(); list.removeAllViews()
            val q = query.text.toString().trim().lowercase(Locale.ROOT)
            val visible = apps.filter { (it.label + " " + it.owner).lowercase(Locale.ROOT).contains(q) }
            val end = minOf(offset + 20, visible.size)
            list.addView(label("${visible.size} 项匹配" + if (truncated) "；系统目录已截断" else "", 12f))
            visible.drop(offset).take(20).forEach { item ->
                val b = button(item.label + "\n" + item.owner) { confirm(target, item.value) }
                b.maxLines = 2; list.addView(b)
                icons.text(b, item.value, "app", OmniPalette.current(this).text, 26)
            }
            val nav = LinearLayout(this)
            nav.addView(button("上一页") { offset = (offset - 20).coerceAtLeast(0); paint() }.apply { isEnabled = offset > 0 }, LinearLayout.LayoutParams(0,-2,1f))
            nav.addView(button("下一页") { offset += 20; paint() }.apply { isEnabled = end < visible.size }, LinearLayout.LayoutParams(0,-2,1f))
            list.addView(nav)
        }
        query.addTextChangedListener(watcher { offset = 0; paint() })
        val chooser = AlertDialog.Builder(this).setTitle("应用图标 · ${target.label}")
            .setView(container).setNegativeButton("取消", null).create()
        show(chooser); pickerBinder = icons
        chooser.setOnDismissListener { icons.cancel(); if (dialog === chooser) { dialog = null; pickerBinder = null } }
        paint()
    }
    private fun confirm(target: Target, value: String?) {
        val description = value ?: "恢复此项目原来的图标"
        show(AlertDialog.Builder(this).setTitle("更换 ${target.label} 的图标？")
            .setMessage("$description\n只改变显示，不会修改搜索目标、默认来源、入口或授权。")
            .setPositiveButton("保存") { _, _ -> save(target, value) }.setNegativeButton("取消", null).create())
    }
    private fun save(target: Target, value: String?) {
        if (!resumed || busy || !loaded) return
        busy = true; closeDialog(); notice = "正在保存图标…"; render()
        val app = applicationContext
        val job = SearchAsyncWorker.submit {
            val outcome = runCatching {
                if (value != null) {
                    val spec = SourceIconSpec.parse(value) ?: error("图标格式无效")
                    if (spec.kind == "app") {
                        // Fail instead of claiming a vanished app icon was applied successfully.
                        @Suppress("DEPRECATION")
                        val info = app.packageManager.getApplicationInfo(requireNotNull(spec.packageName), 0)
                        require(info.enabled) { "所选图标的应用已停用" }
                    }
                }
                val expectedRule = target.rule
                if (expectedRule != null) synchronized(NativeRouteStore) {
                    require(NativeRouteStore.loadAll(app).any { it == expectedRule }) { "来源已修改或删除，请刷新后重试" }
                    OmniUiPreferences.update(app) { current ->
                        require(current.sourceIcons[target.key] == target.expected) { "来源图标已改变，请刷新后重试" }
                        current.copy(sourceIcons = current.sourceIcons.toMutableMap().apply {
                            if (value == null) remove(target.key) else put(target.key, value)
                        })
                    }
                } else SearchButtonIconStore.update(app, target.key, target.expected, value)
            }
            ui.post {
                busy = false
                if (isFinishing || isDestroyed) return@post
                if (resumed) {
                    Toast.makeText(this, outcome.fold({ "图标已保存；返回搜索页后更新" }, { it.message ?: "图标保存未确认" }), Toast.LENGTH_LONG).show()
                    reload()
                }
            }
        }
        if (job == null) { busy = false; notice = "操作繁忙，未保存"; render() }
    }
    private fun closeDialog() { pickerBinder?.cancel(); pickerBinder = null; dialog?.dismiss(); dialog = null }
    private fun show(next: AlertDialog) { closeDialog(); dialog = next; next.show() }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 12f
        OmniNativeUi.styleGlassButton(this@SearchIconSettingsActivity, this, OmniPalette.current(this@SearchIconSettingsActivity))
        setOnClickListener { if (resumed && !busy) action() }
    }
    private fun label(text: String, size: Float) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(OmniPalette.current(this@SearchIconSettingsActivity).text)
        setPadding(0, dp(4), 0, dp(4))
    }
    private fun watcher(changed: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed() }
        override fun afterTextChanged(s: Editable?) {}
    }
    private fun dp(n: Int) = OmniNativeUi.dp(this, n)
}
