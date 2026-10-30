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
import android.widget.EditText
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
    private var selectedId: String? = null
    private var loading = true
    private var loadGeneration = 0L
    private var requestGeneration = 0L
    private var pending: Runnable? = null
    private var active: Future<*>? = null
    private var cancellation: CancellationSignal? = null
    private var blurEnabled = false
    private var blurListener: Consumer<Boolean>? = null
    private var iconGeneration = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root = FrameLayout(this)
        panel = FloatingSearchPanel(this, { finish() }, { chooseSource() },
            { openSettings() }, { showMessage("AI 接口将在独立 AI APK 合同完成后开放") })
        panel.setAiVisible(false)
        panel.setMenuAction { showMenu() }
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
                val rules = NativeRouteStore.loadCached(applicationContext)
                prefs to rules
            }
            ui.post {
                if (isFinishing || isDestroyed || loadGeneration != loadId) return@post
                loading = false
                result.onSuccess { (prefs, rules) ->
                    appearance = prefs
                    sourceRules = rules
                    selectedId = SearchSelectionPolicy.initial(prefs.defaultRuleId, null,
                        rules.map { it.id })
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
                            parsed.kind == SearchQueryParser.Kind.SOURCE_SELECT -> emptyList()
                            parsed.terms.size > 1 -> parsed.terms.take(4)
                            else -> listOf(actual)
                        }
                        val results = variants.filter { NativeLocalSearch.shouldSearchLocal(it) }
                            .map { variant ->
                                signal.throwIfCanceled()
                                NativeLocalSearch.search(applicationContext, variant,
                                    signal, queryScopes)
                            }
                        val merged = results.flatMap { it.items }
                        val ordered = UnifiedSearchRanking.order(merged, actual,
                            { resultKey(it) }, { it.kind }, { it.title },
                            { it.subtitle }, { it.rank }, limit = 56)
                        Triple(parsed, ordered, results.firstOrNull())
                    }
                    ui.post {
                        if (isFinishing || isDestroyed || requestGeneration != generation)
                            return@post
                        outcome.onSuccess { (parsed, items, status) ->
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
        .filter { it.alias.isNotBlank() }.associate { it.alias to it.id }

    private fun resultKey(item: NativeLocalSearch.Item): String = when (item.kind) {
        "app" -> "app:" + item.packageName.orEmpty()
        "shortcut" -> "shortcut:" + item.packageName + "/" + item.shortcutId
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
            if (target != null) {
                if (target.actionType == "url") {
                    selectedId = target.id
                    paintSources()
                    panel.message("已为本次查询选择 " + target.name + "。输入内容后再搜索。")
                } else {
                    panel.results.addView(panel.card("打开 " + target.name,
                        "已配置快捷入口 · " + target.packageName.orEmpty(), "shortcut") {
                        openShortcut(target)
                    })
                }
                return
            }
        }
        if (parsed.kind == SearchQueryParser.Kind.URL) {
            panel.results.addView(panel.card("打开链接", raw, "globe") {
                val chosen = selectedRule()
                if (chosen == null) showMessage("请选择一个搜索来源")
                else executeRule(chosen, raw)
            })
            return
        }
        for (hit in items) {
            val glyph = when (hit.kind) {
                "configured_shortcut" -> "shortcut"
                "setting" -> "settings"
                "calculator" -> "calculator"
                else -> hit.kind
            }
            panel.results.addView(panel.cardWithIcon(hit.title, hit.subtitle, glyph,
                bindIcon = { image -> bindResultIcon(hit, image) }) {
                val rule = if (hit.kind == "configured_shortcut")
                    sourceRules.firstOrNull { it.id == hit.routeRuleId } else null
                if (rule?.actionType == "deepLink" &&
                    rule.urlTemplate.contains("{query}")) {
                    // Explicitly ask for the missing parameter; typing a result name
                    // never invokes an app or invents a keyword.
                    requestShortcutQuery(rule)
                } else {
                    NativeLocalSearch.openAsync(this, hit) { result ->
                        if (isFinishing || isDestroyed) return@openAsync
                        result.onSuccess { if (hit.kind != "calculator") finish() }
                            .onFailure { showMessage(it.message ?: "所选结果已失效") }
                    }
                }
            })
        }
        if (items.isEmpty()) panel.message("没有匹配的本机结果；可以尝试下方的网页来源")
        if (status?.shortcutStatus == "host_permission_required")
            panel.message("Android 未授予系统快捷方式访问资格；可以在设置中添加已知的公开入口")
        if (status?.contactsStatus == "permission_denied" ||
            status?.calendarStatus == "permission_denied")
            panel.message("联系人或日程未授权；可在 Search 设置中按需开启")
        if (status?.appDiscoveryStatus == "query_failed")
            panel.message("系统没有成功返回应用列表，不能将失败当成无匹配")
        val chosen = sourceRules.firstOrNull { it.id == parsed.sourceId } ?: selectedRule()
        if (chosen != null) panel.results.addView(panel.card(
            if (chosen.actionType == "url") "使用 " + chosen.name + " 搜索"
            else "打开 " + chosen.name,
            raw, if (chosen.actionType == "url") "search" else "shortcut") {
                if (chosen.actionType == "deepLink" &&
                    chosen.urlTemplate.contains("{query}") &&
                    parsed.kind != SearchQueryParser.Kind.COMMAND) {
                    requestShortcutQuery(chosen)
                } else executeRule(chosen, raw)
            })
        else panel.message("当前没有可用网页搜索来源，请到 Search 设置添加")
    }

    private fun showLanding() {
        panel.clearResults()
        if (sourceRules.isEmpty()) panel.message("正在读取搜索来源，或尚未添加搜索来源")
        sourceRules.filter { it.actionType in setOf("activity", "deepLink") }
            .take(8).forEach { rule ->
            panel.results.addView(panel.card(rule.name, "快捷入口 · " +
                rule.packageName.orEmpty(), "shortcut") { openShortcut(rule) })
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
            cancelSearch()
            panel.clearResults()
            sourceRules.firstOrNull { it.id == parsed.sourceId }?.let { target ->
                if (target.actionType == "url") {
                    selectedId = target.id
                    paintSources()
                    panel.message("已为本次查询选择 " + target.name + "。输入内容后再搜索。")
                } else openShortcut(target)
            }
            return
        }
        if (parsed.kind == SearchQueryParser.Kind.FORMULA) {
            scheduleSearch(input); return
        }
        val chosen = sourceRules.firstOrNull { it.id == parsed.sourceId } ?: selectedRule()
        if (chosen == null) showMessage("没有可用搜索来源，请打开搜索设置")
        else executeRule(chosen, input)
    }

    private fun selectedRule(): NativeRouteStore.Rule? =
        sourceRules.firstOrNull { it.id == selectedId }

    private fun executeRule(rule: NativeRouteStore.Rule, input: String,
                            honorAlias: Boolean = true) {
        if (rule.actionType in setOf("activity", "deepLink")) {
            // User-edited shortcuts must be read back and revalidated on a worker.
            // A stale card or an open parameter dialog cannot launch a changed target.
            val worker = SearchAsyncWorker.submit {
                val prepared = runCatching {
                    val current = NativeRouteStore.loadAll(applicationContext)
                    val live = current.firstOrNull { it.id == rule.id && it.enabled }
                        ?: throw IllegalArgumentException("快捷入口已删除或禁用，请重新搜索")
                    require(live == rule) {
                        "快捷入口设置已修改，原选择已失效；请重新搜索或打开设置"
                    }
                    NativeRouteStore.resolve(input, live, current, honorAlias)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    prepared.onSuccess { dispatchRoute(it) }
                        .onFailure {
                            showMessage("无法打开所选快捷入口：" +
                                (it.message ?: "目标配置无效") + "；没有切换其他应用")
                        }
                }
            }
            if (worker == null) showMessage("快捷入口仍在检查，请稍后再试")
            return
        }
        val prepared = runCatching {
            NativeRouteStore.resolve(input, rule, sourceRules, honorAlias)
        }
        prepared.onSuccess { dispatchRoute(it) }.onFailure {
            showMessage("无法打开所选来源：" + (it.message ?: "目标不可用") +
                "；没有自动切换目标")
        }
    }

    private fun dispatchRoute(route: NativeRouteStore.Resolved) {
        try {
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

    private fun openShortcut(rule: NativeRouteStore.Rule) {
        if (rule.actionType == "deepLink" && rule.urlTemplate.contains("{query}"))
            requestShortcutQuery(rule)
        else executeRule(rule, "", honorAlias = false)
    }

    private fun requestShortcutQuery(rule: NativeRouteStore.Rule) {
        if (rule.actionType != "deepLink" || !rule.urlTemplate.contains("{query}")) return
        val input = EditText(this).apply {
            hint = "输入要交给 " + rule.name + " 的关键词"
            setSingleLine(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("执行 " + rule.name)
            .setMessage("目标 App：" + rule.packageName.orEmpty() +
                "\n只向这个 App 发送已配置的 Deep Link，不保证目标功能完成。")
            .setView(input)
            .setPositiveButton("打开", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim()
                if (value.isBlank()) showMessage("此快捷入口需要填写关键词")
                else {
                    dialog.dismiss()
                    executeRule(rule, value, honorAlias = false)
                }
            }
        }
        dialog.show()
    }

    private fun paintSources() {
        panel.setSourceLabelVisibility(appearance.showSourceLabels)
        panel.sources.removeAllViews()
        val chosen = selectedRule()
        panel.selected(chosen?.name ?: "来源不可用", chosen?.iconKey ?: "globe")
        iconGeneration++
        val epoch = iconGeneration
        for (rule in sourceRules) {
            val tile = panel.sourceTileWithIcon(rule.name,
                if (rule.packageName != null) "app" else rule.iconKey,
                selected = rule.id == selectedId, showLabel = appearance.showSourceLabels,
                onTap = {
                    if (rule.actionType in setOf("activity", "deepLink")) {
                        openShortcut(rule)
                    } else {
                        selectedId = rule.id
                        paintSources()
                        scheduleSearch(panel.input.text.toString())
                    }
                },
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

    private fun chooseSource() {
        if (loading) { showMessage("正在读取搜索来源"); return }
        if (sourceRules.isEmpty()) { openSettings(); return }
        AlertDialog.Builder(this).setTitle("选择本次搜索来源")
            .setSingleChoiceItems(sourceRules.map { it.name }.toTypedArray(),
                sourceRules.indexOfFirst { it.id == selectedId }) { dialog, index ->
                selectedId = sourceRules[index].id
                paintSources()
                scheduleSearch(panel.input.text.toString())
                dialog.dismiss()
            }.setPositiveButton("管理来源") { _, _ -> openSettings() }
            .setNegativeButton("取消", null).show()
    }

    private fun showMenu() {
        val items = arrayOf("搜索来源与权限", "刷新本机索引", "主题", "显示/隐藏来源名称", "启动诊断")
        AlertDialog.Builder(this).setTitle("Search 菜单").setItems(items) { _, index ->
            when (index) {
                0 -> openSettings()
                1 -> {
                    NativeLocalSearch.invalidateCaches()
                    scheduleSearch(panel.input.text.toString())
                }
                2 -> showThemeChooser()
                3 -> updateAppearance { p -> p.copy(showSourceLabels = !p.showSourceLabels) }
                4 -> showDiagnostics()
            }
        }.show()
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
        startActivity(Intent(this, SearchSettingsActivity::class.java))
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
        else AlertDialog.Builder(this).setMessage(text).setPositiveButton("确定", null).show()
    }

    private fun applyTheme() {
        val palette = OmniPalette.current(this, appearance.theme)
        panel.setPalette(palette)
        window.setBackgroundDrawable(ColorDrawable(
            if (blurEnabled) palette.backdrop else palette.fallbackBackdrop))
        panel.setBackgroundBlurEnabled(blurEnabled)
    }

    private fun installBlur() {
        if (Build.VERSION.SDK_INT < 31) { applyTheme(); return }
        val listener = Consumer<Boolean> { enabled ->
            if (!isFinishing && !isDestroyed) {
                blurEnabled = enabled
                runCatching { window.setBackgroundBlurRadius(if (enabled) dp(20) else 0) }
                applyTheme()
            }
        }
        blurListener = listener
        runCatching {
            windowManager.addCrossWindowBlurEnabledListener(mainExecutor, listener)
            blurEnabled = windowManager.isCrossWindowBlurEnabled
            window.setBackgroundBlurRadius(if (blurEnabled) dp(20) else 0)
        }.onFailure { blurEnabled = false }
        applyTheme()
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
