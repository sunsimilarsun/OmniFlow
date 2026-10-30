package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import android.widget.TextView
import android.widget.Toast
import dev.omniflow.omniflow.content.CoreTextPolicy
import java.util.UUID

/**
 * The only LAUNCHER entry point. This Activity does not inherit FlutterActivity,
 * create a FlutterEngine, instantiate a WebView, or start background services.
 */
class RouterEntryActivity : Activity() {
    companion object {
        @Volatile private var processSelectedId: String? = null
    }
    private val uiPrefs by lazy { getSharedPreferences("omniflow_router_ui", MODE_PRIVATE) }
    private val loaded = mutableListOf<NativeRouteStore.Rule>()
    private lateinit var query: EditText
    private lateinit var shortcuts: LinearLayout
    private lateinit var routerRoot: FrameLayout
    private lateinit var localPanel: ScrollView
    private lateinit var localResults: LinearLayout
    private var localSearchHandler: Handler? = null
    private var localSearchTask: Runnable? = null
    private var localSearchGeneration = 0
    private var localSearchExecutor: ThreadPoolExecutor? = null
    private var localSearchCancellation: android.os.CancellationSignal? = null
    private var selectedId: String? = null
    private var launchRequested: String? = null
    // Preserve an IME/shortcut action made while cold-start rules are loading.
    private var pendingSubmission: String? = null
    private var pendingRuleId: String? = null
    private var isLoading = true
    private var refreshRunning = false
    private var firstDrawSeen = false
    private var focusedOnce = false
    private var wantsLaunchKeyboard = false
    private var launchKeyboardRequested = false
    private var readyReported = false
    private var openingSearchConfiguration = false
    private var openingAiWorkspace = false
    private var shareGeneration = 0
    private var activeShareKey: String? = null
    private var activeShareDigest: String? = null
    private var activeShareCreatedAt: Long = 0L
    private var sharePreviewDialog: AlertDialog? = null
    private lateinit var floatingPanel: FloatingSearchPanel
    private var searchUi = OmniUiPreferences.peek()
    private var defaultSelectionLoaded = false
    private val sourceIconTasks = mutableListOf<Future<*>>()
    private val resultIconTasks = mutableListOf<Future<*>>()
    private var sourceIconGeneration = 0
    private var resultIconGeneration = 0
    private var appearanceRevision = 0
    private var appearanceSaving = false
    private var blurAvailable = false
    private var blurListener: java.util.function.Consumer<Boolean>? = null
    private data class RuleUiLoad(val previousId: String?, val rules: List<NativeRouteStore.Rule>,
        val preferences: SearchUiPreferences)
    private val createdAtMs = SystemClock.elapsedRealtime()
    private val startupEvents = mutableListOf<Pair<String, Long>>()

    private fun stage(name: String) {
        val elapsedMs = SystemClock.elapsedRealtime() - createdAtMs
        startupEvents.add(name to elapsedMs)
        Log.i("OmniFlowStartup", "stage=$name elapsed_ms=$elapsedMs")
    }

    private fun showStartupReport() {
        val report = buildString {
            append("OmniFlow P0.6 Android 启动诊断\n")
            append("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}\n")
            for ((name, milliseconds) in startupEvents) {
                append(name).append(": ").append(milliseconds).append(" ms\n")
            }
            append("\n计时从 Activity 对象创建开始，不包含 Android 进程创建、")
            append("桌面启动动画等更早阶段；first_predraw 不是屏幕最终显示时间。")
        }
        AlertDialog.Builder(this)
            .setTitle("启动诊断")
            .setMessage(report)
            .setPositiveButton("复制报告") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow 启动诊断", report))
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** Fully drawn means rule shortcuts are usable, not merely an empty first frame. */
    private fun markReady(stageName: String) {
        if (readyReported || isFinishing || isDestroyed) return
        readyReported = true
        query.post {
            if (!isFinishing && !isDestroyed) {
                stage(stageName)
                reportFullyDrawn()
            }
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeShareKey = savedInstanceState?.getString("b05_share_key")
        activeShareDigest = savedInstanceState?.getString("b05_share_digest")
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        )
        stage("on_create")
        // No SharedPreferences disk read on the first UI frame.
        // Each fresh Router entry starts from its configured default; never last temporary source.
        selectedId = null
        // Reuse last validated snapshot immediately in a warm process.
        NativeRouteStore.peekCached()?.let { loaded.addAll(it) }
        render()
        stage("view_attached")
        receiveIntent(intent)
        // First frame has priority. The initial disk-backed rule refresh starts
        // only after the window's first pre-draw traversal has completed.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        activeShareKey?.let { outState.putString("b05_share_key", it) }
        activeShareDigest?.let { outState.putString("b05_share_digest", it) }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        sharePreviewDialog?.dismiss()
        sharePreviewDialog = null
        shareGeneration++
        localSearchGeneration++
        localSearchTask?.let { localSearchHandler?.removeCallbacks(it) }
        localSearchCancellation?.cancel()
        localSearchCancellation = null
        localSearchExecutor?.shutdownNow()
        if(Build.VERSION.SDK_INT >= 35 && this::routerRoot.isInitialized)
            routerRoot.setOnApplyWindowInsetsListener(null)
        sourceIconGeneration++
        resultIconGeneration++
        sourceIconTasks.forEach { it.cancel(false) }
        resultIconTasks.forEach { it.cancel(false) }
        if (Build.VERSION.SDK_INT >= 31) blurListener?.let { listener ->
            runCatching { windowManager.removeCrossWindowBlurEnabledListener(listener) }
        }
        blurListener = null
        localSearchHandler = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A new external delivery must not reuse the old capture's write key.
        sharePreviewDialog?.dismiss()
        sharePreviewDialog = null
        shareGeneration++
        activeShareKey = null
        activeShareDigest = null
        setIntent(intent)
        selectedId = null
        defaultSelectionLoaded = false
        receiveIntent(intent)
        if (firstDrawSeen && !isLoading) reloadRules()
    }

    override fun onResume() {
        super.onResume()
        if (openingSearchConfiguration) { defaultSelectionLoaded = false; selectedId = null }
        openingSearchConfiguration = false
        if (!isLoading) reloadRules()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !focusedOnce) {
            focusedOnce = true
            stage("first_window_focus")
        }
        if (hasFocus) requestLaunchKeyboard()
    }

