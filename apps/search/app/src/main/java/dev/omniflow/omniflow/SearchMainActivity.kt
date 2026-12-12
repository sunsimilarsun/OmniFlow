package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
import android.view.ViewGroup
import android.view.ViewTreeObserver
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
    private val configurationLoader = SearchLoadCoordinator("search-configuration")
    private val personalLoader = SearchLoadCoordinator("search-personal-extras")
    private val appDirectoryLoader = SearchLoadCoordinator("search-app-directory")
    private var directorySignal: CancellationSignal? = null
    private var directoryRetries = 0
    private val mergeWorker = SearchLoadCoordinator("search-result-merge")
    private val appShortcutLoader = SearchLoadCoordinator("search-app-shortcut-menu")
    private val quickActionLoader = SearchLoadCoordinator("search-quick-actions")
    private val quickActionOpener = SearchLoadCoordinator("search-quick-action-open")
    private val providers = SearchProviderCoordinator<QueryContribution>(
        setOf("local", "saved_static", "aliases", "shortcuts", "contacts", "calendar", "app_search", "phonetic"))
    private val queryWorker = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { task ->
            Thread(task, "omniflow-search-query").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }

    private lateinit var root: FrameLayout
    private lateinit var panel: FloatingSearchPanel
    private var sourceRules = emptyList<NativeRouteStore.Rule>()
    private var revokedSource: SearchQueryParser.Parsed? = null
    private var savedSystemShortcuts = emptyMap<String, NativeSystemShortcutStore.Ref>()
    private val savingSystemShortcuts = mutableSetOf<String>()
    private var appChoices = emptyMap<String, SearchPersonalPolicy.AppChoice>()
    private var appChoicesReady = false
    private var iconOverrides = emptyMap<String, String>()
    private var pinnedAppItems = emptyList<NativeLocalSearch.Item>()
    private var historyTicket: SearchHistoryStore.Ticket? = null
    private var personalWarning: String? = null
    private data class LoadedSources(
        val rules: List<NativeRouteStore.Rule>,
        val shortcuts: kotlin.Result<List<NativeSystemShortcutStore.Ref>>,
        val choices: kotlin.Result<Map<String, SearchPersonalPolicy.AppChoice>>,
        val icons: kotlin.Result<Map<String, String>>
    )
    private var appearance = SearchUiPreferences()
    private var loading = true
    private var preferencesLoaded = false
    private var configurationReady = false
    private var lastInputAtMs: Long? = null
    private var lastTextChangedAtNs = 0L
    private var directoryReceiverRegistered = false
    private val directoryChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!resumedForInput) return
            NativeLocalSearch.invalidateCaches()
            // Hard invalidation revokes visible actions before the next frame, not just at click.
            cancelSearch(); discardResultCards(); panel.clearResults()
            loadSettingsAndSources()
        }
    }
    private val resultBinder = SearchFrameBatcher(
        { root.postOnAnimation(it) }, { root.removeCallbacks(it) })
    private val sourceBinder = SearchFrameBatcher(
        { root.postOnAnimation(it) }, { root.removeCallbacks(it) })
    private var loadGeneration = 0L
    private var requestGeneration = 0L
    private var pending: Runnable? = null
    private var pendingProviders: Runnable? = null
    private var active: Future<*>? = null
    private var cancellation: CancellationSignal? = null
    private val resultIconJobs = mutableListOf<Future<*>>()
    private val sourceIconJobs = mutableListOf<Future<*>>()
    private val resultRevision = SearchResultRevision()
    private var blurEnabled = false
    private lateinit var componentGlass: SearchComponentGlass
    private var iconGeneration = 0L
    private var resultScope = SearchResultScope.ALL
    private var displayOptions = SearchDisplayOptions()
    private var transientDialog: Dialog? = null
    private var appSearchDialog: AlertDialog? = null
    private var appShortcutMenu: SearchAppShortcutsDialog? = null
    private val permissionMonitor by lazy { SearchPermissionStateMonitor(this, ::permissionStateChanged) }
    private var observedPermissions: SearchPermissionStateMonitor.Snapshot? = null
    private var permissionObservation = 0L
    private var queryPermissionObservation = 0L
    private var permissionRefreshPending = false
    private var directoryRefreshPending = false
    private val refreshForPermissions = Runnable {
        if (resumedForInput && configurationReady &&
            (permissionRefreshPending || directoryRefreshPending) && appShortcutMenu == null)
            scheduleSearch(panel.input.text.toString())
    }
    private var resumedForInput = false
    private var launchKeyboardPending = false
    private var keyboardAttemptsRemaining = 0
    private val showLaunchKeyboard = Runnable { showPendingLaunchKeyboard() }
    private data class ConfigurationSearchState(val query: String, val scope: String, val scrolls: Map<String, Int>,
                                                val priorSource: SearchQueryParser.Parsed?)
    private data class PresentedResult(val raw: String, val batch: QueryBatch)
    private var lastPresented: PresentedResult? = null
    private var scrollQuery = ""
    private val scopeScrolls = mutableMapOf<String, Int>()
    private var presentationGeneration = 0L
    private var presentationComplete = false
    private data class BoundRows(val raw: String, val scope: String, val generation: Long,
        val items: List<NativeLocalSearch.Item>, val matched: Int, val saved: Map<String, NativeSystemShortcutStore.Ref>)
    private var boundRows: BoundRows? = null
    private val resultCards = linkedMapOf<String, SearchResultCardBinding>()
    private var displayedResultOrder = emptyList<String>()
    private var renderedQuery: Triple<String, String, Long>? = null
    private var deferredResultOrder = false
    private var anchorPreDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var pendingResultAnchor: Pair<String, Int>? = null
    private var resultPrefixSignature: List<Any?>? = null
    private var resultPrefix = emptyList<View>()
    private var resultFooterStart = 0
    private var defaultSelectionBusy = false
    private var sessionGeneration = 0L
    private data class QueryBatch(val parsed: SearchQueryParser.Parsed,
        val items: List<NativeLocalSearch.Item>, val status: NativeLocalSearch.Result?,
        val staticReadFailed: Boolean, val issues: List<String> = emptyList(),
        val windows: SearchResultWindow.Snapshot<NativeLocalSearch.Item>? = null,
        val pendingSources: List<String> = emptyList(), val directoryToken: String? = null)
    private data class QueryContribution(
        val local: SearchQueryBatchPolicy.Batch<NativeLocalSearch.JointResult> = SearchQueryBatchPolicy.Batch(emptyList(), 0),
        val static: SearchQueryBatchPolicy.Batch<SearchStaticShortcutQuery.Snapshot>? = null,
        val aliases: List<NativeLocalSearch.Item> = emptyList(),
        val issues: List<String> = emptyList())
    private data class QueryWork(val first: QueryBatch,
        val providers: List<SearchProviderCoordinator.Work<QueryContribution>>,
        val assemble: (SearchProviderCoordinator.Snapshot<QueryContribution>?) -> QueryBatch)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root = FrameLayout(this)
        applyBackdrop(OmniPalette.current(this))
        panel = FloatingSearchPanel(this, { finish() }, { executeDefault() },
            { openSettings() }, { showMessage("AI 接口尚未接入") })
        panel.setAiVisible(false)
        panel.setMenuAction { showMenu() }
        panel.setQuickActions(SearchQuickActionStore.defaults, emptyMap(), ::openQuickAction) {
            SearchSettingsNavigation.actions(this)
        }
        panel.setSourceLongPressAction { openSettings() }
        panel.setResultScope(resultScope, ::selectResultScope)
        panel.resultScroll.onInteractionSettled = {
            if (deferredResultOrder && resumedForInput && configurationReady) {
                deferredResultOrder = false
                lastPresented?.takeIf { currentResult(it.raw, requestGeneration) }?.let { presentBatch(it.raw, it.batch) }
            }
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        panel.input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                revokedSource = null
                lastTextChangedAtNs = SystemClock.elapsedRealtimeNanos()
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
        MessagingSearchAccessibilityService.cancelPending()
        resumedForInput = true
        observeDirectoryChanges()
        NativeShortcutSearch.invalidate()
        SearchShortcutIcons.clear()
        componentGlass.start()
        loadSettingsAndSources()
        loadQuickActions()
        permissionMonitor.start()
        scheduleLaunchKeyboard()
    }
    override fun onPause() {
        resumedForInput = false
        quickActionLoader.cancel(); quickActionOpener.cancel()
        panel.resultScroll.resetInteraction()
        cancelAnchorRestore(); pendingResultAnchor = null
        sourceIconJobs.forEach { it.cancel(true) }; sourceIconJobs.clear()
        if (directoryReceiverRegistered) {
            unregisterReceiver(directoryChanges); directoryReceiverRegistered = false
        }
        permissionMonitor.stop()
        observedPermissions = null
        permissionRefreshPending = false
        ui.removeCallbacks(refreshForPermissions)
        sessionGeneration++
        if (presentationComplete) scopeScrolls[resultScope] = panel.resultScroll.scrollY
        dismissTransientDialog()
        launchKeyboardPending = false
        ui.removeCallbacks(showLaunchKeyboard)
        loadGeneration++
        configurationLoader.cancel(); personalLoader.cancel(); cancelAppDirectory()
        historyTicket = null
        lastPresented = null
        cancelSearch()
        // A return from system settings must never flash rows obtained before a permission revoke.
        boundRows = null
        panel.clearResults()
        sourceBinder.cancel()
        componentGlass.stop()
        panel.cancelIconLoads()
        SearchShortcutIcons.clear()
        super.onPause()
    }
    @Deprecated("Activity result API for standalone minSdk24 app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 3181 || resultCode != RESULT_OK) return
        val text = runCatching { data?.getStringExtra("query") }.getOrNull() ?: return
        if (text.length > 8192 || '\u0000' in text) { showMessage("历史文本格式无效"); return }
        panel.input.setText(text); panel.input.setSelection(text.length)
        panel.input.requestFocus()
        launchKeyboardPending = true; keyboardAttemptsRemaining = 3
        // Filling history is not permission to send it to an external source.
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
        ConfigurationSearchState(panel.input.text.toString(), resultScope, scopeScrolls.toMap(), typedSource()) else null
    override fun onDestroy() {
        quickActionLoader.close(); quickActionOpener.close()
        launchKeyboardPending = false
        ui.removeCallbacks(showLaunchKeyboard)
        dismissTransientDialog()
        cancelSearch(); sourceBinder.cancel(); queryWorker.shutdownNow(); componentGlass.stop()
        panel.cancelIconLoads()
        cancelAppDirectory(); appDirectoryLoader.close()
        configurationLoader.close(); personalLoader.close(); mergeWorker.close(); appShortcutLoader.close(); providers.close()
        SearchQueryTelemetry.cancel()
        permissionMonitor.close()
        ui.removeCallbacksAndMessages(null)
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
        revokedSource = state.priorSource
        panel.input.requestFocus()
    }
    private fun selectResultScope(selected: String) {
        if (!SearchResultScope.valid(selected) || selected == resultScope) return
        appShortcutMenu?.cancel(); appShortcutMenu = null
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
            presentBatch(query, cached.batch)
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
        appSearchDialog?.dismiss(); appSearchDialog = null
        appShortcutMenu?.cancel(); appShortcutMenu = null
        presentationGeneration++
        presentationComplete = false
        resultBinder.cancel()
        resultIconJobs.forEach { it.cancel(true) }; resultIconJobs.clear()
        requestGeneration++
        providers.cancel(); mergeWorker.cancel()
        resultRevision.reset()
        pending?.let(ui::removeCallbacks)
        pending = null
        pendingProviders?.let(ui::removeCallbacks)
        pendingProviders = null
        cancellation?.cancel()
        cancellation = null
        active?.cancel(true)
        active = null
        queryWorker.purge()
    }

    private fun loadSettingsAndSources() {
        val loadId = ++loadGeneration
        personalLoader.cancel()
        cancelAppDirectory()
        directoryRetries = 0
        loading = true; configurationReady = false; preferencesLoaded = false
        appChoicesReady = false; historyTicket = null
        pinnedAppItems = emptyList(); personalWarning = null
        cancelSearch()
        val app = applicationContext
        val accepted = configurationLoader.submit { current ->
            val result = runCatching {
                val prefs = OmniUiPreferences.read(app)
                if (prefs.scopes.apps) NativeSearchIconResolver.observePackages(app)
                val options = runCatching { SearchDisplayOptions.read(app) }
                    .getOrDefault(SearchDisplayOptions(keyboard = false, material = "highcontrast"))
                if (!current()) throw OperationCanceledException()
                ui.post {
                    if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId) return@post
                    appearance = prefs; displayOptions = options; preferencesLoaded = true
                    applyTheme(); scheduleLaunchKeyboard()
                }
                val rules = NativeRouteStore.loadAll(app)
                if (!current()) throw OperationCanceledException()
                val shortcuts = runCatching { NativeSystemShortcutStore.load(app) }
                val choices = runCatching { SearchAppChoices.load(app) }
                val icons = runCatching { SearchIconOverrides.read(app) }
                if (!current()) throw OperationCanceledException()
                LoadedSources(rules, shortcuts, choices, icons)
            }
            ui.post {
                if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId) return@post
                loading = false
                result.onSuccess { loaded ->
                    if (sourceRules !== loaded.rules) {
                        revokedSource = typedSource()?.takeUnless { old ->
                            // The same rule ID may have been renamed or its alias reassigned.
                            old == typedSourceIn(loaded.rules)
                        }
                    }
                    configurationReady = true; sourceRules = loaded.rules
                    savedSystemShortcuts = loaded.shortcuts.getOrDefault(emptyList()).associateBy { it.key }
                    appChoicesReady = loaded.choices.isSuccess
                    appChoices = loaded.choices.getOrDefault(emptyMap())
                    iconOverrides = loaded.icons.getOrDefault(emptyMap())
                    loaded.icons.onFailure { showMessage("自定义图标读取失败，暂用原图标；原配置未覆盖") }
                    personalWarning = if (loaded.choices.isFailure)
                        "应用偏好读取失败，暂不显示应用及快捷入口结果；原文件未覆盖，请到应用偏好中检查" else null
                    paintSources(); lastInputAtMs = null
                    prepareAppDirectory()
                    scheduleSearch(panel.input.text.toString())
                    loaded.shortcuts.onFailure { showMessage("已添加的系统快捷方式读取失败，请进入清单核对") }
                    personalWarning?.let(::showMessage)
                    loadPersonalExtras(loadId)
                }.onFailure { error ->
                    sourceRules = emptyList(); savedSystemShortcuts = emptyMap(); appChoices = emptyMap()
                    panel.clearResults()
                    panel.message("搜索配置读取失败：" + (error.message ?: "未知错误") +
                        "。原有配置未被覆盖，请到 Search 设置中检查。")
                    paintSources()
                }
            }
        }
        if (!accepted) {
            loading = false
            showMessage("配置读取任务不可用，请重新打开 Search；原数据未改动")
        }
    }

    private fun cancelAppDirectory() {
        directoryRefreshPending = false
        directorySignal?.cancel(); directorySignal = null
        appDirectoryLoader.cancel()
    }

    private fun observeDirectoryChanges() {
        if (directoryReceiverRegistered) return
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val identity = IntentFilter().apply {
            addAction(Intent.ACTION_LOCALE_CHANGED); addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE); addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(directoryChanges, packages, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(directoryChanges, identity, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION") registerReceiver(directoryChanges, packages)
            @Suppress("DEPRECATION") registerReceiver(directoryChanges, identity)
        }
        directoryReceiverRegistered = true
    }

    /** Directory IO owns a separate bounded lane. Input only reads published snapshots. */
    private fun prepareAppDirectory() {
        if (!resumedForInput || !configurationReady || !appearance.scopes.apps || !appChoicesReady ||
            directorySignal != null || !NativeLocalSearch.appNamesNeedRefresh(applicationContext)) return
        val signal = CancellationSignal()
        val loadId = loadGeneration
        directorySignal = signal
        val accepted = appDirectoryLoader.submit { current ->
            val loaded = runCatching { NativeLocalSearch.prepareAppNames(applicationContext, signal) }
            if (!current() || signal.isCanceled) return@submit
            ui.post {
                if (directorySignal !== signal) return@post
                directorySignal = null
                if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId ||
                    !configurationReady || !appearance.scopes.apps || !appChoicesReady) return@post
                if (loaded.isSuccess && !NativeLocalSearch.appNamesNeedRefresh(applicationContext)) {
                    directoryRetries = 0
                    if (!panel.input.text.isNullOrBlank()) {
                        // A cache completion is not a new keystroke; do not add a coalescing delay.
                        lastInputAtMs = null
                        // The published snapshot can already have produced an actionable card.
                        // Do not revoke an open shortcut menu's query token while its rows load.
                        // Soft-expiry changes still refresh after dismissal, rather than being lost.
                        if (appShortcutMenu != null) directoryRefreshPending = true
                        else scheduleSearch(panel.input.text.toString())
                    }
                } else if (loaded.exceptionOrNull() is OperationCanceledException && directoryRetries < 2 &&
                    NativeLocalSearch.appNamesNeedRefresh(applicationContext)) {
                    // A second package event can invalidate an in-flight rebuild. Retry the
                    // current directory at most twice; failures do not create a busy loop.
                    directoryRetries++
                    prepareAppDirectory()
                }
            }
        }
        if (!accepted) directorySignal = null
    }

    /** History and pinned-app labels must not block the first usable query/source strip. */
    private fun loadPersonalExtras(loadId: Long) {
        val app = applicationContext
        val choices = appChoices
        val includeApps = appearance.scopes.apps && appChoicesReady
        personalLoader.submit { current ->
            val icons = runCatching { SearchButtonIconStore.read(app) }
            if (!current()) return@submit
            ui.post {
                if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId) return@post
                panel.setButtonIcons(icons.getOrDefault(emptyMap()))
                icons.onFailure { showMessage("按钮图标配置读取失败，暂用默认图标；原文件未改动") }
            }
            val history = runCatching { SearchHistoryStore.load(app) }
            if (!current()) return@submit
            ui.post {
                if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId) return@post
                historyTicket = history.getOrNull()?.takeIf { it.enabled }?.let { SearchHistoryStore.Ticket(it.epoch) }
                history.onFailure { showMessage("历史读取失败，本次不记录；其他搜索仍可用") }
            }
            val pins = runCatching {
                if (includeApps) SearchAppChoices.candidates(app, choices.values, null) else emptyList()
            }
            if (!current()) return@submit
            ui.post {
                if (!resumedForInput || isFinishing || isDestroyed || loadGeneration != loadId) return@post
                pinnedAppItems = pins.getOrDefault(emptyList())
                // An optional-load completion never replaces typed results or restarts a query.
                if (panel.input.text.isNullOrBlank()) showLanding()
                pins.onFailure { showMessage("置顶应用暂时未能加载；仍可输入搜索，不影响其他来源") }
            }
        }
    }

    private fun scheduleSearch(raw: String) {
        ui.removeCallbacks(refreshForPermissions)
        permissionRefreshPending = false
        directoryRefreshPending = false
        queryPermissionObservation = permissionObservation
        if (scrollQuery != raw) { scrollQuery = raw; scopeScrolls.clear() }
        cancelSearch()
        lastPresented = null
        // Keep the previous rows visible while replacing the query, but revoke all actions
        // immediately. Each newly bound action also checks the query generation.
        setResultsEnabled(false)
        if (!resumedForInput) return
        if (raw.isBlank()) {
            lastInputAtMs = null
            showLanding()
            return
        }
        // Do not query with default scopes/aliases before the saved configuration arrives.
        if (loading) { panel.message("正在读取搜索配置…"); return }
        if (!configurationReady) { panel.message("搜索配置尚不可用；请到设置中检查"); return }
        prepareAppDirectory()
        val inputAt = SystemClock.uptimeMillis()
        val delayMs = SearchPerformancePolicy.queryDelayMs(lastInputAtMs, inputAt)
        lastInputAtMs = inputAt
        if (panel.results.childCount == 0) panel.message("正在检索…")
        val generation = requestGeneration
        SearchQueryTelemetry.begin(generation, raw.length, lastTextChangedAtNs)
        val signal = CancellationSignal()
        val queryScopes = appearance.scopes
        val aliases = sourceAliases()
        val rules = sourceRules
        val revoked = revokedSource
        val selectedApps = appChoices
        val choicesReady = appChoicesReady
        val directoryToken = NativeLocalSearch.appDirectoryToken(applicationContext)
        val savedRefs = savedSystemShortcuts.values.toList()
        cancellation = signal
        val task = Runnable {
            if (isFinishing || isDestroyed || requestGeneration != generation) return@Runnable
            try {
                SearchQueryTelemetry.stage(generation, "query_enqueued")
                active = queryWorker.submit {
                    SearchQueryTelemetry.stage(generation, "worker_start")
                    val outcome = runCatching {
                        signal.throwIfCanceled()
                        val parsed = revoked ?: parseInput(raw, aliases, rules)
                        if (parsed.error != null && parsed.kind == SearchQueryParser.Kind.TEXT &&
                            SearchTextUrls.extract(raw).isNotEmpty()) {
                            // Long prose or unmatched phrase quotes can still contain a useful URL.
                            // Keep local token limits; do not query Providers with a rejected query.
                            val batch = QueryBatch(parsed, emptyList(), null, false, listOf(parsed.error))
                            return@runCatching QueryWork(batch, emptyList()) { batch }
                        }
                        require(parsed.error == null) { parsed.error.orEmpty() }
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
                            parsed.terms.isNotEmpty() -> SearchQueryBatchPolicy.variants(parsed)
                            else -> listOf(actual)
                        }
                        val checkCancelled = {
                            signal.throwIfCanceled()
                            if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
                        }
                        fun <T> collect(terms: List<String>, read: (String) -> T) =
                            SearchQueryBatchPolicy.collect(terms, checkCancelled,
                                { it is OperationCanceledException }, read)
                        val local = collect(if (variants.isNotEmpty()) listOf(actual) else emptyList()) { query ->
                            NativeLocalSearch.searchJoint(applicationContext, query, signal, queryScopes,
                                if (NativeSearchUtilities.looksLikeCalculation(query)) NativeLocalSearch.JointSource.FAST_NAMES
                                else NativeLocalSearch.JointSource.APPS_CACHED)
                        }
                        val staticQueries = if (!shortcutCommand && queryScopes.apps && choicesReady &&
                            parsed.kind in setOf(SearchQueryParser.Kind.TEXT, SearchQueryParser.Kind.COMMAND) &&
                            NativeLocalSearch.shouldSearchLocal(actual)) listOf(actual) else emptyList()
                        val staticResult = SearchQueryBatchPolicy.Batch<SearchStaticShortcutQuery.Snapshot>(emptyList(), 0)
                        val savedHits = if (queryScopes.apps && variants.isNotEmpty()) savedRefs.mapNotNull { ref ->
                            val name = SearchPersonalPolicy.fold(ref.label)
                            val owner = SearchPersonalPolicy.fold(ref.owner)
                            if (parsed.terms.isEmpty() || !parsed.terms.all { term ->
                                val folded = SearchPersonalPolicy.fold(term)
                                folded in name || folded in owner
                            }) null else NativeLocalSearch.Item("shortcut", ref.label,
                                "已保存系统入口 · " + ref.owner, packageName = ref.owner,
                                shortcutId = ref.id, rank = 5)
                        } else emptyList()
                        val slow = mutableListOf<SearchProviderCoordinator.Work<QueryContribution>>()
                        if (variants.isNotEmpty() || staticQueries.isNotEmpty()) {
                            val localSignal = CancellationSignal()
                            slow += SearchProviderCoordinator.Work("local", SearchPerformancePolicy.LOCAL_ENRICHMENT_BUDGET_MS,
                                { localSignal.cancel() }, {
                                    val checkLocal = {
                                        localSignal.throwIfCanceled()
                                        if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
                                    }
                                    fun <T> read(terms: List<String>, query: (String) -> T) =
                                        SearchQueryBatchPolicy.collect(terms, checkLocal,
                                            { it is OperationCanceledException }, query)
                                    val names = read(if (variants.isNotEmpty()) listOf(actual) else emptyList()) {
                                        NativeLocalSearch.searchJoint(applicationContext, it, localSignal, queryScopes,
                                            NativeLocalSearch.JointSource.FAST_NAMES)
                                    }
                                    QueryContribution(names)
                                })
                        }
                        if (staticQueries.isNotEmpty()) {
                            val staticSignal = CancellationSignal()
                            slow += SearchProviderCoordinator.Work("saved_static", SearchPerformancePolicy.PROVIDER_BUDGET_MS,
                                { staticSignal.cancel() }, {
                                    QueryContribution(static = SearchQueryBatchPolicy.collect(staticQueries,
                                        { staticSignal.throwIfCanceled() }, { it is OperationCanceledException }) { query ->
                                        SearchStaticShortcutQuery.search(applicationContext, query, staticSignal, false) { owner ->
                                            SearchPersonalPolicy.visible(selectedApps[owner], "static_shortcut", choicesReady)
                                        }
                                    })
                                })
                        }
                        if (queryScopes.apps && choicesReady && variants.isNotEmpty()) {
                            val aliasSignal = CancellationSignal()
                            slow += SearchProviderCoordinator.Work("aliases", SearchPerformancePolicy.PROVIDER_BUDGET_MS,
                                { aliasSignal.cancel() }, {
                                    val found = SearchQueryBatchPolicy.collect(listOf(actual),
                                        { aliasSignal.throwIfCanceled() }, { it is OperationCanceledException }) {
                                        SearchAppChoices.candidates(applicationContext, selectedApps.values, it, aliasSignal)
                                    }
                                    QueryContribution(aliases = found.values.flatten(), issues = if (found.failures > 0)
                                        listOf("应用别名匹配暂时失败，其他来源仍可用") else emptyList())
                                })
                        }
                        fun provider(key: String, source: NativeLocalSearch.JointSource,
                                     budget: Long = SearchPerformancePolicy.PROVIDER_BUDGET_MS) {
                            val providerSignal = CancellationSignal()
                            slow += SearchProviderCoordinator.Work(key, budget,
                                { providerSignal.cancel() }, {
                                    QueryContribution(SearchQueryBatchPolicy.Batch(listOf(
                                        NativeLocalSearch.searchJoint(applicationContext, actual, providerSignal, queryScopes, source)), 0))
                                })
                        }
                        if (variants.isNotEmpty() && !NativeSearchUtilities.looksLikeCalculation(actual) && !shortcutCommand) {
                            if (queryScopes.apps) {
                                val enrichmentSignal = CancellationSignal()
                                slow += SearchProviderCoordinator.Work("phonetic",
                                    SearchPerformancePolicy.LOCAL_ENRICHMENT_BUDGET_MS,
                                    { enrichmentSignal.cancel() }, {
                                        val checkEnrichment = {
                                            enrichmentSignal.throwIfCanceled()
                                            if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
                                        }
                                        // Read each source independently: a failed optional enrichment
                                        // must not erase the already presented name-only batch.
                                        val enrichedLocal = SearchQueryBatchPolicy.collect(listOf(actual), checkEnrichment,
                                            { it is OperationCanceledException }) { query ->
                                            NativeLocalSearch.searchJoint(applicationContext, query, enrichmentSignal,
                                                queryScopes, NativeLocalSearch.JointSource.FAST)
                                        }
                                        val enrichedStatic = SearchQueryBatchPolicy.collect(staticQueries, checkEnrichment,
                                            { it is OperationCanceledException }) { query ->
                                            SearchStaticShortcutQuery.search(applicationContext, query, enrichmentSignal) { owner ->
                                                SearchPersonalPolicy.visible(selectedApps[owner], "static_shortcut", choicesReady)
                                            }
                                        }
                                        QueryContribution(enrichedLocal, enrichedStatic)
                                    })
                            }
                            if (queryScopes.apps) provider("shortcuts", NativeLocalSearch.JointSource.SYSTEM_SHORTCUTS)
                            if (queryScopes.contacts && hasPermission(Manifest.permission.READ_CONTACTS))
                                provider("contacts", NativeLocalSearch.JointSource.CONTACTS)
                            if (queryScopes.calendar && hasPermission(Manifest.permission.READ_CALENDAR))
                                provider("calendar", NativeLocalSearch.JointSource.CALENDAR)
                        }
                        if (queryScopes.apps && choicesReady && parsed.kind == SearchQueryParser.Kind.TEXT &&
                            parsed.text.length in 1..4096) {
                            provider("app_search", NativeLocalSearch.JointSource.APP_SEARCH,
                                SearchPerformancePolicy.APP_SEARCH_BUDGET_MS)
                        }
                        fun assemble(update: SearchProviderCoordinator.Snapshot<QueryContribution>?): QueryBatch {
                            checkCancelled()
                            val localUpdate = update?.values?.get("local")
                            val aliasUpdate = update?.values?.get("aliases")
                            val baseLocal = localUpdate?.local?.takeIf { it.failures == 0 }?.let { complete ->
                                complete.copy(values = complete.values.map {
                                    SearchLocalEnrichment.reconcile(local.values.singleOrNull(), it)
                                })
                            } ?: local
                            val enriched = update?.values?.get("phonetic")
                            // Replace successful source snapshots so improved match ranks and
                            // changed authoritative data do not coexist with stale first-pass rows.
                            val currentLocal = enriched?.local?.takeIf { it.failures == 0 }?.let { complete ->
                                complete.copy(values = complete.values.map {
                                    SearchLocalEnrichment.reconcile(baseLocal.values.singleOrNull(), it)
                                })
                            } ?: baseLocal
                            val currentStatic = enriched?.static?.takeIf { it.failures == 0 }
                                ?: update?.values?.get("saved_static")?.static ?: staticResult
                            val staticItems = currentStatic.values.flatMap { it.items }
                            val staticFields = currentStatic.values.flatMap { it.fields.entries }.associate { it.toPair() }
                            val allLocal = currentLocal.values + update?.values.orEmpty()
                                .filterKeys { it !in setOf("phonetic", "local", "saved_static", "aliases") }
                                .values.flatMap { it.local.values }
                            val results = allLocal.map { it.result }
                            val issues = (aliasUpdate?.issues.orEmpty() + allLocal.flatMap { it.warnings }).toMutableList()
                            if (currentLocal.failures > 0) issues += "部分来源查询失败，已保留成功返回的结果"
                            if (currentStatic.values.any { it.truncated }) issues += "静态入口匹配候选达到上限，结果可能不完整"
                            if (enriched?.local?.failures?.let { it > 0 } == true ||
                                enriched?.static?.failures?.let { it > 0 } == true)
                                issues += "部分拼音匹配补充失败，已保留先返回的结果"
                            val verifiedJointMatches = allLocal.flatMap { it.verifiedMatches }.toSet() + staticItems
                            val fullQueryAppHits = verifiedJointMatches.filter { it.kind == "app" }.toSet()
                            val merged = (results.flatMap { it.items } + staticItems + aliasUpdate?.aliases.orEmpty() + savedHits).filter { hit ->
                                SearchPersonalPolicy.visible(selectedApps[hit.packageName], hit.kind, choicesReady)
                            }
                            var status = mergedQueryStatus(results) ?: NativeLocalSearch.Result(emptyList(),
                                hasPermission(Manifest.permission.READ_CONTACTS),
                                hasPermission(Manifest.permission.READ_CALENDAR), appsEnabled = queryScopes.apps)
                            val states = update?.states ?: slow.associate { it.key to SearchProviderCoordinator.State.PENDING }
                            when (states["phonetic"]) {
                                SearchProviderCoordinator.State.TIMEOUT -> issues += "拼音匹配补充超时，已保留先返回的结果"
                                SearchProviderCoordinator.State.FAILED -> issues += "拼音匹配补充失败，已保留先返回的结果"
                                else -> Unit
                            }
                            when (states["local"]) {
                                SearchProviderCoordinator.State.TIMEOUT -> issues += "本地入口补充超时，已保留先返回的结果"
                                SearchProviderCoordinator.State.FAILED -> issues += "本地入口补充失败，已保留先返回的结果"
                                else -> Unit
                            }
                            for (key in listOf("saved_static", "aliases")) when (states[key]) {
                                SearchProviderCoordinator.State.TIMEOUT -> issues += "${providerLabel(key)}补充超时，已保留其他结果"
                                SearchProviderCoordinator.State.FAILED -> issues += "${providerLabel(key)}补充失败，已保留其他结果"
                                else -> Unit
                            }
                            fun sourceState(key: String, previous: String) = when (states[key]) {
                                SearchProviderCoordinator.State.PENDING -> "pending"
                                SearchProviderCoordinator.State.TIMEOUT -> "timeout"
                                SearchProviderCoordinator.State.FAILED -> "query_failed"
                                else -> previous
                            }
                            status = status.copy(shortcutStatus = sourceState("shortcuts", status.shortcutStatus),
                                contactsStatus = sourceState("contacts", status.contactsStatus),
                                calendarStatus = sourceState("calendar", status.calendarStatus),
                                appSearchStatus = sourceState("app_search", status.appSearchStatus),
                                appSearchEndpoints = status.appSearchEndpoints.filter {
                                    SearchPersonalPolicy.visible(selectedApps[it.packageName], "app", choicesReady)
                                })
                            val contactsAllowed = status.contactsGranted && hasPermission(Manifest.permission.READ_CONTACTS)
                            val calendarAllowed = status.calendarGranted && hasPermission(Manifest.permission.READ_CALENDAR)
                            status = status.copy(contactsGranted = contactsAllowed, calendarGranted = calendarAllowed)
                            val permitted = merged.filter { item ->
                                when (item.kind) {
                                    "contact" -> contactsAllowed
                                    "calendar" -> calendarAllowed
                                    else -> true
                                }
                            }
                            val ranked = UnifiedSearchRanking.order(permitted, actual,
                                { resultKey(it) }, { it.kind }, { it.title },
                                { it.subtitle }, { it.rank }, limit = SearchResultWindow.MAX_RANKED_CANDIDATES,
                                fullQueryAppHits = fullQueryAppHits, verifiedTermMatches = verifiedJointMatches,
                                pinned = { it.kind == "app" && selectedApps[it.packageName]?.pinned == true },
                                extraSearchText = { if (it.kind == "app") selectedApps[it.packageName]?.alias.orEmpty()
                                    else it.configuredRule?.alias.orEmpty() },
                                extraSearchFields = { listOfNotNull(it.packageName) + staticFields[it].orEmpty() +
                                    it.configuredRule?.let(SearchEntryCatalog::commonSearchFields).orEmpty() },
                                queryEvidence = SearchResultEvidence.contacts(permitted, { it.kind }, ::resultKey,
                                    { it.title }, { it.subtitle }), checkCancelled = checkCancelled)
                            if (ranked.size == SearchResultWindow.MAX_RANKED_CANDIDATES)
                                issues += "本次排序候选已达到上限，分类计数仅代表已处理候选"
                            val windows = SearchResultWindow.build(ranked, { it.kind }, checkCancelled = checkCancelled)
                            return QueryBatch(parsed, windows.all.items, status,
                                currentStatic.failures > 0, issues.distinct(), windows,
                                (states.filterValues { it == SearchProviderCoordinator.State.PENDING }.keys.map(::providerLabel) +
                                    if (status.appDiscoveryStatus == "pending") listOf("应用目录") else emptyList()).distinct(),
                                directoryToken)
                        }
                        QueryWork(assemble(null), slow, ::assemble).also {
                            SearchQueryTelemetry.stage(generation, "first_batch")
                        }
                    }
                    if (signal.isCanceled || Thread.currentThread().isInterrupted) return@submit
                    ui.post {
                        if (isFinishing || isDestroyed || requestGeneration != generation)
                            return@post
                        outcome.onSuccess { work ->
                            presentBatch(raw, work.first)
                            // Start on the UI thread only after accepting this query generation.
                            // An old FAST completion therefore cannot restart lanes after onPause/cancel.
                            if (!resumedForInput || requestGeneration != generation || signal.isCanceled)
                                return@onSuccess
                            val launchProviders = Runnable {
                                if (!resumedForInput || requestGeneration != generation || signal.isCanceled)
                                    return@Runnable
                                providers.submit(work.providers) { update ->
                                ui.post sourceUpdate@{
                                    if (!resumedForInput || requestGeneration != generation || signal.isCanceled ||
                                        !resultRevision.accept(update.revision)) return@sourceUpdate
                                    mergeWorker.submit mergeTask@{ current ->
                                        if (signal.isCanceled || !current()) return@mergeTask
                                        val batch = runCatching { work.assemble(update) }
                                        ui.post mergedResult@{
                                            if (!resumedForInput || isFinishing || isDestroyed || requestGeneration != generation ||
                                                !current() || !resultRevision.deliver(update.revision)) return@mergedResult
                                            batch.onSuccess {
                                                presentBatch(raw, it)
                                            }
                                        }
                                    }
                                }
                                }
                            }
                            pendingProviders = launchProviders
                            // Coalesce only the heavier lanes. The in-memory first batch has no
                            // keystroke delay, and cancelled input cannot restart these providers.
                            ui.postDelayed(launchProviders, delayMs)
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
        // Submit the in-memory lane before returning to the UI queue. The executor never
        // runs queries on this thread; delivery still checks the current input generation.
        // Heavy providers retain their independent delayed/coalesced launch above.
        task.run()
    }

    private fun hasPermission(permission: String) =
        applicationContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun providerLabel(key: String): String = when (key) {
        "local" -> "本地入口"
        "saved_static" -> "已保存静态入口"
        "aliases" -> "应用别名"
        "shortcuts" -> "系统快捷方式"
        "contacts" -> "联系人"
        "calendar" -> "日程"
        "app_search" -> "应用搜索入口"
        "phonetic" -> "拼音匹配"
        else -> key
    }

    private fun setResultsEnabled(enabled: Boolean) {
        fun visit(view: View) {
            view.isEnabled = enabled
            if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
        visit(panel.results)
        panel.results.alpha = if (enabled) 1f else .55f
    }

    private fun currentResult(query: String, generation: Long): Boolean =
        SearchResultAccess.canExecute(resumedForInput && configurationReady,
            requestGeneration, generation, panel.input.text.toString(), query) &&
            (lastPresented?.batch?.directoryToken?.let {
                it == NativeLocalSearch.appDirectoryToken(applicationContext)
            } ?: true)

    /** Permission may be revoked after a Provider completed or while its UI delivery was queued. */
    private fun presentBatch(raw: String, batch: QueryBatch) {
        if (batch.directoryToken != null && batch.directoryToken != NativeLocalSearch.appDirectoryToken(applicationContext)) {
            // A package/identity change may have happened between worker completion and this post.
            cancelSearch(); discardResultCards(); panel.clearResults()
            if (resumedForInput && configurationReady) {
                lastInputAtMs = null
                scheduleSearch(panel.input.text.toString())
            }
            return
        }
        SearchQueryTelemetry.stage(requestGeneration, "presentation")
        val contacts = hasPermission(Manifest.permission.READ_CONTACTS) && batch.status?.contactsGranted == true
        val calendar = hasPermission(Manifest.permission.READ_CALENDAR) && batch.status?.calendarGranted == true
        val permitted = batch.items.filter { SearchResultAccess.permitted(it.kind, contacts, calendar) }
        val windows = batch.windows?.let { SearchResultWindow.withPersonalAccess(it, contacts, calendar) { item -> item.kind } }
        val safe = batch.copy(items = permitted, windows = windows, status = batch.status?.copy(
            contactsGranted = contacts, calendarGranted = calendar,
            appSearchEndpoints = batch.status.appSearchEndpoints.filter {
                appearance.scopes.apps && SearchPersonalPolicy.visible(appChoices[it.packageName], "app", appChoicesReady)
            }))
        lastPresented = PresentedResult(raw, safe)
        renderResults(raw, safe.parsed, safe.items, safe.status, safe.staticReadFailed,
            safe.issues, safe.windows, safe.pendingSources)
        val generation = requestGeneration
        SearchQueryTelemetry.watchFirstDraw(generation, root) {
            if (currentResult(raw, generation)) resultCards.values.firstOrNull {
                resultCardIsDisplayed(it.view) && it.view.isEnabled
            }?.view else null
        }
        if (SearchQueryTelemetry.listener != null) {
            SearchQueryTelemetry.watchDraw(generation, root, "desired_result_draw") {
                if (currentResult(raw, generation)) resultCards.values.firstOrNull {
                    resultCardIsDisplayed(it.view) && it.view.isEnabled &&
                        SearchQueryTelemetry.desiredResult?.invoke(it.signature.item) == true
                }?.view else null
            }
            SearchQueryTelemetry.watchDraw(generation, root, "first_screen_icons_draw") {
                if (!currentResult(raw, generation)) null else {
                    val rect = android.graphics.Rect()
                    val visible = resultCards.values.filter { it.view.isShown && it.view.getGlobalVisibleRect(rect) }
                    visible.firstOrNull()?.view?.takeIf { presentationComplete && visible.all { it.realIconReady } }
                }
            }
            if (safe.pendingSources.isEmpty()) SearchQueryTelemetry.stage(generation, "all_sources_complete")
        }
        reconcileInitialPermissionRead()
    }

    /** The resume path already reloads configuration once. Only later capability changes rerun
     * the current query; an assistant-role label alone does not cause another package scan. */
    private fun permissionStateChanged(latest: SearchPermissionStateMonitor.Snapshot) {
        if (!resumedForInput) return
        val previous = observedPermissions
        observedPermissions = latest
        permissionObservation++
        if (previous == null) {
            appShortcutMenu?.let { menu ->
                // The menu can finish before Main has any comparable query batch.
                menu.reconcilePermissions(latest.assistant)
                permissionRefreshPending = true
                queryPermissionObservation = permissionObservation
                return
            }
            reconcileInitialPermissionRead()
            return
        }
        val shortcutChanged = appearance.scopes.apps &&
            (previous.assistant.hostStatus != latest.assistant.hostStatus ||
                previous.assistant.voiceActive != latest.assistant.voiceActive ||
                previous.assistant.voiceQueryFailed != latest.assistant.voiceQueryFailed)
        val personalChanged = (appearance.scopes.contacts && previous.contacts != latest.contacts) ||
            (appearance.scopes.calendar && previous.calendar != latest.calendar)
        if (shortcutChanged || personalChanged) requestPermissionRefresh(refreshMenu = shortcutChanged)
    }

    /** A first monitor response can arrive after a query used the old grant. Compare actual
     * completed source evidence, not pending/failed sources, and never retry the same observation. */
    private fun reconcileInitialPermissionRead() {
        if (permissionObservation <= queryPermissionObservation || !configurationReady) return
        val observed = observedPermissions ?: return
        if (observed.error != null) return
        val status = lastPresented?.batch?.status ?: return
        val reportedHost = when (status.shortcutStatus) {
            "available", "empty" -> true
            "host_permission_required" -> false
            else -> null
        }
        val currentHost = when (observed.assistant.hostStatus) {
            "available" -> true
            "host_permission_required" -> false
            else -> null
        }
        val shortcutMismatch = appearance.scopes.apps && reportedHost != null && currentHost != null && reportedHost != currentHost
        val personalMismatch = (appearance.scopes.contacts && status.contactsStatus !in setOf("not_searched", "disabled", "pending") &&
                status.contactsGranted != observed.contacts) ||
            (appearance.scopes.calendar && status.calendarStatus !in setOf("not_searched", "disabled", "pending") &&
                status.calendarGranted != observed.calendar)
        if (shortcutMismatch || personalMismatch) requestPermissionRefresh(refreshMenu = shortcutMismatch)
    }

    private fun requestPermissionRefresh(refreshMenu: Boolean) {
        if (!resumedForInput || !configurationReady) return // The pending configuration load will use fresh grants.
        permissionRefreshPending = true
        queryPermissionObservation = permissionObservation
        val menu = appShortcutMenu
        if (menu != null) {
            if (refreshMenu) menu.refreshPermissions(observedPermissions?.assistant)
            return // Preserve this menu's query/session token until it is dismissed.
        }
        cancelSearch()
        setResultsEnabled(false)
        ui.removeCallbacks(refreshForPermissions)
        ui.post(refreshForPermissions)
    }

    private fun mergedQueryStatus(results: List<NativeLocalSearch.Result>): NativeLocalSearch.Result? {
        val first = results.firstOrNull() ?: return null
        fun merge(field: (NativeLocalSearch.Result) -> String) = SearchQueryBatchPolicy.mergeStatus(results.map(field))
        return first.copy(items = emptyList(),
            // A cache-only source has no personal-provider permission evidence. Final display
            // also checks current system grants; only queried sources can report a denial here.
            contactsGranted = results.filter { it.contactsStatus != "not_searched" }.all { it.contactsGranted },
            calendarGranted = results.filter { it.calendarStatus != "not_searched" }.all { it.calendarGranted },
            appsDiscovered = results.maxOf { it.appsDiscovered }, shortcutsDiscovered = results.maxOf { it.shortcutsDiscovered },
            appDiscoveryStatus = merge { it.appDiscoveryStatus }, shortcutStatus = merge { it.shortcutStatus },
            pickedShortcutStatus = merge { it.pickedShortcutStatus }, configuredShortcutsStatus = merge { it.configuredShortcutsStatus },
            contactsStatus = merge { it.contactsStatus }, calendarStatus = merge { it.calendarStatus },
            appSearchStatus = merge { it.appSearchStatus },
            appSearchEndpoints = results.flatMap { it.appSearchEndpoints }
                .distinctBy { it.packageName to it.className }.take(120))
    }

    /** Keep only the identity and payload in memory across settings. A deleted long name or
     * alias must not cause unchanged input to be reinterpreted as a shorter name or a default. */
    private fun typedSource(): SearchQueryParser.Parsed? = revokedSource ?: typedSourceIn(sourceRules)

    private fun typedSourceIn(rules: List<NativeRouteStore.Rule>): SearchQueryParser.Parsed? {
        if (rules.isEmpty() || panel.input.text.isNullOrBlank()) return null
        val parsed = parseInput(panel.input.text.toString(), sourceAliases(rules), rules)
        if (rules.none { it.id == parsed.sourceId && it.canShowInDock }) return null
        return SearchQueryParser.Parsed(SearchQueryParser.Kind.SOURCE_SELECT, parsed.text, sourceId = parsed.sourceId)
    }

    private fun sourceAliases(rules: List<NativeRouteStore.Rule> = sourceRules): Map<String, String> = rules.asSequence()
        .filter { it.enabled && it.alias.isNotBlank() }.associate { it.alias to it.id }

    private fun parseInput(raw: String, aliases: Map<String, String>, rules: List<NativeRouteStore.Rule>): SearchQueryParser.Parsed {
        if (raw.trimStart().startsWith("@")) {
            // A disabled or page-only target reserves its full name without authorizing a launch.
            val names = rules.asSequence().filter { it.canShowInDock }.flatMap { rule ->
                sequenceOf(rule.name.trim() to rule.id, rule.alias to rule.id)
            }
            val active = rules.filter { it.enabled && it.acceptsQuery }.mapTo(hashSetOf()) { it.id }
            return SearchQueryParser.parseNamed(raw, names, active::contains)
        }
        return SearchQueryParser.parse(raw, aliases, NativeSearchUtilities::looksLikeCalculation)
    }

    private fun resultKey(item: NativeLocalSearch.Item): String = when (item.kind) {
        "app" -> "app:" + item.packageName.orEmpty()
        "shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
        "picked_shortcut" -> "picked:" + item.packageName + "/" + item.shortcutId
        "configured_shortcut" -> "configured:" + item.routeRuleId
        "static_shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
        "contact" -> "contact:" + item.id + ":" + item.lookupKey.orEmpty()
        "calendar" -> "calendar:" + item.id
        "setting" -> "setting:" + item.settingId
        "calculator" -> "calculator:" + item.copyText
        else -> item.kind + ":" + item.title + ":" + item.id
    }

    private fun renderResults(raw: String, parsed: SearchQueryParser.Parsed,
                              items: List<NativeLocalSearch.Item>, status: NativeLocalSearch.Result?,
                              staticReadFailed: Boolean = false, issues: List<String> = emptyList(),
                              windows: SearchResultWindow.Snapshot<NativeLocalSearch.Item>? = null,
                              pendingSources: List<String> = emptyList()) {
        val queryGeneration = requestGeneration
        val shortcut = shortcutFor(parsed)
        val page = windows?.page(resultScope)
        val visible = page?.items ?: items.filter { SearchResultScope.accepts(resultScope, it.kind) }
        val pageIssues = if (page?.truncated == true)
            issues + "当前分类本批匹配${page.matched}项，仅显示前${visible.size}项；可缩小查询或查看完整目录"
            else issues
        val rows = BoundRows(raw, resultScope, queryGeneration, visible, page?.matched ?: visible.size, savedSystemShortcuts)
        val presentation = ++presentationGeneration
        val identity = Triple(raw, resultScope, queryGeneration)
        val keepScroll = renderedQuery == identity
        renderedQuery = identity
        val previousScroll = panel.resultScroll.scrollY
        // At the top allow fresh ranks to become the first row. Once scrolled, preserve reading position.
        val anchor = if (keepScroll && previousScroll > 0) pendingResultAnchor ?: captureResultAnchor() else null
        cancelAnchorRestore()
        pendingResultAnchor = anchor
        presentationComplete = false
        boundRows = null
        resultBinder.cancel()
        if (shortcut != null || parsed.kind in setOf(SearchQueryParser.Kind.URL, SearchQueryParser.Kind.SOURCE_SELECT)) {
            discardResultCards()
            resultIconJobs.forEach { it.cancel(true) }; resultIconJobs.clear()
            panel.clearResults(sameInput = true)
            setResultsEnabled(true)
        }
        if (shortcut != null) {
            if (appearance.scopes.apps && SearchPersonalPolicy.visible(appChoices[shortcut.packageName],
                    "configured_shortcut", appChoicesReady)) {
                panel.addShortcutCard(panel.shortcutCardWithIcon(shortcut.name, "快捷别名 · " + shortcut.packageName.orEmpty(), "shortcut",
                    bindIcon = { image -> loadSourceIcon(shortcut, image, iconGeneration) }) {
                    if (currentResult(raw, queryGeneration)) openShortcut(shortcut, parsed.text,
                        currentQuery = { currentResult(raw, queryGeneration) })
                })
            } else panel.message("应用与快捷入口搜索已关闭，或此入口已隐藏/隐藏状态尚未就绪")
            restoreScopeScroll(presentation)
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            val target = sourceRules.firstOrNull { it.id == parsed.sourceId }
            panel.message(when {
                parsed.sourceId == null -> "请使用唯一的来源名称或别名，例如 @百度 关键词"
                target == null || !target.enabled || !target.acceptsQuery || parsed === revokedSource ->
                    unavailableSource(parsed.sourceId)
                else -> "请输入要用 ${target.name} 搜索的关键词"
            })
            restoreScopeScroll(presentation)
            return
        }
        val exactPackage = items.any { it.packageName == raw.trim() } || sourceRules.any { it.packageName == raw.trim() }
        val links = if (!exactPackage && parsed.kind in setOf(SearchQueryParser.Kind.TEXT, SearchQueryParser.Kind.URL))
            SearchTextUrls.extract(raw) else emptyList()
        if (parsed.kind == SearchQueryParser.Kind.URL && links.size == 1) {
            panel.results.addView(panel.card("打开链接", links.single(), "globe") {
                openDetectedWebUrl(links.single(), raw, queryGeneration)
            })
            restoreScopeScroll(presentation)
            return
        }
        val heading = if (pendingSources.isNotEmpty()) "已返回 ${visible.size} 项 · 仍在搜索"
        else if (page?.truncated == true)
            "本批 ${page.matched} 项 · 显示 ${visible.size} 项" else "${visible.size} 项匹配"
        val prefixSignature = listOf(raw, queryGeneration, resultScope, links, heading, appearance.theme, displayOptions)
        if (resultPrefixSignature != prefixSignature) {
            resultPrefixSignature = prefixSignature
            resultPrefix = links.map { url -> panel.card("打开链接", url, "globe") {
                openDetectedWebUrl(url, raw, queryGeneration)
            } } + panel.resultHeadingView("本机结果", heading)
        }
        val occurrences = mutableMapOf<String, Int>()
        val incomingPlans = visible.map { hit ->
            // A static declaration and a LauncherApps shortcut must never exchange dispatch identity.
            val base = hit.kind + ":" + resultKey(hit)
            val occurrence = occurrences.getOrDefault(base, 0)
            occurrences[base] = occurrence + 1
            val ref = systemShortcutRef(hit)
            val signature = SearchResultCardSignature(hit.copy(rank = 0, matchType = null), hit.configuredRule,
                resultSaveLabel(hit, ref), OmniPalette.current(this, appearance.theme).dark, displayOptions,
                SearchIconTarget.resolve(SearchIconTarget.key(hit), appearance, iconOverrides, null))
            Triple("$base:$occurrence", hit, signature)
        }
        val incomingOrder = incomingPlans.map { it.first }
        val stableOrder = SearchResultStability.order(displayedResultOrder, incomingOrder,
            keepScroll && panel.resultScroll.interactionActive)
        deferredResultOrder = stableOrder != incomingOrder
        displayedResultOrder = stableOrder
        val byKey = incomingPlans.associateBy { it.first }
        val plans = stableOrder.mapNotNull(byKey::get)
        val signatures = plans.associate { it.first to it.third }
        val obsolete = resultCards.filter { (key, binding) ->
            binding.signature != signatures[key] || !resultCardIsDisplayed(binding.view) || binding.iconJobs.any { it.isCancelled }
        }.keys.toList()
        obsolete.forEach { resultCards.remove(it)?.deactivate() }
        // Remove revoked/hidden/obsolete cards synchronously, before the next frame can add anything.
        fun reconcile() = panel.reconcileResultCards(resultPrefix, plans.mapNotNull { (key, hit, _) ->
            resultCards[key]?.view?.let { it to SearchPersonalPolicy.shortcutKind(hit.kind) }
        })
        plans.forEach { (key, hit, _) -> resultCards[key]?.let {
            updateResultCardActions(it, hit, raw, parsed, queryGeneration)
        } }
        reconcile()
        setResultsEnabled(true)
        resultCards.values.forEach { panel.setResultCardEnabled(it.view, true, it.save != null) }
        val additions = plans.filter { it.first !in resultCards }
        resultBinder.submit(additions, bind = { (key, hit, signature) ->
            val binding = SearchResultCardBinding(signature)
            updateResultCardActions(binding, hit, raw, parsed, queryGeneration)
            val glyph = when (hit.kind) {
                "configured_shortcut", "picked_shortcut", "static_shortcut" -> "shortcut"
                "setting" -> "settings"
                "calculator" -> "calculator"
                else -> hit.kind
            }
            val isShortcut = SearchPersonalPolicy.shortcutKind(hit.kind)
            val onSave: (() -> Unit)? = binding.save?.let { { binding.save() } }
            val card = if (isShortcut) panel.shortcutCardWithIcon(hit.title, hit.subtitle, glyph,
                bindIcon = { image -> bindResultIcon(hit, image, binding) }, saveLabel = signature.saveLabel,
                onSave = onSave, onMore = binding.more?.let { { binding.more() } }, click = binding::open)
            else panel.cardWithIcon(hit.title, hit.subtitle, glyph,
                bindIcon = { image -> bindResultIcon(hit, image, binding) }, saveLabel = signature.saveLabel,
                onSave = onSave, onMore = binding.more?.let { { binding.more() } }, click = binding::open)
            if (binding.longClick != null) card.setOnLongClickListener { binding.longPress() }
            binding.view = card
            resultCards[key] = binding
            reconcile()
        }, complete = {
            if (pendingSources.isEmpty()) SearchQueryTelemetry.stage(queryGeneration, "all_results_bound")
            boundRows = rows
            resultFooterStart = panel.results.childCount
            renderResultFooter(raw, parsed, items, status, staticReadFailed, visible.isEmpty(), pageIssues, pendingSources)
            if (keepScroll) {
                if (anchor != null) {
                    val listener = object : ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            if (anchorPreDraw !== this) return true
                            cancelAnchorRestore(); pendingResultAnchor = null
                            if (presentation == presentationGeneration && currentResult(raw, queryGeneration) && !panel.resultScroll.interactionActive) {
                                val position = resultCards[anchor.first]?.view?.let { resultTop(it) - anchor.second } ?: previousScroll
                                panel.resultScroll.scrollTo(0, position.coerceAtLeast(0))
                            }
                            return true
                        }
                    }
                    anchorPreDraw = listener
                    // Reordering can complete without binding any new card. Animation callbacks run
                    // before layout, so resolve the new top only at pre-draw, after that layout.
                    panel.results.viewTreeObserver.addOnPreDrawListener(listener)
                    panel.results.invalidate()
                }
                panel.resultScroll.postOnAnimation {
                    if (presentation == presentationGeneration && resumedForInput) {
                        if (anchor == null && !panel.resultScroll.interactionActive) panel.resultScroll.scrollTo(0, previousScroll)
                        presentationComplete = true
                        if (SearchQueryTelemetry.listener != null) root.invalidate()
                    }
                }
            } else restoreScopeScroll(presentation)
        })
    }

    private fun resultCardIsDisplayed(view: View): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent === panel.results) return true
            parent = parent.parent
        }
        return false
    }

    private fun resultTop(view: View): Int {
        var top = view.top
        var parent = view.parent
        while (parent is View && parent !== panel.results) { top += parent.top; parent = parent.parent }
        return top
    }

    private fun captureResultAnchor(): Pair<String, Int>? = displayedResultOrder.firstNotNullOfOrNull { key ->
        resultCards[key]?.takeIf { resultCardIsDisplayed(it.view) }?.view?.let { view ->
            val top = resultTop(view)
            if (top + view.height > panel.resultScroll.scrollY) key to (top - panel.resultScroll.scrollY) else null
        }
    }

    private fun cancelAnchorRestore() {
        anchorPreDraw?.let { listener -> panel.results.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(listener) }
        anchorPreDraw = null
    }

    private fun discardResultCards() {
        resultCards.values.forEach(SearchResultCardBinding::deactivate)
        resultCards.clear(); resultPrefixSignature = null; resultPrefix = emptyList()
        displayedResultOrder = emptyList(); renderedQuery = null; deferredResultOrder = false
        cancelAnchorRestore(); pendingResultAnchor = null
    }

    private fun systemShortcutRef(hit: NativeLocalSearch.Item): NativeSystemShortcutStore.Ref? =
        if (hit.kind == "shortcut" && hit.packageName != null && hit.shortcutId != null)
            NativeSystemShortcutStore.Ref(hit.packageName, hit.shortcutId, hit.title) else null

    private fun resultSaveLabel(hit: NativeLocalSearch.Item, ref: NativeSystemShortcutStore.Ref?): String? {
        val previous = savedSystemShortcuts[ref?.key]
        return when {
            hit.kind == "app" && hit.packageName != null -> "快捷入口"
            ref == null -> null
            ref == previous -> "已添加"
            previous != null -> "更新清单"
            else -> "添加到清单"
        }
    }

    /** Every retained view invokes the current binding, never its original query's closure. */
    private fun updateResultCardActions(binding: SearchResultCardBinding, hit: NativeLocalSearch.Item,
        raw: String, parsed: SearchQueryParser.Parsed, queryGeneration: Long) {
        val ref = systemShortcutRef(hit)
        val previous = savedSystemShortcuts[ref?.key]
        binding.more = if (hit.kind == "app" || SearchPersonalPolicy.shortcutKind(hit.kind)) { {
            if (currentResult(raw, queryGeneration)) showResultActions(binding, hit, raw, queryGeneration)
        } } else null
        binding.save = if (hit.kind == "app" && hit.packageName != null) { {
                    if (currentResult(raw, queryGeneration)) showAppShortcuts(hit, raw, queryGeneration)
                } } else if (ref != null && ref != previous) { {
                    if (currentResult(raw, queryGeneration)) saveSystemShortcut(ref)
                } } else null
        binding.click = resultClick@{
                if (!currentResult(raw, queryGeneration)) return@resultClick
                if (!resumedForInput || !configurationReady) { showMessage("正在读取搜索配置，请稍后重试"); return@resultClick }
                if (!SearchPersonalPolicy.visible(appChoices[hit.packageName], hit.kind, appChoicesReady)) {
                    showMessage("应用偏好已变化，请刷新结果"); return@resultClick
                }
                val configured = hit.configuredRule
                val session = sessionGeneration
                if (hit.kind !in setOf("contact", "calendar")) rememberQuery(parsed.text)
                val savedRef = if (hit.kind == "shortcut") savedSystemShortcuts["system:${hit.packageName}/${hit.shortcutId}"]
                    ?.takeIf { it.label == hit.title } else null
            if (configured != null) openShortcut(configured, if (configured.usesSearchPageFill) parsed.text else "", finishOnSuccess = true,
                    currentQuery = { currentResult(raw, queryGeneration) })
                else if (SearchPersonalPolicy.shortcutKind(hit.kind)) openVisibleShortcut(hit, savedRef,
                    currentQuery = { currentResult(raw, queryGeneration) })
                else if (hit.kind == "app") SearchAppChoices.openAsync(this, hit,
                    { currentResult(raw, queryGeneration) && session == sessionGeneration }) { result ->
                    if (resumedForInput && session == sessionGeneration) result.onSuccess { finish() }
                        .onFailure { showMessage(it.message ?: "应用偏好或目标已变化") }
                }
                else NativeStaticShortcutStore.openAsync(this, hit,
                    { currentResult(raw, queryGeneration) && session == sessionGeneration }) { result ->
                    if (!resumedForInput || session != sessionGeneration || isFinishing || isDestroyed) return@openAsync
                    result.onSuccess { if (hit.kind != "calculator") finish() }
                        .onFailure { showMessage(it.message ?: "所选结果已失效") }
                }
            }
        binding.longClick = if (hit.kind == "app" && hit.packageName != null) { {
                    if (currentResult(raw, queryGeneration)) SearchSettingsNavigation.editAppAppearance(this, hit.packageName, hit.title)
                } } else if (hit.kind == "shortcut") { {
                    if (currentResult(raw, queryGeneration)) openPersonal("pins")
                } } else null
    }

    private fun showResultActions(binding: SearchResultCardBinding, hit: NativeLocalSearch.Item,
        raw: String, generation: Long) {
        val actions = mutableListOf(SearchGlassMenu.Item("打开", hit.title, "forward") { binding.open() })
        binding.save?.let { actions += SearchGlassMenu.Item(
            if (hit.kind == "app") "应用快捷入口" else "添加快捷入口", "查看或保存此应用的入口", "shortcut") { binding.save() } }
        SearchIconTarget.key(hit)?.let { key ->
            actions += SearchGlassMenu.Item("编辑图标与外观", "图片、文字、Emoji；应用可编辑别名", "grid") {
                if (currentResult(raw, generation)) SearchSettingsNavigation.editAppearance(this,
                    key, hit.title, hit.packageName, hit.packageName?.let { "app:$it" })
            }
        }
        if (hit.kind == "app" && hit.packageName != null) {
            val expected = appChoices[hit.packageName]
            val choice = expected ?: SearchPersonalPolicy.AppChoice(hit.packageName, hit.title)
            fun save(value: SearchPersonalPolicy.AppChoice) {
                if (!currentResult(raw, generation)) return
                Thread({
                    val result = runCatching { SearchAppChoices.update(applicationContext, expected, value) }
                    ui.post { if (resumedForInput) result.onSuccess { loadSettingsAndSources() }
                        .onFailure { showMessage(it.message ?: "应用偏好保存失败") } }
                }, "search-result-preference").start()
            }
            actions += SearchGlassMenu.Item(if (choice.pinned) "取消置顶" else "置顶", "空搜索及同等相关性结果优先", "bookmark") {
                save(choice.copy(pinned = !choice.pinned, hidden = false, hideShortcuts = false))
            }
            actions += SearchGlassMenu.Item("隐藏应用", "可在设置中的应用列表恢复", "app") {
                save(choice.copy(hidden = true, pinned = false))
            }
        }
        actions += SearchGlassMenu.Item("分享名称", "通过系统分享面板发送名称和所属应用", "globe") {
            if (currentResult(raw, generation)) runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, listOfNotNull(hit.title, hit.packageName).joinToString("\n")), "分享"))
            }.onFailure { showMessage("没有可用的分享应用") }
        }
        trackTransientDialog(SearchGlassMenu.show(this, hit.title, actions))
    }

    private fun renderResultFooter(raw: String, parsed: SearchQueryParser.Parsed,
                                   items: List<NativeLocalSearch.Item>, status: NativeLocalSearch.Result?,
                                   staticReadFailed: Boolean, visibleEmpty: Boolean, issues: List<String>,
                                   pendingSources: List<String>) {
        val queryGeneration = requestGeneration
        fun problem(label: String, code: String?): String? = if (code in setOf("pending",
            "permission_denied", "permission_required", "host_permission_required")) null
            else SearchQueryBatchPolicy.problem(label, code)
        val incomplete = staticReadFailed || issues.isNotEmpty() || listOf(status?.appDiscoveryStatus,
            status?.shortcutStatus, status?.pickedShortcutStatus, status?.configuredShortcutsStatus,
            status?.contactsStatus, status?.calendarStatus, status?.appSearchStatus).any { problem("来源", it) != null }
        if (visibleEmpty) panel.message(if (pendingSources.isNotEmpty()) "正在补充本机结果…"
            else if (items.isEmpty() && incomplete)
            "本次检索未完整返回；请检查下方来源状态，不能据此认定没有匹配"
            else if (items.isEmpty()) "暂时没有本机结果；更换关键词或点击下方来源继续搜索"
            else "此类别暂无匹配；切换为全部可查看其他结果")
        if (!visibleEmpty && pendingSources.isNotEmpty()) panel.message("正在补充：" + pendingSources.joinToString("、"))
        if (appearance.scopes.apps && resultScope in setOf(SearchResultScope.ALL, SearchResultScope.SHORTCUT) &&
            parsed.kind != SearchQueryParser.Kind.FORMULA)
            panel.results.addView(panel.card("查看全部快捷方式",
                "首页显示有界匹配结果；完整目录显示来源数量、分页和截断原因", "shortcut") {
                if (currentResult(raw, queryGeneration)) openShortcuts(parsed.text)
            })
        if (staticReadFailed)
            panel.message("已保存静态入口读取失败，原数据未覆盖；其他搜索来源仍可用")
        val problems = listOf(
            "应用列表" to status?.appDiscoveryStatus,
            "系统快捷方式" to status?.shortcutStatus,
            "创建器快捷入口" to status?.pickedShortcutStatus,
            "自定义入口" to status?.configuredShortcutsStatus,
            "联系人" to status?.contactsStatus,
            "日程" to status?.calendarStatus,
            "应用搜索入口" to status?.appSearchStatus
        ).mapNotNull { (label, code) -> problem(label, code) }
        (issues + problems).distinct().forEach(panel::message)
        personalWarning?.let(panel::message)
        renderStandardAppSearch(raw, parsed, status?.appSearchEndpoints.orEmpty(), queryGeneration)
        renderCommonFunctionSuggestion(raw, parsed, queryGeneration)
        val chosen = targetFor(parsed)
        if (chosen != null) panel.results.addView(panel.card(
            "使用 " + chosen.name + " 搜索", parsed.text, "search") {
                if (currentResult(raw, queryGeneration)) executeRule(chosen, parsed.text, directTarget = true)
            })
        else panel.message(unavailableSource(parsed.sourceId) + "，可按搜索键重新选择来源")
    }

    /** Standard endpoints are destinations to choose, never keyword-matched local content. */
    private fun renderStandardAppSearch(raw: String, parsed: SearchQueryParser.Parsed,
                                        endpoints: List<NativeLocalSearch.AppSearchEndpoint>, generation: Long) {
        if (!appearance.scopes.apps || !appChoicesReady || parsed.kind != SearchQueryParser.Kind.TEXT ||
            parsed.text.length !in 1..4096 || resultScope !in setOf(SearchResultScope.ALL, SearchResultScope.APP)) return
        val visible = endpoints.filter {
            SearchPersonalPolicy.visible(appChoices[it.packageName], "app", appChoicesReady)
        }.take(120)
        if (visible.isEmpty()) return
        val summary = visible.map { it.label }.distinct().take(3).joinToString("、") +
            " · ${visible.size} 个公开搜索入口，选择后发送当前关键词"
        panel.results.addView(panel.card("在应用中搜索", summary, "search") {
            if (!currentResult(raw, generation)) return@card
            val session = sessionGeneration
            val validQuery = { currentResult(raw, generation) && sessionGeneration == session &&
                appearance.scopes.apps && appChoicesReady }
            val choices = visible.filter { SearchPersonalPolicy.visible(appChoices[it.packageName], "app", appChoicesReady) }
            if (choices.isEmpty()) return@card
            val names = choices.map { endpoint ->
                if (choices.count { it.label == endpoint.label } == 1) endpoint.label
                else if (choices.count { it.packageName == endpoint.packageName } == 1)
                    "${endpoint.label} · ${endpoint.packageName}"
                else "${endpoint.label} · ${endpoint.className}"
            }.toTypedArray()
            val dialog = AlertDialog.Builder(this).setTitle("在应用中搜索")
                .setItems(names) { _, index ->
                    val endpoint = choices.getOrNull(index) ?: return@setItems
                    if (!validQuery()) return@setItems
                    SearchAppChoices.withVisibleAppSearch(this, endpoint, validQuery,
                        action = launch@{ current ->
                            if (!current()) return@launch
                            runCatching {
                                val rule = NativeRouteStore.Rule("standard-app-search", endpoint.label, "", "",
                                    "specifiedApp", "app_search", endpoint.packageName, endpoint.className,
                                    iconKey = "app", entryType = "public_activity", intentAction = Intent.ACTION_SEARCH,
                                    showInDock = false)
                                val route = NativeRouteStore.resolve(parsed.text, rule, listOf(rule), honorAlias = false)
                                NativeRouteDispatch.executeInSession(this, route, current) { error("公开搜索不能切换浏览器") }
                            }.onFailure {
                                offerSourceRetry(parsed.text, "无法打开此应用搜索「${endpoint.label}」：" + searchFailure(it),
                                    failedPackage = endpoint.packageName)
                            }
                        }, failed = {
                            offerSourceRetry(parsed.text, it.message ?: "应用搜索入口未能核验，未发送关键词",
                                failedPackage = endpoint.packageName)
                        })
                }.setNegativeButton("取消", null).create()
            showQueryDialog(dialog)
        })
    }

    /** Pure, bounded catalog metadata only. An unsaved candidate is never a runnable result. */
    private fun renderCommonFunctionSuggestion(raw: String, parsed: SearchQueryParser.Parsed, generation: Long) {
        if (!appearance.scopes.apps || !appChoicesReady || parsed.kind != SearchQueryParser.Kind.TEXT ||
            resultScope !in setOf(SearchResultScope.ALL, SearchResultScope.SHORTCUT)) return
        val matches = SearchEntryCatalog.commonSuggestions(parsed.text, sourceRules.filter { it.enabled }).filter {
            SearchPersonalPolicy.visible(appChoices[it.packageName], "configured_shortcut", appChoicesReady)
        }
        if (matches.isEmpty()) return
        val title = if (matches.size == 1) "添加或试用 · ${matches.single().title}" else "添加或试用常用功能"
        panel.results.addView(panel.card(title,
            "${matches.joinToString("、") { it.title }} · 进入列表试运行，再确认添加", "shortcut") {
            if (currentResult(raw, generation)) startActivity(Intent(this, SearchCatalogActivity::class.java)
                .putExtra("catalog_group", SearchCompactPolicy.SHORTCUTS).putExtra("catalog_query", raw))
        })
    }

    private fun showLanding() {
        val queryGeneration = requestGeneration
        discardResultCards()
        boundRows = null
        val presentation = ++presentationGeneration
        presentationComplete = false
        resultBinder.cancel()
        panel.clearResults()
        setResultsEnabled(true)
        if (loading) { panel.message("正在读取搜索配置…"); return }
        if (resultScope !in setOf(SearchResultScope.ALL, SearchResultScope.APP, SearchResultScope.SHORTCUT)) {
            panel.message("输入关键词查看此类别；筛选不会改变默认搜索来源")
            restoreScopeScroll(presentation)
            return
        }
        val appLanding = if (appearance.scopes.apps && appChoicesReady && resultScope != SearchResultScope.SHORTCUT)
            pinnedAppItems.take(8) else emptyList()
        appLanding.forEach { hit ->
            panel.results.addView(panel.cardWithIcon(hit.title, "置顶应用 · ${hit.packageName}", "app",
                bindIcon = { bindResultIcon(hit, it) }) landingClick@{
                if (!currentResult("", queryGeneration)) return@landingClick
                val session = sessionGeneration
                SearchAppChoices.openAsync(this, hit,
                    { currentResult("", queryGeneration) && session == sessionGeneration }) { result ->
                    if (resumedForInput && session == sessionGeneration)
                        result.onFailure { showMessage(it.message ?: "应用暂不可用") }
                }
            }.apply { setOnLongClickListener {
                if (currentResult("", queryGeneration) && hit.packageName != null)
                    SearchSettingsNavigation.editAppAppearance(this@SearchMainActivity, hit.packageName, hit.title)
                true
            } })
        }
        if (resultScope == SearchResultScope.APP) {
            if (appLanding.isEmpty()) panel.message("输入关键词查找应用；长按应用结果可设置别名、置顶或隐藏")
            personalWarning?.let(panel::message)
            restoreScopeScroll(presentation)
            return
        }
        val directEntries = if (appearance.scopes.apps && appChoicesReady) sourceRules.filter { it.enabled &&
            SearchPersonalPolicy.visible(appChoices[it.packageName], "configured_shortcut") &&
            (it.actionType in setOf("activity", "deepLink") ||
                it.actionType == "app_search" && it.entryType == "open_only") } else emptyList()
        val saved = if (appearance.scopes.apps && appChoicesReady) savedSystemShortcuts.values.filter {
            SearchPersonalPolicy.visible(appChoices[it.owner], "shortcut")
        }.take(8) else emptyList()
        saved.forEach { ref ->
            val hit = NativeLocalSearch.Item("shortcut", ref.label, "系统快捷方式 · " + ref.owner,
                packageName = ref.owner, shortcutId = ref.id)
            panel.addShortcutCard(panel.shortcutCardWithIcon(ref.label, hit.subtitle, "shortcut",
                bindIcon = { bindResultIcon(hit, it) }) {
                if (currentResult("", queryGeneration)) openVisibleShortcut(hit, ref,
                    currentQuery = { currentResult("", queryGeneration) })
            }.apply { setOnLongClickListener {
                if (currentResult("", queryGeneration)) openPersonal("pins")
                true
            } })
        }
        directEntries.take(8 - saved.size).forEach { rule ->
            panel.addShortcutCard(panel.shortcutCardWithIcon(rule.name, "已保存 · " + rule.packageName.orEmpty(), "shortcut",
                bindIcon = { image -> loadSourceIcon(rule, image, iconGeneration) }) {
                if (currentResult("", queryGeneration)) openShortcut(rule,
                    currentQuery = { currentResult("", queryGeneration) })
            })
        }
        if (directEntries.isEmpty() && saved.isEmpty() && appLanding.isEmpty()) panel.message("输入后检索应用与已保存入口，或从本机发现更多功能。")
        panel.results.addView(panel.card("发现入口", "静态声明、公开协议与已维护的适配规则", "search") {
            if (currentResult("", queryGeneration)) startActivity(Intent(this, SearchCatalogActivity::class.java))
        })
        panel.results.addView(panel.card("来源与快捷入口", "统一管理搜索来源和已保存动作", "layers") {
            if (currentResult("", queryGeneration)) openSettings()
        })
        restoreScopeScroll(presentation)
        // No invented usage history, contacts or 'frequent apps' copied from the HTML demo.
    }

    // Only the existing plain alias syntax can invoke a configured shortcut. An inert @page
    // preview may also have a source ID, but must never start a page or a fill request.
    private fun shortcutFor(parsed: SearchQueryParser.Parsed): NativeRouteStore.Rule? =
        parsed.sourceId?.takeIf { parsed.alias != null }?.let { id ->
            sourceRules.firstOrNull { it.id == id && it.enabled && NativeLocalSearch.isConfiguredShortcut(it) }
        }

    private fun showAppShortcuts(hit: NativeLocalSearch.Item, raw: String, generation: Long) {
        val owner = hit.packageName ?: return
        if (!currentResult(raw, generation) || !appearance.scopes.apps ||
            !SearchPersonalPolicy.visible(appChoices[owner], "app", appChoicesReady)) return
        val session = sessionGeneration
        appShortcutMenu?.cancel()
        val menu = SearchAppShortcutsDialog(this, owner, hit.title, appShortcutLoader,
            currentSelection = {
                currentResult(raw, generation) && session == sessionGeneration && appearance.scopes.apps &&
                    OmniUiPreferences.peek().scopes.apps &&
                    SearchPersonalPolicy.visible(appChoices[owner], "app", appChoicesReady)
            }, onSaved = { loadSettingsAndSources() },
            onMessage = { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() })
        appShortcutMenu = menu
        trackTransientDialog(menu.dialog) {
            menu.dismissed()
            if (appShortcutMenu === menu) appShortcutMenu = null
            if ((permissionRefreshPending || directoryRefreshPending) && resumedForInput) {
                ui.removeCallbacks(refreshForPermissions)
                ui.post(refreshForPermissions)
            }
        }
        menu.show()
    }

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

    private fun openVisibleShortcut(hit: NativeLocalSearch.Item, saved: NativeSystemShortcutStore.Ref? = null,
                                    currentQuery: () -> Boolean = { true }) {
        if (!appChoicesReady || !SearchPersonalPolicy.visible(appChoices[hit.packageName], hit.kind)) {
            showMessage("此快捷入口已隐藏或隐藏状态尚未就绪，请到应用偏好核对"); return
        }
        val session = sessionGeneration
        SearchAppChoices.withVisibleShortcut(this, hit,
            { resumedForInput && session == sessionGeneration && currentQuery() },
            action = { valid ->
                val completed: (Result<Unit>) -> Unit = { result ->
                    if (resumedForInput && session == sessionGeneration && !isFinishing && !isDestroyed)
                        result.onFailure { showMessage(it.message ?: "快捷入口不可用") }
                }
                if (saved != null) NativeSystemShortcutStore.openAsync(this, saved, valid, completed)
                else NativeStaticShortcutStore.openAsync(this, hit, valid, completed)
            }, failed = { showMessage(it.message ?: "隐藏状态未能核验，未启动入口") })
    }

    private fun openShortcut(rule: NativeRouteStore.Rule, query: String = "", finishOnSuccess: Boolean = false,
                             currentQuery: () -> Boolean = { true }) {
        if (!resumedForInput || loading || !configurationReady) {
            showMessage("搜索配置正在恢复，请稍后重试；未执行旧入口"); return
        }
        if (sourceRules.none { it == rule && it.enabled }) {
            showMessage("来源已改变或停用，请重新选择；未切换目标"); return
        }
        val item = NativeLocalSearch.Item("configured_shortcut", rule.name, "已保存",
            packageName = rule.packageName, componentName = rule.targetClass, routeRuleId = rule.id).bindConfiguredRoute(rule)
        val session = sessionGeneration
        SearchAppChoices.withVisibleShortcut(this, item,
            { resumedForInput && session == sessionGeneration && currentQuery() },
            action = { valid ->
                NativeLocalSearch.openConfiguredInSession(this, item, query, currentSession = valid,
                    onPrompt = { trackTransientDialog(it) }) { result ->
                    if (isFinishing || isDestroyed || !resumedForInput || session != sessionGeneration) return@openConfiguredInSession
                    result.onSuccess { if (finishOnSuccess) finish() }.onFailure { showMessage(it.message ?: "入口已失效") }
                }
            }, failed = { showMessage(it.message ?: "隐藏状态未能核验，未启动入口") })
    }

    private fun showQueryDialog(dialog: AlertDialog) {
        trackTransientDialog(dialog) { if (appSearchDialog === dialog) appSearchDialog = null }
        appSearchDialog = dialog
        dialog.show()
    }

    private fun unavailableSource(id: String?): String {
        if (id == null) return "默认搜索来源不可用"
        val rule = sourceRules.firstOrNull { it.id == id } ?: return "指定来源已移除"
        return when {
            !rule.enabled -> "指定来源「${rule.name}」已停用"
            rule.manualSearchPage -> "「${rule.name}」需要单独打开，请点选应用内搜索页"
            rule.acceptsQuery -> "指定来源的名称或别名已变化，请重新选择"
            else -> "「${rule.name}」不支持关键词搜索"
        }
    }

    private fun searchFailure(error: Throwable): String = when (error) {
        is android.content.ActivityNotFoundException, is PackageManager.NameNotFoundException -> "找不到可用的目标应用或搜索入口"
        is SecurityException -> "当前无权打开此入口"
        is IllegalArgumentException -> when (error.message) {
            "未发现可处理该公开搜索接口的应用", "搜索入口未公开、已停用或当前无权访问",
            "目标搜索页面未公开、已停用或无权访问", "应用已撤销公开搜索声明，请重新搜索",
            "生成的应用搜索地址过长", "生成的 URL 过长" -> error.message.orEmpty()
            else -> "搜索入口或地址无效，请检查来源设置"
        }
        else -> "目标应用或搜索入口暂时不可用"
    }

    /** Retry uses the already-parsed payload once. It never writes the default or reinterprets aliases. */
    private fun offerSourceRetry(input: String, reason: String, failedId: String? = null, failedPackage: String? = null) {
        panel.notice(reason, untilEdited = true)
        val query = input.trim()
        if (!resumedForInput || loading || !configurationReady || isFinishing || isDestroyed ||
            query.length !in 1..4096 || '\u0000' in query) return
        val raw = panel.input.text.toString()
        val generation = requestGeneration
        val session = sessionGeneration
        val choices = sourceRules.filter {
            it.enabled && it.acceptsQuery && it.id != failedId &&
                (failedPackage == null || it.packageName != failedPackage) &&
                (it.packageName == null || SearchPersonalPolicy.visible(appChoices[it.packageName], "app", appChoicesReady))
        }
        fun current(dialog: android.content.DialogInterface) =
            dialog === appSearchDialog && appSearchDialog?.isShowing == true &&
                session == sessionGeneration && currentResult(raw, generation)

        val hint = if (choices.isEmpty()) "没有其他已启用的搜索来源，可返回编辑或管理来源。"
            else "输入已保留，未自动切换来源。\n\n本次关键词\n$query"
        val failure = AlertDialog.Builder(this).setTitle("搜索未执行").setMessage("$reason\n\n$hint")
            .setNegativeButton("返回编辑", null)
            .setNeutralButton("管理来源") { dialog, _ -> if (current(dialog)) openSettings() }
        if (choices.isNotEmpty()) failure.setPositiveButton("改用其他来源") { dialog, _ ->
            if (!current(dialog)) return@setPositiveButton
            val counts = choices.groupingBy { it.name }.eachCount()
            val labels = choices.map { rule ->
                if (counts[rule.name] == 1) rule.name
                else rule.name + " · " + if (rule.alias.isBlank()) rule.id else "@" + rule.alias
            }.toTypedArray()
            val picker = AlertDialog.Builder(this).setTitle("仅本次搜索，默认来源不变")
                .setItems(labels) { list, index ->
                    if (!current(list)) return@setItems
                    val selected = choices.getOrNull(index) ?: return@setItems
                    executeRule(selected, query, directTarget = true)
                }.setNegativeButton("取消", null).create()
            showQueryDialog(picker)
        }
        showQueryDialog(failure.create())
    }

    private fun submitSearch() {
        val input = panel.input.text.toString().trim()
        if (input.isEmpty()) {
            showMessage("请输入关键词")
            return
        }
        val parsed = revokedSource ?: parseInput(input, sourceAliases(), sourceRules)
        // Phrase/token limits govern local retrieval, not an explicit external search.
        // Ambiguous source identities and invalid external text must still stop dispatch.
        if (parsed.error != null && (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT ||
            input.length > 8192 || '\u0000' in input)) { showMessage(parsed.error); return }
        shortcutFor(parsed)?.let { rule ->
            if (appearance.scopes.apps) openShortcut(rule, parsed.text) else showMessage("应用与快捷入口搜索已关闭")
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            val reason = when {
                parsed.sourceId == null -> "来源不存在或名称不唯一，请检查 @名称 或使用唯一别名"
                parsed === revokedSource || targetFor(parsed) == null -> unavailableSource(parsed.sourceId)
                else -> "请在来源名称或别名后输入关键词"
            }
            if (parsed.text.isNotBlank()) offerSourceRetry(parsed.text, reason, parsed.sourceId)
            else { panel.clearResults(); panel.message(reason) }
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.FORMULA) {
            scheduleSearch(input); return
        }
        val chosen = targetFor(parsed)
        if (chosen == null) offerSourceRetry(parsed.text, unavailableSource(parsed.sourceId), parsed.sourceId)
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
                if (rule == null && text.isNotBlank()) offerSourceRetry(text, unavailableSource(null))
                else showDefaultSourcePicker()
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

    /** Link suggestions are exact web destinations, independent of the chosen search source. */
    private fun openDetectedWebUrl(url: String, raw: String, generation: Long) {
        if (!currentResult(raw, generation)) return
        val session = sessionGeneration
        runCatching {
            NativeRouteDispatch.openWebUrlInSession(this, url) {
                currentResult(raw, generation) && session == sessionGeneration
            }
        }.onFailure { showMessage("无法打开链接：" + (it.message ?: "未找到可用的浏览器")) }
    }

    private fun executeRule(rule: NativeRouteStore.Rule, input: String, directTarget: Boolean = false) {
        if (rule.actionType in setOf("intent", "shell")) { openShortcut(rule, input); return }
        if (!resumedForInput || loading || !configurationReady) {
            showMessage("搜索配置正在恢复，请稍后重试；未执行旧入口"); return
        }
        if (sourceRules.none { it == rule && it.enabled }) {
            showMessage("来源已改变或停用，请重新选择；未切换目标"); return
        }
        // The selected rule can be revoked after a row or dialog was displayed.
        if (NativeRouteStore.peekCached() != sourceRules) {
            loadSettingsAndSources()
            panel.notice("来源已变化，请重新选择", untilEdited = true)
            return
        }
        if (rule.acceptsQuery && input.isBlank()) {
            panel.input.requestFocus()
            showMessage("请先输入要搜索的关键词")
            return
        }
        if (input.length > 8192 || '\u0000' in input) { showMessage("查询过长或含无效字符"); return }
        if (rule.acceptsQuery && input.trim().length > 4096) { showMessage("查询过长，请缩短后重试"); return }
        // Explicit Dock/default dispatch keeps raw text; local tokenization does not rewrite or block it.
        try {
            val route = NativeRouteStore.resolve(input, rule, sourceRules, honorAlias = !directTarget)
            var fallbackPresented = false
            NativeRouteDispatch.execute(this, route) { url ->
                fallbackPresented = true
                trackTransientDialog(AlertDialog.Builder(this).setTitle("打开 OmniFlow Browser")
                    .setMessage("Browser 属于独立 APK。若未安装，可以主动选择系统浏览器。")
                    .setPositiveButton("使用系统浏览器") { _, _ ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                            rememberQuery(input)
                        }.onFailure { showMessage("系统浏览器无法打开：" + it.javaClass.simpleName) }
                    }.setNegativeButton("取消", null).show())
            }
            if (!fallbackPresented && rule.acceptsQuery) rememberQuery(input)
        } catch (error: Exception) {
            val reason = "无法打开所选来源「${rule.name}」：" + searchFailure(error)
            if (rule.acceptsQuery) offerSourceRetry(input, reason, rule.id, rule.packageName)
            else showMessage(reason)
        }
    }

    /** Legacy v1 rules may still carry a generic globe icon. Preserve their
     * identity and show a recognizable source glyph without rewriting settings. */
    private fun sourceGlyph(rule: NativeRouteStore.Rule): String =
        SourceIconSpec.parse(appearance.sourceIcons[rule.id])?.takeIf { it.kind == "glyph" }?.resource
        ?: if (rule.iconKey != "globe") rule.iconKey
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
        sourceIconJobs.forEach { it.cancel(true) }; sourceIconJobs.clear()
        panel.setSourceLabelVisibility(appearance.showSourceLabels)
        panel.sources.removeAllViews()
        val chosen = sourceRules.firstOrNull { it.id == appearance.defaultRuleId } ?: defaultRule()
        panel.selected(chosen?.name ?: "默认来源不可用", chosen?.let(::sourceGlyph) ?: "search")
        iconGeneration++
        val epoch = iconGeneration
        if (chosen != null) {
            loadSourceIcon(chosen, panel.selectedIconView, epoch, source = true)
        }
        sourceBinder.submit(sourceRules.filter { it.dockVisible }, bind = { rule ->
            val tile = panel.sourceTileWithIcon(rule.name,
                if (rule.packageName != null) "app" else sourceGlyph(rule),
                selected = false, showLabel = appearance.showSourceLabels,
                onTap = {
                    val query = if (rule.manualSearchPage && !rule.usesSearchPageFill) "" else panel.input.text.toString()
                    executeRule(rule, query, directTarget = true)
                },
                onLongPress = { openSettings() },
                bindIcon = { image -> loadSourceIcon(rule, image, epoch, source = true) },
                manualSearchPage = rule.manualSearchPage &&
                    (!rule.usesSearchPageFill || !MessagingSearchAccessibilityService.isConnected))
            panel.sources.addView(tile)
        })
        panel.finishSources { showDiagnostics() }
    }

    private fun loadSourceIcon(rule: NativeRouteStore.Rule, image: ImageView, epoch: Long,
        binding: SearchResultCardBinding? = null, source: Boolean = false) {
        val value = SearchIconTarget.resolve(SearchProductPolicy.routeKey(rule.id), appearance,
            iconOverrides, SearchIconTarget.fallback(rule)) ?: return
        val spec = SourceIconSpec.parse(value)
        if (spec?.kind == "glyph") {
            val drawable = OmniGlyph(requireNotNull(spec.resource), OmniPalette.current(this, appearance.theme).accent)
            if (image === panel.selectedIconView) panel.setSelectedIconDrawable(drawable)
            else image.setImageDrawable(drawable)
            binding?.realIconReady = true
            return
        }
        if (spec == null) return
        NativeSearchIconResolver.load(applicationContext, value, rule.packageName,
            rule.targetClass, dp(32), OmniPalette.current(this, appearance.theme).accent) { bitmap ->
            if (bitmap != null && resumedForInput && epoch == iconGeneration && image.isAttachedToWindow && binding?.active != false) {
                val drawable = BitmapDrawable(resources, bitmap)
                if (image === panel.selectedIconView) panel.setSelectedIconDrawable(drawable)
                else image.setImageDrawable(drawable)
                binding?.realIconReady = true
            } else if (bitmap == null && value != SearchIconTarget.fallback(rule) && resumedForInput && epoch == iconGeneration && binding?.active != false) {
                val fallback = SearchIconTarget.fallback(rule)
                NativeSearchIconResolver.load(applicationContext, fallback, rule.packageName, rule.targetClass,
                    dp(32), OmniPalette.current(this, appearance.theme).accent) { restored ->
                    if (restored != null && resumedForInput && epoch == iconGeneration && binding?.active != false && image.isAttachedToWindow) {
                        val restoredDrawable = BitmapDrawable(resources, restored)
                        if (image === panel.selectedIconView) panel.setSelectedIconDrawable(restoredDrawable)
                        else image.setImageDrawable(restoredDrawable)
                    }
                }?.let { (if (source) sourceIconJobs else resultIconJobs).add(it); binding?.iconJobs?.add(it) }
            }
        }?.let { (if (source) sourceIconJobs else resultIconJobs).add(it); binding?.iconJobs?.add(it) }
    }

    private fun bindResultIcon(item: NativeLocalSearch.Item, image: ImageView, binding: SearchResultCardBinding? = null) {
        item.configuredRule?.let { rule ->
            // A configured shortcut uses the same icon override as its management entry and Dock.
            loadSourceIcon(rule, image, iconGeneration, binding)
            return
        }
        val custom = SearchIconTarget.resolve(SearchIconTarget.key(item), appearance, iconOverrides, null)
        val pkg = item.packageName
        if (pkg == null && custom == null) { binding?.realIconReady = true; return }
        val epoch = presentationGeneration
        fun currentIcon() = if (binding == null) epoch == presentationGeneration
            else binding.active && resumedForInput
        var shortcutApplied = false
        if (custom != null && SourceIconSpec.parse(custom)?.kind == "glyph") {
            image.setImageDrawable(OmniGlyph(requireNotNull(SourceIconSpec.parse(custom)?.resource), OmniPalette.current(this, appearance.theme).accent))
            binding?.realIconReady = true
            return
        }
        NativeSearchIconResolver.load(applicationContext, custom ?: "app:" + pkg, pkg,
            item.componentName, dp(32), OmniPalette.current(this, appearance.theme).accent) { bmp ->
            if (bmp != null && !shortcutApplied && currentIcon() && image.isAttachedToWindow) {
                image.setImageDrawable(BitmapDrawable(resources, bmp))
                if (custom != null || item.kind != "shortcut") binding?.realIconReady = true
            } else if (bmp == null && custom != null && pkg != null && currentIcon()) {
                NativeSearchIconResolver.load(applicationContext, "app:$pkg", pkg, item.componentName, dp(32),
                    OmniPalette.current(this, appearance.theme).accent) { fallback ->
                    if (fallback != null && currentIcon() && image.isAttachedToWindow)
                        image.setImageDrawable(BitmapDrawable(resources, fallback))
                }?.let { resultIconJobs.add(it); binding?.iconJobs?.add(it) }
            }
        }?.let { resultIconJobs.add(it); binding?.iconJobs?.add(it) }
        if (custom == null && pkg != null && item.kind == "shortcut" && item.shortcutId != null) {
            SearchShortcutIcons.load(applicationContext, pkg, item.shortcutId, dp(32)) { bmp ->
                if (bmp != null && currentIcon() && image.isAttachedToWindow) {
                    shortcutApplied = true
                    image.setImageDrawable(BitmapDrawable(resources, bmp))
                    binding?.realIconReady = true
                }
            }
        }
    }

    private fun loadQuickActions() {
        quickActionLoader.submit { current ->
            val loaded = runCatching { SearchQuickActionStore.read(applicationContext) to SearchIconOverrides.read(applicationContext) }
            ui.post {
                if (!current() || !resumedForInput || isFinishing || isDestroyed) return@post
                loaded.onSuccess { (rows, icons) -> panel.setQuickActions(rows, icons, ::openQuickAction) {
                    SearchSettingsNavigation.actions(this)
                } }.onFailure { panel.setQuickActions(emptyList(), emptyMap(), {}, {})
                    showMessage("动作区读取失败：${it.message}；原配置未覆盖") }
            }
        }
    }
    private fun openQuickAction(row: SearchQuickActionStore.Entry) {
        val session = sessionGeneration
        val generation = requestGeneration; val raw = panel.input.text.toString()
        val active = { resumedForInput && session == sessionGeneration && generation == requestGeneration &&
            panel.input.text.toString() == raw && !isFinishing && !isDestroyed }
        quickActionOpener.submit { current ->
            val prepared = runCatching { SearchQuickActionTargets.prepare(applicationContext, row) }
            ui.post {
                if (!current() || !active()) return@post
                prepared.onFailure { showMessage(it.message ?: "动作不可用") }.onSuccess { target ->
                    val completed: (Result<Unit>) -> Unit = { result -> if (active()) result.onFailure { showMessage(it.message ?: "入口不可用") } }
                    when {
                        target.rule != null -> {
                            val rule = target.rule
                            if (rule.acceptsQuery) executeRule(rule, panel.input.text.toString(), directTarget = true)
                            else openShortcut(rule, panel.input.text.toString(), currentQuery = active)
                        }
                        target.item != null -> {
                            val item = target.item
                            if (item.kind == "app") SearchAppChoices.openAsync(this, item, active, completed)
                            else SearchAppChoices.withVisibleShortcut(this, item, active, action = { valid ->
                                if (target.system != null) NativeSystemShortcutStore.openAsync(this, target.system, valid, completed)
                                else if (item.kind == "static_shortcut") NativeStaticShortcutStore.openAsync(this, item, valid, completed)
                                else NativeLocalSearch.openInSession(this, item, valid, completed)
                            }, failed = { completed(Result.failure(it)) })
                        }
                        else -> runCatching { when (row.kind) {
                            "qr" -> SearchSettingsNavigation.qr(this)
                            "words" -> SearchSettingsNavigation.words(this, panel.input.text)
                            "settings" -> SearchSettingsNavigation.home(this)
                            "advanced" -> SearchSettingsNavigation.advanced(this)
                            "search" -> { panel.input.requestFocus(); launchKeyboardPending = true
                                keyboardAttemptsRemaining = 3; scheduleLaunchKeyboard() }
                        } }.onFailure { showMessage(it.message ?: "无法打开工具") }
                    }
                }
            }
        }
    }

    private fun showMenu() {
        val actions = listOf(
            SearchGlassMenu.Item("扫一扫", "相机或图片识别二维码", "grid") { SearchSettingsNavigation.qr(this) },
            SearchGlassMenu.Item("分词选词", "粘贴文本、选择词块后搜索", "layers") {
                runCatching { SearchSettingsNavigation.words(this, panel.input.text) }
                    .onFailure { showMessage(it.message ?: "无法打开分词工具") }
            },
            SearchGlassMenu.Item("自定义快捷动作区", "添加、排序和编辑常用动作", "zap") { SearchSettingsNavigation.actions(this) },
            SearchGlassMenu.Item("高级 Intent 与 Shell", "编辑入口、预览和导入配置", "shortcut") { SearchSettingsNavigation.advanced(this) },
            SearchGlassMenu.Item("来源与快捷入口", "管理搜索来源与已保存动作", "layers") { openSettings() },
            SearchGlassMenu.Item("添加搜索与快捷入口", "常用候选与已保存入口；本机发现需手动运行", "search") {
                startActivity(Intent(this, SearchCatalogActivity::class.java))
            },
            SearchGlassMenu.Item("权限与能力", "按需开启本机数据与助手能力", "shield") { openAccessModes() },
            SearchGlassMenu.Item("备份与导入预览", "分区备份、冲突对照和受控合并", "layers") {
                SearchSettingsNavigation.backup(this)
            },
            SearchGlassMenu.Item("设置", "外观、启动、数据与维护", "settings") {
                SearchSettingsNavigation.home(this)
            },
            SearchGlassMenu.Item("按钮与来源图标", "逐项选择内置或已安装应用图标", "grid") { SearchSettingsNavigation.icons(this) },
            SearchGlassMenu.Item("搜索历史与应用偏好", "历史默认关闭；管理别名、置顶和隐藏", "layers") { SearchSettingsNavigation.personal(this, "history") },
            SearchGlassMenu.Item("系统快捷方式固定管理", "明确固定、取消固定与移除清单", "shortcut") { SearchSettingsNavigation.personal(this, "pins") },
            SearchGlassMenu.Item("全部快捷方式与诊断", "系统、已保存与静态入口", "layers") { openShortcuts("") },
            SearchGlassMenu.Item("刷新本机搜索", "不修改来源配置", "refresh") {
                NativeLocalSearch.invalidateCaches(); SearchShortcutIcons.clear()
                loadSettingsAndSources()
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
        runCatching { SearchSettingsNavigation.product(this, "sources") }
            .onFailure { showMessage("暂时无法打开入口中心：" + it.javaClass.simpleName) }
    }

    private fun openPersonal(page: String, appPackage: String? = null, appLabel: String? = null) {
        startActivityForResult(Intent(this, SearchPersonalActivity::class.java).putExtra("page", page)
            .putExtra("app_package", appPackage).putExtra("app_label", appLabel), 3181)
    }

    private fun rememberQuery(query: String) {
        panel.clearInputNotice()
        val ticket = historyTicket ?: return
        if (!SearchPersonalPolicy.canRemember(query)) return
        val app = applicationContext
        SearchAsyncWorker.submit {
            runCatching { SearchHistoryStore.record(app, ticket, query) }
                .onFailure { android.util.Log.w("OmniFlowSearch", "History write not confirmed; source data retained") }
        }
    }

    private fun openAccessModes() {
        SearchSettingsNavigation.product(this, "permissions")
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
                "其他 OmniFlow APK 不参与启动\n背景：" + (if (blurEnabled) "透明" else "实色") +
                "\n组件：" + componentGlass.status)
            .setPositiveButton("关闭", null).show())
    }

    private fun showMessage(text: String) {
        if (!this::panel.isInitialized) Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        else panel.notice(text)
    }

    // SR-002: the glass gradients do not cover headings or gaps. Keep the first frame
    // and the entire content area opaque until real component blur layers are active.
    private fun applyBackdrop(palette: OmniPalette) {
        val color = if (blurEnabled) Color.TRANSPARENT else palette.surface
        root.setBackgroundColor(color)
        OmniNativeUi.applySystemBarContrast(window, palette.dark)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = color
            // API 24–25 cannot show dark navigation icons on a light background.
            window.navigationBarColor = if (!blurEnabled && Build.VERSION.SDK_INT < 26) Color.BLACK else color
        }
    }

    private fun applyTheme() {
        val palette = OmniPalette.current(this, appearance.theme)
        applyBackdrop(palette)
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
            if (blurEnabled != enabled) {
                blurEnabled = enabled
                applyBackdrop(OmniPalette.current(this, appearance.theme))
                panel.setBackgroundBlurEnabled(enabled)
            }
        }
        componentGlass.onScrollMotionChanged = panel::setResultMotion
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
