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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import android.widget.TextView
import android.widget.Toast
import dev.omniflow.omniflow.content.ContentDatabase
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.ContentRepository
import dev.omniflow.omniflow.content.ContentContract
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
    private var localSearchExecutor: ExecutorService? = null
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
    private var sharePreviewDialog: AlertDialog? = null
    private lateinit var floatingPanel: FloatingSearchPanel
    private var searchUi = OmniUiPreferences.peek()
    private var defaultSelectionLoaded = false
    private var sourceAppIcons = emptyMap<String, android.graphics.drawable.Drawable.ConstantState>()
    private data class RuleUiLoad(val previousId: String?, val rules: List<NativeRouteStore.Rule>,
        val preferences: SearchUiPreferences,
        val icons: Map<String, android.graphics.drawable.Drawable.ConstantState>)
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
            if (shared.isBlank() || shared.toByteArray(Charsets.UTF_8).size > ContentContract.MAX_BODY_BYTES) {
                showError("分享文字为空或超出 2 MB，未写入内容库。")
                return
            }
            val digest = runCatching { ContentContract.sha256(shared) }.getOrNull()
            if (digest == null) {
                showError("分享内容存在无效字符，未写入内容库。")
                return
            }
            if (activeShareDigest != digest || activeShareKey == null) {
                activeShareDigest = digest
                activeShareKey = "share-" + UUID.randomUUID().toString()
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
            .setTitle("保存到内容库")
            .setMessage(if (isWeb) "标题：$title\n链接：$preview" else "标题：$title\n\n$preview")
            .setNegativeButton("取消") { _, _ ->
                activeShareKey = null
                activeShareDigest = null
                finish()
            }
            .setPositiveButton("保存") { _, _ ->
                val payload = buildMap<String, Any?> {
                    put("content", if (isWeb) mapOf(
                        "kind" to "web", "title" to title, "body" to "",
                        "bodyState" to "link_only", "bodyCoverage" to "none",
                        "originUrl" to trimmed, "sourceLabel" to "外部分享",
                        "tags" to emptyList<String>()
                    ) else mapOf(
                        "kind" to "note", "title" to title, "body" to shared,
                        "bodyState" to "user_authored", "bodyCoverage" to "full",
                        "sourceLabel" to "外部分享", "tags" to emptyList<String>()
                    ))
                    if (isWeb) put("source",
                        mapOf("owner" to "share", "sourceKey" to trimmed))
                }
                saveSharedContent(payload, key, generation)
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

    private fun saveSharedContent(payload: Map<String, Any?>, key: String, generation: Int) {
        Thread({
            val outcome = runCatching {
                val repository = ContentRepository(ContentDatabase.instance(applicationContext))
                val receipt = repository.execute("receipt", mapOf("idempotencyKey" to key))
                if (receipt["found"] == true) {
                    if (receipt["method"] != "create" || receipt["result"] !is Map<*, *>) {
                        throw IllegalStateException("Invalid content receipt")
                    }
                    receipt["result"] as Map<*, *>
                } else {
                    repository.execute("create", payload, key)
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != shareGeneration) return@runOnUiThread
                outcome.onSuccess {
                    Toast.makeText(this, if (it["sourceDuplicate"] == true)
                        "该链接已在内容库中" else "已保存到内容库", Toast.LENGTH_SHORT).show()
                    activeShareKey = null
                    activeShareDigest = null
                    finish()
                }.onFailure { error ->
                    val definitive = error is ContentRejected &&
                        error.code !in setOf("DATABASE_UNAVAILABLE")
                    val code = (error as? ContentRejected)?.code ?: "DATABASE_UNAVAILABLE"
                    AlertDialog.Builder(this)
                        .setTitle(if (definitive) "保存失败" else "写入结果未确认")
                        .setMessage("内容库返回：$code。原始分享文字未自动丢弃。")
                        .setNegativeButton("返回", null)
                        .apply {
                            if (!definitive) setPositiveButton("核对回执并重试") { _, _ ->
                                saveSharedContent(payload, key, generation)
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
        Thread({
            val outcome = runCatching {
                val storedSelection = uiPrefs.getString("selected_rule", null)
                val rules = NativeRouteStore.loadCached(applicationContext)
                val preferences = OmniUiPreferences.read(applicationContext)
                // Resolve only configured package icons, off the first-frame/UI thread.
                val icons = rules.mapNotNull { rule ->
                    val pkg = rule.packageName ?: return@mapNotNull null
                    val kind = preferences.sourceIcons[rule.id] ?: "app"
                    if (kind != "app") return@mapNotNull null
                    runCatching { packageManager.getApplicationIcon(pkg).constantState }
                        .getOrNull()?.let { rule.id to it }
                }.toMap()
                RuleUiLoad(storedSelection, rules, preferences, icons)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshRunning = false
                isLoading = false
                outcome.onSuccess { (storedSelection, rules, preferences, icons) ->
                    sourceAppIcons = icons
                    searchUi = preferences
                    floatingPanel.setPalette(OmniPalette.current(this, searchUi.theme))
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
        if (!NativeLocalSearch.shouldSearchLocal(text)) {
            if (this::localPanel.isInitialized) {
                localResults.removeAllViews()
                localPanel.visibility = View.GONE
            }
            if (this::floatingPanel.isInitialized) showSearchLanding(text)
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
        localSearchCancellation = cancellation
        val task = Runnable {
            if (isFinishing || isDestroyed || generation != localSearchGeneration) return@Runnable
            val executor = localSearchExecutor ?: Executors.newSingleThreadExecutor { job ->
                Thread(job, "omniflow-local-search").apply { isDaemon = true }
            }.also { localSearchExecutor = it }
            executor.execute {
                if (cancellation.isCanceled || Thread.currentThread().isInterrupted)
                    return@execute
                val outcome = runCatching {
                    NativeLocalSearch.search(applicationContext, text, cancellation, searchUi.scopes)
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

    private fun showLocalResults(result: NativeLocalSearch.Result) {
        floatingPanel.clearResults()
        val visible = result.items.filter { searchUi.scopes.allows(it.kind) }
        val groups = listOf(
            "app" to "安装应用", "memo" to "备忘录", "content" to "已保存内容",
            "todo" to "待办事项", "contact" to "联系人", "calendar" to "日历"
        )
        for ((kind, heading) in groups) {
            val found = visible.filter { it.kind == kind }
                .sortedWith(compareBy<NativeLocalSearch.Item>({ it.rank }, { it.title }))
            if (found.isEmpty()) continue
            localResultMessage(heading, heading = true)
            found.forEach { item ->
                localResults.addView(floatingPanel.card(item.title, item.subtitle,
                    if (item.kind == "memo") "bookmark" else item.kind) {
                    if (!searchUi.scopes.allows(item.kind)) return@card
                    try { NativeLocalSearch.open(this, item); finish() }
                    catch (_: Exception) { showError("无法打开所选结果；没有切换其他目标。") }
                })
            }
        }
        if (visible.isEmpty()) localResultMessage("未找到匹配的本机结果，可使用下方来源搜索。")
        when {
            !result.appsEnabled -> localResultMessage("应用搜索已关闭，可在搜索范围中启用。")
            result.appDiscoveryStatus == "permission_denied" ->
                localResultMessage("Android 拒绝枚举启动器应用；请检查系统限制。")
            result.appDiscoveryStatus == "query_failed" ->
                localResultMessage("应用枚举接口不可用，未将失败当作无匹配。")
            result.appsDiscovered == 0 ->
                localResultMessage("系统未返回可枚举应用；可能是设备范围限制或没有可启动应用。")
        }
        when (result.contentIndexStatus) {
            "building" -> localResultMessage("内容库全文索引正在构建，当前结果可能不完整。")
            "degraded" -> localResultMessage("部分内容索引失败；结果可能不完整。")
            "unavailable" -> localResultMessage("内容库暂不可检索，未将错误视作没有内容。")
            "disabled" -> if (!searchUi.scopes.content && !searchUi.scopes.memos)
                localResultMessage("内容库与备忘录搜索已关闭。")
        }
        if (searchUi.scopes.todos && result.todoStatus == "unavailable") {
            localResultMessage("待办数据库暂不可查询，请检查存储或稍后重试。")
        }
        addWebSearchCard()
        if (searchUi.scopes.contacts && !result.contactsGranted ||
            searchUi.scopes.calendar && !result.calendarGranted) {
            localResults.addView(floatingPanel.card("搜索范围与权限", "联系人、日程仅在授权后查询", "settings") {
                openFlutterHost()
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
        if (shortcuts.isEmpty()) floatingPanel.message("输入应用、内容、备忘录或日程；快捷入口可在设置中添加。")
        shortcuts.forEach { rule ->
            floatingPanel.results.addView(floatingPanel.card(rule.name, rule.packageName.orEmpty(), "app") {
                execute(rule, honorAlias = false)
            })
        }
    }

    private fun showSourcePicker() {
        if (isLoading) { showError("来源仍在读取，请稍后重试。"); return }
        if (loaded.isEmpty()) { openSearchConfiguration(); return }
        val palette = OmniPalette.current(this, searchUi.theme)
        val dialog = android.app.Dialog(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(24))
            background = OmniNativeUi.background(this@RouterEntryActivity, palette.panel, 24)
            addView(OmniNativeUi.label(this@RouterEntryActivity, "这次使用哪个来源", 18f, palette.text))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        loaded.forEach { rule ->
            list.addView(floatingPanel.card(rule.name,
                if (rule.id == selectedId) "当前来源" else rule.packageName ?: "按现有规则打开", rule.iconKey) {
                selectedId = rule.id
                paintShortcuts()
                if (query.text.isBlank()) showSearchLanding() else searchLocalOnInput(query.text.toString())
                dialog.dismiss()
            })
        }
        body.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(textButton("搜索设置") { dialog.dismiss(); openSearchConfiguration() })
        body.addView(textButton("返回搜索") { dialog.dismiss() })
        dialog.setContentView(body)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM)
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * .65f).toInt())
        }
        dialog.show()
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
            val saved = runCatching { RouterAiDraftStore(app).create(original, grantAutomatic = true) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                saved.onSuccess { open(it.requestId) }.onFailure {
                    openingAiWorkspace = false
                    showError(if ((it as? RouterAiDraftFailure)?.code == "DRAFT_ACTIVE_LIMIT")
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

    private fun render() {
        floatingPanel = FloatingSearchPanel(this, { finish() }, { showSourcePicker() },
            { openSearchConfiguration() }, { openAiHandoff() })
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
        query.hint = "搜索内容或输入指令"
        query.textSize = 15f
        floatingPanel.setPalette(OmniPalette.current(this, searchUi.theme))
        // Register after setContentView: the attached ViewTreeObserver is the
        // one that receives the real window traversal.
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
        floatingPanel.setSourceLabelVisibility(searchUi.showSourceLabels)
        shortcuts.removeAllViews()
        loaded.forEach { rule ->
            val glyph = searchUi.sourceIcons[rule.id]?.takeUnless { it == "app" } ?: rule.iconKey
            shortcuts.addView(floatingPanel.sourceTile(rule.name, glyph, rule.id == selectedId,
                appIcon = sourceAppIcons[rule.id]?.newDrawable(resources)?.mutate(),
                showLabel = searchUi.showSourceLabels,
                onTap = {
                    selectedId = rule.id
                    paintShortcuts()
                    if (query.text.isNotBlank()) execute(rule, honorAlias = false)
                }, onLongPress = { openSearchConfiguration() }))
        }
        floatingPanel.finishSources { showStartupReport() }
        val selected = selectedRule()
        floatingPanel.selected(selected?.name ?: if (isLoading) "读取中" else "来源不可用",
            selected?.let { searchUi.sourceIcons[it.id]?.takeUnless { icon -> icon == "app" } ?: it.iconKey } ?: "globe",
            selected?.let { sourceAppIcons[it.id]?.newDrawable(resources)?.mutate() })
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
        val normalized = BrowserUrlPolicy.normalize(url)
        if (normalized == null || normalized == BrowserUrlPolicy.BLANK) {
            throw IllegalArgumentException("内置浏览器仅支持 HTTP/HTTPS 网页链接")
        }
        val target = Intent(this, BrowserActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(normalized)
            putExtra(BrowserActivity.EXTRA_URL, normalized)
            // One browser document per explicit routing launch. The browser
            // stays in Recents; the excluded Router task does not follow it.
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        startActivity(target)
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
