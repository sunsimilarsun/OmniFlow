package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * Standalone Search launcher. The Core14 glass panel is reused, but nothing
 * here creates Flutter, Core MainActivity, WebView, Media3 or ZIP services.
 */
class SearchMainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val queryWorker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { task ->
            Thread(task, "omniflow-search-query").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }

    private lateinit var root: FrameLayout
    private lateinit var panel: FloatingSearchPanel
    private var sourceRules = emptyList<NativeRouteStore.Rule>()
    private var appearance = SearchUiPreferences()
    private var loading = true
    private var loadGeneration = 0L
    private var requestGeneration = 0L
    private var pending: Runnable? = null
    private var active: Future<*>? = null
    private var cancellation: CancellationSignal? = null
    private var blurEnabled = false
    private var blurListener: Consumer<Boolean>? = null
    private var iconGeneration = 0L
    private var resultScope = SearchResultScope.ALL
    private data class PresentedResult(
        val raw: String,
        val parsed: SearchQueryParser.Parsed,
        val items: List<NativeLocalSearch.Item>,
        val status: NativeLocalSearch.Result?
    )
    private var lastPresented: PresentedResult? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // The translucent Activity theme exposes the launcher / previous app.
        // Never let Android's default dim or an opaque decor fill turn it black.
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        panel = FloatingSearchPanel(this, { finish() }, { executeDefault() },
            { openSettings() }, { showMessage("AI 接口将在独立 AI APK 合同完成后开放") })
        panel.setAiVisible(false)
        panel.setMenuAction { showMenu() }
        panel.setResultScope(resultScope) { selected ->
            resultScope = selected
            val cached = lastPresented
            val query = panel.input.text.toString()
            if (cached != null && cached.raw == query)
                renderResults(cached.raw, cached.parsed, cached.items, cached.status)
            else scheduleSearch(query)
        }
        root.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        panel.input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                scheduleSearch(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        panel.input.setOnEditorActionListener { _, action, event ->
            when {
                event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                        submitSearch()
                    true
                }
                event == null && action == EditorInfo.IME_ACTION_SEARCH -> {
                    submitSearch(); true
                }
                else -> false
            }
        }
        installInsets()
        installBlur()
        readIncoming(intent)
        panel.clearResults()
        panel.message("输入关键词，搜索应用、快捷方式、系统设置或选择网页搜索来源")
        panel.input.requestFocus()
        ui.post {
            if (!isFinishing) {
                val ime = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                ime.showSoftInput(panel.input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadSettingsAndSources()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIncoming(intent)
    }

    override fun onDestroy() {
        cancelSearch()
        queryWorker.shutdownNow()
        if (Build.VERSION.SDK_INT >= 31) {
            blurListener?.let { listener ->
                runCatching { windowManager.removeCrossWindowBlurEnabledListener(listener) }
            }
        }
        blurListener = null
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener(null)
        super.onDestroy()
    }

    private fun readIncoming(intent: Intent?) {
        val data = when (intent?.action) {
            Intent.ACTION_SEND -> if (intent.type == "text/plain")
                intent.getStringExtra(Intent.EXTRA_TEXT) else null
            Intent.ACTION_PROCESS_TEXT ->
                intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        } ?: return
        if (data.length > 8192 || data.contains('\u0000')) {
            showMessage("外部文本过长或格式无效；未自动搜索和发送")
            return
        }
        panel.input.setText(data)
        panel.input.setSelection(data.length)
    }

    private fun cancelSearch() {
        requestGeneration++
        pending?.let(ui::removeCallbacks)
        pending = null
        cancellation?.cancel()
        cancellation = null
        active?.cancel(true)
        active = null
        queryWorker.purge()
    }

    private fun loadSettingsAndSources() {
        val loadId = ++loadGeneration
        Thread({
            val result = runCatching {
                val prefs = OmniUiPreferences.read(applicationContext)
                val rules = NativeRouteStore.loadAll(applicationContext)
                prefs to rules
            }
            ui.post {
                if (isFinishing || isDestroyed || loadGeneration != loadId) return@post
                loading = false
                result.onSuccess { (prefs, rules) ->
                    appearance = prefs
                    sourceRules = rules
                    applyTheme()
                    paintSources()
                    scheduleSearch(panel.input.text.toString())
                }.onFailure { error ->
                    sourceRules = emptyList()
                    panel.clearResults()
                    panel.message("搜索配置读取失败：" + (error.message ?: "未知错误") +
                        "。原有配置未被覆盖，请到 Search 设置中检查。")
                    paintSources()
                }
            }
        }, "search-load-rules").start()
    }

    private fun scheduleSearch(raw: String) {
        cancelSearch()
        lastPresented = null
        panel.clearResults()
        if (raw.isBlank()) {
            showLanding()
            return
        }
        panel.message("正在检索…")
        val generation = requestGeneration
        val signal = CancellationSignal()
        val queryScopes = appearance.scopes
        cancellation = signal
        val task = Runnable {
            if (isFinishing || isDestroyed || requestGeneration != generation) return@Runnable
            try {
                active = queryWorker.submit {
                    val outcome = runCatching {
                        signal.throwIfCanceled()
                        val parsed = SearchQueryParser.parse(raw, sourceAliases(),
                            NativeSearchUtilities::looksLikeCalculation)
                        val actual = if (parsed.kind == SearchQueryParser.Kind.COMMAND)
                            parsed.text else raw.trim()
                        val variants = when {
                            parsed.kind == SearchQueryParser.Kind.URL ||
                            parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT ||
                            !NativeLocalSearch.shouldSearchLocal(actual) -> emptyList()
                            parsed.terms.size > 1 -> parsed.terms.distinct().take(4)
                            else -> listOf(actual)
                        }
                        val results = variants.filter { NativeLocalSearch.shouldSearchLocal(it) }
                            .map { variant ->
                                signal.throwIfCanceled()
                                NativeLocalSearch.search(applicationContext, variant,
                                    signal, queryScopes)
                            }
                        val fullQueryAppHits = if (queryScopes.apps && results.isNotEmpty() &&
                            parsed.terms.size > 1) {
                            NativeLocalSearch.searchSpacedAppName(applicationContext, actual, signal).toSet()
                        } else emptySet()
                        val merged = results.flatMap { it.items } + fullQueryAppHits
                        val ordered = UnifiedSearchRanking.order(merged, actual,
                            { resultKey(it) }, { it.kind }, { it.title },
                            { it.subtitle }, { it.rank }, limit = 56, fullQueryAppHits = fullQueryAppHits)
                        Triple(parsed, ordered, results.firstOrNull())
                    }
                    ui.post {
                        if (isFinishing || isDestroyed || requestGeneration != generation)
                            return@post
                        outcome.onSuccess { (parsed, items, status) ->
                            lastPresented = PresentedResult(raw, parsed, items, status)
                            renderResults(raw, parsed, items, status)
                        }.onFailure { error ->
                            if (error !is OperationCanceledException)
                                showMessage("搜索暂不可用；" +
                                    (error.message ?: "请稍后重试"))
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                showMessage("搜索任务繁忙，请稍后重试")
            }
        }
        pending = task
        ui.postDelayed(task, 180L)
    }

    private fun sourceAliases(): Map<String, String> = sourceRules.asSequence()
        .filter { it.enabled && it.alias.isNotBlank() && it.acceptsQuery }.associate { it.alias to it.id }

    private fun resultKey(item: NativeLocalSearch.Item): String = when (item.kind) {
        "app" -> "app:" + item.packageName.orEmpty()
        "shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
        "picked_shortcut" -> "picked:" + item.packageName + "/" + item.shortcutId
        "configured_shortcut" -> "configured:" + item.routeRuleId
        "contact" -> "contact:" + item.id
        "calendar" -> "calendar:" + item.id
        "setting" -> "setting:" + item.settingId
        "calculator" -> "calculator:" + item.copyText
        else -> item.kind + ":" + item.title + ":" + item.id
    }

    private fun renderResults(raw: String, parsed: SearchQueryParser.Parsed,
                              items: List<NativeLocalSearch.Item>, status: NativeLocalSearch.Result?) {
        panel.clearResults()
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            val target = sourceRules.firstOrNull { it.id == parsed.sourceId }
            panel.message(if (target != null) "可输入别名后接关键词使用 " + target.name +
                "；默认来源保持不变。" else "请在别名后输入搜索词")
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.URL) {
            panel.results.addView(panel.card("打开链接", raw, "globe") {
                val chosen = defaultRule()
                if (chosen == null) showMessage("请选择一个搜索来源")
                else executeRule(chosen, raw)
            })
            return
        }
        val visible = items.filter { SearchResultScope.accepts(resultScope, it.kind) }
        panel.resultHeading("匹配结果 · " + visible.size, "本机结果")
        for (hit in visible) {
            val glyph = when (hit.kind) {
                "configured_shortcut", "picked_shortcut" -> "shortcut"
                "setting" -> "settings"
                "calculator" -> "calculator"
                else -> hit.kind
            }
            panel.results.addView(panel.cardWithIcon(hit.title, hit.subtitle, glyph,
                bindIcon = { image -> bindResultIcon(hit, image) }) {
                NativeLocalSearch.openAsync(this, hit) { result ->
                    if (isFinishing || isDestroyed) return@openAsync
                    result.onSuccess { if (hit.kind != "calculator") finish() }
                        .onFailure { showMessage(it.message ?: "所选结果已失效") }
                }
            })
        }
        if (visible.isEmpty()) panel.message(
            if (items.isEmpty()) "没有匹配的本机结果；可以点击下方其他搜索来源"
            else "当前类别没有匹配项；可切换为“全部”查看其他结果")
        if (status?.shortcutStatus == "host_permission_required")
            panel.message("Android 未授予系统快捷方式访问资格；可以在设置中添加已知的公开入口")
        if (status?.pickedShortcutStatus == "query_failed")
            panel.message("已选择的快捷方式读取失败，原数据未覆盖；请到来源与快捷入口管理中检查")
        if (status?.contactsStatus == "permission_denied" ||
            status?.calendarStatus == "permission_denied")
            panel.message("联系人或日程未授权；可在 Search 设置中按需开启")
        if (status?.appDiscoveryStatus == "query_failed")
            panel.message("系统没有成功返回应用列表，不能将失败当成无匹配")
        val chosen = sourceRules.firstOrNull { it.id == parsed.sourceId && it.enabled && it.acceptsQuery }
            ?: defaultRule()
        // Web routing is distinct from a local-result filter; show the action
        // only in the complete view, just as the Demo keeps Dock targets direct.
        if (resultScope == SearchResultScope.ALL) {
            if (chosen != null) panel.results.addView(panel.card(
                "使用 " + chosen.name + " 搜索", raw, "search") { executeRule(chosen, raw) })
            else panel.message("默认搜索来源不可用，请在来源与快捷入口管理中设置")
        }
    }

    private fun showLanding() {
        panel.clearResults()
        if (sourceRules.isEmpty()) {
            panel.message("正在读取搜索来源，或尚未添加搜索来源")
            return
        }
        val directEntries = sourceRules.filter { it.enabled &&
            (it.actionType in setOf("activity", "deepLink") ||
                it.actionType == "app_search" && it.entryType == "open_only") }
        panel.resultHeading(if (resultScope == SearchResultScope.SHORTCUT ||
            resultScope == SearchResultScope.ALL) "快捷入口" else "本机搜索",
            if (directEntries.isEmpty()) "" else "直接打开")
        if (resultScope !in setOf(SearchResultScope.ALL, SearchResultScope.SHORTCUT)) {
            panel.message("输入关键词后查看该类别的本机搜索结果")
            return
        }
        if (directEntries.isEmpty()) {
            panel.message("输入关键词搜索本机内容；可从菜单添加快捷入口")
            return
        }
        directEntries.take(8).forEach { rule ->
            panel.results.addView(panel.card(rule.name, "直接打开 · " +
                rule.packageName.orEmpty(), "shortcut") { executeRule(rule, "") })
        }
    }

    private fun submitSearch() {
        val input = panel.input.text.toString().trim()
        if (input.isEmpty()) {
            showMessage("请输入关键词")
            return
        }
        val parsed = SearchQueryParser.parse(input, sourceAliases(),
            NativeSearchUtilities::looksLikeCalculation)
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            panel.clearResults()
            panel.message("请在来源别名后继续输入关键词；不会改变默认搜索方式。")
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.FORMULA) {
            scheduleSearch(input); return
        }
        val chosen = sourceRules.firstOrNull { it.id == parsed.sourceId && it.enabled && it.acceptsQuery }
            ?: defaultRule()
        if (chosen == null) showMessage("默认搜索来源不可用；请打开统一来源管理")
        else executeRule(chosen, input)
    }

    private fun defaultRule(): NativeRouteStore.Rule? {
        val id = SearchSourcePolicy.defaultId(appearance.defaultRuleId, sourceRules.map {
            SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
        })
        return sourceRules.firstOrNull { it.id == id }
    }

    private fun executeDefault() {
        val rule = defaultRule()
        if (rule == null) showMessage("默认搜索来源不可用，请在统一管理页面设置")
        else executeRule(rule, panel.input.text.toString(), directTarget = true)
    }

    private fun executeRule(rule: NativeRouteStore.Rule, input: String, directTarget: Boolean = false) {
        if (rule.acceptsQuery && input.isBlank()) {
            panel.input.requestFocus()
            showMessage("请先输入要搜索的关键词")
            return
        }
        try {
            val route = NativeRouteStore.resolve(input, rule, sourceRules, honorAlias = !directTarget)
            NativeRouteDispatch.execute(this, route) { url ->
                AlertDialog.Builder(this).setTitle("打开 OmniFlow Browser")
                    .setMessage("Browser 属于独立 APK。若未安装，可以主动选择系统浏览器。")
                    .setPositiveButton("使用系统浏览器") { _, _ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                        }.onFailure { showMessage("系统浏览器无法打开：" + it.javaClass.simpleName) }
                    }.setNegativeButton("取消", null).show()
            }
        } catch (error: Exception) {
            showMessage("无法打开所选来源：" + (error.message ?: "目标不可用") +
                "；没有自动切换目标")
        }
    }

    /** Legacy v1 rules may still carry a generic globe icon. Preserve their
     * identity and show a recognizable source glyph without rewriting settings. */
    private fun sourceGlyph(rule: NativeRouteStore.Rule): String =
        if (rule.iconKey != "globe") rule.iconKey
        else when (rule.id.lowercase(java.util.Locale.ROOT)) {
            "google" -> "google"
            "bing" -> "bing"
            "bilibili" -> "bilibili"
            "zhihu" -> "zhihu"
            else -> rule.iconKey
        }

    /** The upper-left glyph always represents the persisted default.
     * Dock buttons dispatch directly and never mutate selection/preferences. */
    private fun paintSources() {
        panel.setSourceLabelVisibility(appearance.showSourceLabels)
        panel.sources.removeAllViews()
        val chosen = defaultRule()
        panel.selected(chosen?.name ?: "默认来源不可用", chosen?.let(::sourceGlyph) ?: "search")
        iconGeneration++
        val epoch = iconGeneration
        if (chosen != null) {
            loadSourceIcon(chosen, panel.selectedIconView, epoch)
        }
        for (rule in sourceRules.filter { it.dockVisible }) {
            val tile = panel.sourceTileWithIcon(rule.name,
                if (rule.packageName != null) "app" else sourceGlyph(rule),
                selected = false, showLabel = appearance.showSourceLabels,
                onTap = { executeRule(rule, panel.input.text.toString(), directTarget = true) },
                onLongPress = { openSettings() },
                bindIcon = { image -> loadSourceIcon(rule, image, epoch) })
            panel.sources.addView(tile)
        }
        panel.finishSources { showDiagnostics() }
    }

    private fun loadSourceIcon(rule: NativeRouteStore.Rule, image: ImageView, epoch: Long) {
        val value = appearance.sourceIcons[rule.id] ?: if (rule.packageName != null)
            "app:" + rule.packageName else rule.iconKey
        if (!value.startsWith("app:") && !value.startsWith("pack:")) return
        NativeSearchIconResolver.load(applicationContext, value, rule.packageName,
            rule.targetClass, dp(32), OmniPalette.current(this, appearance.theme).accent) { bitmap ->
            if (bitmap != null && epoch == iconGeneration && image.isAttachedToWindow)
                image.setImageDrawable(BitmapDrawable(resources, bitmap))
        }
    }

    private fun bindResultIcon(item: NativeLocalSearch.Item, image: ImageView) {
        val pkg = item.packageName ?: return
        NativeSearchIconResolver.load(applicationContext, "app:" + pkg, pkg,
            item.componentName, dp(32), OmniPalette.current(this, appearance.theme).accent) { bmp ->
            if (bmp != null && image.isAttachedToWindow)
                image.setImageDrawable(BitmapDrawable(resources, bmp))
        }
    }

    private fun showMenu() {
        val actions = listOf(
            SearchGlassMenu.Item("搜索来源与快捷入口",
                "网页搜索、应用内部搜索、快捷动作统一管理", "layers") {
                openSettings()
            },
            SearchGlassMenu.Item("刷新本机搜索",
                "重新读取应用和系统快捷入口", "refresh") {
                NativeLocalSearch.invalidateCaches()
                scheduleSearch(panel.input.text.toString())
            },
            SearchGlassMenu.Item("主题",
                "浅色、深色或跟随系统", "theme") { showThemeChooser() },
            SearchGlassMenu.Item("显示/隐藏来源名称",
                "仅影响底部搜索来源 Dock", "settings") {
                updateAppearance { p -> p.copy(showSourceLabels = !p.showSourceLabels) }
            },
            SearchGlassMenu.Item("启动诊断",
                "查看已连接来源与系统权限限制", "shield") { showDiagnostics() }
        )
        // OEM dialog drawing is cosmetic: retain a standard platform fallback.
        runCatching { SearchGlassMenu.show(this, "Search 菜单", actions) }
            .onFailure { error ->
                android.util.Log.e("OmniFlowSearch", "Glass menu fallback", error)
                AlertDialog.Builder(this).setTitle("Search 菜单")
                    .setItems(actions.map { it.label }.toTypedArray()) { _, index ->
                        actions.getOrNull(index)?.onSelect?.invoke()
                    }.show()
            }
    }

    private fun showThemeChooser() {
        AlertDialog.Builder(this).setTitle("界面主题")
            .setSingleChoiceItems(arrayOf("跟随系统", "浅色", "深色"),
                listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)
                    .indexOf(appearance.theme)) { dialog, index ->
                val chosen = listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)[index]
                updateAppearance { it.copy(theme = chosen) }
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun updateAppearance(transform: (SearchUiPreferences) -> SearchUiPreferences) {
        Thread({
            val value = runCatching { OmniUiPreferences.update(applicationContext, transform) }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                value.onSuccess { appearance = it; applyTheme(); paintSources() }
                    .onFailure { showMessage("外观设置未保存：" + it.javaClass.simpleName) }
            }
        }, "search-appearance-write").start()
    }

    private fun openSettings() {
        // A package/ROM launch failure should not take down the active Search UI.
        // Target-Activity lifecycle failures are handled inside its own startup.
        try {
            startActivity(Intent(this, SearchSettingsActivity::class.java))
        } catch (error: RuntimeException) {
            android.util.Log.e("OmniFlowSearch", "Open source manager failed", error)
            showMessage("暂时无法打开搜索来源与快捷入口，请查看 Search 启动诊断")
        }
    }

    private fun showDiagnostics() {
        AlertDialog.Builder(this).setTitle("Search 独立 APK 诊断")
            .setMessage("包名：" + packageName + "\n系统 API：" + Build.VERSION.SDK_INT +
                "\n来源数量：" + sourceRules.size +
                "\n应用查询：按输入后异步执行\n联系人/日程：需单独授权\n" +
                "其他 OmniFlow APK 不参与启动")
            .setPositiveButton("关闭", null).show()
    }

    private fun showMessage(text: String) {
        if (!this::panel.isInitialized) Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        else panel.notice(text)
    }

    private fun applyTheme() {
        val palette = OmniPalette.current(this, appearance.theme)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        panel.setPalette(palette)
        // Both colors have real alpha. Do not render a near-black fullscreen scrim.
        window.setBackgroundDrawable(ColorDrawable(
            if (blurEnabled) palette.backdrop else palette.fallbackBackdrop))
        panel.setBackgroundBlurEnabled(blurEnabled)
    }

    /** Search occupies the whole translucent window, not a floating dialog.
     * Blur BEHIND is required here; background blur alone does not blur an
     * entire non-floating Activity on all Android 12+ devices. */
    @android.annotation.TargetApi(31)
    private fun configureSystemBlur(enabled: Boolean): Boolean = runCatching {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        val params = window.attributes
        params.setBlurBehindRadius(if (enabled) dp(38) else 0)
        window.attributes = params
        true
    }.getOrElse {
        window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        false
    }

    private fun updateWindowBlur(enabled: Boolean) {
        val applied = if (Build.VERSION.SDK_INT >= 31) configureSystemBlur(enabled) else false
        blurEnabled = enabled && applied
        applyTheme()
    }

    private fun installBlur() {
        // API 24–30 and OEMs with blur disabled still show the prior window,
        // covered only by an understated translucent contrast tint.
        if (Build.VERSION.SDK_INT < 31) {
            updateWindowBlur(false)
            return
        }
        val listener = Consumer<Boolean> { enabled ->
            if (!isFinishing && !isDestroyed) updateWindowBlur(enabled)
        }
        blurListener = listener
        val available = runCatching {
            windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener)
            windowManager.isCrossWindowBlurEnabled
        }.getOrDefault(false)
        updateWindowBlur(available)
    }

    private fun installInsets() {
        if (Build.VERSION.SDK_INT < 35) return
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or
                WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val p = RouterInsetsPolicy.padding(Build.VERSION.SDK_INT,
                RouterInsetsPolicy.Edges(bars.left, bars.top, bars.right, bars.bottom),
                RouterInsetsPolicy.Edges(ime.left, ime.top, ime.right, ime.bottom))!!
            view.setPadding(p.left, p.top, p.right, p.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + .5f).toInt()
}
