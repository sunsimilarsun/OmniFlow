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
    private var catalog = emptyList<SearchEntryCatalog.Candidate>()
    private var savedRules = emptyList<NativeRouteStore.Rule>()
    private var loading = true
    private var writing = false
    private var generation = 0L
    private var pendingTestId: String? = null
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
        private const val PENDING_TEST = "catalog_pending_test"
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
            text = "重新扫描应用搜索协议"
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
        pendingTestId?.let { outState.putString(PENDING_TEST, it) }
        outState.putString(FILTER_QUERY, query.text.toString().take(120))
        outState.putInt(FILTER_CATEGORY, selectedCategory)
        outState.putInt(FILTER_LIMIT, visibleLimit)
    }

    override fun onResume() {
        super.onResume()
        glassWindow.refresh() // Reapply status/nav icon contrast after the window attaches.
        resumed = true
        if (!loading && pendingTestId != null) ui.post { showTestResult() }
    }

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
                Pair(NativeRouteStore.loadAll(applicationContext),
                    SearchEntryCatalog.discover(applicationContext))
            }
            ui.post {
                if (isFinishing || isDestroyed || current != generation) return@post
                loading = false
                scanButton.isEnabled = true
                outcome.onSuccess { (rules, choices) ->
                    savedRules = rules
                    catalog = choices.candidates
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
        itemsView.addView(scanSummary, LinearLayout.LayoutParams(-1, -2).apply {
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
        if (shown < filtered.size) {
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
        }
    }

    private fun addRow(candidate: SearchEntryCatalog.Candidate) {
        val entry = candidate.entry
        val duplicate = SearchEntryCatalog.alreadyAdded(entry, savedRules)
        val ready = (candidate.detected || candidate.testable) &&
            !duplicate && !writing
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
                if (entry.requiresTest) explainTest(candidate) else save(candidate)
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
                if (entry.requiresTest) explainTest(candidate) else save(candidate)
            }
        }
        card.isClickable = ready
        card.isFocusable = ready
        itemsView.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
    }

    private fun save(candidate: SearchEntryCatalog.Candidate) {
        if (loading || writing || !candidate.detected) return
        val entry = candidate.entry
        if (entry.requiresTest) return // Only explicit post-test confirmation can save.
        saveValidated(entry)
    }

    private fun saveValidated(entry: SearchEntryCatalog.Entry) {
        if (loading || writing) return
        // Adapter candidates must be tested and manually confirmed on-device.
        if (entry.adapterId != null && pendingTestId != entry.key) {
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
        val explanation = if (entry.adapterId != null)
            "将尝试通过指定的公开 HTTPS VIEW 链接向目标 App 传递“测试”关键词。" +
                " 处理入口存在不等于搜索成功。请确认显示了目标 App 的搜索结果，" +
                "而非浏览器页面或仅打开 App。不会自动保存。"
        else if (entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
            "将向公开的 Android ACTION_SEARCH Activity 发送测试关键词“测试”，" +
                "不读取目标 App 数据，不会自动保存。返回后请确认是否进入搜索界面。"
        else "此链接来自公开社区资料，可能因 App 版本或设备而失效。" +
            " 仅尝试打开已安装的指定 App，返回后请确认功能是否正确。"
        AlertDialog.Builder(this).setTitle("试运行 " + entry.title)
            .setMessage(explanation)
            .setPositiveButton("打开目标 App") { _, _ ->
                pendingTestId = entry.key
                try {
                    if (entry.adapterId != null) {
                        // Use exactly the same validated route as normal
                        // search execution; never let a trial silently fall
                        // through to a browser or different installed App.
                        val rule = SearchEntryCatalog.toRule(entry)
                        val route = NativeRouteStore.resolve("测试", rule,
                            listOf(rule), honorAlias = false)
                        NativeRouteDispatch.execute(this, route) {
                            throw IllegalStateException("适配器不能使用内部浏览器")
                        }
                    } else {
                        val target = if (entry.kind == SearchEntryCatalog.Kind.APP_SEARCH)
                            NativeAppSearchDiscovery.createIntent(
                                entry.packageName.orEmpty(), entry.targetClass.orEmpty(), "测试")
                        else Intent(Intent.ACTION_VIEW, Uri.parse(entry.urlTemplate))
                            .setPackage(entry.packageName)
                        startActivity(target)
                    }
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
        val candidate = catalog.firstOrNull { it.entry.key == key } ?: return
        val duplicate = SearchEntryCatalog.alreadyAdded(candidate.entry, savedRules)
        val confirmationMessage = when {
            duplicate -> "当前规则列表已有“" + candidate.entry.title +
                "”，不会重复添加。"
            candidate.entry.adapterId != null ->
                "目标 App 是否真正展示了关键词“测试”的应用内搜索结果？\n" +
                    "只打开 App、打开浏览器或进入错误页面都不能确认。" +
                    " 只有你亲自确认成功后才添加此来源。"
            candidate.entry.kind == SearchEntryCatalog.Kind.APP_SEARCH ->
                "目标应用是否打开了搜索界面并接收“测试”关键词？\n" +
                    "只有确认正常后才添加此搜索来源。"
            else -> "刚才的“" + candidate.entry.title +
                "”是否实际进入了正确的功能页面？\n" +
                "只确认打开成功后才会加入 Search。"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (duplicate) "此入口已经存在" else "确认功能入口")
            .setMessage(confirmationMessage)
            .setPositiveButton(if (duplicate) "关闭" else "正常，添加") { _, _ ->
                if (duplicate) pendingTestId = null else saveValidated(candidate.entry)
            }
        if (!duplicate) builder.setNegativeButton("未正常打开") { _, _ ->
            pendingTestId = null
        }
        val dialog = builder.create()
        testResultDialog = dialog
        dialog.setOnCancelListener { pendingTestId = null }
        dialog.setOnDismissListener {
            if (testResultDialog === dialog) testResultDialog = null
        }
        dialog.show()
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
