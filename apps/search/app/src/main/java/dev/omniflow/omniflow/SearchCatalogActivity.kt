package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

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
    private lateinit var category: Spinner
    private val categoryChips = mutableListOf<TextView>()
    private lateinit var scanButton: Button
    private var protocolScan = NativeAppSearchDiscovery.Scan(emptyList(), false, false)
    private var adapterCount = 0
    private var adapterHandlerCount = 0
    private var visibleLauncherApps = 0
    private var appsWithPublicSearchEvidence = 0
    private var adapterWarning: String? = null
    private var functionSummary = ""
    private var catalog = emptyList<SearchEntryCatalog.Candidate>()
    private var savedRules = emptyList<NativeRouteStore.Rule>()
    private var loading = true
    private var writing = false
    private var generation = 0L
    private var pendingTestId: String? = null
    private var pendingTestQuery = ""
    private var pendingTestTemplate = ""
    private var testResultDialog: AlertDialog? = null
    private var resumed = false
    private lateinit var glassWindow: SearchGlassPageWindow
    private var pendingFilter: Runnable? = null
    private var visibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
    private var selectedCategory = 0
    private val palette by lazy {
        OmniPalette.current(this, OmniUiPreferences.peek().theme)
    }

    companion object {
        const val PICK_PROVIDER_PACKAGE = "catalog_picker_package"
        const val PICK_PROVIDER_CLASS = "catalog_picker_class"
        private const val PENDING_TEST = "catalog_pending_test"
        private const val PENDING_QUERY = "catalog_pending_query"
        private const val PENDING_TEMPLATE = "catalog_pending_template"
        private const val FILTER_QUERY = "catalog_filter_query"
        private const val FILTER_CATEGORY = "catalog_filter_category"
        private const val FILTER_LIMIT = "catalog_filter_limit"
        private val categories = listOf("全部", "网页搜索", "应用内部搜索", "App 功能直达", "已安装应用")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        glassWindow = SearchGlassPageWindow(this) { palette }
        glassWindow.attach()
        pendingTestId = state?.getString(PENDING_TEST)
        pendingTestQuery = state?.getString(PENDING_QUERY).orEmpty()
        pendingTestTemplate = state?.getString(PENDING_TEMPLATE).orEmpty()
        selectedCategory = (state?.getInt(FILTER_CATEGORY,
            intent.getIntExtra("catalog_category", 0)) ?: intent.getIntExtra(
                "catalog_category", 0)).coerceIn(0, categories.lastIndex)
        visibleLimit = (state?.getInt(FILTER_LIMIT, SearchSourcePagePolicy.CHUNK_SIZE)
            ?: SearchSourcePagePolicy.CHUNK_SIZE).coerceIn(
                SearchSourcePagePolicy.CHUNK_SIZE,
                SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
            setBackgroundColor(Color.TRANSPARENT)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        header.addView(OmniNativeUi.iconButton(this, "back", "返回来源管理", palette) {
            finish()
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(4) })
        header.addView(label("入口目录", 22f, palette.text).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        root.addView(label("自动扫描公开的应用内搜索协议；仅搜索声明，不读取目标 App 数据。",
            12f, palette.secondary).apply { setPadding(dp(2), 0, dp(2), dp(16)) })
        query = EditText(this).apply {
            hint = "搜索名称、App、功能或关键词"
            setSingleLine(true)
            textSize = 16f
            minimumHeight = dp(54)
            filters = arrayOf(InputFilter.LengthFilter(120))
            OmniNativeUi.styleGlassInput(this@SearchCatalogActivity, this, palette)
            setText(state?.getString(FILTER_QUERY)?.take(120).orEmpty())
        }
        root.addView(query, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
        category = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@SearchCatalogActivity,
                android.R.layout.simple_spinner_dropdown_item, categories) {
                override fun getView(position: Int, convertView: View?,
                    parent: android.view.ViewGroup): View {
                    return super.getView(position, convertView, parent).also {
                        (it as? TextView)?.setTextColor(palette.text)
                    }
                }
                override fun getDropDownView(position: Int, convertView: View?,
                    parent: android.view.ViewGroup): View {
                    return super.getDropDownView(position, convertView, parent).also {
                        (it as? TextView)?.setTextColor(palette.text)
                        it.setBackgroundColor(palette.panel)
                    }
                }
            }
            background = OmniNativeUi.glassBackground(this@SearchCatalogActivity,
                palette, 14, false)
        }
        category.setSelection(selectedCategory)
        // Keep the existing Spinner as an internal accessibility/category adapter,
        // but present the same horizontally-scrolling chips as the Search Demo.
        category.visibility = View.GONE
        root.addView(category, LinearLayout.LayoutParams(-1, 0))
        val chipScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val chipStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        categories.forEachIndexed { index, label ->
            val chip = TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = "入口目录筛选：" + label
                setOnClickListener {
                    if (selectedCategory != index) {
                        selectedCategory = index
                        category.setSelection(index)
                        visibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
                        pendingFilter?.let(ui::removeCallbacks)
                        pendingFilter = null
                        refreshCategoryChips()
                        render()
                    }
                }
            }
            categoryChips.add(chip)
            chipStrip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            })
        }
        chipScroll.addView(chipStrip)
        root.addView(chipScroll, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
        refreshCategoryChips()
        scanButton = Button(this).apply {
            text = "重新扫描本机入口"
            textSize = 14f
            OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { if (!loading && !writing) fetch() }
        }
        root.addView(scanButton, LinearLayout.LayoutParams(-1, -2))
        // The whole page scrolls so headers and filters cannot consume all
        // available height in split-screen, with the IME or at large font sizes.
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        itemsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
        }
        root.addView(itemsView, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(root)
        setContentView(scroll)
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                visibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
                pendingFilter?.let(ui::removeCallbacks)
                val job = Runnable { if (!isFinishing && !isDestroyed) render() }
                pendingFilter = job
                ui.postDelayed(job, 140L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        category.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?,
                                        position: Int, id: Long) {
                if (selectedCategory == position) return
                selectedCategory = position
                refreshCategoryChips()
                visibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
                pendingFilter?.let(ui::removeCallbacks)
                pendingFilter = null
                render()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        fetch()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingTestId?.let {
            outState.putString(PENDING_TEST, it)
            outState.putString(PENDING_QUERY, pendingTestQuery)
            outState.putString(PENDING_TEMPLATE, pendingTestTemplate)
        }
        outState.putString(FILTER_QUERY, query.text.toString().take(120))
        outState.putInt(FILTER_CATEGORY, selectedCategory)
        outState.putInt(FILTER_LIMIT, visibleLimit)
    }

    override fun onResume() {
        super.onResume()
        glassWindow.refresh() // Reapply status/nav icon contrast after the window attaches.
        resumed = true
        if (!loading && systemAccessRevoked(catalog)) {
            fetch()
            return
        }
        if (!loading && pendingTestId != null) ui.post { showTestResult() }
    }

    private fun systemAccessRevoked(choices: List<SearchEntryCatalog.Candidate>) =
        choices.any { (it.action as? SearchEntryCatalog.FunctionAction.Open)?.item?.kind == "shortcut" } &&
            !NativeShortcutSearch.hasHostAccess(this)

    private fun refreshCategoryChips() {
        categoryChips.forEachIndexed { index, chip ->
            val active = index == selectedCategory
            chip.setTextColor(if (active) palette.accent else palette.secondary)
            chip.background = OmniNativeUi.background(this,
                if (active) palette.accentSoft else palette.glass, 16,
                if (active) palette.strongLine else palette.line)
            chip.foreground = OmniNativeUi.touchFeedback(this, palette, 16)
            chip.isSelected = active
        }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        generation++
        pendingFilter?.let(ui::removeCallbacks)
        pendingFilter = null
        categoryChips.clear()
        // Confirmed writes continue across rotation; pending confirmation is
        // restored separately and never triggers an automatic save.
        worker.shutdown()
        testResultDialog?.setOnDismissListener(null)
        testResultDialog?.setOnCancelListener(null)
        testResultDialog?.dismiss()
        testResultDialog = null
        glassWindow.detach()
        super.onDestroy()
    }

    private fun fetch() {
        loading = true
        if (::scanButton.isInitialized) scanButton.isEnabled = false
        render()
        val current = ++generation
        worker.execute {
            val outcome = runCatching {
                val rules = NativeRouteStore.loadAll(applicationContext)
                Pair(rules, SearchEntryCatalog.discover(applicationContext, rules))
            }
            ui.post {
                if (isFinishing || isDestroyed || current != generation) return@post
                loading = false
                scanButton.isEnabled = true
                outcome.onSuccess { (rules, choices) ->
                    if (resumed && systemAccessRevoked(choices.candidates)) {
                        fetch()
                        return@onSuccess
                    }
                    savedRules = rules
                    catalog = choices.candidates
                    functionSummary = choices.functionSummary
                    protocolScan = choices.searchProtocols
                    adapterCount = choices.adapterCandidates
                    adapterHandlerCount = choices.adapterHandlers
                    visibleLauncherApps = choices.visibleLauncherApps
                    appsWithPublicSearchEvidence = choices.appsWithPublicSearchEvidence
                    adapterWarning = choices.adapterWarning
                    render()
                    if (pendingTestId != null) showTestResult()
                }.onFailure { error ->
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
        return when (selectedCategory) {
            1 -> entry.kind == SearchEntryCatalog.Kind.WEB
            2 -> entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
            3 -> entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION
            4 -> entry.kind == SearchEntryCatalog.Kind.APP_LAUNCH
            else -> true
        }
    }

    private fun render() {
        if (!::itemsView.isInitialized || !::query.isInitialized ||
            !::category.isInitialized) return
        itemsView.removeAllViews()
        if (loading) {
            itemsView.addView(label("正在读取入口目录和本机应用…", 14f, palette.secondary))
            return
        }
        val count = catalog.count { it.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH }
        val note = buildString {
            append("目录列出 ")
            append(count)
            append(" 个应用搜索候选。公开协议与链接模板均需试运行确认；未出现不代表不支持。")
            if (protocolScan.partial) append(" 部分系统查询失败，结果可能不完整。")
            if (protocolScan.truncated) append(" 仅显示前 120 个已排序入口。")
            append(" 适配规则候选 ")
            append(adapterCount)
            append(" 条；目标 App 可见处理入口 ")
            append(adapterHandlerCount)
            append(" 条，均需用户试运行确认，不能据此认定关键词搜索成功。")
            append(" 可见可启动 App ")
            append(visibleLauncherApps)
            append(" 个，其中 ")
            append(appsWithPublicSearchEvidence)
            append(" 个有公开搜索证据。其余仅表示本次未发现，不能认定不支持。")
        }
        val scanSummary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(72)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.background(this@SearchCatalogActivity, palette.wash, 16)
            foreground = OmniNativeUi.touchFeedback(this@SearchCatalogActivity, palette, 16)
            isFocusable = true
            setOnClickListener {
                AlertDialog.Builder(this@SearchCatalogActivity)
                    .setTitle("扫描详情").setMessage(note)
                    .setPositiveButton("关闭", null).show()
            }
        }
        val summaryHeading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summaryHeading.addView(label("应用搜索候选 · " + count, 16f, palette.text).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        summaryHeading.addView(ImageView(this).apply {
            setImageDrawable(OmniGlyph("forward", palette.secondary))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { leftMargin = dp(8) })
        scanSummary.addView(summaryHeading)
        scanSummary.addView(label("需试运行确认 · 点击查看扫描详情", 12f, palette.secondary))
        if (protocolScan.partial || protocolScan.truncated) {
            scanSummary.addView(label(buildString {
                if (protocolScan.partial) append("部分查询失败，结果可能不完整。")
                if (protocolScan.truncated) append("结果已达到显示上限。")
            }, 12f, palette.secondary))
        }
        val summary = if (selectedCategory == 3) label(functionSummary, 13f, palette.secondary).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.background(this@SearchCatalogActivity, palette.wash, 16)
        } else scanSummary
        itemsView.addView(summary, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        })
        adapterWarning?.let {
            itemsView.addView(label(it, 12f, palette.secondary))
        }
        val filtered = catalog.filter { visible(it.entry) }
        if (filtered.isEmpty()) {
            itemsView.addView(label("没有匹配的候选。部分 App 未公开创建或跳转接口；" +
                "可返回设置使用“从应用选择快捷方式”或高级手动添加。",
                14f, palette.secondary))
            return
        }
        val shown = SearchSourcePagePolicy.count(visibleLimit, filtered.size,
            SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES)
        filtered.take(shown).forEach(::addRow)
        if (shown < filtered.size && shown < SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES) {
            val more = Button(this).apply {
                text = "继续显示（已显示 " + shown + " / " + filtered.size + "）"
                textSize = 14f
                OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette)
                setOnClickListener {
                    visibleLimit = SearchSourcePagePolicy.next(visibleLimit, filtered.size,
                        SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES)
                    render()
                }
            }
            itemsView.addView(more, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(9)
            })
        } else if (shown < filtered.size) itemsView.addView(label(
            "已达单次显示上限，可输入应用名或功能名缩小范围。", 12f, palette.secondary))
    }

    private fun addRow(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        val duplicate = candidate.action == null && SearchEntryCatalog.alreadyAdded(entry, savedRules)
        val retest = duplicate && entry.kind == SearchEntryCatalog.Kind.APP_SEARCH
        val ready = (candidate.detected || candidate.testable) &&
            (!duplicate || retest) && !writing
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OmniNativeUi.glassBackground(this@SearchCatalogActivity,
                palette, 20, false)
            foreground = OmniNativeUi.touchFeedback(this@SearchCatalogActivity, palette, 20)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val glyph = when (entry.kind) {
            SearchEntryCatalog.Kind.WEB -> "search"
            SearchEntryCatalog.Kind.APP_SEARCH -> "search"
            SearchEntryCatalog.Kind.APP_FUNCTION -> "shortcut"
            SearchEntryCatalog.Kind.APP_LAUNCH -> "app"
        }
        heading.addView(ImageView(this).apply {
            setImageDrawable(OmniGlyph(glyph, palette.accent))
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = OmniNativeUi.background(this@SearchCatalogActivity, palette.wash, 13)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
        heading.addView(label(entry.title, 16f, palette.text).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        val action = Button(this).apply {
            text = when {
                candidate.action is SearchEntryCatalog.FunctionAction.Choose -> "选择功能"
                candidate.action is SearchEntryCatalog.FunctionAction.Open -> "打开"
                candidate.action is SearchEntryCatalog.FunctionAction.Public -> "打开 / 添加"
                retest -> "复测"
                duplicate -> "已添加"
                entry.requiresTest && candidate.testable -> "试运行"
                !candidate.detected -> "不可添加"
                entry.requiresTest -> "试运行"
                else -> "添加"
            }
            textSize = 14f
            OmniNativeUi.styleGlassButton(this@SearchCatalogActivity, this, palette)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            isEnabled = ready
            setOnClickListener {
                activate(candidate)
            }
        }
        heading.addView(action, LinearLayout.LayoutParams(dp(92), -2))
        card.addView(heading)
        card.addView(label(entry.detail + " · " + candidate.explanation,
            12f, palette.secondary))
        if (entry.packageName != null)
            card.addView(label(entry.packageName, 12f, palette.muted))
        card.setOnClickListener {
            if (ready) {
                activate(candidate)
            }
        }
        card.isClickable = ready
        card.isFocusable = ready
        itemsView.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
    }

    private fun activate(candidate: SearchEntryCatalog.Candidate) {
        if (loading || writing) return
        when (val action = candidate.action) {
            is SearchEntryCatalog.FunctionAction.Choose -> {
                setResult(RESULT_OK, Intent().putExtra(PICK_PROVIDER_PACKAGE, action.provider.packageName)
                    .putExtra(PICK_PROVIDER_CLASS, action.provider.className))
                finish()
            }
            is SearchEntryCatalog.FunctionAction.Open ->
                NativeLocalSearch.openAsync(this, action.item) { result ->
                    result.onFailure { toast("功能入口未能打开：" + (it.message ?: "请重新扫描")) }
                }
            is SearchEntryCatalog.FunctionAction.Public -> publicActionOptions(action.target)
            null -> if (candidate.entry.requiresTest) explainTest(candidate) else save(candidate)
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

    private fun saveValidated(entry: SearchEntryCatalog.Entry) {
        if (loading || writing) return
        if (entry.requiresTest && (pendingTestId != entry.key || pendingTestTemplate != entry.urlTemplate)) {
            toast("请先试运行并确认实际应用内搜索结果")
            return
        }
        writing = true
        render()
        worker.execute {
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
        if (loading || writing || (!candidate.detected && !candidate.testable) ||
            !entry.requiresTest) return
        if (pendingTestId != null) {
            showTestResult()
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
        } else dialog.setMessage("请在目标 App 确认是否进入了正确的功能页面。")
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
                    if (isSearch) {
                        val rule = SearchEntryCatalog.toRule(entry)
                        val route = NativeRouteStore.resolve(term, rule, listOf(rule), honorAlias = false)
                        NativeRouteDispatch.execute(this, route) {
                            throw IllegalStateException("应用搜索必须在指定 App 中打开")
                        }
                    } else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(entry.urlTemplate))
                        .setPackage(entry.packageName))
                    pendingTestId = entry.key
                    pendingTestQuery = term
                    pendingTestTemplate = entry.urlTemplate
                    trial.dismiss()
                } catch (error: RuntimeException) {
                    toast("无法打开此入口：" + (error.message ?: "目标不可用"))
                }
            }
        }
        trial.show()
    }

    private fun showTestResult() {
        val key = pendingTestId ?: return
        if (!resumed || loading || writing || isFinishing || isDestroyed ||
            testResultDialog?.isShowing == true) return
        val candidate = catalog.firstOrNull { it.entry.key == key }
        if (candidate == null || candidate.entry.urlTemplate != pendingTestTemplate ||
            (candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH && pendingTestQuery.isBlank())) {
            pendingTestId = null
            toast("入口已变化，请重新试运行")
            return
        }
        val duplicate = SearchEntryCatalog.alreadyAdded(candidate.entry, savedRules)
        val confirmationMessage = when {
            candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH ->
                "目标 App 是否真正展示了关键词“" + pendingTestQuery + "”的搜索结果？\n" +
                    "只打开 App 首页、空搜索框或浏览器，都请选择“未显示结果”。"
            duplicate -> "这个功能入口已经添加。"
            else -> "刚才的“" + candidate.entry.title +
                "”是否实际进入了正确的功能页面？\n" +
                "只确认打开成功后才会加入 Search。"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                "核对搜索结果" else "确认功能入口")
            .setMessage(confirmationMessage)
            .setPositiveButton(if (duplicate) "已确认" else "正常，添加") { _, _ ->
                if (duplicate) pendingTestId = null else saveValidated(candidate.entry)
            }
        if (!duplicate || candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
            builder.setNegativeButton(if (candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                "未显示结果" else "未正常打开") { _, _ ->
                pendingTestId = null
                if (duplicate) offerDisableFailedSource(candidate.entry)
            }
        val dialog = builder.create()
        testResultDialog = dialog
        dialog.setOnCancelListener { pendingTestId = null }
        dialog.setOnDismissListener {
            if (testResultDialog === dialog) testResultDialog = null
        }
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

    private fun label(value: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(3), 0, dp(5))
        }

    private fun toast(message: String) {
        if (!isFinishing && !isDestroyed)
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int) =
        (resources.displayMetrics.density * value + 0.5f).toInt()
}