    private fun requestLaunchKeyboard() {
        if (!wantsLaunchKeyboard || launchKeyboardRequested ||
            isFinishing || isDestroyed || !window.decorView.hasWindowFocus()) return
        launchKeyboardRequested = true
        query.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(query, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun receiveIntent(incoming: Intent?) {
        if (incoming == null) return
        if (incoming.action == Intent.ACTION_SEND) {
            // Never read incoming content:// attachments or temporary Uri grants.
            if (incoming.type != "text/plain" || incoming.hasExtra(Intent.EXTRA_STREAM) ||
                (incoming.clipData?.let { clip ->
                    (0 until clip.itemCount).any { clip.getItemAt(it).uri != null }
                } == true)) {
                showError("仅支持纯文本；不读取分享附带的文件或临时 URI。")
                return
            }
            val shared = incoming.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (shared.isBlank() || shared.toByteArray(Charsets.UTF_8).size > CoreTextPolicy.MAX_SHARE_BYTES) {
                showError("分享文字为空或超出 2 MB，未写入内容库。")
                return
            }
            val digest = runCatching { CoreTextPolicy.sha256(shared) }.getOrNull()
            if (digest == null) {
                showError("分享内容存在无效字符，未写入内容库。")
                return
            }
            if (activeShareDigest != digest || activeShareKey == null) {
                activeShareDigest = digest
                activeShareKey = "share-" + UUID.randomUUID().toString()
                activeShareCreatedAt = System.currentTimeMillis()
            }
            showSharedContentPreview(shared, activeShareKey!!, shareGeneration)
            return
        }
        val value = when (incoming.action) {
            Intent.ACTION_VIEW -> incoming.dataString
            Intent.ACTION_PROCESS_TEXT -> incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (!value.isNullOrBlank()) {
            query.setText(value)
            query.setSelection(value.length)
            launchRequested = if (incoming.action == Intent.ACTION_VIEW) value else null
        }
    }

    private fun showSharedContentPreview(shared: String, key: String, generation: Int) {
        val trimmed = shared.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val isWeb = uri?.scheme?.lowercase() in setOf("http", "https") &&
            !uri?.host.isNullOrBlank() && trimmed.none { it == '\n' || it == '\r' }
        val title = if (isWeb) {
            uri?.host?.take(300) ?: "分享链接"
        } else {
            shared.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(300)
                ?.takeIf { it.isNotEmpty() } ?: "外部分享"
        }
        val preview = shared.take(4000) + if (shared.length > 4000) "\n\n……（预览已截断，保存时仍校验完整文字）" else ""
        sharePreviewDialog?.dismiss()
        val dialog = AlertDialog.Builder(this)
            .setTitle("另存为新文件笔记")
            .setMessage(if (isWeb) "标题：$title\n链接：$preview" else "标题：$title\n\n$preview")
            .setNegativeButton("取消") { _, _ ->
                activeShareKey = null
                activeShareDigest = null
                finish()
            }
            .setPositiveButton("保存") { _, _ ->
                // Only user-confirmed text is captured. No legacy WEB/NOTE row.
                // For a URL save the link as visible Markdown without fetching.
                saveSharedContent(title, if (isWeb) trimmed else shared,
                    isWeb, key, activeShareCreatedAt, generation)
            }
            .create()
        sharePreviewDialog = dialog
        dialog.setOnCancelListener {
            activeShareKey = null
            activeShareDigest = null
            finish()
        }
        dialog.setOnDismissListener {
            if (sharePreviewDialog === dialog) sharePreviewDialog = null
        }
        dialog.show()
    }

    private fun saveSharedContent(title: String, rawText: String, webLink: Boolean,
        key: String, createdAt: Long, generation: Int) {
        Thread({
            val outcome = runCatching {
                val noteId = key.removePrefix("share-")
                OptionalFeaturePorts.notes(applicationContext).saveUserConfirmed(
                    applicationContext, noteId, createdAt, title, rawText, webLink
                )
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != shareGeneration) return@runOnUiThread
                outcome.onSuccess {
                    Toast.makeText(this, "已保存至文件笔记", Toast.LENGTH_SHORT).show()
                    activeShareKey = null
                    activeShareDigest = null
                    finish()
                }.onFailure { error ->
                    val code = (error as? ModulePortFailure)?.code ?: "PROVIDER_UNAVAILABLE"
                    val uncertain = code in setOf("WRITE_UNCERTAIN", "STATE_NOT_SAVED",
                        "PRIMARY_PENDING_CONFLICT")
                    AlertDialog.Builder(this)
                        .setTitle(if (uncertain) "写入结果尚未确认" else "文件保存失败")
                        .setMessage(if (code == "MODULE_NOT_INSTALLED" || code == "MODULE_DISABLED")
                            "Notes 模块未安装或已停用，原始分享内容仍保留；请在模块中心检查。"
                            else "文件工作区返回：$code。请在备忘录中检查授权和原始文件；" +
                                "不会回退写入旧数据库。")
                        .setNegativeButton("返回", null)
                        .apply {
                            if (uncertain) setPositiveButton("按相同身份复核") { _, _ ->
                                saveSharedContent(title, rawText, webLink, key, createdAt, generation)
                            }
                        }
                        .show()
                }
            }
        }, "omniflow-share-save").start()
    }

    private fun reloadRules() {
        if (refreshRunning) return
        refreshRunning = true
        isLoading = true
        stage("rules_load_begin")
        val preferencesAtStart = appearanceRevision
        Thread({
            val outcome = runCatching {
                val storedSelection = uiPrefs.getString("selected_rule", null)
                val rules = NativeRouteStore.loadCached(applicationContext)
                val preferences = OmniUiPreferences.read(applicationContext)
                RuleUiLoad(storedSelection, rules, preferences)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshRunning = false
                isLoading = false
                outcome.onSuccess { (storedSelection, rules, preferences) ->
                    searchUi = if(preferencesAtStart == appearanceRevision) preferences else OmniUiPreferences.peek()
                    applySearchAppearance()
                    if (!defaultSelectionLoaded) {
                        selectedId = SearchSelectionPolicy.initial(preferences.defaultRuleId, storedSelection, rules.map { it.id })
                        defaultSelectionLoaded = true
                    }
                    loaded.clear()
                    loaded.addAll(rules)
                    // A removed configured source stays visibly unavailable; do not silently reroute.
                    processSelectedId = selectedId
                    paintShortcuts()
                    if (query.text.isNotBlank()) searchLocalOnInput(query.text.toString())
                    val pending = launchRequested
                    launchRequested = null
                    val typed = pendingSubmission
                    val requestedRule = pendingRuleId
                    pendingSubmission = null
                    pendingRuleId = null
                    markReady(if (loaded.isEmpty()) "rules_empty" else "rules_ready")
                    if (typed != null && loaded.isNotEmpty()) {
                        // A user submission takes precedence over an incoming VIEW intent.
                        query.setText(typed)
                        query.setSelection(typed.length)
                        val chosen = if (requestedRule != null) loaded.firstOrNull { it.id == requestedRule }
                            else selectedRule()
                        if (chosen != null) execute(chosen, honorAlias = requestedRule == null)
                        else showError("原请求的来源不可用；没有自动切换目标。")
                    } else if (pending != null && loaded.isNotEmpty()) {
                        val chosen = selectedRule()
                        if (chosen != null) execute(chosen, honorAlias = false)
                        else showError("默认来源不可用；没有自动切换目标。")
                    } else if ((typed != null || pending != null) && loaded.isEmpty()) {
                        showError("没有已启用的路由规则，请在设置中先启用一个搜索来源。")
                    }
                }.onFailure { error ->
                    // A failed parse must not leave an old ACTION_VIEW URL
                    // armed for an unrelated later reload.
                    launchRequested = null
                    pendingSubmission = null
                    pendingRuleId = null
                    loaded.clear()
                    paintShortcuts()
                    markReady("rules_error")
                    showError("读取既有搜索规则失败：" + (error.message ?: "未知错误") +
                        "\n原有配置不会被覆盖，请进入完整设置检查。")
                }
            }
        }, "omniflow-rule-load").start()
    }

    /** Construct the optional results panel only after text is entered. */
    private fun ensureLocalPanel() {
        if (this::localPanel.isInitialized) return
        localPanel = ScrollView(this).apply {
            background = glass()
            elevation = dp(5).toFloat()
            visibility = View.GONE
            isFillViewport = false
        }
        localResults = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        localPanel.addView(localResults)
        routerRoot.addView(localPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(12), dp(84), dp(12), dp(88)) })
    }

