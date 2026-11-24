package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.text.InputFilter
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Catalog grouping is presentation-only. Trial confirmation and source owners stay unchanged. */
class SearchCatalogActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "search-entry-catalog").apply { isDaemon = true }
    }
    private lateinit var itemsView: LinearLayout
    private lateinit var query: EditText
    private lateinit var scroll: ScrollView
    private lateinit var tabs: SearchLineTabs
    private lateinit var filterStrip: LinearLayout
    private lateinit var typeFilter: TextView
    private lateinit var originSelector: TextView
    private lateinit var shortcuts: TextView
    private lateinit var scanSummary: TextView
    private lateinit var scanProgress: android.widget.ProgressBar
    private lateinit var catalogRoot: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var previousPage: Button
    private lateinit var nextPage: Button
    private var group = SearchCompactPolicy.SEARCH
    private var categoryIndex = 0
    private var originFilter = "all"
    private var page = 0
    private var compact = false
    private val panels = SearchCompactPolicy.groups.associate { it.first to SearchCompactPolicy.Page() }
    private var pendingScroll: Int? = 0
    private var renderEpoch = 0L
    private var renderComplete = false
    private val renderFilter = Runnable { render() }
    private val rows = SearchFrameBatcher({ catalogRoot.postOnAnimation(it) }, { catalogRoot.removeCallbacks(it) })
    private var showTechnical = false
    private var viewStyle: SearchProductStyle? = null
    private val productStyle get() = viewStyle ?: SearchProductStyle(this, palette.dark, SearchDisplayOptions.peek()).also { viewStyle = it }
    private var staticScan = NativeStaticShortcuts.Scan()
    private var savedStatics = emptyList<StaticShortcutPolicy.Ref>()
    private var staticReadProblem: String? = null
    private var pendingStaticRef: StaticShortcutPolicy.Ref? = null
    private var testing = false
    private var lastScan: SearchEntryCatalog.Scan? = null
    private var discoverySnapshot: SearchEntryCatalog.Scan? = null
    private var scanningDevice = false
    private var pendingTrialEntry: SearchEntryCatalog.Entry? = null
    private var scanSignal: CancellationSignal? = null
    private var scanTask: Future<*>? = null
    private var protocolScan = NativeAppSearchDiscovery.Scan(emptyList(), false, false)
    private var catalog = emptyList<SearchEntryCatalog.Candidate>()
    private var savedRules = emptyList<NativeRouteStore.Rule>()
    private var loading = true
    private var writing = false
    private var generation = 0L
    private var pendingTestId: String? = null
    private var pendingTestQuery = ""
    private var pendingTrialJourney = SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE
    private var pendingTrialDispatched = false
    private var testResultDialog: AlertDialog? = null
    private var resumed = false
    private val palette by lazy { OmniPalette.current(this, OmniUiPreferences.peek().theme) }

    companion object {
        const val PICK_PROVIDER_PACKAGE = "catalog_picker_package"
        const val PICK_PROVIDER_CLASS = "catalog_picker_class"
        private const val PENDING_TEST = "catalog_pending_test"
        private val categories = listOf("全部", "网页搜索", "应用内部搜索", "功能直达", "打开应用")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        pendingTestId = state?.getString(PENDING_TEST)
        pendingTestQuery = state?.getString("catalog_trial_query").orEmpty()
        pendingTrialJourney = runCatching {
            SearchCatalogTrialPolicy.Journey.valueOf(state?.getString("catalog_trial_journey").orEmpty())
        }.getOrDefault(SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE)
        pendingTrialDispatched = state?.getBoolean("catalog_trial_dispatched") == true
        pendingStaticRef = state?.getString("pending_static_ref")?.let {
            runCatching { NativeStaticShortcutStore.decodeRef(it) }.getOrNull()
        }
        pendingTrialEntry = state?.getBundle("catalog_trial_entry")?.let { saved ->
            runCatching {
                SearchEntryCatalog.Entry(saved.getString("key").orEmpty(), saved.getString("title").orEmpty(),
                    saved.getString("detail").orEmpty(), "", SearchEntryCatalog.Kind.valueOf(saved.getString("kind").orEmpty()),
                    saved.getString("url").orEmpty(), saved.getString("package"), saved.getString("class"),
                    protocolEvidence = saved.getString("protocol")?.let { NativeAppSearchDiscovery.Evidence.valueOf(it) },
                    adapterId = saved.getString("adapter"), staticRef = pendingStaticRef,
                    referenceUrl = saved.getString("reference_url").orEmpty(),
                    trialHint = saved.getString("trial_hint").orEmpty())
            }.getOrNull()?.takeIf { it.key == pendingTestId && it.requiresTest }
        }
        if (pendingTestId?.startsWith("static:") == true &&
            pendingTestId != pendingStaticRef?.let { "static:" + it.key }) pendingTestId = null
        if (pendingTrialEntry == null || pendingTrialEntry?.key != pendingTestId || !pendingTrialDispatched)
            clearPendingTest()
        val legacyCategory = (state?.getInt("catalog_category") ?: intent.getIntExtra("catalog_category", 0)).coerceIn(0, categories.lastIndex)
        group = (state?.getString("catalog_group") ?: intent.getStringExtra("catalog_group"))
            .takeIf { value -> SearchCompactPolicy.groups.any { it.first == value } }
            ?: if (legacyCategory in 1..2) SearchCompactPolicy.SEARCH else SearchCompactPolicy.SHORTCUTS
        for ((id, saved) in panels) {
            saved.category = SearchCompactPolicy.validCategory(id, state?.getInt("${id}_category") ?: if (id == group) legacyCategory else 0)
            saved.origin = state?.getString("${id}_origin").orEmpty().takeIf { value ->
                SearchProductPolicy.origins.any { it.first == value }
            } ?: "all"
            saved.page = (state?.getInt("${id}_page") ?: 0).coerceAtLeast(0)
            saved.scroll = (state?.getInt("${id}_scroll") ?: 0).coerceAtLeast(0)
        }
        loadPanel()
        showTechnical = state?.getBoolean("catalog_technical") ?: false
        val style = productStyle
        catalogRoot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(style.screen) }
        catalogRoot.addView(style.heading("添加搜索与快捷入口", "先试运行，再保存到搜索；已保存入口可直接打开", { finish() }))
        val controls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), 0) }
        catalogRoot.addView(controls)
        val overview = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        scanSummary = style.label("准备读取常用与已保存入口", 11f)
        overview.addView(scanSummary, LinearLayout.LayoutParams(0, -2, 1f))
        scanButton = style.button("实验发现") {
            if (loading) cancelScan() else if (!writing && !testing) {
                if (pendingTestId != null) showTestResult(userInitiated = true) else fetch(discoverDevice = true)
            }
        }
        overview.addView(scanButton, LinearLayout.LayoutParams(dp(88), dp(48)))
        controls.addView(overview, LinearLayout.LayoutParams(-1, -2))
        scanProgress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true; visibility = View.GONE
        }
        controls.addView(scanProgress, LinearLayout.LayoutParams(-1, dp(3)))
        val initialQuery = (state?.getString("catalog_query") ?: intent.getStringExtra("catalog_query"))
            .orEmpty().filterNot(Char::isISOControl).take(200)
        query = style.input("搜索应用或功能，例如：支付宝扫码", initialQuery, 200)
        controls.addView(query, LinearLayout.LayoutParams(-1, -2))
        tabs = SearchLineTabs(this, SearchCompactPolicy.groups, ::selectGroup).apply {
            applyStyle(style, SearchDisplayOptions.peek().reduceMotion); select(group, false)
        }
        controls.addView(tabs, LinearLayout.LayoutParams(-1, dp(48)))
        filterStrip = LinearLayout(this)
        typeFilter = textAction("") { chooseType() }
        originSelector = textAction("") { chooseOrigin() }
        filterStrip.addView(typeFilter, LinearLayout.LayoutParams(0, dp(48), 1f))
        filterStrip.addView(originSelector, LinearLayout.LayoutParams(0, dp(48), 1f))
        controls.addView(filterStrip)
        shortcuts = textAction("系统快捷方式 / 应用创建器  ›") {
            AlertDialog.Builder(this).setTitle("其他发现渠道")
                .setItems(arrayOf("系统快捷方式与实际资格", "由应用选择快捷功能（高级管理）")) { _, which ->
                    startActivity(Intent(this, if (which == 0) SearchShortcutsActivity::class.java else SearchSettingsActivity::class.java))
                }.show()
        }
        controls.addView(shortcuts)
        renderFilters()
        scroll = ScrollView(this).apply { isFillViewport = false }
        itemsView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(7), dp(14), dp(20)) }
        scroll.addView(itemsView)
        val swipe = SearchSwipeHost(this) { step ->
            val current = SearchCompactPolicy.groups.indexOfFirst { it.first == group }
            val next = SearchCompactPolicy.nextIndex(current, step, SearchCompactPolicy.groups.size)
            if (next != current) selectGroup(SearchCompactPolicy.groups[next].first)
        }
        swipe.addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1))
        catalogRoot.addView(swipe, LinearLayout.LayoutParams(-1, 0, 1f))
        val pager = LinearLayout(this).apply { setPadding(dp(14), dp(5), dp(14), dp(8)) }
        previousPage = style.button("上一页") { page--; pendingScroll = 0; render() }
        nextPage = style.button("下一页") { page++; pendingScroll = 0; render() }
        pager.addView(previousPage, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        pager.addView(nextPage, LinearLayout.LayoutParams(0, -2, 1f))
        catalogRoot.addView(pager)
        catalogRoot.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val nextCompact = bottom - top - catalogRoot.paddingTop - catalogRoot.paddingBottom in 1 until dp(420)
            if (compact != nextCompact) { compact = nextCompact; renderFilters(); render() }
        }
        setContentView(catalogRoot)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            catalogRoot.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
                android.view.WindowInsets.CONSUMED
            }
        }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                panels.values.forEach { it.page = 0; it.scroll = 0 }
                page = 0; pendingScroll = 0
                renderComplete = false
                catalogRoot.removeCallbacks(renderFilter)
                catalogRoot.postOnAnimation(renderFilter)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }
    private fun textAction(title: String, action: () -> Unit): TextView = productStyle.label(title, 11f).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48); minWidth = dp(48)
        setPadding(dp(4), 0, dp(4), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }
    private fun rememberPanel() {
        panels.getValue(group).apply {
            category = categoryIndex; origin = originFilter; this.page = this@SearchCatalogActivity.page
            if (this@SearchCatalogActivity::scroll.isInitialized && renderComplete) this.scroll = this@SearchCatalogActivity.scroll.scrollY
        }
    }
    private fun loadPanel() {
        panels.getValue(group).let {
            categoryIndex = it.category; originFilter = it.origin; page = it.page; pendingScroll = it.scroll
        }
    }
    private fun selectGroup(selected: String) {
        if (selected == group || SearchCompactPolicy.groups.none { it.first == selected }) return
        rememberPanel(); group = selected; loadPanel()
        tabs.select(group); renderFilters(); render()
        // No fetch()/discover(): both pages filter the same scan snapshot, even while scanning.
    }
    private fun renderFilters() {
        typeFilter.text = "类型：${categories[categoryIndex]} ▾"
        originSelector.text = "来源：${SearchProductPolicy.origins.firstOrNull { it.first == originFilter }?.second ?: "全部"} ▾"
        shortcuts.visibility = if (group == SearchCompactPolicy.SHORTCUTS && !compact) View.VISIBLE else View.GONE
    }
    private fun chooseType() {
        val options = if (group == SearchCompactPolicy.SEARCH) listOf(0, 1, 2) else listOf(0, 3, 4)
        AlertDialog.Builder(this).setTitle("入口类型")
            .setSingleChoiceItems(options.map { categories[it] }.toTypedArray(), options.indexOf(categoryIndex)) { dialog, index ->
                categoryIndex = options[index]; page = 0; pendingScroll = 0; renderFilters(); render(); dialog.dismiss()
        }.setNegativeButton("取消", null).show()
    }
    private fun chooseOrigin() {
        val options = SearchProductPolicy.origins
        AlertDialog.Builder(this).setTitle("发现来源")
            .setSingleChoiceItems(options.map { it.second }.toTypedArray(), options.indexOfFirst { it.first == originFilter }) { dialog, index ->
                originFilter = options[index].first; page = 0; pendingScroll = 0; renderFilters(); render(); dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }
    private fun cancelScan() {
        generation++; scanSignal?.cancel(); scanTask?.cancel(true)
        loading = false; scanButton.isEnabled = !writing && !testing
        render(); toast("扫描已停止，已载入候选保留")
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        rememberPanel()
        pendingTestId?.let {
            outState.putString(PENDING_TEST, it)
            outState.putString("catalog_trial_query", pendingTestQuery)
            outState.putString("catalog_trial_journey", pendingTrialJourney.name)
            outState.putBoolean("catalog_trial_dispatched", pendingTrialDispatched)
        }
        pendingStaticRef?.let { outState.putString("pending_static_ref", NativeStaticShortcutStore.encodeRef(it)) }
        pendingTrialEntry?.let { entry ->
            outState.putBundle("catalog_trial_entry", Bundle().apply {
                putString("key", entry.key); putString("title", entry.title); putString("detail", entry.detail)
                putString("kind", entry.kind.name); putString("url", entry.urlTemplate)
                putString("package", entry.packageName); putString("class", entry.targetClass)
                putString("protocol", entry.protocolEvidence?.name); putString("adapter", entry.adapterId)
                putString("reference_url", entry.referenceUrl); putString("trial_hint", entry.trialHint)
            })
        }
        outState.putString("catalog_query", query.text.toString())
        outState.putString("catalog_group", group)
        outState.putBoolean("catalog_technical", showTechnical)
        for ((id, saved) in panels) {
            outState.putInt("${id}_category", saved.category); outState.putString("${id}_origin", saved.origin)
            outState.putInt("${id}_page", saved.page); outState.putInt("${id}_scroll", saved.scroll)
        }
    }
    override fun onResume() {
        super.onResume()
        pendingTrialJourney = pendingTrialJourney.resumed()
        resumed = true
        if (!writing) fetch()
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pendingTestId != null && pendingTrialDispatched)
            pendingTrialJourney = pendingTrialJourney.userLeaving()
    }
    override fun onPause() {
        pendingTrialJourney = pendingTrialJourney.paused()
        catalogRoot.removeCallbacks(renderFilter)
        rememberPanel(); rows.cancel(); renderEpoch++
        resumed = false
        generation++; scanSignal?.cancel(); scanTask?.cancel(true); testing = false
        super.onPause()
    }
    override fun onDestroy() {
        generation++; scanSignal?.cancel(); scanTask?.cancel(true); rows.cancel(); renderEpoch++
        // Confirmed writes survive rotation; confirmation never becomes an automatic save.
        worker.shutdown()
        testResultDialog?.setOnDismissListener(null); testResultDialog?.setOnCancelListener(null)
        testResultDialog?.dismiss(); testResultDialog = null
        super.onDestroy()
    }
    private fun fetch(discoverDevice: Boolean = false) {
        if (!resumed || writing) return
        scanSignal?.cancel(); scanTask?.cancel(true)
        val cancellation = CancellationSignal().also { scanSignal = it }
        loading = true
        scanningDevice = discoverDevice
        if (::scanButton.isInitialized) scanButton.isEnabled = true
        render()
        val current = ++generation
        val previousDiscovery = discoverySnapshot
        val pendingEntry = pendingTrialEntry
        scanTask = worker.submit {
            var discovered: SearchEntryCatalog.Scan? = null
            val outcome = runCatching {
                val rules = NativeRouteStore.loadAll(applicationContext)
                val curated = SearchEntryCatalog.curated(applicationContext, rules, cancellation)
                discovered = SearchCatalogLoadPolicy.discovery(discoverDevice) {
                    SearchEntryCatalog.discover(applicationContext, rules, cancellation)
                }
                val expanded = discovered ?: previousDiscovery
                // Turning app search off also removes the session's prior discovery projection.
                val allowApps = OmniUiPreferences.read(applicationContext).scopes.apps
                val choices = (expanded?.takeIf { allowApps } ?: curated).copy(
                    candidates = SearchEntryCatalog.mergeCurated(curated.candidates,
                        expanded?.candidates.orEmpty().takeIf { allowApps }.orEmpty(),
                        pendingEntry.takeIf { allowApps }),
                    systemBookmarks = curated.systemBookmarks)
                Triple(rules, choices,
                    runCatching { NativeStaticShortcutStore.load(applicationContext) })
            }
            ui.post {
                if (!resumed || isFinishing || isDestroyed || current != generation) return@post
                loading = false
                scanButton.isEnabled = true
                outcome.onSuccess { (rules, choices, statics) ->
                    if (discovered != null) discoverySnapshot = discovered
                    savedRules = rules
                    catalog = choices.candidates.distinctBy { it.entry.key }
                    lastScan = choices
                    protocolScan = choices.searchProtocols
                    staticScan = choices.staticShortcuts
                    staticReadProblem = statics.exceptionOrNull()?.message
                    savedStatics = statics.getOrDefault(emptyList())
                    render()
                    if (pendingTestId != null) showTestResult()
                }.onFailure { error ->
                    render()
                    itemsView.addView(label("目录读取失败：" + (error.message ?: "未知错误") +
                        "。已载入候选保留；当前配置未被覆盖。", 14f, palette.secondary), 0)
                }
            }
        }
    }
    private fun visible(candidate: SearchEntryCatalog.Candidate, keyword: String): Boolean {
        val entry = candidate.entry
        if (SearchCompactPolicy.group(entry.kind.name, entry.staticRef != null) != group) return false
        val system = candidate.action as? SearchEntryCatalog.FunctionAction.System
        if (!SearchEntryCatalog.matches(entry, keyword) &&
            (system == null || !SearchAccessPolicy.matches(keyword, listOf(system.ref.label, system.ref.owner)))) return false
        val originMatches = when (originFilter) {
            "static" -> entry.staticRef != null
            "protocol" -> entry.protocolEvidence != null
            "device" -> system != null || entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION && entry.staticRef == null && entry.urlTemplate.isEmpty()
            "builtin" -> entry.adapterId != null || entry.kind == SearchEntryCatalog.Kind.WEB ||
                (entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION && entry.urlTemplate.isNotBlank())
            "launcher" -> entry.kind == SearchEntryCatalog.Kind.APP_LAUNCH
            else -> true
        }
        if (!originMatches) return false
        return when (categoryIndex) {
            1 -> entry.kind == SearchEntryCatalog.Kind.WEB
            2 -> entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
            3 -> entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION || entry.staticRef != null
            4 -> entry.kind == SearchEntryCatalog.Kind.APP_LAUNCH
            else -> true
        }
    }
    private fun render() {
        if (!resumed || !::itemsView.isInitialized || !::query.isInitialized || !::filterStrip.isInitialized) return
        catalogRoot.removeCallbacks(renderFilter)
        val targetScroll = pendingScroll ?: if (renderComplete) scroll.scrollY else panels.getValue(group).scroll
        pendingScroll = null
        rows.cancel(); val epoch = ++renderEpoch; renderComplete = false
        itemsView.removeAllViews()
        scanProgress.visibility = if (loading) View.VISIBLE else View.GONE
        val searches = catalog.count { SearchCompactPolicy.group(it.entry.kind.name, it.entry.staticRef != null) == SearchCompactPolicy.SEARCH }
        val launches = catalog.count { it.entry.kind == SearchEntryCatalog.Kind.APP_LAUNCH }
        val functions = catalog.count { it.entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION || it.entry.staticRef != null }
        scanSummary.text = SearchCatalogLoadPolicy.summary(loading, scanningDevice, discoverySnapshot != null) +
            if (loading) "" else "\n搜索 $searches · 功能 $functions · 打开应用 $launches"
        scanButton.text = if (loading) "停止" else "实验发现"
        scanButton.isEnabled = !writing && !testing
        val note = buildString {
            if (discoverySnapshot == null) append("尚未扫描本机。点“实验发现”才枚举公开协议、静态声明和系统入口；返回本页不会自动重扫。\n")
            if (group == SearchCompactPolicy.SEARCH) {
                val count = protocolScan.endpoints.size
                append("公开应用内搜索 $count 个（不是功能直达数量）。")
                lastScan?.let {
                    append("\n可见应用 ${it.visibleLauncherApps}，其中有公开搜索证据 ${it.appsWithPublicSearchEvidence}。")
                    append("适配候选 ${it.adapterCandidates}，匹配处理器 ${it.adapterHandlers}。")
                    append("未检出不代表不支持；仅打开 App 不能据此认定关键词搜索成功。")
                    it.adapterWarning?.let { warning -> append("\n$warning") }
                }
                if (protocolScan.partial) append(" 搜索协议查询部分失败。")
                if (protocolScan.truncated) append(" 搜索协议扫描被截断。")
            } else {
                lastScan?.let { append(it.functionSummary).append("\n") }
                if (lastScan?.systemBookmarks == null && !loading)
                    append("系统快捷方式保存清单读取失败，请重试或检查清单。\n")
                append("预置功能 ${SearchEntryCatalog.appFunctions.size} 条；应用静态声明 ${staticScan.candidates.size} 条，")
                append("其中普通权限可试运行 ${staticScan.candidates.count { it.runnable }} 条。\n")
                append("可见启动入口 ${staticScan.visibleLaunchers}，声明文件 ${staticScan.metadataFiles}，异常/重复 ${staticScan.rejected}。")
                if (staticScan.truncated) append(" 扫描达到限额，结果并非全量。")
                staticScan.warnings.forEach { append("\n$it") }
                staticReadProblem?.let { append("\n静态入口保存数据读取失败；原数据未覆盖，暂不可添加：$it") }
                append("\n打开应用是一级启动入口，不是二级功能。静态声明无需助手、Launcher 或 Root；不包含在规则 JSON 导出内。")
            }
            append("\n已检测不等于已验证，已添加不代表当前可用；仅扫描当前用户资料的可见应用。")
        }
        itemsView.addView(textAction(if (showTechnical) "收起诊断  ▴" else "发现与可用性分别核验 · 诊断  ▾") {
            showTechnical = !showTechnical; render()
        })
        if (showTechnical) itemsView.addView(label(note, 12f, palette.secondary))
        if (group == SearchCompactPolicy.SEARCH) itemsView.addView(textAction("为应用配置搜索填词  ›") {
            startActivity(SearchPageSetupActivity.intent(this))
        })
        // Keep alternate discovery reachable on short screens, inside the scrollable body.
        if (compact && group == SearchCompactPolicy.SHORTCUTS) itemsView.addView(textAction("系统快捷方式 / 应用创建器  ›") { shortcuts.performClick() })
        val keyword = query.text.toString()
        val filtered = catalog.filter { visible(it, keyword) }
        val window = SearchAccessPolicy.page(filtered, page)
        if (!loading || catalog.isNotEmpty()) {
            page = window.page; panels.getValue(group).page = page
        }
        previousPage.isEnabled = page > 0 && !loading && !writing && !testing
        nextPage.isEnabled = page + 1 < window.pages && !loading && !writing && !testing
        itemsView.addView(label("匹配 ${window.total}，显示 ${window.from}–${window.to}；第 ${window.page + 1}/${window.pages} 页", 12f, palette.secondary))
        if (filtered.isEmpty()) itemsView.addView(label(if (loading) "正在读取入口目录…" else
            "此分类没有匹配入口。可切换筛选，或手动进行实验发现；未出现不等于应用不支持。", 14f, palette.secondary))
        rows.submit(window.items, bind = ::addRow, complete = {
            scroll.postOnAnimation {
                if (!resumed || isDestroyed || isFinishing || epoch != renderEpoch) return@postOnAnimation
                scroll.scrollTo(0, targetScroll); renderComplete = !loading
            }
        })
    }

    private fun addRow(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        val matching = if (candidate.action == null && entry.staticRef == null)
            SearchCatalogTrialPolicy.matchingRules(entry, savedRules) else emptyList()
        val disabled = entry.requiresTest && matching.isNotEmpty() && matching.none { it.enabled }
        val duplicate = candidate.action == null && !disabled && alreadyAdded(entry)
        val retest = duplicate && entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
        val system = candidate.action as? SearchEntryCatalog.FunctionAction.System
        val ready = !loading && !writing && !testing && (system != null ||
            ((candidate.detected || candidate.testable) && (!duplicate || retest) &&
                (entry.staticRef == null || staticReadProblem == null)))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = productStyle.glass(17)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val entryIcon = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setImageDrawable(OmniGlyph(if (entry.packageName != null) "app" else "globe", productStyle.accent))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        heading.addView(entryIcon, LinearLayout.LayoutParams(dp(39), dp(39)).apply { rightMargin = dp(10) })
        val epoch = renderEpoch
        entry.packageName?.let { pkg ->
            NativeSearchIconResolver.load(applicationContext, "app:" + pkg, pkg,
                entry.targetClass, dp(32), productStyle.accent) { bitmap ->
                if (bitmap != null && epoch == renderEpoch && entryIcon.isAttachedToWindow && !isDestroyed)
                    entryIcon.setImageDrawable(android.graphics.drawable.BitmapDrawable(resources, bitmap))
            }
        }
        heading.addView(label(entry.title, 13f, palette.text), LinearLayout.LayoutParams(0, -2, 1f))
        val action = productStyle.button("", primary = true) {}.apply {
            text = when {
                system != null -> when {
                    lastScan?.systemBookmarks == null -> "打开"
                    system.ref in lastScan?.systemBookmarks.orEmpty() -> "打开 / 已保存"
                    else -> "打开 / 添加"
                }
                candidate.action is SearchEntryCatalog.FunctionAction.Choose -> "选择功能"
                candidate.action is SearchEntryCatalog.FunctionAction.Open -> "打开"
                candidate.action is SearchEntryCatalog.FunctionAction.Public -> "打开 / 添加"
                disabled -> "试运行 / 启用"
                retest -> "复测"
                duplicate -> "已添加"
                candidate.testable && entry.requiresTest -> "试运行"
                !candidate.detected -> "不可添加"
                entry.staticRef != null && savedStatics.any { it.key == entry.staticRef.key } -> "重新验证"
                entry.requiresTest -> "试运行"
                else -> "添加"
            }
            textSize = 12f; isEnabled = ready
            setOnClickListener { activate(candidate) }
        }
        heading.addView(action, LinearLayout.LayoutParams(dp(88), dp(48)))
        card.addView(heading)
        card.addView(label(if (system != null) {
            if (entry.staticRef == null) "设备功能 · 系统快捷方式" else "设备功能 · 系统快捷方式 / 静态声明"
        } else if (entry.staticRef != null) "应用安装包 · 静态声明" else when (entry.kind) {
            SearchEntryCatalog.Kind.APP_SEARCH -> if (entry.adapterId == null) "应用内部搜索 · 公开搜索协议" else "应用内部搜索 · 适配候选"
            SearchEntryCatalog.Kind.APP_LAUNCH -> "打开应用 · 不是二级功能"
            SearchEntryCatalog.Kind.WEB -> "网页搜索 · 适配规则库"
            SearchEntryCatalog.Kind.APP_FUNCTION -> if (entry.urlTemplate.isNotBlank()) "功能直达 · 社区方案" else "功能直达 · 本机入口"
        }, 10f, palette.secondary))
        card.addView(label(if (candidate.saved || duplicate ||
            (system != null && system.ref in lastScan?.systemBookmarks.orEmpty()))
            "已保存 · 当前可用性在打开时核验" else if (entry.requiresTest) "未验证 · 需试运行后确认" else "未添加", 11f, palette.secondary))
        card.addView(label(entry.detail + " · " + candidate.explanation, 12f, palette.secondary))
        if (entry.referenceUrl.startsWith("https://")) card.addView(textAction("查看方案来源 ↗") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.referenceUrl))) }
                .onFailure { toast("无法打开方案说明，请稍后重试") }
        })
        if (system != null && system.ref.label != entry.title)
            card.addView(label("系统快捷方式：" + system.ref.label, 12f, palette.secondary))
        if (showTechnical && entry.packageName != null) card.addView(label(entry.packageName, 11f, palette.muted))
        card.setOnClickListener { if (ready) activate(candidate) }
        itemsView.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun activate(candidate: SearchEntryCatalog.Candidate) {
        if (!resumed || loading || writing || testing) return
        when (val action = candidate.action) {
            is SearchEntryCatalog.FunctionAction.Choose -> {
                val selection = Intent().putExtra(PICK_PROVIDER_PACKAGE, action.provider.packageName)
                    .putExtra(PICK_PROVIDER_CLASS, action.provider.className)
                if (callingActivity?.className == SearchSettingsActivity::class.java.name) {
                    setResult(RESULT_OK, selection)
                    finish()
                } else {
                    startActivity(selection.setClass(this, SearchSettingsActivity::class.java))
                }
            }
            is SearchEntryCatalog.FunctionAction.Open -> {
                val epoch = generation
                NativeStaticShortcutStore.openAsync(this, action.item, { resumed && generation == epoch }) { result ->
                    result.onFailure { toast("功能入口未能打开：" + (it.message ?: "请重新扫描")) }
                }
            }
            is SearchEntryCatalog.FunctionAction.System -> systemOptions(candidate, action.ref)
            is SearchEntryCatalog.FunctionAction.Public -> publicActionOptions(action.target)
            null -> if (candidate.entry.requiresTest) explainTest(candidate) else save(candidate)
        }
    }

    private fun systemOptions(candidate: SearchEntryCatalog.Candidate, ref: NativeSystemShortcutStore.Ref) {
        val saved = lastScan?.systemBookmarks
        val options = mutableListOf("通过系统打开" to {
            if (ref in saved.orEmpty()) {
                val epoch = generation
                NativeSystemShortcutStore.openAsync(this, ref, { resumed && generation == epoch }) { result ->
                    result.onFailure { toast(it.message ?: "系统快捷方式已不可用") }
                }
            } else runCatching { NativeShortcutSearch.open(this, ref.owner, ref.id) }
                .onFailure { toast(it.message ?: "系统快捷方式已不可用") }
            Unit
        })
        if (saved != null && ref !in saved) {
            val label = if (saved.any { it.key == ref.key }) "更新清单名称" else "添加到清单"
            options += label to { saveSystem(ref) }
        }
        if (candidate.entry.staticRef != null && candidate.detected && staticReadProblem == null)
            options += "试运行静态声明" to { explainTest(candidate) }
        AlertDialog.Builder(this).setTitle(ref.label)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton("取消", null).show()
    }

    private fun saveSystem(ref: NativeSystemShortcutStore.Ref) {
        if (!resumed || writing || loading || testing) return
        writing = true
        render()
        worker.execute {
            val result = runCatching { NativeSystemShortcutStore.save(applicationContext, ref) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                writing = false
                result.onSuccess { toast("已添加到清单") }.onFailure { toast(it.message ?: "保存失败") }
                fetch()
            }
        }
    }

    private fun publicActionOptions(target: SearchPublicAppActions.Entry) {
        AlertDialog.Builder(this)
            .setTitle(target.appLabel + " · " + target.label)
            .setItems(arrayOf("打开", "添加到搜索")) { _, which ->
                if (which == 0) {
                    runCatching { SearchPublicAppActions.open(this, target) }
                        .onFailure { toast("功能入口未能打开：" + (it.message ?: "请重新扫描")) }
                } else if (!loading && !writing) {
                    writing = true
                    render()
                    worker.execute {
                        val saved = runCatching { SearchPublicAppActions.save(applicationContext, target) }
                        ui.post {
                            if (isFinishing || isDestroyed) return@post
                            writing = false
                            saved.onSuccess {
                                toast("已添加到搜索")
                                fetch()
                            }.onFailure {
                                toast("添加失败：" + (it.message ?: "请重新扫描"))
                                render()
                            }
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun save(candidate: SearchEntryCatalog.Candidate) {
        if (loading || writing || !candidate.detected) return
        val entry = candidate.entry
        if (entry.requiresTest) return // Only explicit post-test confirmation can save.
        saveValidated(entry)
    }

    private fun saveValidated(entry: SearchEntryCatalog.Entry, confirmedDisabledId: String? = null) {
        if (loading || writing || testing) return
        if (entry.staticRef != null) { saveStatic(entry); return }
        if (entry.requiresTest && (pendingTestId != entry.key || !matchesTrial(entry))) {
            toast("入口已变化，请重新试运行")
            return
        }
        writing = true
        render()
        worker.execute {
            var action = SearchCatalogTrialPolicy.SaveAction.ADDED
            val outcome = runCatching {
                when (entry.kind) {
                    SearchEntryCatalog.Kind.WEB -> Unit
                    SearchEntryCatalog.Kind.APP_SEARCH -> {
                        if (entry.adapterId != null) {
                            SearchAppAdapterRegistry.requireCurrentSpec(applicationContext,
                                entry.adapterId, entry.packageName.orEmpty(), entry.urlTemplate)
                        } else require(
                            NativeAppSearchDiscovery.isAvailable(applicationContext,
                                entry.packageName.orEmpty(), entry.targetClass.orEmpty())
                        ) { "目标应用已取消公开搜索协议，请重新扫描" }
                    }
                    SearchEntryCatalog.Kind.APP_FUNCTION ->
                        SearchCatalogTrialPolicy.requireCurrentFunction(entry)
                    SearchEntryCatalog.Kind.APP_LAUNCH -> require(
                        SearchEntryCatalog.installedLaunchers(applicationContext).any {
                            it.packageName == entry.packageName && it.targetClass == entry.targetClass
                        }
                    ) { "目标应用启动入口已失效" }
                }
                // The append owns one store lock from re-read through commit.
                NativeRouteStore.update(applicationContext) { latest ->
                    SearchCatalogTrialPolicy.save(entry, latest, confirmedDisabledId).also {
                        action = it.action
                    }.rules
                }
            }
            val refreshed = if (outcome.isFailure)
                runCatching { NativeRouteStore.loadAll(applicationContext) }.getOrNull() else null
            ui.post {
                if (isFinishing || isDestroyed) return@post
                writing = false
                outcome.onSuccess { updated ->
                    savedRules = updated
                    if (pendingTestId == entry.key) clearPendingTest()
                    toast(when (action) {
                        SearchCatalogTrialPolicy.SaveAction.ADDED -> "已添加："
                        SearchCatalogTrialPolicy.SaveAction.REENABLED -> "已重新启用："
                        SearchCatalogTrialPolicy.SaveAction.EXISTING -> "此入口已保存："
                    } + entry.title)
                    if (resumed) fetch() else render()
                }.onFailure { error ->
                    if (refreshed != null) savedRules = refreshed
                    toast("添加失败：" + (error.message ?: "请稍后再试")); render()
                    if (pendingTestId != null) showTestResult()
                }
            }
        }
    }

    private fun explainTest(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        if (!resumed || loading || writing || testing || (!candidate.detected && !candidate.testable) ||
            !entry.requiresTest) return
        if (pendingTestId != null) {
            showTestResult(userInitiated = true)
            return
        }
        if (entry.staticRef != null) {
            AlertDialog.Builder(this).setTitle("试运行 " + entry.title)
                .setMessage("将按应用的静态声明打开页面。返回后确认功能正确才会保存。")
                .setPositiveButton("打开目标 App") { _, _ -> launchStaticTrial(entry) }
                .setNegativeButton("取消", null).show()
            return
        }
        val isSearch = entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
        val dialog = AlertDialog.Builder(this).setTitle("试运行 " + entry.title)
        val input = if (isSearch) EditText(this).apply {
            hint = "输入一个容易辨认的关键词"
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(120))
            setText("咖啡")
            selectAll()
        } else null
        if (input != null) {
            dialog.setMessage("输入平时会搜的词。打开目标 App 后，请查看显示的结果是否对应这个词。")
            dialog.setView(LinearLayout(this).apply {
                setPadding(dp(24), dp(8), dp(24), 0)
                addView(input, LinearLayout.LayoutParams(-1, -2))
            })
        } else dialog.setMessage("请在目标 App 确认是否进入了正确的功能页面。" +
            entry.trialHint.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty())
        val trial = dialog.setPositiveButton("打开目标 App", null)
            .setNegativeButton("取消", null).create()
        trial.setOnShowListener {
            trial.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val term = input?.text?.toString()?.trim().orEmpty()
                if (input != null && term.isEmpty()) {
                    input.error = "请输入关键词"
                    return@setOnClickListener
                }
                try {
                    if (!isSearch) SearchCatalogTrialPolicy.requireCurrentFunction(entry)
                    beginTrial(entry, term)
                    val rule = SearchEntryCatalog.toRule(entry)
                    val route = NativeRouteStore.resolve(term, rule, listOf(rule), honorAlias = false)
                    NativeRouteDispatch.execute(this, route) {
                        throw IllegalStateException("试运行必须在指定 App 中打开")
                    }
                    pendingTrialDispatched = true
                    trial.dismiss()
                } catch (error: RuntimeException) {
                    clearPendingTest()
                    toast("无法打开此入口：" + (error.message ?: "目标不可用"))
                }
            }
        }
        trial.show()
    }

    private fun showTestResult(userInitiated: Boolean = false) {
        val key = pendingTestId ?: return
        if (!resumed || loading || writing || isFinishing || isDestroyed || testResultDialog?.isShowing == true) return
        if (!pendingTrialDispatched || pendingTrialJourney != SearchCatalogTrialPolicy.Journey.RETURNED) {
            if (userInitiated) {
                val waiting = AlertDialog.Builder(this).setTitle("尚未完成试运行")
                    .setMessage("还没有记录到离开本页后返回。请在目标 App 核对页面；如果没有成功切换，可取消本次试运行后重试。")
                    .setPositiveButton("继续等待", null)
                    .setNegativeButton("取消本次") { _, _ -> clearPendingTest(); render() }
                    .create()
                testResultDialog = waiting
                waiting.setOnDismissListener { if (testResultDialog === waiting) testResultDialog = null }
                waiting.show()
            }
            return
        }
        val candidate = catalog.firstOrNull { it.entry.key == key }
        if (candidate == null) {
            clearPendingTest()
            toast("试运行入口已消失，请重新扫描")
            return
        }
        val staticRef = pendingStaticRef
        if (key.startsWith("static:") && (staticRef == null || candidate.entry.staticRef?.fingerprint != staticRef.fingerprint)) {
            clearPendingTest(); toast("入口在试运行期间发生变化，请重新验证"); return
        }
        if (!matchesTrial(candidate.entry)) {
            clearPendingTest()
            toast("入口在试运行期间发生变化，请重新验证")
            return
        }
        val matches = if (candidate.entry.staticRef == null)
            SearchCatalogTrialPolicy.matchingRules(candidate.entry, savedRules) else emptyList()
        val duplicate = if (candidate.entry.staticRef == null) matches.any { it.enabled }
            else alreadyAdded(candidate.entry)
        val disabled = matches.singleOrNull { !it.enabled }.takeIf { !duplicate && matches.size == 1 }
        if (!duplicate && matches.size > 1) {
            clearPendingTest()
            toast("存在多个已停用的同目标规则，请在来源管理中选择要启用的规则")
            return
        }
        val confirmationMessage = when {
            candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH ->
                "目标 App 是否真正展示了关键词“" + pendingTestQuery + "”的搜索结果？\n" +
                    "只打开 App 首页、空搜索框或浏览器，都请选择“未显示结果”。"
            duplicate -> "这个功能入口已经添加。"
            else -> "刚才的“" + candidate.entry.title +
                "”是否实际进入了正确的功能页面？\n" +
                "只确认打开成功后才会加入 Search。"
        } + candidate.entry.trialHint.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty() +
            if (disabled != null) "\n确认后将重新启用“${disabled.name}”，保留原名称、别名和显示设置。" else ""
        val builder = AlertDialog.Builder(this)
            .setTitle(if (candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                "核对搜索结果" else "确认功能入口")
            .setMessage(confirmationMessage)
            .setPositiveButton(when {
                duplicate -> "已确认"
                disabled != null -> "正常，重新启用"
                else -> "正常，添加"
            }) { _, _ ->
                if (duplicate) clearPendingTest() else saveValidated(candidate.entry, disabled?.id)
            }
        if (!duplicate || candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
            builder.setNegativeButton(if (candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                "未显示结果" else "未正常打开") { _, _ ->
                clearPendingTest()
                if (duplicate) offerDisableFailedSource(candidate.entry)
            }
        val dialog = builder.create()
        testResultDialog = dialog
        dialog.setOnCancelListener { clearPendingTest() }
        dialog.setOnDismissListener { if (testResultDialog === dialog) testResultDialog = null }
        dialog.show()
    }

    private fun offerDisableFailedSource(entry: SearchEntryCatalog.Entry) {
        val rule = savedRules.singleOrNull { it.enabled && SearchEntryCatalog.alreadyAdded(entry, listOf(it)) }
        if (rule == null) {
            toast("可在来源管理中查看已添加的规则")
            return
        }
        AlertDialog.Builder(this).setTitle("停用这个搜索来源？")
            .setMessage("“" + rule.name + "”没有显示对应结果。停用后会从搜索栏移除，随时可以在来源管理中重新启用。")
            .setNegativeButton("保留", null)
            .setPositiveButton("停用来源") { _, _ ->
                writing = true
                render()
                worker.execute {
                    val outcome = runCatching {
                        NativeRouteStore.update(applicationContext) { current ->
                            require(current.firstOrNull { it.id == rule.id } == rule) {
                                "规则已修改，请重新扫描"
                            }
                            current.map { if (it.id == rule.id) it.copy(enabled = false) else it }
                        }
                    }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        writing = false
                        outcome.onSuccess { savedRules = it; toast("已停用来源") }
                            .onFailure { toast(it.message ?: "停用失败，请重新扫描") }
                        render()
                    }
                }
            }.show()
    }

    private fun alreadyAdded(entry: SearchEntryCatalog.Entry): Boolean {
        val ref = entry.staticRef ?: return SearchEntryCatalog.alreadyAdded(entry, savedRules)
        return savedStatics.any { it.key == ref.key && it.fingerprint == ref.fingerprint }
    }
    private fun matchesTrial(entry: SearchEntryCatalog.Entry): Boolean =
        SearchCatalogTrialPolicy.canConfirm(pendingTrialEntry, entry, pendingTestQuery,
            pendingTrialJourney, pendingTrialDispatched)

    private fun beginTrial(entry: SearchEntryCatalog.Entry, term: String = "") {
        pendingTestId = entry.key
        pendingTrialEntry = entry
        pendingStaticRef = entry.staticRef
        pendingTestQuery = term
        pendingTrialJourney = SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE
        pendingTrialDispatched = false
    }

    private fun clearPendingTest() {
        pendingTestId = null
        pendingTrialEntry = null
        pendingStaticRef = null
        pendingTestQuery = ""
        pendingTrialJourney = SearchCatalogTrialPolicy.Journey.WAITING_FOR_LEAVE
        pendingTrialDispatched = false
    }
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
                    beginTrial(entry)
                    NativeStaticShortcuts.launch(this, prepared, resumed && generation == epoch)
                }.onSuccess {
                    pendingTrialDispatched = true
                }.onFailure { clearPendingTest(); toast(it.message ?: "试运行失败") } },
                    { clearPendingTest(); toast(it.message ?: "入口验证失败") })
                render()
            }
        }
    }
    private fun saveStatic(entry: SearchEntryCatalog.Entry) {
        val ref = entry.staticRef ?: return
        if (pendingTestId != entry.key || pendingStaticRef?.fingerprint != ref.fingerprint || !matchesTrial(entry)) {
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
    private fun label(value: String, size: Float, color: Int): TextView = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(3), 0, dp(5))
    }
    private fun toast(message: String) {
        if (!isFinishing && !isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value + 0.5f).toInt()
}
