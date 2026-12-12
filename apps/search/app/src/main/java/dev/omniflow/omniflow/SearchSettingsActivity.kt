package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.TextUtils
import android.graphics.Typeface
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors

/** Search-owned native settings: no Flutter preferences writer and no Core screen. */
class SearchSettingsActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-search-settings").apply { isDaemon = true }
    }
    private lateinit var rows: LinearLayout
    private var rules = emptyList<NativeRouteStore.Rule>()
    private var prefs = SearchUiPreferences()
    private val appearanceIcons by lazy { SearchButtonIconBinder(this) }
    private var iconOverrides = emptyMap<String, String>()
    private var loading = true
    private var ruleWriteInFlight = false
    private var generation = 0L
    private var pendingScope: String? = null
    private lateinit var glassWindow: SearchGlassPageWindow

    private var pickedShortcuts = emptyList<NativePickedShortcutStore.Entry>()
    private var pendingPicker: NativeShortcutPicker.Provider? = null
    private var discoveringShortcutProviders = false
    private var pendingShortcutDraft: NativePickedShortcutStore.Draft? = null
    private var pendingShortcutRequestId: String? = null
    private var pendingShortcutName = ""
    private var pendingShortcutWasSaving = false
    private var shortcutSaveInFlight = false
    private var shortcutConfirmation: AlertDialog? = null
    private var shortcutNameInput: EditText? = null

    private var shortcutLoadProblem: String? = null

    // Display-only filter state: never changes the authoritative rule order.
    private var sourceQuery = ""
    private var sourceCategory = SearchSourceViewPolicy.ALL
    private var sourceRows: LinearLayout? = null
    private var sourceTitle: TextView? = null
    private val sourceSummaryNumbers = mutableListOf<TextView>()
    private val sourceFilterButtons = mutableListOf<Button>()
    private var sourceVisibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
    private var pendingSourceFilter: Runnable? = null

    companion object {
        private const val PERMISSION_CODE = 3171
        private const val PICK_SHORTCUT_CODE = 3172
        private const val CATALOG_CODE = 3173
        private const val PICK_PACKAGE = "shortcut_picker_package"
        private const val PICK_CLASS = "shortcut_picker_class"
        private const val PICK_LABEL = "shortcut_picker_label"
        private const val DRAFT_LABEL = "shortcut_draft_label"
        private const val DRAFT_OWNER = "shortcut_draft_owner"
        private const val DRAFT_URI = "shortcut_draft_uri"
        private const val DRAFT_REQUEST = "shortcut_draft_request"
        private const val DRAFT_NAME = "shortcut_draft_name"
        private const val DRAFT_SAVING = "shortcut_draft_saving"
        private const val SOURCE_QUERY = "source_manager_filter_query"
        private const val SOURCE_CATEGORY = "source_manager_filter_category"
        private const val SOURCE_VISIBLE_LIMIT = "source_manager_visible_limit"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        glassWindow = SearchGlassPageWindow(this) { OmniPalette.current(this, prefs.theme) }
        glassWindow.attach()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
            clipToPadding = false
        }
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(OmniSpacing.LG), dp(OmniSpacing.MD), dp(OmniSpacing.LG), dp(OmniSpacing.XXL + 4))
            setBackgroundColor(Color.TRANSPARENT)
        }
        scroll.addView(rows)
        setContentView(scroll)
        if (savedInstanceState == null) {
            val pkg = intent.getStringExtra(SearchCatalogActivity.PICK_PROVIDER_PACKAGE)
            val cls = intent.getStringExtra(SearchCatalogActivity.PICK_PROVIDER_CLASS)
            if (!pkg.isNullOrBlank() && !cls.isNullOrBlank()) chooseShortcutProvider(pkg, cls)
        }
        sourceQuery = savedInstanceState?.getString(SOURCE_QUERY)?.take(120).orEmpty()
        sourceCategory = (savedInstanceState?.getInt(
            SOURCE_CATEGORY, SearchSourceViewPolicy.ALL) ?: SearchSourceViewPolicy.ALL)
            .coerceIn(SearchSourceViewPolicy.ALL, SearchSourceViewPolicy.SHORTCUT)
        sourceVisibleLimit = (savedInstanceState?.getInt(
            SOURCE_VISIBLE_LIMIT, SearchSourcePagePolicy.CHUNK_SIZE)
            ?: SearchSourcePagePolicy.CHUNK_SIZE).coerceIn(
                SearchSourcePagePolicy.CHUNK_SIZE, SearchSourcePagePolicy.MAX_SOURCES)
        savedInstanceState?.let { state ->
            val pkg = state.getString(PICK_PACKAGE)
            val cls = state.getString(PICK_CLASS)
            val title = state.getString(PICK_LABEL)
            if (!pkg.isNullOrBlank() && !cls.isNullOrBlank() && !title.isNullOrBlank())
                pendingPicker = NativeShortcutPicker.Provider(pkg, cls, title)
        }
        renderLoading()
        if (savedInstanceState?.containsKey(DRAFT_URI) == true) {
            runCatching {
                val draft = NativePickedShortcutStore.Draft(
                    savedInstanceState.getString(DRAFT_LABEL).orEmpty(),
                    savedInstanceState.getString(DRAFT_OWNER).orEmpty(),
                    savedInstanceState.getString(DRAFT_URI).orEmpty())
                val requestId = savedInstanceState.getString(DRAFT_REQUEST).orEmpty()
                val name = savedInstanceState.getString(DRAFT_NAME).orEmpty()
                NativePickedShortcutStore.validateDraft(draft)
                require(name.length <= 80) { "快捷方式名称过长" }
                NativePickedShortcutStore.existingRequest(emptyList(), requestId, draft, name)
                showShortcutSaveDialog(draft, requestId, name,
                    savedInstanceState.getBoolean(DRAFT_SAVING))
            }.onFailure { toast("快捷方式草稿无法恢复，请重新选择：" + it.message.orEmpty()) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SOURCE_QUERY, sourceQuery)
        outState.putInt(SOURCE_CATEGORY, sourceCategory)
        outState.putInt(SOURCE_VISIBLE_LIMIT, sourceVisibleLimit)
        pendingPicker?.let { provider ->
            outState.putString(PICK_PACKAGE, provider.packageName)
            outState.putString(PICK_CLASS, provider.className)
            outState.putString(PICK_LABEL, provider.label)
        }
        pendingShortcutDraft?.let { draft ->
            outState.putString(DRAFT_LABEL, draft.label)
            outState.putString(DRAFT_OWNER, draft.owner)
            outState.putString(DRAFT_URI, draft.intentUri)
            outState.putString(DRAFT_REQUEST, pendingShortcutRequestId)
            outState.putString(DRAFT_NAME,
                shortcutNameInput?.text?.toString() ?: pendingShortcutName)
            outState.putBoolean(DRAFT_SAVING, pendingShortcutWasSaving)
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        appearanceIcons.cancel()
        generation++
        pendingSourceFilter?.let(ui::removeCallbacks)
        pendingSourceFilter = null
        sourceRows = null
        sourceTitle = null
        sourceSummaryNumbers.clear()
        sourceFilterButtons.clear()
        // Confirmed saves must finish even when the settings page is closed.
        io.shutdown()
        shortcutConfirmation?.setOnDismissListener(null)
        shortcutConfirmation?.dismiss()
        shortcutConfirmation = null
        shortcutNameInput = null
        glassWindow.detach()
        super.onDestroy()
    }

    private fun reload() {
        val id = ++generation
        loading = true
        if (sourceRows != null) renderSourceRows()
        else if (rules.isEmpty()) renderLoading()
        else render()
        io.execute {
            var loadedIcons = emptyMap<String, String>()
            val result = runCatching {
                loadedIcons = SearchIconOverrides.read(applicationContext)
                Triple(NativeRouteStore.loadAll(applicationContext),
                    OmniUiPreferences.read(applicationContext),
                    runCatching { NativePickedShortcutStore.load(applicationContext) })
            }
            ui.post {
                if (isFinishing || isDestroyed || generation != id) return@post
                loading = false
                ruleWriteInFlight = false
                result.onSuccess { (r, p, selected) ->
                    iconOverrides = loadedIcons
                    val preserveList = sourceRows != null && prefs == p
                    rules = r
                    prefs = p
                    shortcutLoadProblem = null
                    pickedShortcuts = selected.getOrElse { error ->
                        shortcutLoadProblem = error.message ?: error.javaClass.simpleName
                        emptyList()
                    }
                    if (preserveList) {
                        sourceTitle?.text = "搜索来源与快捷入口（" +
                            (rules.size + pickedShortcuts.size) + "）"
                        refreshSourceSummary()
                        renderSourceRows()
                    } else render()
                }.onFailure { error ->
                    sourceTitle = null
                    sourceRows = null
                    rows.removeAllViews()
                    heading("搜索配置读取失败")
                    description("现有配置未覆盖：" + (error.message ?: "未知错误"))
                    actionButton("重试") { reload() }
                    actionButton("复制当前原始规则 JSON") { exportRules() }
                    actionButton("复制此前隔离的损坏规则备份") { exportCorruptBackup() }
                    actionButton("备份损坏规则后恢复默认", mutatesRules = true) {
                        AlertDialog.Builder(this).setTitle("备份并恢复损坏的规则？")
                            .setMessage("仅在规则文件已损坏时执行。原始 JSON 会先保留在" +
                                " Search 私有存储中，再写入默认规则；已有隔离备份" +
                                "不会被覆盖。建议先复制当前原始 JSON。")
                            .setPositiveButton("确认备份并恢复") { _, _ ->
                                recoverCorruptedRules()
                            }.setNegativeButton("取消", null).show()
                    }
                }
            }
        }
    }

    private fun renderLoading() {
        sourceRows = null
        sourceTitle = null
        sourceSummaryNumbers.clear()
        sourceFilterButtons.clear()
        rows.removeAllViews()
        heading("OmniFlow Search 设置")
        description("正在读取独立 Search APK 的规则与偏好")
    }

    /**
     * Keep the manager reachable even when an OEM View implementation fails
     * while styling the full source list. Do not change stored rules here.
     * The original stack trace remains available in AndroidRuntime/logcat.
     */
    private fun render() {
        try {
            renderFullPage()
        } catch (error: RuntimeException) {
            android.util.Log.e("OmniFlowSearch", "SearchSettings render failed", error)
            renderMinimalRecovery(error)
        }
    }

    private fun renderMinimalRecovery(error: RuntimeException) {
        sourceRows = null
        sourceTitle = null
        sourceSummaryNumbers.clear()
        sourceFilterButtons.clear()
        rows.removeAllViews()
        val message = TextView(this).apply {
            text = "搜索来源页面的显示组件出现异常，已切换到安全视图。" +
                "\n原有规则和快捷方式没有被删除。" +
                "\n错误类型：" + error.javaClass.simpleName
            textSize = 15f
            setPadding(dp(14), dp(20), dp(14), dp(20))
        }
        rows.addView(message)
        rows.addView(Button(this).apply {
            text = "复制现有来源规则备份"
            setOnClickListener { exportRules() }
        })
        rows.addView(Button(this).apply {
            text = "重新加载来源管理"
            setOnClickListener { reload() }
        })
    }

    private fun renderFullPage() {
        pendingSourceFilter?.let(ui::removeCallbacks)
        pendingSourceFilter = null
        sourceRows = null
        sourceTitle = null
        sourceSummaryNumbers.clear()
        sourceFilterButtons.clear()
        rows.removeAllViews()
        val palette = OmniPalette.current(this, prefs.theme)
        glassWindow.refresh()
        rows.setBackgroundColor(Color.TRANSPARENT)
        (rows.parent as? ScrollView)?.setBackgroundColor(Color.TRANSPARENT)

        sourceTitle = heading("搜索来源与快捷入口（" +
            (rules.size + pickedShortcuts.size) + "）")
        showSourceSummary(palette)
        actionButton("＋ 添加搜索来源或快捷入口", mutatesRules = true) { showAddEntry() }
        showSourceFilters(palette)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sourceRows = list
        rows.addView(list, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        renderSourceRows()

        heading("快速添加")
        actionButton("从入口目录添加", mutatesRules = true) {
            openCatalog(0)
        }
        actionButton("自动发现应用内部搜索协议", mutatesRules = true) {
            openCatalog(2)
        }
        actionButton("由应用选择快捷功能", mutatesRules = true) {
            chooseShortcutProvider()
        }

        heading("本机搜索范围")
        settingSwitch("已安装应用和系统入口", prefs.scopes.apps) { enable ->
            updatePrefs { p -> p.copy(scopes = p.scopes.copy(apps = enable)) }
        }
        settingSwitch("联系人搜索（需授权）", prefs.scopes.contacts) { enable ->
            changeSensitiveScope("contacts", Manifest.permission.READ_CONTACTS, enable)
        }
        settingSwitch("日程搜索（需授权）", prefs.scopes.calendar) { enable ->
            changeSensitiveScope("calendar", Manifest.permission.READ_CALENDAR, enable)
        }
        heading("外观与搜索行为")
        settingSwitch("来源栏显示名称", prefs.showSourceLabels) { enable ->
            updatePrefs { p -> p.copy(showSourceLabels = enable) }
        }
        actionButton("浅色 / 深色 / 跟随系统") { showThemePicker() }
        actionButton("应用、入口与按钮图标") { SearchSettingsNavigation.icons(this) }

        heading("备份与维护")
        actionButton("导入应用快捷入口 JSON（候选）") { showShortcutCandidateImportDialog() }
        actionButton("复制应用快捷入口候选 JSON") { exportShortcutCandidates() }
        description("标准快捷方式会在各应用的快捷入口列表中读取；特殊入口可通过 JSON 补充。" +
            "导入后按应用查看，点击打开，长按后才加入可直接搜索的快捷入口。")
        actionButton("导入应用搜索适配器 JSON（候选规则）") {
            showAdapterImportDialog()
        }
        actionButton("复制自定义适配器 JSON") {
            exportCustomAdapters()
        }
        description("适配器 JSON 保存待验证的网页链接或公开应用搜索 URI；" +
            "不会直接修改已启用来源、快捷入口或默认搜索方式。")
        description("完整配置、图标资产与旧格式导入统一在备份页面预览和处理；系统授权不会随备份恢复。")
        actionButton("完整备份、导入预览与冲突处理") { SearchSettingsNavigation.backup(this) }
        actionButton("恢复默认网页来源", mutatesRules = true) {
            AlertDialog.Builder(this).setTitle("恢复默认来源？")
                .setMessage("这将覆盖全部现有来源，请先复制 JSON 备份。")
                .setPositiveButton("确认覆盖") { _, _ ->
                    saveRules(NativeRouteStore.defaults(),
                                    operation = SearchRuleEditPolicy.Operation.REPLACE_ALL)
                }.setNegativeButton("取消", null).show()
        }
        description("Android 的动态/固定快捷方式受 Shortcut Host 资格限制。" +
            " 仍可使用应用主动公开的快捷方式创建入口；不会绕过权限。")
    }

    private fun refreshSourceSummary() {
        if (sourceSummaryNumbers.size != 3) return
        val counts = intArrayOf(
            rules.count { it.actionType == "url" },
            rules.count { it.actionType == "app_search" },
            rules.count { it.actionType !in setOf("url", "app_search") } +
                pickedShortcuts.size
        )
        counts.forEachIndexed { index, count ->
            sourceSummaryNumbers[index].text = count.toString()
        }
    }

    /** v0.21 Demo: a single glass summary with web/app/shortcut metrics. */
    private fun showSourceSummary(palette: OmniPalette) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = OmniNativeUi.glassBackground(
                this@SearchSettingsActivity, palette, 22, false)
        }
        card.addView(TextView(this).apply {
            text = "统一入口列表"
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = 16f
            setTextColor(palette.text)
        })
        card.addView(TextView(this).apply {
            text = "网页搜索传入关键词，应用内搜索调用公开接口，快捷入口直接打开目标。"
            textSize = 12f
            setTextColor(palette.secondary)
            setPadding(0, dp(6), 0, dp(14))
        })
        val metrics = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val types = listOf("网页搜索", "应用内搜索", "快捷入口")
        for (type in types) {
            val metric = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(10), dp(4), dp(10))
                background = OmniNativeUi.background(
                    this@SearchSettingsActivity, palette.wash, 14)
            }
            val amount = TextView(this).apply {
                textSize = 22f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.accent)
                gravity = Gravity.CENTER
            }
            sourceSummaryNumbers.add(amount)
            metric.addView(amount)
            metric.addView(TextView(this).apply {
                text = type
                textSize = 12f
                setTextColor(palette.secondary)
                gravity = Gravity.CENTER
            })
            metrics.addView(metric, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = if (type == types.last()) 0 else dp(6)
            })
        }
        card.addView(metrics)
        rows.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        refreshSourceSummary()
    }

    private fun updateSourceFilterChips() {
        val palette = OmniPalette.current(this, prefs.theme)
        sourceFilterButtons.forEachIndexed { index, button ->
            val selected = index == sourceCategory
            button.setTextColor(if (selected) palette.accent else palette.secondary)
            button.background = OmniNativeUi.background(this,
                if (selected) palette.accentSoft else palette.glass, 16,
                if (selected) palette.strongLine else palette.line)
            button.foreground = OmniNativeUi.touchFeedback(this, palette, 16)
            button.isSelected = selected
        }
    }

    private fun showSourceFilters(palette: OmniPalette) {
        val search = EditText(this).apply {
            hint = "搜索名称、别名或应用"
            setSingleLine(true)
            textSize = 16f
            minimumHeight = dp(52)
            filters = arrayOf(InputFilter.LengthFilter(120))
            OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this, palette)
            setText(sourceQuery)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val next = s?.toString().orEmpty()
                    if (sourceQuery == next) return
                    sourceQuery = next
                    sourceVisibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
                    pendingSourceFilter?.let(ui::removeCallbacks)
                    val task = Runnable {
                        if (!isFinishing && !isDestroyed) renderSourceRows()
                    }
                    pendingSourceFilter = task
                    ui.postDelayed(task, 120L)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        rows.addView(search, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        val labels = listOf("全部", "网页搜索", "应用内搜索", "快捷入口")
        val filterScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labels.forEachIndexed { position, label ->
            val chip = Button(this).apply {
                text = label
                textSize = 13f
                isAllCaps = false
                minimumHeight = dp(48)
                minWidth = dp(48)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                contentDescription = "入口筛选：" + label
                setOnClickListener {
                    if (sourceCategory != position) {
                        sourceCategory = position
                        sourceVisibleLimit = SearchSourcePagePolicy.CHUNK_SIZE
                        pendingSourceFilter?.let(ui::removeCallbacks)
                        pendingSourceFilter = null
                        updateSourceFilterChips()
                        renderSourceRows()
                    }
                }
            }
            sourceFilterButtons.add(chip)
            strip.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8)
            })
        }
        filterScroll.addView(strip)
        rows.addView(filterScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })
        updateSourceFilterChips()
    }

    /**
     * Render at most 24 glass cards at first. Users may expand in 24-row
     * increments, avoiding 200+ nested View objects on every search keystroke.
     * The source list is display-only: original indices and IDs are preserved.
     */
    private fun renderSourceRows() {
        appearanceIcons.cancel()
        try {
            drawSourceRows()
        } catch (error: RuntimeException) {
            android.util.Log.e("OmniFlowSearch", "SearchSettings list render failed", error)
            renderMinimalRecovery(error)
        }
    }

    private fun drawSourceRows() {
        val list = sourceRows ?: return
        if (list.parent == null) return
        list.removeAllViews()
        val palette = OmniPalette.current(this, prefs.theme)
        if (loading || ruleWriteInFlight) {
            list.addView(TextView(this).apply {
                text = "来源正在读取或保存，请稍候"
                textSize = 12f
                setTextColor(palette.secondary)
                setPadding(dp(10), dp(8), dp(10), dp(12))
            })
        }

        val matches = rules.withIndex().filter { (_, rule) ->
            SearchSourceViewPolicy.visible(sourceCategory, sourceQuery,
                SearchSourceViewPolicy.group(rule.actionType), rule.name,
                rule.alias, rule.packageName, rule.urlTemplate)
        }
        val matchingShortcuts = pickedShortcuts.filter { shortcut ->
            SearchSourceViewPolicy.visible(sourceCategory, sourceQuery,
                SearchSourceViewPolicy.SHORTCUT, shortcut.label,
                packageName = shortcut.owner)
        }
        val total = matches.size + matchingShortcuts.size
        val visibleCount = SearchSourcePagePolicy.count(sourceVisibleLimit, total)
        val effectiveDefault = SearchSourcePolicy.defaultId(prefs.defaultRuleId,
            rules.map { SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled) })

        matches.take(visibleCount).forEach { (index, rule) ->
            showRule(rule, index, list, effectiveDefault)
        }
        val shortcutSlots = (visibleCount - matches.size).coerceAtLeast(0)
        matchingShortcuts.take(shortcutSlots).forEach { showPickedShortcut(it, list) }

        if (visibleCount < total) {
            val more = Button(this).apply {
                text = "继续显示（已显示 " + visibleCount + " / " + total + "）"
                textSize = 14f
                OmniNativeUi.styleGlassButton(this@SearchSettingsActivity, this, palette)
                setOnClickListener {
                    sourceVisibleLimit = SearchSourcePagePolicy.next(sourceVisibleLimit, total)
                    renderSourceRows()
                }
            }
            list.addView(ruleControl(more), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }

        if (shortcutLoadProblem != null) {
            list.addView(TextView(this).apply {
                text = "部分已选快捷方式无法读取，原数据未被覆盖：" + shortcutLoadProblem
                textSize = 12f
                setTextColor(palette.secondary)
                setPadding(dp(10), dp(10), dp(10), dp(12))
            })
        }
        if (total == 0) {
            list.addView(TextView(this).apply {
                text = if (sourceQuery.isBlank() &&
                    sourceCategory == SearchSourceViewPolicy.ALL)
                    "还没有来源，可点击上方添加" else "没有符合当前筛选条件的来源"
                textSize = 13f
                setTextColor(palette.secondary)
                setPadding(dp(12), dp(16), dp(12), dp(18))
            })
        }
    }

    private fun showAddEntry() {
        AlertDialog.Builder(this).setTitle("添加搜索来源或快捷入口")
            .setItems(arrayOf("网页搜索引擎", "应用内部搜索", "Activity 快捷入口", "自定义 Deep Link")) { _, index ->
                when (index) {
                    0 -> showEditor(null, false)
                    1 -> showAppSearchEditor(null)
                    2 -> showEditor(null, true)
                    3 -> showEditor(null, false, deepLinkEntry = true)
                }
            }.setNegativeButton("取消", null).show()
    }

    @Suppress("DEPRECATION")
    private fun openCatalog(category: Int) {
        startActivityForResult(Intent(this, SearchCatalogActivity::class.java)
            .putExtra("catalog_category", category), CATALOG_CODE)
    }

    private fun chooseShortcutProvider(selectedPackage: String? = null, selectedClass: String? = null) {
        if (discoveringShortcutProviders || (loading && selectedPackage == null)) return
        if (pendingShortcutDraft != null || pendingPicker != null) {
            toast("请先完成或关闭当前快捷方式选择")
            return
        }
        discoveringShortcutProviders = true
        toast("正在读取可创建快捷方式的应用")
        io.execute {
            val outcome = runCatching { NativeShortcutPicker.discover(applicationContext) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                discoveringShortcutProviders = false
                outcome.onFailure {
                    toast("读取快捷方式创建入口失败：" + (it.message ?: "系统暂不可用"))
                }.onSuccess { providers ->
                    if (selectedPackage != null) {
                        val provider = providers.firstOrNull { it.packageName == selectedPackage &&
                            it.className == selectedClass }
                        if (provider == null) toast("该应用已不再提供此选择器，请重新扫描")
                        else launchShortcutProvider(provider)
                        return@onSuccess
                    }
                    if (providers.isEmpty()) {
                        AlertDialog.Builder(this).setTitle("没有可选择的应用")
                            .setMessage("目前没有应用公开 ACTION_CREATE_SHORTCUT 创建入口。" +
                                " 可继续使用设置中的公开 Activity 或 App 直达链接。")
                            .setPositiveButton("确定", null).show()
                        return@onSuccess
                    }
                    val labels = providers.map { it.label + " · " + it.packageName }
                        .toTypedArray()
                    AlertDialog.Builder(this).setTitle("选择应用快捷方式来源")
                        .setItems(labels) { _, index ->
                            launchShortcutProvider(providers[index])
                        }.setNegativeButton("取消", null).show()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun launchShortcutProvider(provider: NativeShortcutPicker.Provider) {
        pendingPicker = provider
        try {
            startActivityForResult(NativeShortcutPicker.createIntent(provider), PICK_SHORTCUT_CODE)
        } catch (error: RuntimeException) {
            pendingPicker = null
            toast("无法打开目标应用的快捷方式选择器：" + (error.message ?: error.javaClass.simpleName))
        }
    }

    @Deprecated("Legacy ACTION_CREATE_SHORTCUT requires an Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CATALOG_CODE) {
            if (resultCode == Activity.RESULT_OK) {
                val pkg = data?.getStringExtra(SearchCatalogActivity.PICK_PROVIDER_PACKAGE)
                val cls = data?.getStringExtra(SearchCatalogActivity.PICK_PROVIDER_CLASS)
                if (!pkg.isNullOrBlank() && !cls.isNullOrBlank()) chooseShortcutProvider(pkg, cls)
            }
            return
        }
        if (requestCode != PICK_SHORTCUT_CODE) return
        val provider = pendingPicker
        pendingPicker = null
        if (resultCode != Activity.RESULT_OK) {
            toast("已取消选择快捷方式")
            return
        }
        if (provider == null) {
            toast("快捷方式来源已失效，请重新选择应用")
            return
        }
        val draft = runCatching {
            NativePickedShortcutStore.fromResult(provider.packageName, data, provider.label)
        }
        draft.onFailure {
            toast("无法导入此快捷方式：" + (it.message ?: "返回数据不受支持"))
        }.onSuccess { showShortcutSaveDialog(it) }
    }

    private fun clearShortcutDraft() {
        pendingShortcutDraft = null
        pendingShortcutRequestId = null
        pendingShortcutName = ""
        pendingShortcutWasSaving = false
        shortcutNameInput = null
        shortcutConfirmation = null
    }

    private fun showShortcutSaveDialog(draft: NativePickedShortcutStore.Draft,
                                      requestId: String = UUID.randomUUID().toString(),
                                      editedName: String = draft.label,
                                      wasSaving: Boolean = false) {
        pendingShortcutDraft = draft
        pendingShortcutRequestId = requestId
        pendingShortcutName = editedName
        pendingShortcutWasSaving = wasSaving
        val name = EditText(this).apply {
            hint = "快捷方式名称"
            filters = arrayOf(android.text.InputFilter.LengthFilter(80))
            setText(editedName)
            setSingleLine(true)
            isEnabled = !wasSaving
            setPadding(dp(16), dp(8), dp(16), dp(8))
            selectAll()
        }
        val dialog = AlertDialog.Builder(this).setTitle("保存到 OmniFlow Search")
            .setMessage("该入口来自 " + draft.owner +
                "。仅保存到 Search 私有存储，不添加桌面图标。" +
                if (wasSaving) "\n上次保存已提交，结果待确认；点击核对使用原请求，不会重复新增。关闭不会撤销已提交的保存。"
                else "")
            .setView(name)
            .setPositiveButton(if (wasSaving) "核对并完成保存" else "保存", null)
            .setNegativeButton(if (wasSaving) "关闭" else "取消", null).create()
        shortcutConfirmation = dialog
        shortcutNameInput = name
        dialog.setOnDismissListener { if (!shortcutSaveInFlight) clearShortcutDraft() }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val label = name.text.toString().trim()
                if (!NativePickedShortcutStore.validMetadata(label, draft.owner, draft.intentUri)) {
                    toast("请输入 1–80 个字符的快捷方式名称")
                    return@setOnClickListener
                }
                pendingShortcutName = label
                pendingShortcutWasSaving = true
                shortcutSaveInFlight = true
                name.isEnabled = false
                dialog.setCancelable(false)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                io.execute {
                    val result = runCatching {
                        NativePickedShortcutStore.add(applicationContext, draft, label, requestId)
                    }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        shortcutSaveInFlight = false
                        result.onSuccess {
                            clearShortcutDraft()
                            dialog.dismiss()
                            toast((if (it.id == requestId) "已保存快捷方式：" else
                                "相同快捷入口已经存在，未重复添加：") + it.label)
                            reload()
                        }.onFailure {
                            dialog.setCancelable(true)
                            dialog.setMessage("保存结果未确认。重试使用同一请求，不会重复新增；关闭不会撤销已提交的保存。")
                            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                                isEnabled = true
                                text = "关闭"
                            }
                            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                            toast("保存失败：" + (it.message ?: "存储不可用"))
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    /** Compact identities, short metadata and independent accessible controls. */
    private fun compactSourceRow(
        container: LinearLayout, title: String, subtitle: String, glyph: String,
        enabled: Boolean?, onToggle: ((Boolean) -> Unit)?,
        onOpen: () -> Unit, onMenu: (View) -> Unit, item: NativeLocalSearch.Item? = null
    ) {
        val palette = OmniPalette.current(this, prefs.theme)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setPadding(dp(12), dp(10), dp(6), dp(10))
            background = OmniNativeUi.glassBackground(this@SearchSettingsActivity,
                palette, 18, false)
        }
        val glyphView = ImageView(this).apply {
            setImageDrawable(OmniGlyph(glyph, palette.accent))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = OmniNativeUi.background(this@SearchSettingsActivity,
                palette.wash, 13)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        if (item != null) appearanceIcons.imageTarget(glyphView, item, prefs, iconOverrides, palette.text, 32)
        card.addView(glyphView, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            rightMargin = dp(10)
        })
        val textArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(0, dp(3), dp(4), dp(3))
            background = OmniNativeUi.touchFeedback(this@SearchSettingsActivity, palette, 12)
            isClickable = true
            isFocusable = true
            contentDescription = title + "，" + subtitle + "，点击查看"
            setOnClickListener {
                if (!loading && !ruleWriteInFlight) onOpen()
            }
        }
        textArea.addView(TextView(this).apply {
            text = title
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        textArea.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(palette.secondary)
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(ruleControl(textArea), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (enabled != null && onToggle != null) {
            val toggle = Switch(this).apply {
                text = ""
                isChecked = enabled
                contentDescription = "启用" + title
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                OmniNativeUi.tintGlassSwitch(this, palette)
                setOnCheckedChangeListener { _, next ->
                    if (!loading && !ruleWriteInFlight && next != enabled)
                        onToggle(next)
                }
            }
            card.addView(ruleControl(toggle), LinearLayout.LayoutParams(dp(52), dp(48)))
        }
        val more = ImageButton(this).apply {
            contentDescription = "更多操作：" + title
            setImageDrawable(OmniGlyph("more", palette.secondary))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = OmniNativeUi.touchFeedback(this@SearchSettingsActivity,
                palette, 14)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setOnClickListener { if (!loading && !ruleWriteInFlight) onMenu(this) }
        }
        card.addView(ruleControl(more), LinearLayout.LayoutParams(dp(48), dp(48)))
        container.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }

    private fun showPickedShortcut(entry: NativePickedShortcutStore.Entry,
                                  container: LinearLayout) {
        compactSourceRow(container, entry.label, "应用快捷入口 · " + entry.owner,
            "shortcut", null, null,
            onOpen = { showPickedShortcutDetails(entry) },
            onMenu = { view -> showPickedShortcutMenu(entry, view) },
            item = NativeLocalSearch.Item("picked_shortcut", entry.label, "应用提供", packageName = entry.owner, shortcutId = entry.id))
    }

    private fun showPickedShortcutDetails(entry: NativePickedShortcutStore.Entry) {
        AlertDialog.Builder(this).setTitle(entry.label)
            .setMessage("已选择的应用快捷入口\n来源：" + entry.owner +
                "\n仅保存于 Search 内，不影响系统桌面。")
            .setPositiveButton("关闭", null).show()
    }

    private fun showPickedShortcutMenu(entry: NativePickedShortcutStore.Entry, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "查看详情")
        popup.menu.add(0, 2, 1, "删除快捷入口")
        popup.menu.add(0, 3, 2, "编辑图标")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { showPickedShortcutDetails(entry); true }
                2 -> { confirmPickedShortcutDeletion(entry); true }
                3 -> { SearchSettingsNavigation.editAppearance(this, SearchProductPolicy.pickedKey(entry.id), entry.label, entry.owner, "app:${entry.owner}"); true }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmPickedShortcutDeletion(entry: NativePickedShortcutStore.Entry) {
        AlertDialog.Builder(this).setTitle("删除快捷入口？")
            .setMessage("仅从 Search 删除“" + entry.label + "”，不影响原应用或桌面。")
            .setPositiveButton("删除") { _, _ ->
                io.execute {
                    val result = runCatching {
                        NativePickedShortcutStore.delete(applicationContext, entry.id, entry)
                    }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        result.onFailure { toast("删除失败：" + (it.message ?: "未知错误")) }
                            .onSuccess { reload() }
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun showRule(rule: NativeRouteStore.Rule, position: Int,
                         container: LinearLayout, effectiveDefault: String?) {
        val type = when (rule.actionType) {
            "url" -> "网页搜索"
            "app_search" -> when (rule.entryType) {
                "open_only" -> "应用启动"
                "search_page" -> rule.searchPageLabel
                else -> "应用内部搜索"
            }
            else -> "快捷入口"
        }
        val label = rule.name + if (effectiveDefault == rule.id) " · 默认" else ""
        val subtitle = buildString {
            append(type)
            if (!rule.enabled) append(" · 已停用")
            if (rule.alias.isNotBlank()) append(" · " + rule.alias)
            if (rule.dockVisible) append(" · 搜索栏")
        }
        val glyph = when {
            rule.iconKey in setOf("google", "bing", "bilibili", "zhihu") -> rule.iconKey
            rule.actionType == "url" || rule.actionType == "app_search" -> "search"
            else -> "shortcut"
        }
        compactSourceRow(container, label, subtitle, glyph, rule.enabled,
            onToggle = { next ->
                saveRules(rules.map {
                    if (it.id == rule.id) it.copy(enabled = next) else it
                })
            },
            onOpen = { editRule(rule) },
            onMenu = { anchor -> showRuleMenu(rule, position, anchor) },
            item = NativeLocalSearch.Item("configured_shortcut", rule.name, "配置入口", packageName = rule.packageName,
                componentName = rule.targetClass, routeRuleId = rule.id).bindConfiguredRoute(rule))
    }

    /** Keep each rule's original index even when the list is filtered. */
    private fun showRuleMenu(rule: NativeRouteStore.Rule,
                             renderedPosition: Int, anchor: View) {
        if (loading || ruleWriteInFlight) return
        val index = if (rules.getOrNull(renderedPosition)?.id == rule.id)
            renderedPosition else rules.indexOfFirst { it.id == rule.id }
        if (index == -1 || rules[index] != rule) {
            toast("来源已变化，请重新加载")
            return
        }
        val popup = PopupMenu(this, anchor)
        val actions = mutableMapOf<Int, () -> Unit>()
        fun action(label: String, available: Boolean = true, task: () -> Unit) {
            val id = actions.size + 1
            popup.menu.add(0, id, id, label).isEnabled = available
            actions[id] = task
        }
        if (rule.acceptsQuery) {
            val currentDefault = SearchSourcePolicy.defaultId(prefs.defaultRuleId,
                rules.map {
                    SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
                })
            action("设为默认搜索方式", rule.enabled && currentDefault != rule.id) {
                updatePrefs { it.copy(defaultRuleId = rule.id) }
            }
        }
        if (rule.canShowInDock) {
            action(if (rule.showInDock) "从搜索栏隐藏" else "显示在搜索栏") {
                saveRules(rules.map {
                    if (it.id == rule.id) it.copy(showInDock = !rule.showInDock)
                    else it
                })
            }
        }
        action("编辑") { editRule(rule) }
        action("编辑图标") { SearchSettingsNavigation.editAppearance(this, SearchProductPolicy.routeKey(rule.id), rule.name, rule.packageName, SearchIconTarget.fallback(rule)) }
        action("上移", index > 0) { moveRule(index, -1) }
        action("下移", index < rules.lastIndex) { moveRule(index, 1) }
        action("删除") { confirmDelete(rule) }
        popup.setOnMenuItemClickListener { item ->
            actions[item.itemId]?.let { it(); true } ?: false
        }
        popup.show()
    }

    private fun editRule(rule: NativeRouteStore.Rule) {
        if (rule.actionType in setOf("intent", "shell")) SearchSettingsNavigation.advanced(this, rule.id)
        else if (rule.actionType == "app_search") showAppSearchEditor(rule)
        else showEditor(rule, rule.actionType == "activity")
    }

    private fun moveRule(index: Int, delta: Int) {
        val target = index + delta
        if (target !in rules.indices) return
        val next = rules.toMutableList()
        val moved = next.removeAt(index)
        next.add(target, moved)
        saveRules(next, operation = SearchRuleEditPolicy.Operation.REORDER)
    }

    private fun showEditor(existing: NativeRouteStore.Rule?, activityEntry: Boolean,
                           deepLinkEntry: Boolean = existing?.actionType == "deepLink") {
        val wrap = ScrollView(this)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        wrap.addView(fields)
        fun field(hint: String, value: String): EditText =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                setSingleLine(true)
                textSize = 14f
                OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this,
                    OmniPalette.current(this@SearchSettingsActivity, prefs.theme))
                fields.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
            }
        val name = field("显示名称", existing?.name.orEmpty())
        val alias = field("快捷别名（可留空）", existing?.alias.orEmpty())
        val template = if (!activityEntry)
            field(if (deepLinkEntry) "公开链接，可用 {query} 请求输入" else "https://example.com/search?q={query}",
                existing?.urlTemplate ?: if (deepLinkEntry) "" else "https://www.google.com/search?q={query}")
            else null
        val targetPackage = field("目标包名（指定 App 时填写）",
            existing?.packageName.orEmpty())
        if (deepLinkEntry) fields.addView(Button(this).apply {
            text = "从已安装应用选择目标包名"
            setOnClickListener { pickInstalledSearchApp(targetPackage) { pkg, _ -> targetPackage.setText(pkg) } }
        })
        val targetClass = if (activityEntry || deepLinkEntry && existing?.targetClass != null)
            field("公开 Activity 全限定类名", existing?.targetClass.orEmpty())
            else null
        if (activityEntry) {
            fields.addView(Button(this).apply {
                isAllCaps = false
                text = "选择已安装应用（自动填入公开启动入口）"
                setOnClickListener {
                    pickInstalledSearchApp(targetPackage) { pkg, appName ->
                        val activity = packageManager.getLaunchIntentForPackage(pkg)?.component
                        if (activity == null) toast("该应用未提供公开的启动入口")
                        else {
                            targetPackage.setText(pkg)
                            targetClass?.setText(activity.className)
                            if (name.text.isBlank()) name.setText(appName)
                        }
                    }
                }
            })
            fields.addView(TextView(this).apply {
                text = "仅能自动选择系统公开的应用主页入口；二级快捷方式受 Android Shortcut Host 资格限制，不能推断隐藏 Activity。"
                textSize = 12f
                setPadding(0, dp(5), 0, dp(7))
                setTextColor(OmniPalette.current(this@SearchSettingsActivity, prefs.theme).secondary)
            })
        }
        val modeOptions = listOf("system", "specifiedApp", "internalBrowser")
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("系统浏览器", "指定 App", "OmniFlow Browser（可选）"))
            setSelection(if (activityEntry || deepLinkEntry) 1 else
                modeOptions.indexOf(existing?.mode ?: "system").coerceAtLeast(0))
            isEnabled = !activityEntry && !deepLinkEntry
        }
        fields.addView(mode, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(55)))
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增搜索来源" else "编辑搜索来源")
            .setView(wrap)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val result = NativeRouteStore.Rule(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.text.toString().trim(),
                    alias = alias.text.toString().trim(),
                    urlTemplate = template?.text?.toString()?.trim().orEmpty(),
                    mode = if (activityEntry || deepLinkEntry) "specifiedApp"
                        else modeOptions[mode.selectedItemPosition],
                    actionType = if (deepLinkEntry) "deepLink" else if (activityEntry) "activity" else "url",
                    packageName = targetPackage.text.toString().trim().ifBlank { null },
                    targetClass = targetClass?.text?.toString()?.trim()?.ifBlank { null },
                    enabled = existing?.enabled ?: true,
                    iconKey = existing?.iconKey ?: if (activityEntry) "app" else "globe",
                    entryType = if (deepLinkEntry && (existing == null || template?.text.toString().contains("{query}")))
                        "browsable" else existing?.entryType.orEmpty(),
                    showInDock = existing?.showInDock ?: (!activityEntry && !deepLinkEntry)
                )
                val next = if (existing == null) rules + result
                    else rules.map { if (it.id == existing.id) result else it }
                val validation = runCatching { NativeRouteStore.validateAll(next) }
                validation.onFailure { failure ->
                    toast("配置无效：" + (failure.message ?: "请检查输入"))
                }.onSuccess {
                    dialog.dismiss()
                    saveRules(next)
                }
            }
        }
        dialog.show()
    }

    /** Configure only public/documented search entry points.
     * No target-app private data, click automation, or inferred magic Extras. */
    private fun showAppSearchEditor(existing: NativeRouteStore.Rule?) {
        val wrap = ScrollView(this)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(7), dp(17), dp(9))
        }
        wrap.addView(fields)
        fun input(hint: String, value: String = ""): EditText = EditText(this).apply {
            this.hint = hint
            setSingleLine(true)
            textSize = 14f
            setText(value)
            OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this,
                OmniPalette.current(this@SearchSettingsActivity, prefs.theme))
            fields.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54)))
        }
        val name = input("显示名称，例如 地图搜索", existing?.name.orEmpty())
        val alias = input("搜索别名（可选，例如 map）", existing?.alias.orEmpty())
        val packageName = input("目标包名，例如 com.example.maps",
            existing?.packageName.orEmpty())
        val pick = Button(this).apply {
            text = "从已安装应用中选择"
            setOnClickListener {
                pickInstalledSearchApp(packageName) { pkg, title ->
                    packageName.setText(pkg)
                    if (name.text.isBlank()) name.setText(title + " 搜索")
                }
            }
        }
        fields.addView(pick)
        fields.addView(TextView(this).apply {
            text = "仅配置目标 App 已公开且支持的搜索接口；不能把任意 Activity 当作搜索入口。"
            textSize = 12f
            setPadding(0, dp(9), 0, dp(9))
            setTextColor(OmniPalette.current(this@SearchSettingsActivity, prefs.theme).secondary)
        })
        val types = listOf("public_intent", "public_deeplink",
            "public_activity", "public_web", "open_only", "search_page")
        val titles = listOf("公开搜索 Intent", "公开 Deep Link",
            "公开 Activity + Extras", "公开网页搜索", "仅打开 App（不传关键词）", "打开搜索页（可配置自动填词）")
        val method = Spinner(this).apply {
            adapter = ArrayAdapter(this@SearchSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item, titles)
            setSelection(types.indexOf(existing?.entryType ?: "public_intent").coerceAtLeast(0))
        }
        fields.addView(method)
        val url = input("公开 URI/HTTPS 模板，使用 {query}",
            existing?.urlTemplate.orEmpty())
        val action = input("公开搜索 Action（默认 ACTION_SEARCH）",
            existing?.intentAction.orEmpty())
        val extraKey = input("关键词 Extra 名称（例如 query）",
            existing?.queryKey ?: "query")
        val activityClass = input("公开 Activity 全限定类名（Deep Link 可留空）",
            existing?.targetClass.orEmpty())
        val dockSwitch = Switch(this).apply {
            text = "显示在悬浮搜索栏"
            isChecked = existing?.showInDock ?: true
        }
        fields.addView(dockSwitch)
        fun updateFields() {
            val type = types[method.selectedItemPosition.coerceIn(types.indices)]
            url.visibility = if (type in setOf("public_deeplink", "public_web")) View.VISIBLE else View.GONE
            action.visibility = if (type in setOf("public_intent", "public_activity")) View.VISIBLE else View.GONE
            extraKey.visibility = action.visibility
            activityClass.visibility = if (type in setOf("public_deeplink", "public_activity", "search_page")) View.VISIBLE else View.GONE
            dockSwitch.visibility = if (SearchSourcePolicy.canShowInDock("app_search", type)) View.VISIBLE else View.GONE
        }
        method.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?,
                                        position: Int, id: Long) { updateFields() }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateFields()
        fun draft(): NativeRouteStore.Rule {
            val type = types[method.selectedItemPosition.coerceIn(types.indices)]
            val pkg = packageName.text.toString().trim().ifBlank { null }
            val cls = activityClass.text.toString().trim().ifBlank { null }
            return NativeRouteStore.Rule(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.text.toString().trim(),
                alias = alias.text.toString().trim(),
                urlTemplate = if (type in setOf("public_deeplink", "public_web"))
                    url.text.toString().trim() else "",
                mode = if (type == "public_web") "system" else "specifiedApp",
                actionType = "app_search",
                packageName = pkg,
                targetClass = if (type in setOf("public_deeplink", "public_activity", "search_page"))
                    cls else null,
                searchPageFill = existing?.takeIf {
                    type == "search_page" && it.packageName == pkg && it.targetClass == cls
                }?.searchPageFill,
                enabled = existing?.enabled ?: true,
                iconKey = existing?.iconKey ?: "app",
                entryType = type,
                intentAction = if (type in setOf("public_intent", "public_activity"))
                    action.text.toString().trim() else "",
                queryKey = if (type in setOf("public_intent", "public_activity"))
                    extraKey.text.toString().trim() else "query",
                showInDock = SearchSourcePolicy.canShowInDock("app_search", type) && dockSwitch.isChecked)
        }
        fun nextRules(rule: NativeRouteStore.Rule) = if (existing == null) rules + rule
            else rules.map { if (it.id == existing.id) rule else it }
        val preview = Button(this).apply {
            text = "验证配置并预览传参（不启动 App）"
            setOnClickListener {
                runCatching {
                    val rule = draft()
                    NativeRouteStore.validateAll(nextRules(rule))
                    val result = NativeRouteStore.resolve("中文 搜索 & 空格",
                        rule, nextRules(rule), honorAlias = false)
                    val payload = if (rule.entryType in setOf("public_deeplink", "public_web"))
                        "生成地址：" + result.url
                    else if (rule.entryType == "open_only") "只打开目标应用主页；不传关键词"
                    else if (rule.usesSearchPageFill) "开启搜索填词服务后，会把测试关键词填入目标搜索框"
                    else if (rule.manualSearchPage) "打开 ${rule.targetClass}，请在目标应用输入关键词"
                    else "Action：" + rule.intentAction.ifBlank { "android.intent.action.SEARCH" } +
                        "\nExtra " + rule.queryKey + "：中文 搜索 & 空格"
                    "目标：" + rule.packageName + "\n方式：" + rule.entryType +
                        "\n" + payload + "\n此预览不代表目标 App 已验证支持。"
                }.onSuccess { explanation ->
                    AlertDialog.Builder(this@SearchSettingsActivity)
                        .setTitle("应用内部搜索预览")
                        .setMessage(explanation).setPositiveButton("关闭", null).show()
                }.onFailure { error ->
                    toast("配置校验失败：" + (error.message ?: "格式不正确"))
                }
            }
        }
        fields.addView(preview)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新增应用内部搜索" else "编辑应用内部搜索")
            .setView(wrap).setPositiveButton("保存", null)
            .setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rule = draft()
                val next = nextRules(rule)
                runCatching { NativeRouteStore.validateAll(next) }
                    .onFailure { toast("配置无效：" + (it.message ?: "请检查输入")) }
                    .onSuccess {
                        dialog.dismiss()
                        saveRules(next)
                    }
            }
        }
        dialog.show()
    }

    private fun pickInstalledSearchApp(target: EditText, onPick: (String, String) -> Unit) {
        io.execute {
            val result = runCatching {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                val pm = packageManager
                val found = if (Build.VERSION.SDK_INT >= 33)
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                else pm.queryIntentActivities(intent, 0)
                found.asSequence().mapNotNull { entry ->
                    val pkg = entry.activityInfo?.packageName ?: return@mapNotNull null
                    val label = runCatching { entry.loadLabel(pm)?.toString()?.take(80) }.getOrNull() ?: pkg
                    pkg to label
                }.distinctBy { it.first }.take(512)
                    .sortedWith(compareBy({ it.second }, { it.first })).toList()
            }
            ui.post {
                if (isFinishing || isDestroyed || !target.isAttachedToWindow) return@post
                result.onSuccess { apps ->
                    if (apps.isEmpty()) {
                        toast("系统未返回可选择的启动应用，请手动填写目标包名")
                        return@onSuccess
                    }
                    val container = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(6))
                    }
                    val search = EditText(this).apply {
                        hint = "按应用名或包名筛选"
                        setSingleLine(true)
                    }
                    val list = ListView(this)
                    val adapter = ArrayAdapter<String>(
                        this, android.R.layout.simple_list_item_1, mutableListOf<String>())
                    list.adapter = adapter
                    var visible = apps
                    fun filter(value: String) {
                        visible = apps.filter { it.first.contains(value, ignoreCase = true) ||
                            it.second.contains(value, ignoreCase = true) }
                        adapter.clear()
                        adapter.addAll(visible.map { it.second + "  ·  " + it.first })
                        adapter.notifyDataSetChanged()
                    }
                    filter("")
                    search.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int,
                                                       count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int,
                                                   count: Int) { filter(s?.toString().orEmpty()) }
                        override fun afterTextChanged(s: Editable?) {}
                    })
                    container.addView(search)
                    container.addView(list, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp((resources.configuration.screenHeightDp / 2).coerceIn(180, 380))))
                    val chooser = AlertDialog.Builder(this).setTitle("选择目标 App")
                        .setView(container).setNegativeButton("取消", null).create()
                    list.setOnItemClickListener { _, _, position, _ ->
                        val selected = visible.getOrNull(position) ?: return@setOnItemClickListener
                        onPick(selected.first, selected.second)
                        chooser.dismiss()
                    }
                    chooser.show()
                }.onFailure {
                    toast("读取应用列表失败，请手动输入目标包名")
                }
            }
        }
    }

    private fun confirmDelete(rule: NativeRouteStore.Rule) {
        if (rules.size <= 1) { toast("至少保留一条来源"); return }
        AlertDialog.Builder(this).setTitle("删除来源？")
            .setMessage("删除 " + rule.name + " 后不会自动替换默认来源。")
            .setPositiveButton("删除") { _, _ ->
                saveRules(rules.filterNot { it.id == rule.id })
            }.setNegativeButton("取消", null).show()
    }

    /**
     * Compare against the snapshot which produced this edit, but commit through
     * the store's synchronized update. Unrelated catalog additions survive.
     * A stale edit to the same rule or stale bulk import fails without writing.
     */
    private fun saveRules(
        updated: List<NativeRouteStore.Rule>,
        operation: SearchRuleEditPolicy.Operation = SearchRuleEditPolicy.Operation.INCREMENTAL
    ) {
        if (loading || ruleWriteInFlight) {
            toast("规则正在保存或刷新，请稍后重试")
            return
        }
        val observed = rules.toList()
        ruleWriteInFlight = true
        // Keep the filter EditText and scroll position; do not rebuild the page.
        if (sourceRows != null) renderSourceRows() else render()
        io.execute {
            val outcome = runCatching {
                NativeRouteStore.update(applicationContext) { latest ->
                    SearchRuleEditPolicy.reconcile(observed, updated, latest, operation)
                }
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                outcome.onFailure {
                    toast("保存结果未确认，已重新读取来源：" +
                        (it.message ?: "请核对后重试"))
                }
                reload()
            }
        }
    }

    private fun updatePrefs(change: (SearchUiPreferences) -> SearchUiPreferences) {
        io.execute {
            val result = runCatching { OmniUiPreferences.update(applicationContext, change) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { updated ->
                    val defaultOnly = sourceRows != null &&
                        prefs.copy(defaultRuleId = updated.defaultRuleId) == updated
                    prefs = updated
                    // Setting the default changes only source row badges.
                    if (defaultOnly) renderSourceRows() else render()
                }.onFailure { toast("偏好未保存：" + (it.message ?: "未知错误")) }
            }
        }
    }

    private fun changeSensitiveScope(scope: String, permission: String, enable: Boolean) {
        if (!enable) {
            updatePrefs { p -> p.copy(scopes = when (scope) {
                "contacts" -> p.scopes.copy(contacts = false)
                else -> p.scopes.copy(calendar = false)
            }) }
            return
        }
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            enableSensitiveScope(scope)
        } else {
            pendingScope = scope
            requestPermissions(arrayOf(permission), PERMISSION_CODE)
        }
    }

    @Deprecated("Android permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>,
                                            grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_CODE) return
        val scope = pendingScope
        pendingScope = null
        if (scope != null && grantResults.firstOrNull() ==
            PackageManager.PERMISSION_GRANTED) enableSensitiveScope(scope)
        else { toast("系统未授予权限，未启动敏感来源查询"); reload() }
    }

    private fun enableSensitiveScope(scope: String) {
        updatePrefs { p -> p.copy(scopes = if (scope == "contacts")
            p.scopes.copy(contacts = true) else p.scopes.copy(calendar = true)) }
    }

    private fun exportRules() {
        io.execute {
            val result = runCatching { NativeRouteStore.exportJson(applicationContext) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { raw ->
                    runCatching {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow Search JSON", raw))
                    }.onSuccess {
                        toast("规则已复制，请妥善保管并注意剪贴板隐私")
                    }.onFailure { toast("复制失败：" + (it.message ?: "剪贴板不可用")) }
                }.onFailure { toast("导出失败：" + (it.message ?: "未知错误")) }
            }
        }
    }

    private fun exportCorruptBackup() {
        io.execute {
            val result = runCatching {
                NativeRouteStore.exportCorruptBackup(applicationContext)
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { backup ->
                    if (backup == null) {
                        toast("没有隔离备份")
                        return@onSuccess
                    }
                    runCatching {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                            "OmniFlow Search recovery backup", backup))
                    }.onSuccess {
                        toast("隔离备份已复制，请妥善保管并注意剪贴板隐私")
                    }.onFailure { toast("复制失败：" + (it.message ?: "系统剪贴板不可用")) }
                }.onFailure { toast("读取隔离备份失败：" + (it.message ?: "无法读取")) }
            }
        }
    }

    private fun recoverCorruptedRules() {
        if (ruleWriteInFlight) return
        ruleWriteInFlight = true
        io.execute {
            val result = runCatching {
                NativeRouteStore.recoverCorruptedWithBackup(applicationContext)
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                ruleWriteInFlight = false
                result.onSuccess {
                    toast("损坏规则已隔离备份，默认来源已恢复")
                    reload()
                }.onFailure {
                    toast("未执行恢复：" + (it.message ?: "请先复制原始规则"))
                    reload()
                }
            }
        }
    }

    private fun exportCustomAdapters() {
        io.execute {
            val result = runCatching {
                SearchAppAdapterRegistry.exportCustom(applicationContext)
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { raw ->
                    runCatching {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(
                            "OmniFlow Search adapter candidates", raw))
                    }.onSuccess { toast("自定义适配器已复制（不含快捷 Intent）") }
                        .onFailure { toast("复制失败：" + (it.message ?: "系统剪贴板不可用")) }
                }.onFailure { toast("读取适配器失败：" + (it.message ?: "数据不可用")) }
            }
        }
    }

    private fun exportShortcutCandidates() {
        io.execute {
            val result = runCatching { SearchImportedShortcutRegistry.exportCustom(applicationContext) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { raw ->
                    runCatching {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow Search shortcut candidates", raw))
                    }.onSuccess { toast("快捷入口候选已复制") }
                        .onFailure { toast("复制失败：" + (it.message ?: "系统剪贴板不可用")) }
                }.onFailure { toast("读取候选失败：" + (it.message ?: "数据不可用")) }
            }
        }
    }

    private fun showShortcutCandidateImportDialog() {
        val field = EditText(this).apply {
            hint = "{\"schemaVersion\":1,\"shortcuts\":[...]}"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(128 * 1024))
            minLines = 5; maxLines = 9
            OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this,
                OmniPalette.current(this@SearchSettingsActivity, prefs.theme))
        }
        val dialog = AlertDialog.Builder(this).setTitle("导入应用快捷入口候选")
            .setMessage("替换导入候选清单，保留已保存的快捷入口。导入不会启动应用；" +
                "之后在对应应用的“快捷入口”中点击打开，长按收藏。建议先复制原候选 JSON。")
            .setView(field).setPositiveButton("检查 JSON", null).setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            val check = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            check.setOnClickListener {
                val raw = field.text.toString()
                check.isEnabled = false
                io.execute {
                    val result = runCatching {
                        SearchImportedShortcutRegistry.parse(raw) to SearchImportedShortcutRegistry.load(applicationContext)
                    }
                    ui.post {
                        if (isFinishing || isDestroyed || !dialog.isShowing) return@post
                        check.isEnabled = true
                        result.onFailure { toast("候选格式或现有数据无法读取：" + (it.message ?: "请检查 JSON")) }
                            .onSuccess { (entries, expected) ->
                                dialog.dismiss()
                                val preview = entries.take(6).joinToString("\n") { "${it.name} · ${it.packageName}" }
                                AlertDialog.Builder(this).setTitle("确认替换快捷入口候选？")
                                    .setMessage("将保存 ${entries.size} 条用户提供的入口。原已收藏项保持不变。\n\n" + preview +
                                        if (entries.size > 6) "\n另有 ${entries.size - 6} 条" else "")
                                    .setPositiveButton("确认导入") { _, _ ->
                                        io.execute {
                                            val saved = runCatching {
                                                SearchImportedShortcutRegistry.replaceCustom(applicationContext, raw, expected)
                                            }
                                            ui.post importComplete@{
                                                if (isFinishing || isDestroyed) return@importComplete
                                                saved.onSuccess { toast("已导入 $it 条候选，可在对应应用的快捷入口中查看") }
                                                    .onFailure { toast("导入未确认：" + (it.message ?: "请重新检查")) }
                                            }
                                        }
                                    }.setNegativeButton("取消", null).show()
                            }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showAdapterImportDialog() {
        val field = EditText(this).apply {
            hint = "{\"schemaVersion\":1,\"adapters\":[...]}"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(128 * 1024))
            minLines = 5
            maxLines = 9
            OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this,
                OmniPalette.current(this@SearchSettingsActivity, prefs.theme))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("导入应用搜索适配器候选")
            .setMessage("接受经校验的 HTTPS 模板，或标为 user_supplied 的公开应用搜索 URI。" +
                "导入会替换自定义适配器清单，不影响内置模板和已保存的搜索来源。" +
                "所有新候选必须在目标 App 上手动试运行，不能直接认定兼容。")
            .setView(field)
            .setPositiveButton("检查 JSON", null)
            .setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = field.text.toString()
                val parsed = runCatching { SearchAppAdapterRegistry.parse(raw) }
                parsed.onFailure { toast("适配器格式无效：" + (it.message ?: "解析失败")) }
                    .onSuccess { entries ->
                        dialog.dismiss()
                        AlertDialog.Builder(this)
                            .setTitle("确认替换自定义适配器候选？")
                            .setMessage("将保存 " + entries.size + " 条待验证模板。" +
                                " 不会覆盖现有搜索来源。建议先复制原自定义 JSON。")
                            .setPositiveButton("确认导入") { _, _ ->
                                io.execute {
                                    val result = runCatching {
                                        SearchAppAdapterRegistry.replaceCustom(
                                            applicationContext, raw)
                                    }
                                    ui.post {
                                        if (isFinishing || isDestroyed) return@post
                                        result.onSuccess { count ->
                                            toast("已导入 " + count +
                                                " 条候选，请进入入口目录试运行")
                                        }.onFailure {
                                            toast("适配器未确认保存：" +
                                                (it.message ?: "请核对后重试"))
                                        }
                                    }
                                }
                            }.setNegativeButton("取消", null).show()
                    }
            }
        }
        dialog.show()
    }

    private fun showImportDialog() {
        val field = EditText(this).apply {
            hint = "粘贴 Search 规则 JSON"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            OmniNativeUi.styleGlassInput(this@SearchSettingsActivity, this,
                OmniPalette.current(this@SearchSettingsActivity, prefs.theme))
            minLines = 5
            maxLines = 10
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val dialog = AlertDialog.Builder(this).setTitle("导入规则 JSON")
            .setMessage("导入前会校验全部来源；确认后将覆盖本机规则，不读取旧 Core 数据。")
            .setView(field)
            .setPositiveButton("检查格式", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = field.text.toString()
                val parsed = runCatching { NativeRouteStore.decode(raw) }
                parsed.onFailure { toast("JSON 校验失败：" + (it.message ?: "格式无效")) }
                    .onSuccess { items ->
                        dialog.dismiss()
                        AlertDialog.Builder(this).setTitle("确认覆盖全部来源？")
                            .setMessage("将以 " + items.size + " 条导入规则覆盖当前 " +
                                rules.size + " 条规则。建议先复制 JSON 备份。")
                            .setPositiveButton("确认导入") { _, _ ->
                                saveRules(items, operation = SearchRuleEditPolicy.Operation.REPLACE_ALL)
                            }.setNegativeButton("取消", null).show()
                    }
            }
        }
        dialog.show()
    }

    private fun showThemePicker() {
        val modes = listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)
        AlertDialog.Builder(this).setTitle("Search 外观")
            .setSingleChoiceItems(arrayOf("跟随系统", "浅色", "深色"),
                modes.indexOf(prefs.theme)) { dialog, index ->
                updatePrefs { it.copy(theme = modes[index]) }
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun heading(label: String): TextView {
        val p = OmniPalette.current(this, prefs.theme)
        val pageTitle = rows.childCount == 0
        val title = TextView(this).apply {
            text = label
            textSize = if (pageTitle) 22f else 14f
            setTextColor(if (pageTitle) p.text else p.secondary)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(2), if (pageTitle) dp(8) else dp(24), dp(2), dp(12))
        }
        if (pageTitle) {
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(OmniNativeUi.iconButton(this, "back", "返回搜索", p) {
                finish()
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(4) })
            header.addView(title, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            rows.addView(header)
        } else rows.addView(title)
        return title
    }

    private fun description(label: String) {
        val p = OmniPalette.current(this, prefs.theme)
        rows.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(p.secondary)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(3), dp(5), dp(3), dp(16))
        })
    }

    private fun actionButton(label: String, mutatesRules: Boolean = false, action: () -> Unit) {
        val p = OmniPalette.current(this, prefs.theme)
        val button = Button(this).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            OmniNativeUi.styleGlassButton(this@SearchSettingsActivity, this, p)
            minimumHeight = dp(52)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { action() }
        }
        rows.addView(if (mutatesRules) ruleControl(button) else button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
    }

    private fun <T : View> ruleControl(view: T): T = view.also {
        it.isEnabled = !loading && !ruleWriteInFlight
    }

    private fun settingSwitch(label: String, selected: Boolean, action: (Boolean) -> Unit) {
        val p = OmniPalette.current(this, prefs.theme)
        rows.addView(Switch(this).apply {
            text = label
            isChecked = selected
            textSize = 16f
            setTextColor(p.text)
            minimumHeight = dp(60)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = OmniNativeUi.interactiveGlassBackground(
                this@SearchSettingsActivity, p, 16, false)
            OmniNativeUi.tintGlassSwitch(this, p)
            setOnCheckedChangeListener { _, value -> action(value) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(7)
        })
    }

    private fun toast(text: String) {
        if (!isFinishing && !isDestroyed)
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density + .5f).toInt()
}