    /** Search work is started only after the user types, never on cold launch. */
    private fun searchLocalOnInput(text: String) {
        localSearchGeneration++
        localSearchCancellation?.cancel()
        localSearchCancellation = null
        val generation = localSearchGeneration
        localSearchTask?.let { localSearchHandler?.removeCallbacks(it) }
        resultIconGeneration++
        resultIconTasks.forEach { it.cancel(false) }
        resultIconTasks.clear()
        if (!NativeLocalSearch.shouldSearchLocal(text)) {
            if (this::localPanel.isInitialized) {
                localResults.removeAllViews()
                localPanel.visibility = View.GONE
            }
            if (this::floatingPanel.isInitialized) showSearchLanding(text)
            return
        }
        // An existing source alias is an explicit command, not ordinary local search.
        // Preview it without executing or changing the saved default source.
        val aliases = loaded.asSequence().filter { it.enabled && it.alias.isNotBlank() }
            .associate { it.alias to it.id }
        val parsed = SearchQueryParser.parse(text, aliases, NativeSearchUtilities::looksLikeCalculation)
        if (parsed.kind == SearchQueryParser.Kind.COMMAND ||
            parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
            ensureLocalPanel()
            localPanel.visibility = View.VISIBLE
            floatingPanel.clearResults()
            localResults.removeAllViews()
            val rule = loaded.firstOrNull { it.id == parsed.sourceId && it.enabled }
            if (rule != null) {
                localResultMessage("搜索命令", heading = true)
                val commandTitle = if (parsed.kind == SearchQueryParser.Kind.COMMAND)
                    "使用 ${rule.name}" else "选择 ${rule.name}"
                val explanation = when {
                    parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT -> "切换本次来源，不修改默认来源"
                    rule.actionType == "activity" -> "启动已配置 Activity（不会传递关键词）"
                    else -> parsed.text
                }
                localResults.addView(floatingPanel.card(commandTitle, explanation, "search") {
                    if (parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT) {
                        selectedId = rule.id
                        query.text.clear()
                        paintShortcuts()
                    } else execute(rule, honorAlias = true)
                })
            }
            return
        }
        ensureLocalPanel()
        val handler = localSearchHandler ?: Handler(Looper.getMainLooper()).also {
            localSearchHandler = it
        }
        localPanel.visibility = View.VISIBLE
        floatingPanel.clearResults()
        localResults.removeAllViews()
        localResultMessage("正在搜索本机…")
        val cancellation = android.os.CancellationSignal()
        val scopes = searchUi.scopes
        localSearchCancellation = cancellation
        val task = Runnable {
            if (isFinishing || isDestroyed || generation != localSearchGeneration) return@Runnable
            val executor = localSearchExecutor ?: ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
                ArrayBlockingQueue<Runnable>(1), { job ->
                    Thread(job, "omniflow-local-search").apply { isDaemon = true }
                }, ThreadPoolExecutor.DiscardOldestPolicy()).also { localSearchExecutor = it }
            try { executor.execute {
                if (cancellation.isCanceled || Thread.currentThread().isInterrupted)
                    return@execute
                val outcome = runCatching {
                    NativeLocalSearch.search(applicationContext, text, cancellation, scopes)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != localSearchGeneration) {
                        return@runOnUiThread
                    }
                    localResults.removeAllViews()
                    outcome.onSuccess { result ->
                        showLocalResults(result)
                    }.onFailure { error ->
                        localResultMessage("本机搜索未完成；请检查权限或重试。")
                    }
                }
            } } catch (_: RejectedExecutionException) {
                if (!isFinishing && !isDestroyed && generation == localSearchGeneration)
                    localResultMessage("搜索正在关闭，请重新打开后重试。")
            }
        }
        localSearchTask = task
        handler.postDelayed(task, 220)
    }

    private fun localResultMessage(message: String, heading: Boolean = false) {
        val palette = OmniPalette.current(this, searchUi.theme)
        localResults.addView(OmniNativeUi.label(this, message,
            if (heading) 14f else 13f, if (heading) palette.text else palette.secondary).apply {
            setPadding(dp(12), dp(if (heading) 14 else 9), dp(12), dp(9))
            if (heading) setTypeface(null, android.graphics.Typeface.BOLD)
        })
    }

    private fun localResultIdentity(item: NativeLocalSearch.Item): String = when (item.kind) {
        "app" -> "app:${item.packageName}"
        "shortcut" -> "shortcut:${item.packageName}:${item.shortcutId}"
        "configured_shortcut" -> "route:${item.routeRuleId}"
        "contact" -> "contact:${item.lookupKey ?: item.id}"
        "calendar" -> "calendar:${item.id}"
        "todo" -> "todo:${item.todoId}"
        "setting" -> "setting:${item.settingId}"
        "calculator" -> "calculator:${item.copyText}"
        else -> "${item.kind}:${item.title}:${item.subtitle}"
    }

    private fun showLocalResults(result: NativeLocalSearch.Result) {
        floatingPanel.clearResults()
        // Cross-type relevance replaces the old fixed app/shortcut/contact groups.
        // Keep the original per-provider item and its restricted open action.
        val visible = UnifiedSearchRanking.order(
            result.items.filter { searchUi.scopes.allows(it.kind) },
            query.text.toString(),
            identity = ::localResultIdentity,
            kind = { it.kind },
            title = { it.title },
            subtitle = { it.subtitle },
            providerRank = { it.rank }
        )
        if (visible.isNotEmpty()) localResultMessage("综合结果", heading = true)
        visible.forEach { item ->
            val glyph = when (item.kind) {
                "memo" -> "bookmark"
                "setting" -> "settings"
                "configured_shortcut" -> "shortcut"
                else -> item.kind
            }
            localResults.addView(floatingPanel.cardWithIcon(item.title, item.subtitle, glyph,
                bindIcon = { bindResultIcon(item, it) }) {
                if (!searchUi.scopes.allows(item.kind)) return@cardWithIcon
                NativeLocalSearch.openAsync(this, item) { outcome ->
                    if (isFinishing || isDestroyed) return@openAsync
                    outcome.onSuccess { if (item.kind != "calculator") finish() }
                        .onFailure { showError(it.message ?: "无法打开所选结果；没有切换其他目标。") }
                }
            })
        }
        val calculationOnly = NativeSearchUtilities.looksLikeCalculation(query.text.toString())
        if (visible.isEmpty()) localResultMessage(if(calculationOnly)
            "暂时无法计算，请检查数字、括号和除数。" else "未找到匹配的本机结果，可使用下方来源搜索。")
        if(calculationOnly) { addWebSearchCard(); return }
        when {
            !result.appsEnabled -> localResultMessage("应用搜索已关闭，可在搜索范围中启用。")
            result.appDiscoveryStatus == "permission_denied" ->
                localResultMessage("Android 拒绝枚举启动器应用；请检查系统限制。")
            result.appDiscoveryStatus == "query_failed" ->
                localResultMessage("应用枚举接口不可用，未将失败当作无匹配。")
            result.appsDiscovered == 0 && result.appDiscoveryStatus != "not_searched" ->
                localResultMessage("系统未返回可枚举应用；可能是设备范围限制或没有可启动应用。")
        }
        // Old B05/Room search has been retired. Do not claim a successful
        // empty lookup or resurrect a legacy source using saved scope flags.
        if (searchUi.scopes.content || searchUi.scopes.memos) {
            localResultMessage("文件笔记请在“备忘录”页面搜索；旧内容库不再检索。")
        }
        if (searchUi.scopes.todos && result.todoStatus == "unavailable") {
            localResultMessage("待办数据库暂不可查询，请检查存储或稍后重试。")
        }
        if(result.shortcutStatus == "host_permission_required") {
            localResults.addView(floatingPanel.card("添加应用快捷入口",
                "系统快捷方式需要桌面资格；可配置已知 Activity 入口", "shortcut") { openSearchConfiguration() })
        } else if(result.shortcutStatus == "query_failed") {
            localResultMessage("系统快捷方式暂不可查询；已配置的入口仍可使用。")
        }
        if(result.configuredShortcutsStatus == "query_failed")
            localResultMessage("已配置快捷入口读取失败，请检查搜索配置。")
        if(result.contactsStatus == "query_failed" || result.calendarStatus == "query_failed")
            localResultMessage("联系人或日历查询未完成，请稍后重试。")
        addWebSearchCard()
        if (searchUi.scopes.contacts && !result.contactsGranted ||
            searchUi.scopes.calendar && !result.calendarGranted) {
            localResults.addView(floatingPanel.card("搜索范围与权限", "联系人、日程仅在授权后查询", "settings") {
                openCoreWorkspace("search_permissions")
            })
        }
    }

    private fun addWebSearchCard() {
        if (query.text.isBlank()) return
        val selected = selectedRule()
        val target = if (this::localPanel.isInitialized &&
            localPanel.visibility == View.VISIBLE) localResults else floatingPanel.results
        target.addView(floatingPanel.card(
            selected?.let { "使用 ${it.name} 搜索" } ?: "默认来源不可用",
            query.text.toString(), "search") {
            if (selected == null) openSearchConfiguration() else execute(selected, honorAlias = true)
        })
    }

    private fun showSearchLanding(text: String = query.text.toString()) {
        floatingPanel.clearResults()
        if (text.isNotBlank()) { addWebSearchCard(); return }
        val shortcuts = if (searchUi.scopes.apps) loaded.filter { it.actionType == "activity" } else emptyList()
        if (shortcuts.isEmpty()) floatingPanel.message("搜索应用、联系人、日程或输入算式。已知应用入口可在菜单中配置。")
        shortcuts.take(8).forEach { rule ->
            floatingPanel.results.addView(floatingPanel.card(rule.name, rule.packageName.orEmpty(), "app") {
                execute(rule, honorAlias = false)
            })
        }
    }

    private fun showSourcePicker() {
        if (isLoading) { showError("来源仍在读取，请稍后重试。"); return }
        if (loaded.isEmpty()) { openSearchConfiguration(); return }
        val choices = loaded.toList()
        val theme = if(OmniPalette.current(this,searchUi.theme).dark)
            android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        // Native ListView recycles rows; do not inflate/decode 200 source cards.
        AlertDialog.Builder(this,theme).setTitle("这次使用哪个来源")
            .setSingleChoiceItems(choices.map { it.name }.toTypedArray(),
                choices.indexOfFirst { it.id == selectedId }) { dialog, index ->
                selectedId = choices[index].id
                paintShortcuts()
                if (query.text.isBlank()) showSearchLanding() else searchLocalOnInput(query.text.toString())
                dialog.dismiss()
            }.setPositiveButton("搜索配置") { _, _ -> openSearchConfiguration() }
            .setNegativeButton("返回搜索",null).show()
    }

    /** Explicit AI tap: hand original text to the already lazy Flutter workspace.
     * Classification and all action review happen there, never on Router's first frame. */
    private fun openAiHandoff() {
        if (openingAiWorkspace || isFinishing || isDestroyed) return
        val original = query.text.toString()
        if (original.length > 16_000 || original.contains('\u0000')) {
            showError("AI 输入过长或包含无效字符；原输入未发送。")
            return
        }
        if (!ModulePreferences.isEnabled(this, "ai")) {
            showError("AI 模块尚未安装或已停用；输入内容没有被发送。")
            return
        }
        openingAiWorkspace = true
        launchRequested = null
        pendingSubmission = null
        pendingRuleId = null
        fun open(draftId: String?) {
          if (isFinishing || isDestroyed) return
          try {
            startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_DESTINATION, WorkspaceDestination.AI_HANDOFF.wireValue)
                if (original.isNotBlank()) putExtra(MainActivity.EXTRA_AI_INPUT, original)
                if (draftId != null) putExtra(MainActivity.EXTRA_AI_REQUEST_ID, draftId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            finish()
        } catch (_: Exception) {
            openingAiWorkspace = false
            showError("无法打开 AI 工作区。没有执行指令或发送网络请求。")
          }
        }
        if (original.isBlank()) { open(null); return }
        // Persist before leaving the editor. A crash after this commit leaves a
        // recoverable draft; only this live explicit tap grants one send attempt.
        val app = applicationContext
        Thread({
            val saved = runCatching { OptionalFeaturePorts.ai(app).createApprovedDraft(app, original) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                saved.onSuccess { open(it) }.onFailure {
                    openingAiWorkspace = false
                    showError(if ((it as? ModulePortFailure)?.code == "DRAFT_ACTIVE_LIMIT")
                        "未处理草稿已满，请打开空白 AI 工作区整理草稿；本次原文未发送。"
                        else "AI 草稿保存未确认完成；原文仍在此处，请先核对草稿后重试。")
                }
            }
        }, "omniflow-router-draft-save").start()
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()

    private fun glass(): GradientDrawable = GradientDrawable().apply {
        setColor(Color.argb(223, 245, 249, 250))
        cornerRadius = dp(20).toFloat()
        setStroke(dp(1), Color.argb(110, 120, 150, 157))
    }

    private fun textButton(label: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.rgb(25, 82, 85))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setOnClickListener { action() }
        }

    /** System compositor blur only; result text is never rasterized/blurred each frame. */
    private fun startWindowGlass() {
        if (Build.VERSION.SDK_INT < 31 || blurListener != null) return
        val listener = java.util.function.Consumer<Boolean> { enabled ->
            if (!isFinishing && !isDestroyed) {
                blurAvailable = enabled
                applySearchAppearance()
            }
        }
        runCatching {
            windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener)
            blurListener = listener
            blurAvailable = windowManager.isCrossWindowBlurEnabled
        }.onFailure { blurAvailable = false }
        applySearchAppearance()
    }

    private fun applySearchAppearance() {
        val palette = OmniPalette.current(this, searchUi.theme)
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching { window.setBackgroundBlurRadius(if(blurAvailable) dp(20) else 0) }
                .onFailure { blurAvailable = false }
        }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
            if(blurAvailable) palette.backdrop else palette.fallbackBackdrop))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = palette.glass
        var visibility = window.decorView.systemUiVisibility
        visibility = if(palette.dark) visibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            else visibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if(Build.VERSION.SDK_INT >= 26) visibility = if(palette.dark)
            visibility and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            else visibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = visibility
        floatingPanel.setPalette(palette)
        floatingPanel.setBackgroundBlurEnabled(blurAvailable)
    }

    private fun installEdgeToEdgeInsets(root: View) {
        if(Build.VERSION.SDK_INT < 35) return
        // API35+ requires this behavior. Keeping adjustResize requests IME
        // insets, but decorFits=false prevents the framework fitting content:
        // this root is the one owner, so keyboard/nav heights are never added.
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                android.view.WindowInsets.Type.displayCutout())
            val ime=insets.getInsets(android.view.WindowInsets.Type.ime())
            val padding=RouterInsetsPolicy.padding(Build.VERSION.SDK_INT,
                RouterInsetsPolicy.Edges(bars.left,bars.top,bars.right,bars.bottom),
                RouterInsetsPolicy.Edges(ime.left,ime.top,ime.right,ime.bottom))!!
            if(view.paddingLeft != padding.left || view.paddingTop != padding.top ||
                view.paddingRight != padding.right || view.paddingBottom != padding.bottom)
                view.setPadding(padding.left,padding.top,padding.right,padding.bottom)
            android.view.WindowInsets.CONSUMED
        }
        if(root.isAttachedToWindow) root.requestApplyInsets()
        else root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                view.removeOnAttachStateChangeListener(this)
                view.requestApplyInsets()
            }
            override fun onViewDetachedFromWindow(view: View) {}
        })
    }

    private fun showSearchMenu() {
        val labels = arrayOf("搜索配置", "搜索范围与权限", "外观主题",
            if(searchUi.showSourceLabels) "隐藏来源名称" else "显示来源名称",
            "模块中心", "刷新本机结果", "启动诊断")
        val theme = if(OmniPalette.current(this,searchUi.theme).dark)
            android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        AlertDialog.Builder(this,theme).setTitle("搜索菜单").setItems(labels) { _, which ->
            when(which) {
                0 -> openSearchConfiguration()
                1 -> openCoreWorkspace("search_permissions")
                2 -> showThemeMenu()
                3 -> updateAppearance { it.copy(showSourceLabels = !it.showSourceLabels) }
                4 -> openCoreWorkspace("modules")
                5 -> {
                    NativeLocalSearch.invalidateCaches()
                    if(query.text.isNotBlank()) searchLocalOnInput(query.text.toString()) else showSearchLanding()
                }
                6 -> showStartupReport()
            }
        }.setNegativeButton("返回搜索",null).show()
    }

    private fun showThemeMenu() {
        val modes = arrayOf(OmniThemeMode.AUTO,OmniThemeMode.LIGHT,OmniThemeMode.DARK)
        val theme = if(OmniPalette.current(this,searchUi.theme).dark)
            android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert
        AlertDialog.Builder(this,theme).setTitle("外观主题")
            .setSingleChoiceItems(arrayOf("跟随系统","浅色","深色"),modes.indexOf(searchUi.theme)) { dialog, which ->
                dialog.dismiss()
                updateAppearance { it.copy(theme=modes[which]) }
            }.setNegativeButton("取消",null).show()
    }

    private fun updateAppearance(transform: (SearchUiPreferences) -> SearchUiPreferences) {
        if(appearanceSaving) return
        appearanceSaving = true
        appearanceRevision++
        Thread({
            val outcome = runCatching { OmniUiPreferences.update(applicationContext,transform) }
            runOnUiThread {
                if(isFinishing || isDestroyed) return@runOnUiThread
                appearanceSaving = false
                outcome.onSuccess {
                    searchUi = it
                    applySearchAppearance()
                    paintShortcuts()
                    if(query.text.isNotBlank()) searchLocalOnInput(query.text.toString())
                }.onFailure { showError("外观未保存，请重试。") }
            }
        },"omniflow-search-appearance").start()
    }

    private fun openCoreWorkspace(destination: String) {
        if(openingSearchConfiguration || isFinishing || isDestroyed) return
        launchRequested = null; pendingSubmission = null; pendingRuleId = null
        openingSearchConfiguration = true
        try {
            startActivity(Intent(this,MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_DESTINATION,destination)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        } catch (_: Exception) {
            openingSearchConfiguration = false
            showError("无法打开设置页面，请稍后重试。")
        }
    }

    private fun sourceGlyph(rule: NativeRouteStore.Rule): String =
        searchUi.sourceIcons[rule.id]?.takeUnless { it == "app" || ':' in it } ?: rule.iconKey

    private fun bindSourceIcon(rule: NativeRouteStore.Rule, target: ImageView) {
        if(!firstDrawSeen) return // Placeholder first; package/icon work follows the first frame.
        val value = searchUi.sourceIcons[rule.id] ?: if(rule.packageName != null) "app" else rule.iconKey
        if(value != "app" && !value.startsWith("app:") && !value.startsWith("pack:")) return
        val requestValue = if(value == "app" && rule.packageName != null) "app:${rule.packageName}" else value
        val generation = sourceIconGeneration
        NativeSearchIconResolver.load(applicationContext,requestValue,rule.packageName,rule.targetClass,
            dp(32),OmniPalette.current(this,searchUi.theme).accent) { bitmap ->
            if(bitmap != null && generation == sourceIconGeneration && !isFinishing && !isDestroyed) {
                if(target === floatingPanel.selectedIconView)
                    floatingPanel.setSelectedIconDrawable(android.graphics.drawable.BitmapDrawable(resources,bitmap))
                else target.setImageBitmap(bitmap)
            }
        }?.let { sourceIconTasks.add(it) }
    }

    private fun bindResultIcon(item: NativeLocalSearch.Item, target: ImageView) {
        if(item.kind !in setOf("app","shortcut","configured_shortcut") || item.packageName == null) return
        val generation = resultIconGeneration
        NativeSearchIconResolver.load(applicationContext,"app:${item.packageName}",item.packageName,item.componentName,
            dp(32),OmniPalette.current(this,searchUi.theme).accent) { bitmap ->
            if(bitmap != null && generation == resultIconGeneration && !isFinishing && !isDestroyed)
                target.setImageBitmap(bitmap)
        }?.let { resultIconTasks.add(it) }
    }

    private fun render() {
        floatingPanel = FloatingSearchPanel(this, { finish() }, { showSourcePicker() },
            { openSearchConfiguration() }, { openAiHandoff() })
        floatingPanel.setMenuAction { showSearchMenu() }
        val root = floatingPanel
        routerRoot = root
        shortcuts = floatingPanel.sources
        localPanel = floatingPanel.resultScroll
        localResults = floatingPanel.results
        query = floatingPanel.input.apply {
            hint = "搜索或输入网址"
            setHintTextColor(Color.DKGRAY)
            setTextColor(Color.rgb(22, 45, 49))
            textSize = 17f
            background = null
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?, start: Int, count: Int, after: Int
                ) {}
                override fun onTextChanged(
                    s: CharSequence?, start: Int, before: Int, count: Int
                ) {
                    searchLocalOnInput(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                    if (isLoading) {
                        pendingSubmission = query.text.toString()
                        pendingRuleId = null
                    } else {
                        val chosen = selectedRule()
                        if (chosen != null) execute(chosen, honorAlias = true)
                        else showError("默认搜索来源不可用，请手动选择来源；没有自动切换目标。")
                    }
                    true
                } else false
            }
        }
        // FloatingSearchPanel owns the visual tree. Real IME resizes this Activity;
        // never embed the prototype keyboard or hard-code a 254px inset.
        query.hint = "搜索应用、联系人或计算"
        query.textSize = 15f
        applySearchAppearance()
        // Register after setContentView: the attached ViewTreeObserver is the
        // one that receives the real window traversal.
        installEdgeToEdgeInsets(root)
        setContentView(root)
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!firstDrawSeen) {
                    firstDrawSeen = true
                    root.viewTreeObserver.removeOnPreDrawListener(this)
                    stage("first_predraw")
                    // Posted during pre-draw, so the initial layout/draw pass
                    // can complete before file metadata and background parsing
                    // begin competing for CPU. No splash delay or timer.
                    root.post {
                        stage("first_frame_posted")
                        if (!isFinishing && !isDestroyed) {
                            startWindowGlass()
                            // Load the preference after first draw, not on the critical first-frame path.
                            wantsLaunchKeyboard = uiPrefs.getBoolean("auto_show_keyboard", true) &&
                                launchRequested == null && intent?.action != Intent.ACTION_SEND
                            if (wantsLaunchKeyboard) {
                                query.requestFocus()
                                window.setSoftInputMode(
                                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                )
                                requestLaunchKeyboard()
                            }
                            reloadRules()
                        }
                    }
                }
                return true
            }
        })
        paintShortcuts()
    }

    private fun selectedRule(): NativeRouteStore.Rule? =
        loaded.firstOrNull { it.id == selectedId }

    private fun paintShortcuts() {
        sourceIconGeneration++
        sourceIconTasks.forEach { it.cancel(false) }
        sourceIconTasks.clear()
        floatingPanel.setSourceLabelVisibility(searchUi.showSourceLabels)
        shortcuts.removeAllViews()
        val selected = selectedRule()
        val visibleSources = loaded.take(8).toMutableList()
        if(selected != null && visibleSources.none { it.id == selected.id }) visibleSources.add(0,selected)
        visibleSources.forEach { rule ->
            shortcuts.addView(floatingPanel.sourceTileWithIcon(rule.name, sourceGlyph(rule), rule.id == selectedId,
                showLabel = searchUi.showSourceLabels,
                onTap = {
                    selectedId = rule.id
                    paintShortcuts()
                    if (query.text.isNotBlank()) execute(rule, honorAlias = false)
                }, onLongPress = { openSearchConfiguration() }, bindIcon = { bindSourceIcon(rule,it) }))
        }
        if(loaded.size > visibleSources.size) shortcuts.addView(floatingPanel.sourceTile(
            "全部来源","grid",false,showLabel=searchUi.showSourceLabels,onTap={showSourcePicker()}))
        floatingPanel.finishSources { showStartupReport() }
        floatingPanel.selected(selected?.name ?: if (isLoading) "读取中" else "来源不可用",
            selected?.let { sourceGlyph(it) } ?: "globe")
        selected?.let { bindSourceIcon(it,floatingPanel.selectedIconView) }
        if (query.text.isBlank()) showSearchLanding()
    }

    private fun execute(chosen: NativeRouteStore.Rule, honorAlias: Boolean) {
        if (isLoading) {
            pendingSubmission = query.text.toString()
            pendingRuleId = if (honorAlias) null else chosen.id
            return
        }
        try {
            // Typing only an alias selects a rule, as in the current Flutter UI.
            val input = query.text.toString().trim()
            if (honorAlias) {
                val aliasRule = loaded.firstOrNull { it.alias.isNotEmpty() &&
                    it.alias.equals(input, ignoreCase = true) }
                if (aliasRule != null) {
                    selectedId = aliasRule.id
                    processSelectedId = selectedId
                    // Temporary alias selection only; persisted default stays unchanged.
                    query.text.clear()
                    paintShortcuts()
                    return
                }
            }
            val route = NativeRouteStore.resolve(input, chosen, loaded, honorAlias)
            if (honorAlias && route.rule.id != selectedId) {
                selectedId = route.rule.id
                processSelectedId = selectedId
                // Temporary source for this entry only.
                paintShortcuts()
            }
            NativeRouteDispatch.execute(this, route, ::openNativeBrowser)
            finish()
        } catch (error: ActivityNotFoundException) {
            showError("指定应用不存在或无法处理此链接；不会自动切换应用。")
        } catch (error: SecurityException) {
            showError("Android 拒绝启动目标应用：" + error.message)
        } catch (error: Exception) {
            showError((error.message ?: "执行路由失败") + "\n不会自动切换应用。")
        }
    }

    private fun openNativeBrowser(url: String) {
        if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
            throw IllegalStateException("内置浏览器已关闭，请在设置的模块中心启用")
        }
        val normalized = BrowserUrlPolicy.normalize(url)
        if (normalized == null || normalized == BrowserUrlPolicy.BLANK) {
            throw IllegalArgumentException("内置浏览器仅支持 HTTP/HTTPS 网页链接")
        }
        if (!FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)) {
            throw IllegalStateException("浏览器模块尚未安装；请在 OmniFlow 模块中心安装")
        }
        startActivity(FeatureEntryPoints.browser(this, url = normalized))
        finish()
    }

    private fun openSearchConfiguration() {
        if (openingSearchConfiguration || isFinishing || isDestroyed) return
        openingSearchConfiguration = true
        // Configuration is an explicit change of intent. Do not dispatch a
        // queued VIEW/submission later while another workspace is in front.
        launchRequested = null
        pendingSubmission = null
        pendingRuleId = null
        val target = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_DESTINATION, WorkspaceDestination.SEARCH_CONFIG.wireValue)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(target)
            // No finish(): system Back must return to the same input/cursor.
        } catch (error: Exception) {
            openingSearchConfiguration = false
            showError("无法打开搜索配置：" + error.message)
        }
    }

    private fun openFlutterHost() {
        val target = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(target)
            finish()
        } catch (error: Exception) {
            showError("无法启动完整功能界面：" + error.message)
        }
    }

    private fun showError(message: String) {
        AlertDialog.Builder(this)
            .setTitle("OmniFlow")
            .setMessage(message)
            .setPositiveButton("关闭", null)
            .setNeutralButton("完整设置") { _, _ -> openFlutterHost() }
            .show()
    }
}
