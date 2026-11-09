package dev.omniflow.omniflow

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Product UI shell for actual capabilities, backed by existing repositories and launch validators.
 * Not exported; legacy advanced editing/recovery remains available without replacing its storage guards.
 */
class SearchProductActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "search-product-settings") }
    private var reader: Future<*>? = null
    private var generation = 0L
    private var resumed = false
    private var busy = false
    private var snapshot: SearchEntryPresentation.Snapshot? = null
    private var style: SearchProductStyle = SearchProductStyle(this, false)
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private var list: LinearLayout? = null
    private var sheet: Dialog? = null
    private var confirmation: Dialog? = null
    private var page = "settings"
    private var filter = "all"
    private var query = ""
    private var listPage = 0
    private val backStack = mutableListOf<String>()
    private var unregisterPageBack: (() -> Unit)? = null
    private var pendingPermission: String? = null
    private var permissionRequestedBefore = false
    private var pendingSettingsPermission: String? = null
    private val permissionHistory by lazy { getSharedPreferences("search_permission_requests", MODE_PRIVATE) }
    private var notice = ""
    private var editor: Editor? = null
    private var nameInput: EditText? = null
    private var aliasInput: EditText? = null
    private var templateInput: EditText? = null
    private data class Editor(val expected: NativeRouteStore.Rule?, val seed: NativeRouteStore.Rule,
                              var name: String, var alias: String, var template: String)
    companion object {
        private const val PERMISSION_REQUEST = 3241
        private val pages = setOf("sources", "settings", "appearance", "launch", "permissions", "data")
        fun open(context: Context, page: String) {
            context.startActivity(Intent(context, SearchProductActivity::class.java).putExtra("page", page))
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = (state?.getString("page") ?: intent.getStringExtra("page")).takeIf { it in pages } ?: "settings"
        query = state?.getString("query").orEmpty().take(200)
        filter = state?.getString("filter").takeIf { value -> SearchProductPolicy.kinds.any { it.first == value } } ?: "all"
        listPage = (state?.getInt("list_page") ?: 0).coerceAtLeast(0)
        backStack.addAll(state?.getStringArrayList("back_stack").orEmpty().filter { it in pages })
        pendingPermission = SearchPermissionPolicy.dataKey(state?.getString("permission"))
        permissionRequestedBefore = state?.getBoolean("permission_requested_before", false) ?: false
        pendingSettingsPermission = SearchPermissionPolicy.dataKey(state?.getString("settings_permission"))
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        updatePageBackCallback()
        installInsets()
        state?.getString("editor_seed")?.let { serialized ->
            runCatching {
                val seed = NativeRouteStore.decode(serialized).single()
                val expected = state.getString("editor_expected")?.let { NativeRouteStore.decode(it).single() }
                editor = Editor(expected, seed, state.getString("editor_name").orEmpty().take(60),
                    state.getString("editor_alias").orEmpty().take(20), state.getString("editor_template").orEmpty().take(4096))
            }.onFailure { notice = "未保存表单无法恢复；现有配置没有改变。" }
        }
        showLoading()
    }
    override fun onResume() { super.onResume(); resumed = true; reload() }
    override fun onPause() { resumed = false; generation++; reader?.cancel(true); super.onPause() }
    override fun onDestroy() {
        unregisterPageBack?.invoke()
        generation++; reader?.cancel(true); worker.shutdown()
        sheet?.setOnDismissListener(null); sheet?.dismiss(); sheet = null
        confirmation?.dismiss(); confirmation = null
        super.onDestroy()
    }
    override fun onSaveInstanceState(out: Bundle) {
        syncDraft()
        out.putString("page", page); out.putString("query", query); out.putString("filter", filter)
        out.putInt("list_page", listPage); out.putStringArrayList("back_stack", ArrayList(backStack))
        pendingPermission?.let {
            out.putString("permission", it)
            out.putBoolean("permission_requested_before", permissionRequestedBefore)
        }
        pendingSettingsPermission?.let { out.putString("settings_permission", it) }
        editor?.let { e ->
            out.putString("editor_seed", NativeRouteStore.encode(listOf(e.seed)))
            e.expected?.let { out.putString("editor_expected", NativeRouteStore.encode(listOf(it))) }
            out.putString("editor_name", e.name); out.putString("editor_alias", e.alias); out.putString("editor_template", e.template)
        }
        super.onSaveInstanceState(out)
    }
    private fun installInsets() {
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
    }
    private fun showLoading() {
        root.removeAllViews()
        root.addView(style.heading("Search", "正在读取真实配置…", ::goBack))
    }
    private fun reload() {
        if (busy || !resumed) return
        // Settings has no reliable permission result code. Read the actual grant after returning.
        pendingSettingsPermission?.let { key ->
            pendingSettingsPermission = null
            if (permissionGranted(key)) {
                permissionHistory.edit().remove(key).apply()
                updateScope(key, true)
                return
            }
            notice = "尚未授权；可再次打开系统权限设置，其他搜索功能不受影响。"
        }
        val epoch = ++generation
        reader?.cancel(true)
        reader = worker.submit {
            val result = runCatching { SearchEntryPresentation.load(applicationContext) }
            ui.post {
                if (epoch != generation || !resumed || isFinishing || isDestroyed) return@post
                result.onSuccess {
                    snapshot = it
                    style = SearchProductStyle(this, OmniPalette.current(this, it.prefs.theme).dark, it.options)
                    render()
                    if (editor != null && sheet?.isShowing != true) renderEditor()
                }.onFailure { error ->
                    snapshot = null; root.removeAllViews()
                    root.addView(style.heading("配置读取失败", "原始数据未覆盖", ::goBack))
                    root.addView(style.label(error.message ?: "未知错误", color = style.red))
                    root.addView(style.button("重试") { reload() })
                    root.addView(style.button("打开高级管理与恢复") { legacy() })
                }
            }
        }
    }
    private fun go(target: String) {
        if (target !in pages || busy) return
        if (page != target) backStack += page
        updatePageBackCallback()
        page = target; notice = ""; render()
    }
    private fun goBack() {
        if (sheet?.isShowing == true) {
            sheet?.let { if (editor != null) discardEditor(it) else it.dismiss() }
            return
        }
        if (backStack.isEmpty()) {
            finish()
        } else {
            page = backStack.removeAt(backStack.lastIndex)
            updatePageBackCallback()
            render()
        }
    }
    private fun updatePageBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return
        if (backStack.isEmpty()) {
            unregisterPageBack?.invoke()
            unregisterPageBack = null
        } else if (unregisterPageBack == null) {
            val dispatcher = onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { goBack() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            unregisterPageBack = { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }
    // API 24–32 and devices using legacy back dispatch still call Activity.onBackPressed().
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Platform back compatibility")
    override fun onBackPressed() = goBack()
    private fun legacy() { startActivity(Intent(this, SearchSettingsActivity::class.java)) }
    private fun catalog() { startActivity(Intent(this, SearchCatalogActivity::class.java)) }
    private fun render() {
        val data = snapshot ?: return
        root.removeAllViews(); list = null
        root.setBackgroundColor(style.screen)
        OmniNativeUi.applySystemBarContrast(window, style.dark)
        val names = mapOf("sources" to ("来源与快捷入口" to "搜索来源与动作，统一管理"),
            "settings" to ("设置" to "让搜索按你的习惯工作"),
            "appearance" to ("外观" to "透明背景 · 局部玻璃"),
            "launch" to ("启动与返回" to "新入口回搜索，正常回调继续原操作"),
            "permissions" to ("权限与能力" to "按功能开启，基础搜索始终可用"),
            "data" to ("数据与备份" to "保留现有格式与恢复机制"))
        val (title, subtitle) = names.getValue(page)
        val extra = if (page == "sources") OmniNativeUi.iconButton(this, "search", "添加来源或入口", OmniPalette(style.dark)) { addMenu() }.apply {
            setImageDrawable(SearchProductGlyph("plus", style.sub))
        } else null
        root.addView(style.heading(title, subtitle, ::goBack, extra))
        val scroll = ScrollView(this).apply { isFillViewport = false }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(style.dp(14), 0, style.dp(14), style.dp(24))
        }
        scroll.addView(body); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (notice.isNotBlank()) textNotice(notice)
        if (busy) textNotice("正在保存，请勿重复操作。")
        data.warnings.forEach(::textNotice)
        when (page) {
            "sources" -> sources(data)
            "settings" -> settings(data)
            "appearance" -> appearance(data)
            "launch" -> launch(data)
            "permissions" -> permissions(data)
            "data" -> dataPage(data)
        }
    }
    private fun section(text: String) { body.addView(style.label(text, 11f, style.sub).apply { setPadding(3, style.dp(16), 3, style.dp(9)) }) }
    private fun textNotice(text: String) { body.addView(style.card(13).apply { addView(style.label(text, 11f, style.sub)) }) }
    private fun navigation(title: String, subtitle: String, glyph: String, action: () -> Unit) {
        body.addView(style.row(title, subtitle, glyph) { if (!busy) action() })
    }
    private fun sources(data: SearchEntryPresentation.Snapshot) {
        val metrics = LinearLayout(this)
        for ((kind, name) in SearchProductPolicy.kinds.drop(1)) {
            val box = style.card(15).apply {
                addView(style.label(data.rows.count { it.kind == kind }.toString(), 22f))
                addView(style.label(name, 10f, style.sub)); isClickable = true; isFocusable = true
                contentDescription = "$name，${data.rows.count { it.kind == kind }} 项"
                setOnClickListener { filter = kind; listPage = 0; render() }
            }
            metrics.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = style.dp(6) })
        }
        body.addView(metrics)
        val search = style.input("搜索名称、别名或应用", query)
        body.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(10); bottomMargin = style.dp(10) })
        val strip = LinearLayout(this)
        for ((id, name) in SearchProductPolicy.kinds) strip.addView(style.chip(name, filter == id) {
            filter = id; listPage = 0; syncDraft(); render()
        })
        body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
        section("已保存 · ${data.rows.size} 项")
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; list = rows; body.addView(rows)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s?.toString().orEmpty(); listPage = 0; renderRows() }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderRows()
        textNotice("搜索栏只显示接收关键词的来源。设备绑定入口支持打开、复验与移除；不伪装为可移植网页规则。")
        navigation("高级编辑与应用创建器", "保留完整 Intent 编辑、创建器回执及恢复流程", "settings", ::legacy)
    }
    private fun renderRows() {
        val target = list ?: return
        val data = snapshot ?: return
        target.removeAllViews()
        val filtered = data.rows.filter { (filter == "all" || it.kind == filter) && SearchProductPolicy.matches(query, it.fields) }
        val start = SearchProductPolicy.pageStart(filtered.size, listPage)
        listPage = start / SearchProductPolicy.PAGE_SIZE
        if (filtered.isEmpty()) target.addView(style.card().apply {
            addView(style.label("没有找到对应入口", 14f, bold = true))
            addView(style.label("更换关键词，或从本机发现新的入口。", 11f, style.sub))
            addView(style.button("发现入口", true) { catalog() })
        })
        for (entry in filtered.drop(start).take(SearchProductPolicy.PAGE_SIZE)) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = style.dp(73); setPadding(style.dp(10), style.dp(10), style.dp(4), style.dp(10))
                background = style.glass(17)
            }
            val open = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isClickable = true; isFocusable = true; minimumHeight = style.dp(48)
                contentDescription = "${entry.name}，${entry.kindLabel}，${entry.origin}，${entry.stateLabel}"
                setOnClickListener { if (!busy) details(entry) }
            }
            open.addView(icon(entry), LinearLayout.LayoutParams(style.dp(39), style.dp(39)))
            val copy = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(style.dp(10), 0, style.dp(4), 0)
                addView(style.label(entry.name, 13f, bold = true))
                addView(style.label(entry.kindLabel + " · " + entry.origin, 10f, style.sub))
                val badges = buildList {
                    if (entry.rule != null && entry.rule.id == data.defaultId) add("默认")
                    if (entry.rule?.dockVisible == true) add("搜索栏")
                    if (!entry.enabled) add("已停用")
                }
                if (badges.isNotEmpty()) addView(style.label(badges.joinToString(" · "), 10f, style.sub))
            }
            open.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            open.alpha = if (entry.enabled) 1f else .55f
            card.addView(open, LinearLayout.LayoutParams(0, -2, 1f))
            entry.rule?.let { r ->
                card.addView(Switch(this).apply {
                    isChecked = r.enabled; contentDescription = "启用 ${entry.name}"
                    minimumHeight = style.dp(48); isEnabled = !busy
                    setOnCheckedChangeListener { _, enabled ->
                        isEnabled = false
                        if (!enabled && r.id == data.defaultId)
                            confirm("停用默认来源？", "默认来源会保持不可用，不会自动切换服务。", { renderRows() }) {
                                write { SearchEntryPresentation.replace(applicationContext, r, r.copy(enabled = false)) }
                            }
                        else write { SearchEntryPresentation.replace(applicationContext, r, r.copy(enabled = enabled)) }
                    }
                }, LinearLayout.LayoutParams(style.dp(48), -2))
            }
            card.addView(OmniNativeUi.iconButton(this, "more", "${entry.name}的更多操作", OmniPalette(style.dark)) {
                if (!busy) more(entry)
            }, LinearLayout.LayoutParams(style.dp(48), style.dp(48)))
            target.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(8) })
        }
        if (filtered.size > SearchProductPolicy.PAGE_SIZE) {
            target.addView(style.label("显示 ${start + 1}–${minOf(start + SearchProductPolicy.PAGE_SIZE, filtered.size)} / ${filtered.size}", 11f, style.sub))
            val pager = LinearLayout(this)
            pager.addView(style.button("上一页") { listPage--; renderRows() }.apply { isEnabled = listPage > 0 }, LinearLayout.LayoutParams(0, -2, 1f))
            pager.addView(style.button("下一页") { listPage++; renderRows() }.apply { isEnabled = listPage + 1 < SearchProductPolicy.pageCount(filtered.size) }, LinearLayout.LayoutParams(0, -2, 1f))
            target.addView(pager)
        }
    }
    private fun icon(entry: SearchEntryPresentation.Row): ImageView {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(style.dp(5), style.dp(5), style.dp(5), style.dp(5))
            setImageDrawable(OmniGlyph(entry.rule?.iconKey ?: "shortcut", style.ink))
            background = OmniNativeUi.background(this@SearchProductActivity, style.wash, 12)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        if (entry.owner.isNotBlank()) NativeSearchIconResolver.load(applicationContext, "app:" + entry.owner,
            entry.owner, entry.rule?.targetClass, style.dp(32), style.accent) { bitmap ->
            if (bitmap != null && image.isAttachedToWindow && !isDestroyed) image.setImageDrawable(BitmapDrawable(resources, bitmap))
        }
        return image
    }
    private fun modal(title: String, content: LinearLayout) {
        sheet?.dismiss()
        sheet = style.sheet(this, title, content) { closed -> if (sheet === closed) sheet = null }
    }
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun details(entry: SearchEntryPresentation.Row) {
        val content = vertical()
        content.addView(style.label(entry.name, 22f, bold = true))
        content.addView(style.label(entry.kindLabel + " · " + entry.origin, 12f, style.sub))
        content.addView(style.label(entry.stateLabel, 12f, style.sub))
        content.addView(style.label("目标：" + entry.owner.ifBlank { "已配置浏览器" }, 11f, style.sub))
        content.addView(style.label("发现、系统接收请求与用户确认功能到达是不同状态。", 11f, style.sub))
        content.addView(style.button("试运行") { sheet?.dismiss(); test(entry) })
        if (entry.rule != null) content.addView(style.button("编辑常用字段") { sheet?.dismiss(); edit(entry.rule) })
        content.addView(style.button("更多操作") { sheet?.dismiss(); more(entry) })
        modal("入口详情", content)
    }
    private fun more(entry: SearchEntryPresentation.Row) {
        val r = entry.rule
        val content = vertical()
        if (r?.acceptsQuery == true) {
            content.addView(style.button("设为默认搜索方式") { sheet?.dismiss(); write {
                require(NativeRouteStore.loadAll(applicationContext).firstOrNull { it.id == r.id } == r && r.enabled) { "入口已变化或停用，请刷新" }
                OmniUiPreferences.update(applicationContext) { it.copy(defaultRuleId = r.id) }
            } })
            content.addView(style.button(if (r.showInDock) "从搜索栏移除" else "显示在搜索栏") {
                sheet?.dismiss(); write { SearchEntryPresentation.replace(applicationContext, r, r.copy(showInDock = !r.showInDock)) }
            })
        }
        if (r != null) {
            content.addView(style.button("编辑配置") { sheet?.dismiss(); edit(r) })
            for ((delta, label) in listOf(-1 to "向前移动", 1 to "向后移动")) {
                val expected = snapshot?.rules.orEmpty()
                content.addView(style.button(label) { sheet?.dismiss(); write { SearchEntryPresentation.move(applicationContext, expected, r.id, delta) } })
            }
        } else content.addView(style.label("这是设备绑定引用；可重新试运行或移除，不修改目标应用的原始声明。", 11f, style.sub))
        content.addView(style.button("试运行") { sheet?.dismiss(); test(entry) })
        content.addView(style.button("删除入口") {
            sheet?.dismiss()
            confirm("删除 ${entry.name}？", "只删除 Search 保存的此项。" +
                if (r != null && r.id == snapshot?.defaultId) "默认来源不会被替换，请随后明确选择。" else "不会删除目标应用中的内容。") {
                write { SearchEntryPresentation.remove(applicationContext, entry) }
            }
        })
        modal(entry.name, content)
    }
    private fun confirm(title: String, text: String, cancel: () -> Unit = {}, action: () -> Unit) {
        confirmation?.dismiss()
        val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(text)
            .setPositiveButton("确认") { _, _ -> action() }.setNegativeButton("取消") { _, _ -> cancel() }.create()
        confirmation = dialog
        dialog.setOnCancelListener { cancel() }
        dialog.setOnDismissListener { if (confirmation === dialog) confirmation = null }
        dialog.show()
    }
    private fun addMenu() {
        val content = vertical()
        content.addView(style.button("添加搜索与快捷入口", true) { sheet?.dismiss(); catalog() })
        content.addView(style.button("新建网页搜索来源") { sheet?.dismiss(); edit(null) })
        content.addView(style.button("应用创建器 / 高级 Intent 配置") { sheet?.dismiss(); legacy() })
        modal("添加来源或入口", content)
    }
    private fun edit(rule: NativeRouteStore.Rule?) {
        val seed = rule ?: NativeRouteStore.Rule(UUID.randomUUID().toString(), "新搜索来源", "",
            "https://example.com/search?q={query}", "system", showInDock = false)
        editor = Editor(rule, seed, rule?.name.orEmpty(), rule?.alias.orEmpty(), rule?.urlTemplate.orEmpty())
        renderEditor()
    }
    private fun syncDraft() { editor?.let { e -> nameInput?.let { e.name = it.text.toString() }; aliasInput?.let { e.alias = it.text.toString() }; templateInput?.let { e.template = it.text.toString() } } }
    private fun renderEditor() {
        val e = editor ?: return
        val content = vertical()
        content.addView(style.label("名称", 11f, style.sub))
        nameInput = style.input("入口名称", e.name, 60).also(content::addView)
        content.addView(style.label("快捷别名（现有格式为一个别名）", 11f, style.sub))
        aliasInput = style.input("例如 g、bing", e.alias, 20).also(content::addView)
        val hasTemplate = e.seed.actionType in setOf("url", "deepLink") || e.seed.entryType in setOf("public_web", "public_deeplink")
        templateInput = if (hasTemplate) style.input("网址模板 / 公开链接", e.template, 4096).also(content::addView) else null
        if (e.seed.packageName != null) content.addView(style.label("已绑定：${e.seed.packageName}\n高级组件和类型化参数保持原样。", 11f, style.sub))
        val error = style.label("", 11f, style.red).also(content::addView)
        content.addView(style.button("保存配置", true) {
            if (busy) return@button
            syncDraft()
            val next = e.seed.copy(name = e.name.trim(), alias = e.alias.trim(),
                urlTemplate = if (hasTemplate) e.template.trim() else e.seed.urlTemplate
            ).let(NativeRouteStore::upgradeLegacyRule)
            runCatching { NativeRouteStore.validateAll(listOf(next)) }.onFailure {
                error.text = it.message ?: "字段格式无效"
            }.onSuccess {
                write(onSuccess = { editor = null; sheet?.dismiss(); nameInput = null; aliasInput = null; templateInput = null },
                    onFailure = { error.text = it }) { SearchEntryPresentation.replace(applicationContext, e.expected, next) }
            }
        })
        content.addView(style.button("取消编辑") { sheet?.let(::discardEditor) })
        sheet?.dismiss()
        sheet = style.sheet(this, if (e.expected == null) "新建来源" else "编辑入口", content,
            requestClose = ::discardEditor) { closed ->
            if (sheet === closed) { syncDraft(); sheet = null }
        }
        sheet?.setCanceledOnTouchOutside(false)
    }
    private fun discardEditor(dialog: Dialog) {
        syncDraft()
        val e = editor ?: run { dialog.dismiss(); return }
        val dirty = e.name != e.expected?.name.orEmpty() || e.alias != e.expected?.alias.orEmpty() ||
            e.template != e.expected?.urlTemplate.orEmpty()
        fun discard() { editor = null; nameInput = null; aliasInput = null; templateInput = null; dialog.dismiss() }
        if (busy) { toast("保存尚未完成，请勿重复操作"); return }
        if (dirty) confirm("放弃未保存修改？", "这次表单尚未写入来源配置。", action = ::discard) else discard()
    }
    private fun test(entry: SearchEntryPresentation.Row) {
        if (!entry.enabled || busy) { toast("入口已停用或正在保存"); return }
        if (entry.rule?.let { it.acceptsQuery || it.needsShortcutInput } == true) {
            val content = vertical(); val field = style.input("本次测试关键词", "")
            content.addView(field)
            content.addView(style.label("仅在点击后向该来源提交；系统接受请求不等于功能可用。", 11f, style.sub))
            content.addView(style.button("打开目标", true) { val q = field.text.toString().trim(); if (q.isEmpty()) toast("请输入测试关键词") else { sheet?.dismiss(); launchEntry(entry, q) } })
            modal("测试 ${entry.name}", content)
        } else confirm("试运行 ${entry.name}？", "将打开已绑定的目标功能，不会切换到其他应用兜底。") { launchEntry(entry, "") }
    }
    private fun launchEntry(entry: SearchEntryPresentation.Row, query: String) {
        entry.systemRef?.let { ref ->
            val session = generation
            NativeSystemShortcutStore.openAsync(this, ref, isCurrentSession = { resumed && generation == session }) { result ->
                result.onFailure { toast(it.message ?: "系统快捷方式不可用") }
            }
            return
        }
        val epoch = generation
        val static = entry.staticRef
        if (static != null) {
            NativeStaticShortcutStore.openAsync(this, NativeStaticShortcutStore.item(static), { resumed && epoch == generation }) {
                if (resumed && epoch == generation) it.onFailure { error -> toast(error.message ?: "入口失效") }
            }
            return
        }
        val picked = entry.picked
        if (picked != null) { NativeLocalSearch.openAsync(this, NativeLocalSearch.Item("picked_shortcut", picked.label, "应用提供", packageName = picked.owner, shortcutId = picked.id)) { it.onFailure { error -> toast(error.message ?: "入口失效") } }; return }
        val expected = entry.rule ?: return
        worker.execute {
            val prepared = runCatching {
                val rules = NativeRouteStore.loadAll(applicationContext)
                require(rules.firstOrNull { it.id == expected.id } == expected) { "入口已改变，请重新读取" }
                NativeRouteStore.resolve(query, expected, rules, honorAlias = false)
            }
            ui.post {
                if (!resumed || epoch != generation || isFinishing || isDestroyed) return@post
                prepared.onSuccess { route -> runCatching {
                    NativeRouteDispatch.execute(this, route) { throw IllegalArgumentException("此规则指定了尚未接入的独立浏览器，请在高级管理中明确选择目标") }
                }.onFailure { toast(it.message ?: "打开失败；未切换目标") } }.onFailure { toast(it.message ?: "入口不可用") }
            }
        }
    }
    private fun settings(data: SearchEntryPresentation.Snapshot) {
        textNotice("OmniFlow Search · 独立搜索 · 本机优先")
        section("搜索与入口")
        navigation("添加搜索与快捷入口", "常用功能、网页与应用搜索来源", "shortcut", ::catalog)
        navigation("来源与快捷入口", "${data.rows.size} 项已保存 · 默认 ${data.rules.firstOrNull { it.id == data.defaultId }?.name ?: "不可用或尚未配置"}", "globe") { go("sources") }
        navigation("启动与返回", "新入口回搜索 · 最近任务隐藏", "app") { go("launch") }
        section("界面与能力")
        navigation("外观", "主题、玻璃材质、字号与搜索栏", "theme") { go("appearance") }
        navigation("权限与能力", "联系人、日历、助手与身份诊断", "shield") { go("permissions") }
        section("数据与维护")
        navigation("数据与备份", "现有规则导入导出与损坏隔离", "download") { go("data") }
        navigation("快捷方式与诊断", "实际访问资格、载入数量与失败原因", "shortcut") { startActivity(Intent(this, SearchShortcutsActivity::class.java)) }
        navigation("高级规则管理", "完整编辑、应用创建器与存储恢复", "settings", ::legacy)
    }
    private fun choiceRow(choices: List<Pair<String, String>>, selected: String, action: (String) -> Unit) {
        val strip = LinearLayout(this)
        choices.forEach { (key, name) -> strip.addView(style.chip(name, key == selected) { if (!busy) action(key) }.apply { isEnabled = !busy }) }
        body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
    }
    private fun toggle(title: String, subtitle: String, checked: Boolean, action: (Boolean) -> Unit) {
        val row = style.card(17).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = style.dp(68) }
        row.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(style.label(title, 13f, bold = true)); addView(style.label(subtitle, 11f, style.sub)) }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Switch(this).apply { isChecked = checked; contentDescription = title; minimumHeight = style.dp(48); isEnabled = !busy
            setOnCheckedChangeListener { _, value -> isEnabled = false; action(value) }
        }, LinearLayout.LayoutParams(style.dp(48), -2))
        body.addView(row)
    }
    private fun appearance(data: SearchEntryPresentation.Snapshot) {
        section("主题")
        choiceRow(listOf("light" to "浅色", "auto" to "跟随系统", "dark" to "深色"), data.prefs.theme.wire) { value -> write {
            OmniUiPreferences.update(applicationContext) { it.copy(theme = when (value) { "light" -> OmniThemeMode.LIGHT; "dark" -> OmniThemeMode.DARK; else -> OmniThemeMode.AUTO }) }
        } }
        section("玻璃材质")
        choiceRow(listOf("thin" to "轻薄", "balanced" to "均衡", "highcontrast" to "高对比"), data.options.material) { value -> write { SearchDisplayOptions.update(applicationContext) { it.copy(material = value) } } }
        textNotice("搜索空白背景保持透明。系统不支持模糊时仅组件回退半透明；管理页保留稳定窗口，不显示原型壁纸。")
        section("文字大小")
        choiceRow(listOf("1.0" to "标准", "1.15" to "较大", "1.3" to "大字体"), data.options.textScale.toString()) { value -> write { SearchDisplayOptions.update(applicationContext) { it.copy(textScale = value.toFloat()) } } }
        section("显示")
        toggle("搜索栏显示来源名称", "关闭后仍保留无障碍标签", data.prefs.showSourceLabels) { value -> write { OmniUiPreferences.update(applicationContext) { it.copy(showSourceLabels = value) } } }
    }
    private fun launch(data: SearchEntryPresentation.Snapshot) {
        textNotice("桌面或助手新入口回到空搜索；分享文字仅预填。权限、创建器和文件选择返回继续原操作。")
        toggle("自动展开输入法", "仅新搜索会话自动请求键盘", data.options.keyboard) { value -> write { SearchDisplayOptions.update(applicationContext) { it.copy(keyboard = value) } } }
        navigation("获取助手权限", "打开系统默认助手选择；将替换原助手，保留现有桌面", "shield") { SearchSettingsNavigation.requestAccess(this, "assistant") }
        navigation("查看助手权限状态与说明", "分别核验服务与快捷方式访问资格", "shield") { SearchSettingsNavigation.access(this) }
        textNotice("隐藏最近任务卡片不等于结束进程。旋转与字号调整保留当前查询和筛选。")
    }
    private fun permissions(data: SearchEntryPresentation.Snapshot) {
        textNotice("普通搜索独立可用。静态入口发现无需默认桌面、Root 或助手。")
        section("本机数据")
        toggle("已安装应用与快捷入口", "控制本机应用扫描与执行范围", data.prefs.scopes.apps) { value -> write { OmniUiPreferences.update(applicationContext) { it.copy(scopes = it.scopes.copy(apps = value)) } } }
        for ((key, title) in listOf("contacts" to "联系人", "calendar" to "日历")) {
            val allowed = permissionGranted(key)
            val enabled = if (key == "contacts") data.prefs.scopes.contacts else data.prefs.scopes.calendar
            if (allowed) {
                // A later platform revocation should get a fresh request, not a stale denial flag.
                if (permissionHistory.contains(key)) permissionHistory.edit().remove(key).apply()
                toggle(title, "系统已授权 · 可独立关闭检索", enabled) { value ->
                    if (value) requestDataPermission(key) else updateScope(key, false)
                }
            } else {
                val blocked = permissionAction(key) == SearchPermissionPolicy.Action.OPEN_SETTINGS
                navigation(if (blocked) "前往系统设置授权$title" else "授权$title",
                    if (blocked) "系统不再显示授权弹窗；打开 Search 应用信息后选择权限"
                    else "打开系统授权请求；授权后启用此类检索", "shield") { requestDataPermission(key) }
            }
        }
        section("系统入口")
        navigation("获取助手权限", "打开系统默认助手选择；将替换原助手，保留现有桌面", "shield") { SearchSettingsNavigation.requestAccess(this, "assistant") }
        navigation("查看助手权限状态与说明", "分别查看角色、交互服务及快捷方式访问资格", "shield") { SearchSettingsNavigation.access(this) }
        section("高级诊断")
        navigation("Root 身份诊断", "当前不用于搜索，授权不会增加可发现的入口", "settings") { SearchSettingsNavigation.access(this, "root") }
        textNotice("无障碍搜索、Shizuku 执行、相机扫码、OCR 与 AI 尚未接入。本页不显示模拟授权开关。")
    }
    private fun updateScope(key: String, enabled: Boolean) { write { OmniUiPreferences.update(applicationContext) { p ->
        p.copy(scopes = if (key == "contacts") p.scopes.copy(contacts = enabled) else p.scopes.copy(calendar = enabled))
    } } }
    private fun permissionName(key: String): String = when (key) {
        "contacts" -> Manifest.permission.READ_CONTACTS
        "calendar" -> Manifest.permission.READ_CALENDAR
        else -> error("未知授权类型")
    }
    private fun permissionGranted(key: String) = checkSelfPermission(permissionName(key)) == PackageManager.PERMISSION_GRANTED
    private fun permissionAction(key: String) = SearchPermissionPolicy.action(permissionGranted(key),
        permissionHistory.getBoolean(key, false), shouldShowRequestPermissionRationale(permissionName(key)))

    private fun requestDataPermission(key: String) {
        if (!resumed || busy || pendingPermission != null || pendingSettingsPermission != null) return
        when (permissionAction(key)) {
            SearchPermissionPolicy.Action.ENABLE -> updateScope(key, true)
            SearchPermissionPolicy.Action.REQUEST -> {
                pendingPermission = key
                permissionRequestedBefore = permissionHistory.getBoolean(key, false)
                permissionHistory.edit().putBoolean(key, true).apply()
                runCatching { requestPermissions(arrayOf(permissionName(key)), PERMISSION_REQUEST) }
                    .onFailure {
                        pendingPermission = null
                        restorePermissionRequestHistory(key)
                        notice = "无法打开系统授权请求；可在系统应用信息中为 Search 授权。"
                        reload()
                    }
            }
            SearchPermissionPolicy.Action.OPEN_SETTINGS -> {
                pendingSettingsPermission = key
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }.onFailure {
                    pendingSettingsPermission = null
                    notice = "系统未提供可用入口，请手动打开设置 → 应用 → Search → 权限。"
                    reload()
                }
            }
        }
    }
    private fun restorePermissionRequestHistory(key: String) {
        val edit = permissionHistory.edit()
        if (permissionRequestedBefore) edit.putBoolean(key, true) else edit.remove(key)
        edit.apply()
        permissionRequestedBefore = false
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        val key = pendingPermission ?: return; pendingPermission = null
        // Android can return empty arrays when a request is interrupted. Neither that nor an
        // unrelated reply is a denial; preserve the history that existed before this request.
        if (permissions.size != 1 || grantResults.size != 1 || permissions[0] != permissionName(key) ||
            grantResults[0] !in setOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED)) {
            restorePermissionRequestHistory(key)
            notice = "授权请求已取消或中断，可再次点击授权；搜索范围未改变。"
            reload()
            return
        }
        permissionRequestedBefore = false
        val allowed = permissionGranted(key)
        if (allowed) {
            permissionHistory.edit().remove(key).apply()
            updateScope(key, true)
        } else {
            notice = if (permissionAction(key) == SearchPermissionPolicy.Action.OPEN_SETTINGS)
                "未授权；再次点击授权可进入系统应用权限设置。" else "未授权；其他搜索功能不受影响。"
            reload()
        }
    }
    private fun dataPage(data: SearchEntryPresentation.Snapshot) {
        textNotice("普通规则 JSON 不包含设备绑定的静态引用、应用私有快捷回执、权限或 Root 身份。Demo 的导出格式不是 Android 配置格式。")
        navigation("规则备份与恢复", "使用既有校验、冲突保护与损坏隔离流程", "download", ::legacy)
        navigation("复制诊断摘要", "仅包含运行环境、配置数量和显示选项", "copy") {
            val summary = listOf("OmniFlow Search", "package=$packageName", "api=${Build.VERSION.SDK_INT}",
                "rules=${data.rules.size}", "static_refs=${data.rows.count { it.staticRef != null }}",
                "material=${data.options.material}", "keyboard=${data.options.keyboard}",
                "configuration_read_errors=${data.warnings.size}").joinToString("\n")
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Search 诊断", summary))
            toast("诊断摘要已复制")
        }
        textNotice("差异预览、配置合并和删除撤销尚未接入此页面；不会用提示成功代替实际保存。")
    }
    private fun write(onSuccess: () -> Unit = {}, onFailure: (String) -> Unit = {}, action: () -> Unit) {
        if (busy || isFinishing || isDestroyed) return
        busy = true
        // Do not recreate a dirty editor; the stable field views must survive validation errors.
        if (editor == null) render()
        worker.execute {
            val result = runCatching(action)
            ui.post {
                busy = false
                if (isDestroyed || isFinishing) return@post
                result.onSuccess { onSuccess(); notice = "已保存，配置以重新读取的结果为准。" }
                    .onFailure { val message = it.message ?: "保存失败，原数据未主动清空"; notice = message; onFailure(message) }
                if (resumed) reload()
            }
        }
    }
    private fun toast(text: String) { if (!isDestroyed && !isFinishing) Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
}
