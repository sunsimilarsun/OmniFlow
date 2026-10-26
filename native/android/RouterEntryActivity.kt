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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import android.widget.TextView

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
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        )
        stage("on_create")
        // No SharedPreferences disk read on the first UI frame.
        selectedId = processSelectedId
        // Reuse last validated snapshot immediately in a warm process.
        NativeRouteStore.peekCached()?.let { loaded.addAll(it) }
        render()
        stage("view_attached")
        receiveIntent(intent)
        // First frame has priority. The initial disk-backed rule refresh starts
        // only after the window's first pre-draw traversal has completed.
    }

    override fun onDestroy() {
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
        setIntent(intent)
        receiveIntent(intent)
        if (firstDrawSeen && !isLoading) reloadRules()
    }

    override fun onResume() {
        super.onResume()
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
        val value = when (incoming.action) {
            Intent.ACTION_VIEW -> incoming.dataString
            Intent.ACTION_SEND -> incoming.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (!value.isNullOrBlank()) {
            query.setText(value)
            query.setSelection(value.length)
            // Links explicitly delegated by Android are routed after rules are loaded.
            // Shares / selected text require a user action.
            launchRequested = if (incoming.action == Intent.ACTION_VIEW) value else null
        }
    }

    private fun reloadRules() {
        if (refreshRunning) return
        refreshRunning = true
        isLoading = true
        stage("rules_load_begin")
        Thread({
            val outcome = runCatching {
                val storedSelection = uiPrefs.getString("selected_rule", null)
                Pair(storedSelection, NativeRouteStore.loadCached(applicationContext))
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshRunning = false
                isLoading = false
                outcome.onSuccess { (storedSelection, rules) ->
                    if (selectedId == null) selectedId = storedSelection
                    loaded.clear()
                    loaded.addAll(rules)
                    if (loaded.none { it.id == selectedId }) selectedId = loaded.firstOrNull()?.id
                    processSelectedId = selectedId
                    paintShortcuts()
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
                        val chosen = loaded.firstOrNull { it.id == requestedRule } ?: selectedRule()
                        chosen?.let { execute(it, honorAlias = requestedRule == null) }
                    } else if (pending != null && loaded.isNotEmpty()) {
                        selectedRule()?.let { execute(it, honorAlias = false) }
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
                localPanel.visibility = View.GONE
                localResults.removeAllViews()
            }
            return
        }
        ensureLocalPanel()
        val handler = localSearchHandler ?: Handler(Looper.getMainLooper()).also {
            localSearchHandler = it
        }
        localPanel.visibility = View.VISIBLE
        localResults.removeAllViews()
        localResults.addView(textButton("正在搜索本机…") {})
        val cancellation = android.os.CancellationSignal()
        localSearchCancellation = cancellation
        val task = Runnable {
            if (isFinishing || isDestroyed || generation != localSearchGeneration) return@Runnable
            val executor = localSearchExecutor ?: Executors.newSingleThreadExecutor { job ->
                Thread(job, "omniflow-local-search").apply { isDaemon = true }
            }.also { localSearchExecutor = it }
            executor.execute {
                val outcome = runCatching {
                    NativeLocalSearch.search(applicationContext, text, cancellation)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != localSearchGeneration) {
                        return@runOnUiThread
                    }
                    localResults.removeAllViews()
                    outcome.onSuccess { result ->
                        showLocalResults(result)
                    }.onFailure { error ->
                        localResults.addView(textButton(
                            "本机搜索失败：" + (error.message ?: "未知错误")
                        ) {})
                    }
                }
            }
        }
        localSearchTask = task
        handler.postDelayed(task, 220)
    }

    private fun showLocalResults(result: NativeLocalSearch.Result) {
        if (result.items.isEmpty()) {
            localResults.addView(textButton("未找到本机结果，可使用下方搜索来源") {})
        }
        result.items.forEach { item ->
            val itemRow = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }
            itemRow.addView(TextView(this).apply {
                text = item.title
                textSize = 16f
                setTextColor(Color.rgb(22, 45, 49))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            itemRow.addView(TextView(this).apply {
                text = item.subtitle
                textSize = 12f
                setTextColor(Color.DKGRAY)
            })
            itemRow.setOnClickListener {
                try {
                    NativeLocalSearch.open(this, item)
                    finish()
                } catch (error: Exception) {
                    showError("无法打开本机结果：" + (error.message ?: "未知错误"))
                }
            }
            localResults.addView(itemRow)
        }
        if (!result.contactsGranted || !result.calendarGranted) {
            localResults.addView(textButton("授权联系人或日历搜索 · 设置") {
                openFlutterHost()
            })
        }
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
        val root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        routerRoot = root
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glass()
            setPadding(dp(10), dp(4), dp(4), dp(4))
            elevation = dp(6).toFloat()
        }
        query = EditText(this).apply {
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
                        selectedRule()?.let { execute(it, honorAlias = true) }
                    }
                    true
                } else false
            }
        }
        top.addView(query, LinearLayout.LayoutParams(0, dp(54), 1f))
        top.addView(textButton("设置") { openFlutterHost() }.apply {
            setOnLongClickListener {
                showStartupReport()
                true
            }
        })
        root.addView(top, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply { setMargins(dp(12), dp(10), dp(12), 0) })

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass()
            elevation = dp(6).toFloat()
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(4), dp(7), dp(4))
        }
        scroll.addView(shortcuts)
        bottom.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(68)
        ))
        root.addView(bottom, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply { setMargins(dp(12), 0, dp(12), dp(6)) })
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
                                launchRequested == null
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
        loaded.firstOrNull { it.id == selectedId } ?: loaded.firstOrNull()

    private fun paintShortcuts() {
        shortcuts.removeAllViews()
        if (loaded.isEmpty()) {
            shortcuts.addView(textButton(if (isLoading) "正在读取规则…" else "无可用规则 · 进入设置") {
                openFlutterHost()
            })
            return
        }
        loaded.forEach { rule ->
            val item = textButton(rule.name) { execute(rule, honorAlias = false) }
            if (rule.id == selectedId) {
                item.setTextColor(Color.rgb(0, 98, 102))
                item.setTypeface(null, android.graphics.Typeface.BOLD)
            }
            item.setOnLongClickListener { openFlutterHost(); true }
            shortcuts.addView(item)
        }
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
                    uiPrefs.edit().putString("selected_rule", selectedId).apply()
                    query.text.clear()
                    paintShortcuts()
                    return
                }
            }
            val route = NativeRouteStore.resolve(input, chosen, loaded, honorAlias)
            if (honorAlias && route.rule.id != selectedId) {
                selectedId = route.rule.id
                processSelectedId = selectedId
                    uiPrefs.edit().putString("selected_rule", selectedId).apply()
                paintShortcuts()
            }
            val rule = route.rule
            when {
                rule.mode == "internalBrowser" -> {
                    if (rule.actionType != "url") {
                        throw IllegalArgumentException("内置浏览器仅支持 URL 规则")
                    }
                    openNativeBrowser(route.url)
                }
                rule.actionType == "activity" -> {
                    val pkg = rule.packageName ?: throw IllegalArgumentException("缺少应用包名")
                    val cls = rule.targetClass ?: throw IllegalArgumentException("缺少 Activity 类名")
                    startActivity(Intent(Intent.ACTION_MAIN).setClassName(pkg, cls)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
                else -> {
                    val uri = Uri.parse(route.url)
                    val target = Intent(Intent.ACTION_VIEW, uri).apply {
                        // Never attach a third-party App to the excluded router task.
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (rule.mode == "specifiedApp") {
                            if (rule.targetClass.isNullOrBlank()) {
                                setPackage(rule.packageName)
                            } else {
                                setClassName(rule.packageName!!, rule.targetClass)
                            }
                        }
                    }
                    if (rule.mode == "system" &&
                        (uri.scheme == "http" || uri.scheme == "https")) {
                        // Prevent an infinite loop if OmniFlow is the default browser.
                        val resolved = packageManager.resolveActivity(
                            target, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                        if (resolved?.activityInfo?.packageName == packageName) {
                            throw IllegalArgumentException(
                                "OmniFlow 是当前默认浏览器，系统默认路由会形成循环；请指定目标 App")
                        }
                    }
                    startActivity(target)
                    finish()
                }
            }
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
