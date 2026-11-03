package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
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
import android.os.SystemClock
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
    private var savedSystemShortcuts = emptyMap<String, NativeSystemShortcutStore.Ref>()
    private val savingSystemShortcuts = mutableSetOf<String>()
    private var appearance = SearchUiPreferences()
    private var loading = true
    private var preferencesLoaded = false
    private var configurationReady = false
    private var lastInputAtMs: Long? = null
    private val resultBinder = SearchFrameBatcher(
        { root.postOnAnimation(it) }, { root.removeCallbacks(it) })
    private val sourceBinder = SearchFrameBatcher(
        { root.postOnAnimation(it) }, { root.removeCallbacks(it) })
    private var loadGeneration = 0L
    private var requestGeneration = 0L
    private var pending: Runnable? = null
    private var active: Future<*>? = null
    private var cancellation: CancellationSignal? = null
    private var blurEnabled = false
    private lateinit var componentGlass: SearchComponentGlass
    private var iconGeneration = 0L
    private var resultScope = SearchResultScope.ALL
    private var displayOptions = SearchDisplayOptions()
    private var transientDialog: Dialog? = null
    private var resumedForInput = false
    private var launchKeyboardPending = false
    private var keyboardAttemptsRemaining = 0
    private val showLaunchKeyboard = Runnable { showPendingLaunchKeyboard() }
    private data class ConfigurationSearchState(val query: String, val scope: String, val scrolls: Map<String, Int>)
    private data class PresentedResult(val raw: String, val batch: QueryBatch)
    private var lastPresented: PresentedResult? = null
    private var scrollQuery = ""
    private val scopeScrolls = mutableMapOf<String, Int>()
    private var presentationGeneration = 0L
    private var presentationComplete = false
    private var defaultSelectionBusy = false
    private var sessionGeneration = 0L
    private data class QueryBatch(val parsed: SearchQueryParser.Parsed,
        val items: List<NativeLocalSearch.Item>, val status: NativeLocalSearch.Result?,
        val staticReadFailed: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        panel = FloatingSearchPanel(this, { finish() }, { executeDefault() },
            { openSettings() }, { showMessage("AI 接口尚未接入") })
        panel.setAiVisible(false)
        panel.setMenuAction { showMenu() }
        panel.setSourceLongPressAction { openSettings() }
        panel.setResultScope(resultScope, ::selectResultScope)
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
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
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) submitSearch()
                    true
                }
                event == null && action == EditorInfo.IME_ACTION_SEARCH -> { submitSearch(); true }
                else -> false
            }
        }
        installInsets(); installBlur()
        val retained = lastNonConfigurationInstance as? ConfigurationSearchState
        if (retained == null) openSearchSession(intent) else restoreConfigurationSearch(retained)
    }
    override fun onResume() {
        super.onResume()
        resumedForInput = true
        NativeShortcutSearch.invalidate()
        componentGlass.start()
        loadSettingsAndSources()
        scheduleLaunchKeyboard()
    }
    override fun onPause() {
        resumedForInput = false
        sessionGeneration++
        if (presentationComplete) scopeScrolls[resultScope] = panel.resultScroll.scrollY
        dismissTransientDialog()
        launchKeyboardPending = false
        ui.removeCallbacks(showLaunchKeyboard)
        loadGeneration++
        cancelSearch()
        sourceBinder.cancel()
        componentGlass.stop()
        super.onPause()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); openSearchSession(intent)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) scheduleLaunchKeyboard()
    }
    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any? = if (this::panel.isInitialized)
        ConfigurationSearchState(panel.input.text.toString(), resultScope, scopeScrolls.toMap()) else null
    override fun onDestroy() {
        launchKeyboardPending = false
        ui.removeCallbacks(showLaunchKeyboard)
        dismissTransientDialog()
        cancelSearch(); sourceBinder.cancel(); queryWorker.shutdownNow(); componentGlass.stop()
        if (Build.VERSION.SDK_INT >= 35) root.setOnApplyWindowInsetsListener(null)
        super.onDestroy()
    }
    /** New launch ONLY: permission/picker returns must not reset the current flow. */
    private fun openSearchSession(incoming: Intent?) {
        sessionGeneration++
        scopeScrolls.clear(); scrollQuery = ""
        hideCurrentTaskFromRecents(); dismissTransientDialog(); cancelSearch()
        lastPresented = null
        lastInputAtMs = null
        resultScope = SearchResultScope.ALL
        panel.setResultScope(resultScope, ::selectResultScope)
        panel.input.setText(""); panel.clearResults(); panel.resultScroll.scrollTo(0, 0)
        showLanding(); readIncoming(incoming)
        launchKeyboardPending = true; keyboardAttemptsRemaining = 3
        panel.input.requestFocus(); scheduleLaunchKeyboard()
    }
    private fun restoreConfigurationSearch(state: ConfigurationSearchState) {
        hideCurrentTaskFromRecents()
        scrollQuery = state.query; scopeScrolls.putAll(state.scrolls)
        resultScope = state.scope.takeIf(SearchResultScope::valid) ?: SearchResultScope.ALL
        panel.setResultScope(resultScope, ::selectResultScope)
        panel.input.setText(state.query); panel.input.setSelection(state.query.length)
        panel.input.requestFocus()
    }
    private fun selectResultScope(selected: String) {
        if (!SearchResultScope.valid(selected) || selected == resultScope) return
        if (presentationComplete) scopeScrolls[resultScope] = panel.resultScroll.scrollY
        resultBinder.cancel()
        presentationGeneration++
        resultScope = selected
        panel.setResultScope(selected, ::selectResultScope)
        presentCurrentResults()
    }
    private fun presentCurrentResults() {
        val cached = lastPresented
        val query = panel.input.text.toString()
        if (cached != null && cached.raw == query) {
            val b = cached.batch
            renderResults(query, b.parsed, b.items, b.status, b.staticReadFailed)
        } else if (query.isBlank()) {
            showLanding()
        }
        // An in-flight query will render with the current scope and default source.
    }
    private fun restoreScopeScroll(epoch: Long) {
        panel.resultScroll.postOnAnimation {
            if (!resumedForInput || isDestroyed || isFinishing || epoch != presentationGeneration) return@postOnAnimation
            panel.resultScroll.scrollTo(0, scopeScrolls[resultScope] ?: 0)
            presentationComplete = true
        }
    }
    @Suppress("DEPRECATION")
    private fun hideCurrentTaskFromRecents() {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        runCatching {
            manager.appTasks.firstOrNull { task ->
                val info = task.taskInfo
                info.id == taskId && info.baseIntent.component?.packageName == packageName
            }?.setExcludeFromRecents(true)
        }.onFailure { android.util.Log.w("OmniFlowSearch", "Current task visibility update unavailable", it) }
    }
    private fun scheduleLaunchKeyboard() {
        // The first asynchronous preference read decides keyboard behavior; never flash it when disabled.
        if (!preferencesLoaded || !displayOptions.keyboard || !launchKeyboardPending || !resumedForInput ||
            !hasWindowFocus() || isFinishing || isDestroyed || !this::panel.isInitialized) return
        ui.removeCallbacks(showLaunchKeyboard); ui.post(showLaunchKeyboard)
    }
    private fun showPendingLaunchKeyboard() {
        if (!displayOptions.keyboard || !launchKeyboardPending || !resumedForInput || !hasWindowFocus() ||
            isFinishing || isDestroyed || !panel.input.isAttachedToWindow) return
        panel.input.requestFocus()
        val ime = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        if (ime.showSoftInput(panel.input, InputMethodManager.SHOW_IMPLICIT)) launchKeyboardPending = false
        else if (--keyboardAttemptsRemaining > 0) ui.postDelayed(showLaunchKeyboard, 80L)
        else launchKeyboardPending = false
    }
    private fun trackTransientDialog(dialog: Dialog?, onDismiss: () -> Unit = {}) {
        dismissTransientDialog(); transientDialog = dialog
        dialog?.setOnDismissListener {
            if (transientDialog === dialog) transientDialog = null
            onDismiss()
        }
    }
    private fun dismissTransientDialog() {
        val dialog = transientDialog; transientDialog = null; dialog?.dismiss()
    }

    private fun readIncoming(intent: Intent?) {
        val data = try {
            when (intent?.action) {
                Intent.ACTION_SEND -> if (intent.type == "text/plain")
                    intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null
                Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
                else -> null
            }
        } catch (_: RuntimeException) { showMessage("外部文本格式无效；未自动搜索和发送"); return } ?: return
        if (data.length > 8192 || data.contains('\u0000')) {
            showMessage("外部文本过长或格式无效；未自动搜索和发送"); return
        }
        panel.input.setText(data); panel.input.setSelection(data.length)
    }

    private fun cancelSearch() {
        presentationGeneration++
        presentationComplete = false
        resultBinder.cancel()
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
        loading = true
        configurationReady = false
        preferencesLoaded = false
        cancelSearch()
        Thread({
            val result = runCatching {
                val prefs = OmniUiPreferences.read(applicationContext)
                val options = runCatching { SearchDisplayOptions.read(applicationContext) }
                    .getOrDefault(SearchDisplayOptions(keyboard = false, material = "highcontrast"))
                // Keyboard readiness must not wait for parsing/validating up to 200 rules.
                // This post precedes the rules post on the same main-thread Handler.
                ui.post {
                    if (isFinishing || isDestroyed || loadGeneration != loadId) return@post
                    appearance = prefs
                    displayOptions = options
                    preferencesLoaded = true
                    applyTheme()
                    scheduleLaunchKeyboard()
                }
                val rules = NativeRouteStore.loadAll(applicationContext)
                val shortcuts = runCatching { NativeSystemShortcutStore.load(applicationContext) }
                rules to shortcuts
            }
            ui.post {
                if (isFinishing || isDestroyed || loadGeneration != loadId) return@post
                loading = false
                result.onSuccess { (rules, shortcuts) ->
                    configurationReady = true
                    sourceRules = rules
                    savedSystemShortcuts = shortcuts.getOrDefault(emptyList()).associateBy { it.key }
                    paintSources()
                    lastInputAtMs = null
                    scheduleSearch(panel.input.text.toString())
                    shortcuts.onFailure { showMessage("已添加的系统快捷方式读取失败，请进入清单核对") }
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
        if (scrollQuery != raw) { scrollQuery = raw; scopeScrolls.clear() }
        cancelSearch()
        lastPresented = null
        panel.clearResults()
        if (raw.isBlank()) {
            lastInputAtMs = null
            showLanding()
            return
        }
        // Do not query with default scopes/aliases before the saved configuration arrives.
        if (loading) { panel.message("正在读取搜索配置…"); return }
        if (!configurationReady) { panel.message("搜索配置尚不可用；请到设置中检查"); return }
        val inputAt = SystemClock.uptimeMillis()
        val delayMs = SearchPerformancePolicy.queryDelayMs(lastInputAtMs, inputAt)
        lastInputAtMs = inputAt
        panel.message("正在检索…")
        val generation = requestGeneration
        val signal = CancellationSignal()
        val queryScopes = appearance.scopes
        val aliases = sourceAliases()
        val rules = sourceRules
        cancellation = signal
        val task = Runnable {
            if (isFinishing || isDestroyed || requestGeneration != generation) return@Runnable
            try {
                active = queryWorker.submit {
                    val outcome = runCatching {
                        signal.throwIfCanceled()
                        val parsed = parseInput(raw, aliases, rules)
                        val actual = if (parsed.kind == SearchQueryParser.Kind.COMMAND)
                            parsed.text else raw.trim()
                        val shortcutCommand = parsed.sourceId != null && rules.any {
                            it.id == parsed.sourceId && NativeLocalSearch.isConfiguredShortcut(it)
                        }
                        val variants = when {
                            shortcutCommand -> emptyList()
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
                        val staticResult = if (!shortcutCommand && queryScopes.apps &&
                            parsed.kind in setOf(SearchQueryParser.Kind.TEXT, SearchQueryParser.Kind.COMMAND) &&
                            NativeLocalSearch.shouldSearchLocal(actual))
                            runCatching { NativeStaticShortcutStore.search(applicationContext, actual) }
                        else kotlin.Result.success(emptyList<NativeLocalSearch.Item>())
                        val fullQueryAppHits = if (queryScopes.apps && results.isNotEmpty() &&
                            parsed.terms.size > 1) {
                            NativeLocalSearch.searchSpacedAppName(applicationContext, actual, signal).toSet()
                        } else emptySet()
                        signal.throwIfCanceled()
                        val merged = results.flatMap { it.items } + staticResult.getOrDefault(emptyList()) + fullQueryAppHits
                        val ordered = UnifiedSearchRanking.order(merged, actual,
                            { resultKey(it) }, { it.kind }, { it.title },
                            { it.subtitle }, { it.rank }, limit = 56, fullQueryAppHits = fullQueryAppHits)
                        QueryBatch(parsed, ordered, results.firstOrNull(), staticResult.isFailure)
                    }
                    ui.post {
                        if (isFinishing || isDestroyed || requestGeneration != generation)
                            return@post
                        outcome.onSuccess { batch ->
                            val (parsed, items, status, staticReadFailed) = batch
                            lastPresented = PresentedResult(raw, batch)
                            renderResults(raw, parsed, items, status, staticReadFailed)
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
        ui.postDelayed(task, delayMs)
    }

    private fun sourceAliases(): Map<String, String> = sourceRules.asSequence()
        .filter { it.enabled && it.alias.isNotBlank() }.associate { it.alias to it.id }

    private fun parseInput(raw: String, aliases: Map<String, String>, rules: List<NativeRouteStore.Rule>): SearchQueryParser.Parsed {
        if (raw.trimStart().startsWith("@")) {
            val names = rules.asSequence().filter { it.enabled && it.acceptsQuery }.flatMap { rule ->
                sequenceOf(rule.name.trim() to rule.id, rule.alias to rule.id)
            }
            return SearchQueryParser.parseNamed(raw, names)
        }
        return SearchQueryParser.parse(raw, aliases, NativeSearchUtilities::looksLikeCalculation)
    }

    private fun resultKey(item: NativeLocalSearch.Item): String = when (item.kind) {
        "app" -> "app:" + item.packageName.orEmpty()
        "shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
        "picked_shortcut" -> "picked:" + item.packageName + "/" + item.shortcutId
        "configured_shortcut" -> "configured:" + item.routeRuleId
        "static_shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
        "contact" -> "contact:" + item.id
        "calendar" -> "calendar:" + item.id
        "setting" -> "setting:" + item.settingId
        "calculator" -> "calculator:" + item.copyText
        else -> item.kind + ":" + item.title + ":" + item.id
    }

    private fun renderResults(raw: String, parsed: SearchQueryParser.Parsed,
                              items: List<NativeLocalSearch.Item>, status: NativeLocalSearch.Result?,
                              staticReadFailed: Boolean = false) {
        val presentation = ++presentationGeneration
        presentationComplete = false
        resultBinder.cancel()
        panel.clearResults()
        val shortcut = shortcutFor(parsed)
        if (shortcut != null) {
            if (appearance.scopes.apps) {
                panel.results.addView(panel.card(shortcut.name, "快捷别名 · " + shortcut.packageName.orEmpty(), "shortcut") {
                    openShortcut(shortcut, parsed.text)
                })
            } else panel.message("应用与快捷入口搜索已关闭")
            restoreScopeScroll(presentation)
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            val target = sourceRules.firstOrNull { it.id == parsed.sourceId }
            panel.message(if (target != null) "请输入要用 ${target.name} 搜索的关键词"
                else "请使用唯一的来源名称或别名，例如 @百度 关键词")
            restoreScopeScroll(presentation)
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.URL) {
            panel.results.addView(panel.card("打开链接", raw, "globe") {
                val chosen = defaultRule()
                if (chosen == null) showMessage("请选择一个搜索来源")
                else executeRule(chosen, raw)
            })
            restoreScopeScroll(presentation)
            return
        }
        val visible = items.filter { SearchResultScope.accepts(resultScope, it.kind) }
        panel.resultHeading("本机结果", "${visible.size} 项匹配")
        resultBinder.submit(visible, bind = { hit ->
            val glyph = when (hit.kind) {
                "configured_shortcut", "picked_shortcut", "static_shortcut" -> "shortcut"
                "setting" -> "settings"
                "calculator" -> "calculator"
                else -> hit.kind
            }
            val ref = if (hit.kind == "shortcut" && hit.packageName != null && hit.shortcutId != null)
                NativeSystemShortcutStore.Ref(hit.packageName, hit.shortcutId, hit.title) else null
            val previous = savedSystemShortcuts[ref?.key]
            val saveLabel = when {
                ref == null -> null
                ref == previous -> "已添加"
                previous != null -> "更新清单"
                else -> "添加到清单"
            }
            panel.results.addView(panel.cardWithIcon(hit.title, hit.subtitle, glyph,
                bindIcon = { image -> bindResultIcon(hit, image) },
                saveLabel = saveLabel,
                onSave = if (ref != null && ref != previous) { { saveSystemShortcut(ref) } } else null) {
                val configured = hit.configuredRule
                val session = sessionGeneration
                if (configured != null) openShortcut(configured, finishOnSuccess = true)
                else NativeStaticShortcutStore.openAsync(this, hit, { resumedForInput && session == sessionGeneration }) { result ->
                    if (!resumedForInput || session != sessionGeneration || isFinishing || isDestroyed) return@openAsync
                    result.onSuccess { if (hit.kind != "calculator") finish() }
                        .onFailure { showMessage(it.message ?: "所选结果已失效") }
                }
            })
        }, complete = {
            renderResultFooter(raw, parsed, items, status, staticReadFailed, visible.isEmpty())
            restoreScopeScroll(presentation)
        })
    }

    private fun renderResultFooter(raw: String, parsed: SearchQueryParser.Parsed,
                                   items: List<NativeLocalSearch.Item>, status: NativeLocalSearch.Result?,
                                   staticReadFailed: Boolean, visibleEmpty: Boolean) {
        if (visibleEmpty) panel.message(if (items.isEmpty())
            "暂时没有本机结果；更换关键词或点击下方来源继续搜索"
            else "此类别暂无匹配；切换为全部可查看其他结果")
        if (resultScope == SearchResultScope.SHORTCUT && status?.shortcutStatus == "host_permission_required")
            panel.results.addView(panel.card("系统快捷方式尚未获得访问资格",
                "打开权限模式，设置默认助手后重新核验；不需要更换桌面", "settings") {
                openAccessModes()
            })
        if (appearance.scopes.apps && resultScope in setOf(SearchResultScope.ALL, SearchResultScope.SHORTCUT) &&
            parsed.kind != SearchQueryParser.Kind.FORMULA)
            panel.results.addView(panel.card("查看全部快捷方式",
                "首页每类最多预览 8 条；完整目录显示来源数量、分页和截断原因", "shortcut") {
                openShortcuts(parsed.text)
            })
        if (staticReadFailed)
            panel.message("已保存静态入口读取失败，原数据未覆盖；其他搜索来源仍可用")
        if (status?.pickedShortcutStatus == "query_failed")
            panel.message("已选择的快捷方式读取失败，原数据未覆盖；请到来源与快捷入口管理中检查")
        if (resultScope in setOf(SearchResultScope.CONTACT, SearchResultScope.CALENDAR)) {
            val contact = resultScope == SearchResultScope.CONTACT
            val granted = if (contact) status?.contactsGranted == true else status?.calendarGranted == true
            val enabled = if (contact) appearance.scopes.contacts else appearance.scopes.calendar
            if (!granted || !enabled) panel.results.addView(panel.card(
                if (contact) "开启联系人搜索" else "开启日程搜索",
                "仅影响此类本机结果；授权后再检索", "shield") { openAccessModes() })
        }
        if (status?.appDiscoveryStatus == "query_failed")
            panel.message("系统没有成功返回应用列表，不能将失败当成无匹配")
        val chosen = targetFor(parsed)
        if (chosen != null) panel.results.addView(panel.card(
            "使用 " + chosen.name + " 搜索", parsed.text, "search") {
                executeRule(chosen, parsed.text, directTarget = true)
            })
        else panel.message("默认搜索来源不可用，请在来源与快捷入口管理中设置")
    }

    private fun showLanding() {
        val presentation = ++presentationGeneration
        presentationComplete = false
        resultBinder.cancel()
        panel.clearResults()
        if (loading) { panel.message("正在读取搜索配置…"); return }
        if (resultScope !in setOf(SearchResultScope.ALL, SearchResultScope.SHORTCUT)) {
            panel.message("输入关键词查看此类别；筛选不会改变默认搜索来源")
            restoreScopeScroll(presentation)
            return
        }
        val directEntries = if (appearance.scopes.apps) sourceRules.filter { it.enabled &&
            (it.actionType in setOf("activity", "deepLink") ||
                it.actionType == "app_search" && it.entryType == "open_only") } else emptyList()
        val saved = if (appearance.scopes.apps) savedSystemShortcuts.values.take(8) else emptyList()
        saved.forEach { ref ->
            panel.results.addView(panel.card(ref.label, "系统快捷方式 · " + ref.owner, "shortcut") {
                val session = sessionGeneration
                NativeSystemShortcutStore.openAsync(this, ref, { resumedForInput && session == sessionGeneration }) { result ->
                    result.onFailure { if (session == sessionGeneration) showMessage(it.message ?: "系统快捷方式不可用") }
                }
            })
        }
        directEntries.take(8 - saved.size).forEach { rule ->
            panel.results.addView(panel.card(rule.name, "已保存 · " + rule.packageName.orEmpty(), "shortcut") {
                openShortcut(rule)
            })
        }
        if (directEntries.isEmpty() && saved.isEmpty()) panel.message("输入后检索应用与已保存入口，或从本机发现更多功能。")
        panel.results.addView(panel.card("发现入口", "静态声明、公开协议与已维护的适配规则", "search") {
            startActivity(Intent(this, SearchCatalogActivity::class.java))
        })
        panel.results.addView(panel.card("来源与快捷入口", "统一管理搜索来源和已保存动作", "layers") { openSettings() })
        restoreScopeScroll(presentation)
        // No invented usage history, contacts or 'frequent apps' copied from the HTML demo.
    }

    private fun shortcutFor(parsed: SearchQueryParser.Parsed): NativeRouteStore.Rule? =
        parsed.sourceId?.let { id -> sourceRules.firstOrNull { it.id == id && it.enabled && NativeLocalSearch.isConfiguredShortcut(it) } }

    private fun saveSystemShortcut(ref: NativeSystemShortcutStore.Ref) {
        if (!savingSystemShortcuts.add(ref.key)) return
        val loadId = loadGeneration
        val job = SearchAsyncWorker.submit {
            val result = runCatching {
                NativeSystemShortcutStore.save(applicationContext, ref)
                NativeSystemShortcutStore.load(applicationContext).associateBy { it.key }
            }
            ui.post {
                savingSystemShortcuts.remove(ref.key)
                if (!resumedForInput || isFinishing || isDestroyed) return@post
                result.onSuccess {
                    if (loadId != loadGeneration) {
                        loadSettingsAndSources()
                    } else {
                        savedSystemShortcuts = it
                        if (presentationComplete) scopeScrolls[resultScope] = panel.resultScroll.scrollY
                        presentCurrentResults()
                    }
                    showMessage("已添加到清单：" + ref.label)
                }.onFailure { showMessage(it.message ?: "添加失败，请重新打开清单核对") }
            }
        }
        if (job == null) {
            savingSystemShortcuts.remove(ref.key)
            showMessage("正在处理其他入口，请稍后再试")
        }
    }

    private fun openShortcut(rule: NativeRouteStore.Rule, query: String = "", finishOnSuccess: Boolean = false) {
        val item = NativeLocalSearch.Item("configured_shortcut", rule.name, "已保存",
            packageName = rule.packageName, componentName = rule.targetClass, routeRuleId = rule.id).bindConfiguredRoute(rule)
        NativeLocalSearch.openConfigured(this, item, query, onPrompt = { trackTransientDialog(it) }) { result ->
            if (isFinishing || isDestroyed) return@openConfigured
            result.onSuccess { if (finishOnSuccess) finish() }.onFailure { showMessage(it.message ?: "入口已失效") }
        }
    }

    private fun submitSearch() {
        val input = panel.input.text.toString().trim()
        if (input.isEmpty()) {
            showMessage("请输入关键词")
            return
        }
        val parsed = parseInput(input, sourceAliases(), sourceRules)
        shortcutFor(parsed)?.let { rule ->
            if (appearance.scopes.apps) openShortcut(rule, parsed.text) else showMessage("应用与快捷入口搜索已关闭")
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            panel.clearResults()
            panel.message(if (parsed.sourceId == null) "来源不存在或名称不唯一，请检查 @名称 或使用唯一别名"
                else "请在来源名称或别名后输入关键词")
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.FORMULA) {
            scheduleSearch(input); return
        }
        val chosen = targetFor(parsed)
        if (chosen == null) showMessage("默认搜索来源不可用；请打开统一来源管理")
        else executeRule(chosen, parsed.text, directTarget = true)
    }

    private fun targetFor(parsed: SearchQueryParser.Parsed): NativeRouteStore.Rule? =
        if (parsed.sourceId == null) defaultRule() else sourceRules.firstOrNull {
            it.id == parsed.sourceId && it.enabled && it.acceptsQuery
        }

    private fun defaultRule(): NativeRouteStore.Rule? {
        val id = SearchSourcePolicy.defaultId(appearance.defaultRuleId, sourceRules.map {
            SearchSourcePolicy.Entry(it.id, it.actionType, it.entryType, it.enabled)
        })
        return sourceRules.firstOrNull { it.id == id }
    }

    private fun executeDefault() {
        val text = panel.input.text.toString()
        val rule = defaultRule()
        when (SearchCompactPolicy.leftAction(loading || defaultSelectionBusy, configurationReady, text, rule != null)) {
            SearchCompactPolicy.LeftAction.LOADING -> showMessage("正在读取或保存搜索配置…")
            SearchCompactPolicy.LeftAction.UNAVAILABLE -> showMessage("搜索配置尚不可用；请从菜单打开设置检查")
            SearchCompactPolicy.LeftAction.CHOOSE -> {
                if (rule == null && text.isNotBlank()) showMessage("默认来源不可用；选择后请再次点击搜索")
                showDefaultSourcePicker()
            }
            SearchCompactPolicy.LeftAction.SEARCH -> executeRule(requireNotNull(rule), text, directTarget = true)
        }
    }

    private fun showDefaultSourcePicker() {
        if (loading || !configurationReady || defaultSelectionBusy) return
        val choices = sourceRules.filter { SearchCompactPolicy.canChoose(it.enabled, it.acceptsQuery) }
        val session = sessionGeneration
        val expectedDefault = appearance.defaultRuleId
        val currentDefault = defaultRule()?.id
        val text = panel.input.text.toString()
        val selectionStart = panel.input.selectionStart
        val selectionEnd = panel.input.selectionEnd
        val imeVisible = if (Build.VERSION.SDK_INT >= 30)
            root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        else android.graphics.Rect().let { bounds ->
            root.getWindowVisibleDisplayFrame(bounds)
            root.rootView.height - bounds.bottom > dp(100)
        }
        val builder = AlertDialog.Builder(this).setTitle("默认搜索方式")
            .setNegativeButton("取消", null)
            .setNeutralButton(if (choices.isEmpty()) "添加搜索来源" else "管理搜索来源") { _, _ ->
                if (choices.isEmpty()) startActivity(Intent(this, SearchCatalogActivity::class.java)
                    .putExtra("catalog_group", SearchCompactPolicy.SEARCH)) else openSettings()
            }
        if (choices.isEmpty()) builder.setMessage("暂无已启用的搜索来源；快捷动作不能设为默认搜索。")
        else builder.setSingleChoiceItems(choices.map { it.name }.toTypedArray(),
            choices.indexOfFirst { it.id == currentDefault }) { dialog, index ->
            if (defaultSelectionBusy) return@setSingleChoiceItems
            val selected = choices.getOrNull(index) ?: return@setSingleChoiceItems
            defaultSelectionBusy = true
            val picker = dialog as AlertDialog
            picker.listView.isEnabled = false
            picker.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            picker.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
            picker.setCancelable(false)
            val context = applicationContext
            Thread({
                val result = runCatching {
                    // Same lock order as source editing: routes, then UI preferences.
                    synchronized(NativeRouteStore) {
                        val latest = NativeRouteStore.loadAll(context)
                        require(latest.any { it == selected && it.enabled && it.acceptsQuery }) {
                            "所选来源已变化或停用，请重新选择"
                        }
                        val updated = OmniUiPreferences.update(context) { current ->
                            require(current.defaultRuleId == expectedDefault) { "默认来源已变化，请刷新后重试" }
                            current.copy(defaultRuleId = selected.id)
                        }
                        updated to latest
                    }
                }
                ui.post {
                    defaultSelectionBusy = false
                    runCatching { picker.dismiss() }
                    if (isFinishing || isDestroyed) return@post
                    if (session != sessionGeneration) {
                        if (resumedForInput) loadSettingsAndSources()
                        return@post
                    }
                    if (!resumedForInput) return@post
                    result.onSuccess { (prefs, rules) ->
                        val searchInputsChanged = appearance.scopes != prefs.scopes || sourceRules != rules
                        if (presentationComplete) scopeScrolls[resultScope] = panel.resultScroll.scrollY
                        appearance = prefs
                        sourceRules = rules
                        paintSources()
                        if (searchInputsChanged) scheduleSearch(panel.input.text.toString())
                        else presentCurrentResults()
                        showMessage("已设为默认：${selected.name}；未发送搜索内容")
                    }.onFailure {
                        loadSettingsAndSources()
                        Toast.makeText(this, "默认来源未确认保存：" + (it.message ?: "请重试"), Toast.LENGTH_LONG).show()
                    }
                }
            }, "search-default-source-write").start()
        }
        val dialog = builder.create()
        trackTransientDialog(dialog) {
            if (resumedForInput && !isFinishing && !isDestroyed && session == sessionGeneration) {
                panel.input.requestFocus()
                if (panel.input.text.toString() == text) panel.input.setSelection(
                    selectionStart.coerceIn(0, text.length), selectionEnd.coerceIn(0, text.length))
                if (imeVisible && displayOptions.keyboard) {
                    launchKeyboardPending = true; keyboardAttemptsRemaining = 3; scheduleLaunchKeyboard()
                }
            }
        }
        dialog.show()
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
                trackTransientDialog(AlertDialog.Builder(this).setTitle("打开 OmniFlow Browser")
                    .setMessage("Browser 属于独立 APK。若未安装，可以主动选择系统浏览器。")
                    .setPositiveButton("使用系统浏览器") { _, _ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                        }.onFailure { showMessage("系统浏览器无法打开：" + it.javaClass.simpleName) }
                    }.setNegativeButton("取消", null).show())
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
        val chosen = sourceRules.firstOrNull { it.id == appearance.defaultRuleId } ?: defaultRule()
        panel.selected(chosen?.name ?: "默认来源不可用", chosen?.let(::sourceGlyph) ?: "search")
        iconGeneration++
        val epoch = iconGeneration
        if (chosen != null) {
            loadSourceIcon(chosen, panel.selectedIconView, epoch)
        }
        sourceBinder.submit(sourceRules.filter { it.dockVisible }, bind = { rule ->
            val tile = panel.sourceTileWithIcon(rule.name,
                if (rule.packageName != null) "app" else sourceGlyph(rule),
                selected = false, showLabel = appearance.showSourceLabels,
                onTap = { executeRule(rule, panel.input.text.toString(), directTarget = true) },
                onLongPress = { openSettings() },
                bindIcon = { image -> loadSourceIcon(rule, image, epoch) })
            panel.sources.addView(tile)
        })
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
        val epoch = presentationGeneration
        NativeSearchIconResolver.load(applicationContext, "app:" + pkg, pkg,
            item.componentName, dp(32), OmniPalette.current(this, appearance.theme).accent) { bmp ->
            if (bmp != null && epoch == presentationGeneration && image.isAttachedToWindow)
                image.setImageDrawable(BitmapDrawable(resources, bmp))
        }
    }

    private fun showMenu() {
        val actions = listOf(
            SearchGlassMenu.Item("来源与快捷入口", "管理搜索来源与已保存动作", "layers") { openSettings() },
            SearchGlassMenu.Item("发现入口", "扫描静态声明与公开搜索方式", "search") {
                startActivity(Intent(this, SearchCatalogActivity::class.java))
            },
            SearchGlassMenu.Item("权限与能力", "按需开启本机数据与助手能力", "shield") { openAccessModes() },
            SearchGlassMenu.Item("设置", "外观、启动、数据与维护", "settings") {
                SearchProductActivity.open(this, "settings")
            },
            SearchGlassMenu.Item("全部快捷方式与诊断", "系统、已保存与静态入口", "layers") { openShortcuts("") },
            SearchGlassMenu.Item("刷新本机搜索", "不修改来源配置", "refresh") {
                NativeLocalSearch.invalidateCaches(); scheduleSearch(panel.input.text.toString())
            }
        )
        runCatching { SearchGlassMenu.show(this, "Search", actions) }
            .onSuccess(::trackTransientDialog)
            .onFailure { error ->
                android.util.Log.e("OmniFlowSearch", "Glass menu fallback", error)
                trackTransientDialog(AlertDialog.Builder(this).setTitle("Search")
                    .setItems(actions.map { it.label }.toTypedArray()) { _, index -> actions.getOrNull(index)?.onSelect?.invoke() }.show())
            }
    }

    private fun showThemeChooser() {
        trackTransientDialog(AlertDialog.Builder(this).setTitle("界面主题")
            .setSingleChoiceItems(arrayOf("跟随系统", "浅色", "深色"),
                listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)
                    .indexOf(appearance.theme)) { dialog, index ->
                val chosen = listOf(OmniThemeMode.AUTO, OmniThemeMode.LIGHT, OmniThemeMode.DARK)[index]
                updateAppearance { it.copy(theme = chosen) }
                dialog.dismiss()
            }.setNegativeButton("取消", null).show())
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
        runCatching { SearchProductActivity.open(this, "sources") }
            .onFailure { showMessage("暂时无法打开入口中心：" + it.javaClass.simpleName) }
    }

    private fun openAccessModes() {
        SearchProductActivity.open(this, "permissions")
    }

    private fun openShortcuts(query: String) {
        startActivity(Intent(this, SearchShortcutsActivity::class.java)
            .putExtra("query", query.take(200)))
    }

    private fun showDiagnostics() {
        trackTransientDialog(AlertDialog.Builder(this).setTitle("Search 独立 APK 诊断")
            .setMessage("包名：" + packageName + "\n系统 API：" + Build.VERSION.SDK_INT +
                "\n来源数量：" + sourceRules.size +
                "\n应用查询：按输入后异步执行\n联系人/日程：需单独授权\n" +
                "其他 OmniFlow APK 不参与启动\n背景：透明\n组件：" + componentGlass.status)
            .setPositiveButton("关闭", null).show())
    }

    private fun showMessage(text: String) {
        if (!this::panel.isInitialized) Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        else panel.notice(text)
    }

    private fun applyTheme() {
        val palette = OmniPalette.current(this, appearance.theme)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        panel.setDisplayOptions(displayOptions)
        panel.setPalette(palette)
        if (Build.VERSION.SDK_INT >= 35) {
            // A View vote, not a forced display mode: idle screens create no frame loop.
            val rate = if (displayOptions.reduceMotion) {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            }
            panel.resultScroll.setRequestedFrameRate(rate)
            panel.sources.setRequestedFrameRate(rate)
        }
        // The host is transparent; blur belongs to the component subwindows only.
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or
            WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.setDimAmount(0f)
        if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(0)
        panel.setBackgroundBlurEnabled(blurEnabled)
    }

    private fun installBlur() {
        componentGlass = SearchComponentGlass(this, root, { panel.glassSurfaces() }) { enabled ->
            blurEnabled = enabled
            panel.setBackgroundBlurEnabled(enabled)
        }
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
