package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.WindowInsets
import android.widget.ImageView
import android.view.Gravity
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Search-owned searchable catalog. No Core dependency or default launcher role.
 * App-function schemes are test-first and are never saved from detection alone.
 */
class SearchCatalogActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "search-entry-catalog").apply { isDaemon = true }
    }
    private lateinit var itemsView: LinearLayout
    private lateinit var query: EditText
    private var categoryIndex = 0
    private var originFilter = "all"
    private lateinit var filterHost: LinearLayout
    private lateinit var scanSummary: TextView
    private lateinit var glassWindow: SearchGlassPageWindow
    private var pendingFilter: Runnable? = null
    private lateinit var scanButton: Button
    private lateinit var previousPage: Button
    private lateinit var nextPage: Button
    private var page = 0
    private var staticScan = NativeStaticShortcuts.Scan()
    private var savedStatics = emptyList<StaticShortcutPolicy.Ref>()
    private var staticReadProblem: String? = null
    private var pendingStaticRef: StaticShortcutPolicy.Ref? = null
    private var testing = false
    private var scanSignal: CancellationSignal? = null
    private var scanTask: Future<*>? = null
    private var protocolScan = NativeAppSearchDiscovery.Scan(emptyList(), false, false)
    private var catalog = emptyList<SearchEntryCatalog.Candidate>()
    private var savedRules = emptyList<NativeRouteStore.Rule>()
    private var loading = true
    private var writing = false
    private var generation = 0L
    private var pendingTestId: String? = null
    private var testResultDialog: AlertDialog? = null
    private var resumed = false
    private val palette by lazy {
        OmniPalette.current(this, OmniUiPreferences.peek().theme)
    }

    companion object {
        private const val PENDING_TEST = "catalog_pending_test"
        private val categories = listOf("全部", "网页搜索", "应用内部搜索", "App 功能直达", "已安装应用")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        glassWindow = SearchGlassPageWindow(this) { palette }
        glassWindow.attach()
        originFilter = state?.getString("origin_filter")?.takeIf { it in setOf("all", "static", "protocol", "builtin", "launcher") } ?: "all"
        pendingTestId = state?.getString(PENDING_TEST)
        pendingStaticRef = state?.getString("pending_static_ref")?.let {
            runCatching { NativeStaticShortcutStore.decodeRef(it) }.getOrNull()
        }
        if (pendingTestId?.startsWith("static:") == true &&
            pendingTestId != pendingStaticRef?.let { "static:" + it.key }) pendingTestId = null
        page = state?.getInt("catalog_page") ?: 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(10))
            setBackgroundColor(Color.TRANSPARENT)
        }
        root.addView(SearchProductUi.header(this, "发现入口", "来自本机应用与已维护的规则", palette) { finish() })
        scanSummary = label("准备扫描可见应用；发现与可用性分别核验", 12f, palette.secondary).apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = SearchProductUi.glass(this@SearchCatalogActivity, palette, 18)
        }
        root.addView(scanSummary)
        query = EditText(this).apply {
            hint = "搜索名称、App、功能或关键词"
            setSingleLine(true)
            textSize = 14f
            OmniNativeUi.styleGlassInput(this@SearchCatalogActivity, this, palette)
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
            setText(state?.getString("catalog_query").orEmpty())
        }
        root.addView(query, LinearLayout.LayoutParams(-1, dp(54)))
        categoryIndex = (state?.getInt("catalog_category") ?: intent.getIntExtra("catalog_category", 0))
            .coerceIn(0, categories.lastIndex)
        filterHost = SearchProductUi.column(this)
        root.addView(filterHost)
        renderFilters()
        scanButton = Button(this).apply {
            text = "扫描本机入口"
            OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette)
            setOnClickListener {
                if (loading) stopScan() else if (!writing && !testing) { clearPendingTest(); fetch() }
            }
        }
        root.addView(scanButton, LinearLayout.LayoutParams(-1, dp(48)))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        itemsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(7), 0, dp(20))
        }
        scroll.addView(itemsView)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val pager = LinearLayout(this)
        previousPage = Button(this).apply { text = "上一页"; OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette); setOnClickListener {
            page--; render(); scroll.scrollTo(0, 0)
        } }
        nextPage = Button(this).apply { text = "下一页"; OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette); setOnClickListener {
            page++; render(); scroll.scrollTo(0, 0)
        } }
        pager.addView(previousPage, LinearLayout.LayoutParams(0, -2, 1f))
        pager.addView(nextPage, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(pager)
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(dp(14) + bars.left, bars.top, dp(14) + bars.right, dp(10) + maxOf(bars.bottom, ime.bottom))
                WindowInsets.CONSUMED
            }
        }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                page = 0
                pendingFilter?.let(ui::removeCallbacks)
                pendingFilter = Runnable { if (!isFinishing && !isDestroyed) render() }.also { ui.postDelayed(it, 140L) }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun renderFilters() {
        filterHost.removeAllViews()
        filterHost.addView(SearchProductUi.chips(this, categories.mapIndexed { i, name -> i.toString() to name }, categoryIndex.toString(), palette) { value ->
            categoryIndex = value.toInt(); page = 0; renderFilters(); render()
        })
        filterHost.addView(SearchProductUi.chips(this, listOf("all" to "所有来源", "static" to "静态声明", "protocol" to "搜索协议", "builtin" to "适配库", "launcher" to "启动入口"), originFilter, palette) { value ->
            originFilter = value; categoryIndex = 0; page = 0; renderFilters(); render()
        })
    }
    private fun stopScan() {
        generation++; scanSignal?.cancel(); scanTask?.cancel(true); loading = false
        scanSummary.text = "扫描已停止；下方保留上次成功读取的候选，未将本次扫描标记为完成"
        scanButton.text = "重新扫描"; render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("origin_filter", originFilter)
        pendingTestId?.let { outState.putString(PENDING_TEST, it) }
        pendingStaticRef?.let { outState.putString("pending_static_ref", NativeStaticShortcutStore.encodeRef(it)) }
        outState.putString("catalog_query", query.text.toString())
        outState.putInt("catalog_category", categoryIndex)
        outState.putInt("catalog_page", page)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!writing) fetch()
    }

    override fun onPause() {
        resumed = false
        generation++; scanSignal?.cancel(); scanTask?.cancel(true); testing = false
        super.onPause()
    }

    override fun onDestroy() {
        generation++; scanSignal?.cancel(); scanTask?.cancel(true)
        pendingFilter?.let(ui::removeCallbacks); pendingFilter = null
        glassWindow.detach()
        // Confirmed writes continue across rotation; pending confirmation is
        // restored separately and never triggers an automatic save.
        worker.shutdown()
        testResultDialog?.setOnDismissListener(null)
        testResultDialog?.setOnCancelListener(null)
        testResultDialog?.dismiss()
        testResultDialog = null
        super.onDestroy()
    }

    private fun fetch() {
        if (!resumed || writing) return
        scanSignal?.cancel(); scanTask?.cancel(true)
        val cancellation = CancellationSignal().also { scanSignal = it }
        loading = true
        if (::scanButton.isInitialized) { scanButton.isEnabled = true; scanButton.text = "停止扫描" }
        scanSummary.text = "正在读取可见应用的静态声明与公开搜索协议…"
        render()
        val current = ++generation
        scanTask = worker.submit {
            val outcome = runCatching {
                Triple(NativeRouteStore.loadAll(applicationContext),
                    SearchEntryCatalog.discover(applicationContext, cancellation),
                    runCatching { NativeStaticShortcutStore.load(applicationContext) })
            }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || current != generation) return@post
                loading = false
                scanButton.isEnabled = true; scanButton.text = "重新扫描"
                outcome.onSuccess { (rules, choices, statics) ->
                    savedRules = rules
                    catalog = choices.candidates
                    protocolScan = choices.searchProtocols
                    staticScan = choices.staticShortcuts
                    staticReadProblem = statics.exceptionOrNull()?.message
                    savedStatics = statics.getOrDefault(emptyList())
                    scanSummary.text = "扫描完成 · ${catalog.size} 项候选\n发现声明不等于已验证功能，普通模式即可扫描静态入口。"
                    render()
                    if (pendingTestId != null) showTestResult()
                }.onFailure { error ->
                    scanSummary.text = "扫描未完成；原配置未改变"
                    itemsView.removeAllViews()
                    itemsView.addView(label("目录读取失败：" +
                        (error.message ?: "未知错误") + "。当前配置未被覆盖。",
                        14f, palette.secondary))
                }
            }
        }
    }

    private fun visible(entry: SearchEntryCatalog.Entry): Boolean {
        if (!SearchEntryCatalog.matches(entry, query.text.toString())) return false
        val origin = SearchProductPolicy.origin(entry.staticRef != null, entry.kind.name)
        if (originFilter != "all" && originFilter != origin) return false
        return when (categoryIndex) {
            1 -> entry.kind == SearchEntryCatalog.Kind.WEB
            2 -> entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
            3 -> entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION
            4 -> entry.kind == SearchEntryCatalog.Kind.APP_LAUNCH
            else -> true
        }
    }

    private fun render() {
        if (!::itemsView.isInitialized || !::query.isInitialized ||
            !::filterHost.isInitialized) return
        itemsView.removeAllViews()
        if (loading) {
            previousPage.isEnabled = false; nextPage.isEnabled = false
            itemsView.addView(label("正在读取入口目录和本机应用…", 14f, palette.secondary))
            return
        }
        val count = catalog.count { it.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH }
        val note = buildString {
            if (categoryIndex in setOf(0, 2)) {
                append("公开应用内搜索 $count 个（不是功能直达数量）。")
                if (protocolScan.partial) append(" 搜索协议查询部分失败。")
                if (protocolScan.truncated) append(" 搜索协议扫描被截断。")
                append("\n")
            }
            if (categoryIndex in setOf(0, 3)) {
                append("预置功能 ${SearchEntryCatalog.appFunctions.size} 条；应用静态声明 ${staticScan.candidates.size} 条，")
                append("其中普通权限可试运行 ${staticScan.candidates.count { it.runnable }} 条。\n")
                append("可见启动入口 ${staticScan.visibleLaunchers}，声明文件 ${staticScan.metadataFiles}，异常/重复 ${staticScan.rejected}。")
                if (staticScan.truncated) append(" 扫描达到限额，结果并非全量。")
                staticScan.warnings.forEach { append("\n$it") }
                staticReadProblem?.let { append("\n静态入口保存数据读取失败；原数据未覆盖，暂不可添加：$it") }
                append("\n静态声明扫描无需助手、Launcher 或 Root；已保存入口在“全部快捷方式”中管理，不包含在规则 JSON 导出内。")
            }
            append("\n仅当前用户资料的可见应用；未出现不等于应用完全没有快捷功能。")
        }
        itemsView.addView(label(note, 12f, palette.secondary))
        val filtered = catalog.filter { visible(it.entry) }
        val window = SearchAccessPolicy.page(filtered, page)
        page = window.page
        previousPage.isEnabled = page > 0 && !writing && !testing
        nextPage.isEnabled = page + 1 < window.pages && !writing && !testing
        itemsView.addView(label("匹配 ${window.total}，显示 ${window.from}–${window.to}；第 ${window.page + 1}/${window.pages} 页", 12f, palette.secondary))
        if (filtered.isEmpty()) {
            itemsView.addView(label("没有匹配的候选。部分 App 未公开创建或跳转接口；" +
                "可返回设置使用“从应用选择快捷方式”或高级手动添加。",
                14f, palette.secondary))
            return
        }
        window.items.forEach(::addRow)
    }

    private fun addRow(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        val duplicate = alreadyAdded(entry)
        val ready = candidate.detected && !duplicate && !writing && !testing &&
            (entry.staticRef == null || staticReadProblem == null)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = OmniNativeUi.glassBackground(this@SearchCatalogActivity,
                palette, 17, false)
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        heading.gravity = Gravity.CENTER_VERTICAL
        val icon = ImageView(this).apply {
            setImageDrawable(OmniGlyph(if (entry.kind == SearchEntryCatalog.Kind.APP_SEARCH) "search" else "shortcut", palette.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        heading.addView(icon, LinearLayout.LayoutParams(dp(39), dp(39)).apply { marginEnd = dp(10) })
        entry.packageName?.let { pkg -> NativeSearchIconResolver.load(applicationContext, "app:$pkg", pkg, null, dp(39), palette.accent) { bitmap ->
            if (!isFinishing && !isDestroyed && bitmap != null && icon.isAttachedToWindow) icon.setImageDrawable(BitmapDrawable(resources, bitmap))
        } }
        val copy = SearchProductUi.column(this)
        copy.addView(label(entry.title, 14f, palette.text))
        copy.addView(label(SearchProductPolicy.originLabel(SearchProductPolicy.origin(entry.staticRef != null, entry.kind.name)), 10f, palette.secondary))
        heading.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val action = Button(this).apply {
            text = when {
                duplicate -> "已添加"
                !candidate.detected -> "不可添加"
                entry.staticRef != null && savedStatics.any { it.key == entry.staticRef.key } -> "重新验证"
                entry.requiresTest -> "试运行"
                else -> "添加"
            }
            textSize = 12f
            OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette)
            isEnabled = ready
            setOnClickListener {
                if (entry.requiresTest) explainTest(candidate) else save(candidate)
            }
        }
        heading.addView(action, LinearLayout.LayoutParams(dp(92), dp(48)))
        card.addView(heading)
        card.addView(label(if (duplicate) "已保存 · 执行前仍会重验目标" else if (!candidate.detected) "当前不可试运行" else "待验证 · 请确认是否到达目标功能", 10f, palette.secondary))
        card.addView(label(entry.detail + " · " + candidate.explanation,
            12f, palette.secondary))
        if (entry.packageName != null)
            card.addView(label(entry.packageName, 11f, palette.muted))
        card.setOnClickListener {
            if (ready) {
                if (entry.requiresTest) explainTest(candidate) else save(candidate)
            }
        }
        itemsView.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(8)
        })
    }

    private fun save(candidate: SearchEntryCatalog.Candidate) {
        if (loading || writing || !candidate.detected) return
        val entry = candidate.entry
        if (entry.requiresTest) return // Only explicit post-test confirmation can save.
        saveValidated(entry)
    }

    private fun saveValidated(entry: SearchEntryCatalog.Entry) {
        if (loading || writing || testing) return
        if (entry.staticRef != null) { saveStatic(entry); return }
        writing = true
        render()
        worker.execute {
            val outcome = runCatching {
                when (entry.kind) {
                    SearchEntryCatalog.Kind.WEB -> Unit
                    SearchEntryCatalog.Kind.APP_SEARCH -> require(
                        NativeAppSearchDiscovery.isAvailable(applicationContext,
                            entry.packageName.orEmpty(), entry.targetClass.orEmpty())
                    ) { "目标应用已取消公开搜索协议，请重新扫描" }
                    SearchEntryCatalog.Kind.APP_FUNCTION -> require(
                        SearchEntryCatalog.appFunctionDetected(applicationContext, entry)
                    ) { "目标应用公开入口已消失，请重新检测" }
                    SearchEntryCatalog.Kind.APP_LAUNCH -> require(
                        SearchEntryCatalog.installedLaunchers(applicationContext).any {
                            it.packageName == entry.packageName &&
                                it.targetClass == entry.targetClass
                        }
                    ) { "目标应用启动入口已失效" }
                }
                // The append owns one store lock from re-read through commit.
                // Existing settings screens retain their full-list save behavior.
                NativeRouteStore.update(applicationContext) { latest ->
                    require(!SearchEntryCatalog.alreadyAdded(entry, latest)) {
                        "此入口已经添加"
                    }
                    require(latest.size < 200) { "搜索来源已达到 200 条上限" }
                    latest + SearchEntryCatalog.toRule(entry)
                }
            }
            val refreshed = if (outcome.isFailure)
                runCatching { NativeRouteStore.loadAll(applicationContext) }.getOrNull()
                else null
            ui.post {
                if (isFinishing || isDestroyed) return@post
                writing = false
                outcome.onSuccess { updated ->
                    savedRules = updated
                    if (pendingTestId == entry.key) pendingTestId = null
                    toast("已添加：" + entry.title)
                    render()
                }.onFailure { error ->
                    if (refreshed != null) savedRules = refreshed
                    toast("添加失败：" + (error.message ?: "请稍后再试"))
                    render()
                    if (pendingTestId != null) showTestResult()
                }
            }
        }
    }

    private fun explainTest(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        if (loading || writing || testing || !candidate.detected || !entry.requiresTest) return
        if (pendingTestId != null) {
            showTestResult()
            return
        }
        val explanation = if (entry.staticRef != null)
            "将按应用静态声明启动完整页面栈；首个页面遵循静态快捷方式的新任务/清理原任务语义。" +
                " 只打开原发布应用，不读取私有数据。返回后需要你确认功能正确，才会保存。"
        else if (entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
            "将向公开的 Android ACTION_SEARCH Activity 发送测试关键词“测试”，" +
                "不读取目标 App 数据，不会自动保存。返回后请确认是否进入搜索界面。"
        else "此链接来自公开社区资料，可能因 App 版本或设备而失效。" +
            " 仅尝试打开已安装的指定 App，返回后请确认功能是否正确。"
        AlertDialog.Builder(this).setTitle("试运行 " + entry.title)
            .setMessage(explanation)
            .setPositiveButton("打开目标 App") { _, _ ->
                if (entry.staticRef != null) { launchStaticTrial(entry); return@setPositiveButton }
                pendingTestId = entry.key
                try {
                    val target = if (entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                        NativeAppSearchDiscovery.createIntent(
                            entry.packageName.orEmpty(), entry.targetClass.orEmpty(), "测试")
                    else Intent(Intent.ACTION_VIEW, Uri.parse(entry.urlTemplate))
                        .setPackage(entry.packageName)
                    startActivity(target)
                } catch (error: RuntimeException) {
                    pendingTestId = null
                    toast("无法打开此入口：" + (error.message ?: "目标不可用"))
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun showTestResult() {
        val key = pendingTestId ?: return
        if (!resumed || loading || writing || isFinishing || isDestroyed ||
            testResultDialog?.isShowing == true) return
        val candidate = catalog.firstOrNull { it.entry.key == key } ?: run {
            clearPendingTest(); toast("试运行入口已消失，请重新扫描"); return
        }
        val staticRef = pendingStaticRef
        if (key.startsWith("static:") && (staticRef == null ||
            candidate.entry.staticRef?.fingerprint != staticRef.fingerprint)) {
            clearPendingTest(); toast("入口在试运行期间发生变化，请重新验证"); return
        }
        val duplicate = alreadyAdded(candidate.entry)
        val builder = AlertDialog.Builder(this)
            .setTitle(if (duplicate) "此入口已经存在" else "确认功能入口")
            .setMessage(if (duplicate) "当前规则列表已有“" + candidate.entry.title +
                "”，不会重复添加。" else if (candidate.entry.kind ==
                SearchEntryCatalog.Kind.APP_SEARCH) "目标应用是否打开了搜索界面并接收“测试”关键词？\n" +
                    "只有确认正常后才添加此搜索来源。"
                else "刚才的“" + candidate.entry.title +
                    "”是否实际进入了正确的功能页面？\n只确认打开成功后才会加入 Search。")
            .setPositiveButton(if (duplicate) "关闭" else "正常，添加") { _, _ ->
                if (duplicate) clearPendingTest() else saveValidated(candidate.entry)
            }
        if (!duplicate) builder.setNegativeButton("未正常打开") { _, _ ->
            clearPendingTest()
        }
        val dialog = builder.create()
        testResultDialog = dialog
        dialog.setOnCancelListener { clearPendingTest() }
        dialog.setOnDismissListener {
            if (testResultDialog === dialog) testResultDialog = null
        }
        dialog.show()
    }

    private fun alreadyAdded(entry: SearchEntryCatalog.Entry): Boolean {
        val ref = entry.staticRef ?: return SearchEntryCatalog.alreadyAdded(entry, savedRules)
        return savedStatics.any { it.key == ref.key && it.fingerprint == ref.fingerprint }
    }

    private fun clearPendingTest() { pendingTestId = null; pendingStaticRef = null }

    private fun launchStaticTrial(entry: SearchEntryCatalog.Entry) {
        val ref = entry.staticRef ?: return
        if (testing || writing || !resumed) return
        testing = true; render()
        val epoch = generation
        worker.execute {
            val result = runCatching { NativeStaticShortcuts.prepare(applicationContext, ref) }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || generation != epoch) return@post
                testing = false
                result.fold({ prepared -> runCatching {
                    require(hasWindowFocus()) { "页面不在前台，未执行入口" }
                    NativeStaticShortcuts.launch(this, prepared)
                }.onSuccess {
                    pendingTestId = entry.key; pendingStaticRef = ref
                }.onFailure { clearPendingTest(); toast(it.message ?: "试运行失败") } },
                    { clearPendingTest(); toast(it.message ?: "入口验证失败") })
                render()
            }
        }
    }

    private fun saveStatic(entry: SearchEntryCatalog.Entry) {
        val ref = entry.staticRef ?: return
        if (pendingTestId != entry.key || pendingStaticRef?.fingerprint != ref.fingerprint) {
            toast("请先试运行这个静态入口"); return
        }
        writing = true; render()
        worker.execute {
            val result = runCatching { NativeStaticShortcutStore.saveConfirmed(applicationContext, ref) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                writing = false
                result.onSuccess {
                    savedStatics = it; staticReadProblem = null; clearPendingTest()
                    toast("已添加静态入口：${ref.label}；可在全部快捷方式中移除")
                }.onFailure { toast("保存失败：" + (it.message ?: "原数据未覆盖")) }
                render()
            }
        }
    }

    private fun label(value: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(3), 0, dp(5))
        }

    private fun toast(message: String) {
        if (!isFinishing && !isDestroyed)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int) =
        (resources.displayMetrics.density * value + 0.5f).toInt()
}
