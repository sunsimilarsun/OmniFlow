package dev.omniflow.omniflow

import android.app.Activity
import android.app.Dialog
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.role.RoleManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.*
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Optional native HOME. Changes only the presentation/own layout, not Router or media.
 * Show a lightweight shell first; Home IO, applications and Widget services are lazy.
 */
class OmniHomeActivity : Activity() {
    companion object {
        const val EXTRA_PREVIEW = "dev.omniflow.home.PREVIEW"
        private const val REQUEST_HOME = 3101
    }
    private data class HomeApp(val info: LauncherActivityInfo, val label: String, val serial: Long) {
        val key get() = "$serial|${info.componentName.flattenToString()}"
    }
    private enum class Screen { HOME, DRAWER, CUSTOMIZE }
    private data class ResultEvent(val request: Int, val result: Int, val id: Int?)
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omniflow-home-apps").apply { isDaemon = true }
    }
    private val layout by lazy { HomeLayoutStore(this) }
    private val launcher by lazy { getSystemService(LAUNCHER_APPS_SERVICE) as LauncherApps }
    private val users by lazy { getSystemService(USER_SERVICE) as UserManager }
    private val widgetManager by lazy { AppWidgetManager.getInstance(this) }
    private val widgetHost by lazy { AppWidgetHost(this, 41201) } // existing stable host id
    private val hosted = mutableMapOf<Int, AppWidgetHostView>()
    private val widgetSizeListeners = mutableMapOf<Int, View.OnLayoutChangeListener>()
    private var widgetCoordinator: HomeWidgetCoordinator? = null
    private var pendingJournal: HomeWidgetTransaction? = null
    private val queuedResults = ArrayList<ResultEvent>(2)
    private var widgetListening = false
    private var foreground = false
    private var isPreview = false
    private var screen = Screen.HOME
    private var state: HomeLayoutSnapshot? = null
    private var dataFailure = ""
    private var journalFailure = false
    private var layoutBusy = false
    private var dataGeneration = 0
    private var appGeneration = 0
    private var lastRefreshAt = 0L
    private var apps: List<HomeApp> = emptyList()
    private var appsLoading = true
    private var appError = ""
    private val iconCache = LruCache<String, Drawable>(64)
    private var summary = HomeSnapshotStore.Data("", 0L, emptyList())
    private var focusOpening = false
    private val summaryListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.post {
            if (foreground && initialized && alive()) {
                val safe = HomeSnapshotStore.forDisplay(summary)
                if (safe != summary) { summary = safe; render() }
                reloadState()
            }
        }
    }
    @Volatile private var focusRecoveryGeneration = 0
    private var timeReceiverRegistered = false
    private val focusBoundary = HomeFocusBoundaryTimer(main) { refreshFocusAfterBoundary() }
    private val focusTimeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            main.post { refreshFocusAfterBoundary() }
        }
    }
    private lateinit var root: LinearLayout
    private var scroll: ScrollView? = null
    private var renderedPageId: String? = null
    private val scrollAnchors = linkedMapOf<String, Int>()
    private var adapter: AppListAdapter? = null
    private var drawerQuery = ""
    private var sheet: Dialog? = null
    private var palette = OmniPalette(false)
    private val ui get() = HomeUi(this, palette)
    private var restoredPage: String? = null
    private var initialized = false
    private var pinsHost: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        screen = runCatching { Screen.valueOf(savedInstanceState?.getString("home.screen") ?: "HOME") }
            .getOrDefault(Screen.HOME)
        drawerQuery = savedInstanceState?.getString("home.drawerQuery").orEmpty().take(120)
        restoredPage = savedInstanceState?.getString("home.page")
        savedInstanceState?.getBundle("home.scrolls")?.let { saved ->
            saved.keySet().take(5).forEach { key ->
                if (HomeLayoutPolicy.validId(key)) scrollAnchors[key] = saved.getInt(key, 0).coerceIn(0, 100000)
            }
        }
        palette = OmniPalette.current(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        installInsets()
        render()
        // No synchronous SharedPreferences scan, app enumeration or Widget binding before this draw.
        root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                root.post { if (!isFinishing && !isDestroyed) {
                    initialized = true; reloadState(); loadApps(); recoverFocusAfterDraw()
                } }
                return true
            }
        })
    }
    private fun installInsets() {
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        root.requestApplyInsets()
    }
    private fun themeWindow() {
        root.setBackgroundColor(palette.screen)
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
            if (palette.dark) 0 else android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        else {
            @Suppress("DEPRECATION")
            val base = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            @Suppress("DEPRECATION")
            val light = if (palette.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = base or light
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        isPreview = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        rememberScroll(); screen = Screen.HOME; render()
    }
    override fun onStart() {
        super.onStart(); foreground = true
        HomeSnapshotStore.observe(applicationContext, summaryListener, true)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            if (Build.VERSION.SDK_INT >= 28) addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
        }
        timeReceiverRegistered = runCatching {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(focusTimeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION") registerReceiver(focusTimeReceiver, filter)
            }
            true
        }.getOrDefault(false)
        if (state?.pages?.any { it.widgets.isNotEmpty() } == true) startWidgetListening()
    }
    override fun onResume() {
        super.onResume()
        HomeSnapshotStore.suspendVisibility()
        summary = HomeSnapshotStore.forDisplay(summary)
        if (initialized) {
            render()
            // Clock/zone/permission validity can change with identical prefs.
            reloadState(forceRender = true)
            recoverFocusAfterDraw()
            if (SystemClock.elapsedRealtime() - lastRefreshAt > 30000L) loadApps()
        }
    }
    override fun onStop() {
        focusRecoveryGeneration++
        focusBoundary.cancel()
        if (timeReceiverRegistered) runCatching { unregisterReceiver(focusTimeReceiver) }
        timeReceiverRegistered = false
        HomeSnapshotStore.observe(applicationContext, summaryListener, false)
        foreground = false; rememberScroll()
        if (widgetListening) { runCatching { widgetHost.stopListening() }; widgetListening = false }
        super.onStop()
    }
    override fun onDestroy() {
        dataGeneration++; appGeneration++
        sheet?.dismiss(); sheet = null
        widgetCoordinator?.detach()
        if (widgetListening) runCatching { widgetHost.stopListening() }
        widgetListening = false
        hosted.keys.toList().forEach(::detachHostedWidget)
        widgetSizeListeners.clear(); iconCache.evictAll(); loader.shutdownNow()
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        rememberScroll()
        outState.putString("home.screen", screen.name)
        outState.putString("home.page", state?.activePageId)
        outState.putString("home.drawerQuery", drawerQuery)
        outState.putBundle("home.scrolls", Bundle().apply { scrollAnchors.forEach { (key, value) -> putInt(key, value) } })
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Compatible with API24+; no second Router navigation stack.")
    override fun onBackPressed() {
        if (sheet?.isShowing == true) { sheet?.dismiss(); return }
        if (screen != Screen.HOME) { rememberScroll(); screen = Screen.HOME; hideIme(); render() }
        else if (state?.activePageId != state?.pages?.firstOrNull()?.id && state != null) selectPage(state!!.pages.first().id)
        else if (isPreview) finish()
        else render() // Actual HOME must never finish into a blank surface.
    }
    private fun dp(n: Int) = OmniNativeUi.dp(this, n)
    private fun alive() = !isFinishing && !isDestroyed
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    private fun hideIme() {
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(root.windowToken, 0)
    }
    private fun readableFailure(error: Throwable): String = when ((error as? HomeStateException)?.code) {
        "PAGE_NOT_EMPTY" -> "最后一页还有应用或组件，请先迁移或移除"
        "LAST_PAGE" -> "至少保留一个桌面页面"
        "PAGE_FULL" -> "此页已达到应用或组件数量上限"
        "BAD_PAGE_COUNT" -> "桌面支持 1–5 页"
        "PAGE_MISSING" -> "目标页面已不存在，原记录未改动"
        "BINDING_PENDING" -> "该页仍有待处理的组件添加，请先完成或取消"
        "REVISION_CONFLICT" -> "布局已经更新，请查看最新布局后重试"
        "DUPLICATE_PIN" -> "目标页已有这个入口"
        "DUPLICATE_CARD" -> "桌面已添加相同的卡片或备忘录"
        "BAD_CARD_SIZE" -> "卡片尺寸不在允许范围"
        "BAD_CARD_TARGET" -> "备忘录编号无效，未更改布局"
        "UNSUPPORTED_SCHEMA", "UNSUPPORTED_JOURNAL" -> "布局版本不受支持，原文件保留，已停止写入"
        else -> "无法安全读取或保存桌面布局，原文件保留；未重置配置"
    }
    private fun reloadState(forceRender: Boolean = false) {
        if (!alive() || layoutBusy || widgetCoordinator?.busy == true) return
        val generation = ++dataGeneration
        HomeIo.executor.execute {
            val loaded = runCatching { layout.load() }
            val pending = runCatching { layout.pendingWidget() }
            val snap = runCatching { HomeSnapshotStore.read(applicationContext) }
            runCatching { OmniUiPreferences.read(applicationContext) }
            main.post {
                if (!alive() || generation != dataGeneration) return@post
                if (layoutBusy || widgetCoordinator?.busy == true) return@post
                val nextPalette = OmniPalette.current(this)
                val oldState = state; val oldSummary = summary; val oldPalette = palette
                palette = nextPalette
                loaded.onSuccess { fresh ->
                    // Saved page only fills process-recreation UI; do not overwrite a newer durable layout.
                    state = fresh; dataFailure = ""
                    restoredPage = null
                }.onFailure { error -> dataFailure = readableFailure(error) }
                summary = HomeSnapshotStore.forDisplay(snap.getOrDefault(summary))
                journalFailure = pending.isFailure
                pendingJournal = pending.getOrNull()
                if (pendingJournal != null || state?.releaseWidgetIds?.isNotEmpty() == true) {
                    coordinator().attach(pendingJournal)
                } else widgetCoordinator?.attach(null)
                if (forceRender || oldState != state || oldSummary != summary || oldPalette != palette || dataFailure.isNotBlank() ||
                    pendingJournal != null || !renderedReady()) render()
                armFocusBoundary()
                state?.takeIf { !journalFailure }?.let { current ->
                    if (current.pages.any { it.widgets.isNotEmpty() }) startWidgetListening()
                    widgetCoordinator?.reconcile(current)
                    if (pendingJournal == null && current.releaseWidgetIds.isNotEmpty()) coordinator().drainReleases()
                }
                if (queuedResults.isNotEmpty() && widgetCoordinator?.busy != true) {
                    if (pendingJournal != null) coordinator()
                    deliverQueuedResults()
                }
            }
        }
    }

    /** Post through the completed first draw; no DB/SAF work in the first frame. */
    private fun recoverFocusAfterDraw() {
        if (!initialized || !foreground || !alive()) return
        val generation = ++focusRecoveryGeneration
        root.postOnAnimation {
            main.post {
                if (!alive() || !foreground || generation != focusRecoveryGeneration) return@post
                HomeIo.executor.execute {
                    if (generation != focusRecoveryGeneration) return@execute
                    HomeFocusNativePublisher.reconcileExisting(applicationContext)
                    main.post {
                        if (alive() && foreground && generation == focusRecoveryGeneration)
                            reloadState(forceRender = true)
                    }
                }
            }
        }
    }

    private fun armFocusBoundary() {
        focusBoundary.cancel()
        if (!initialized || !foreground || !alive()) return
        focusBoundary.arm(summary.focus)
    }

    private fun refreshFocusAfterBoundary() {
        if (!initialized || !foreground || !alive()) return
        HomeSnapshotStore.suspendVisibility()
        summary = HomeSnapshotStore.forDisplay(summary)
        render()
        recoverFocusAfterDraw()
        armFocusBoundary()
    }
    private fun renderedReady() = root.tag == "loaded"
    private fun coordinator(): HomeWidgetCoordinator = widgetCoordinator ?: HomeWidgetCoordinator(this, layout,
        widgetHost, widgetManager, { foreground }, { updated ->
            pendingJournal = widgetCoordinator?.pending
            if (updated != null) { state = updated; dataFailure = "" }
            render()
            if (state?.pages?.any { it.widgets.isNotEmpty() } == true) startWidgetListening()
            main.post { deliverQueuedResults() }
        }, ::toast).also { it.attach(pendingJournal); widgetCoordinator = it }
    private fun mutate(change: (HomeLayoutSnapshot) -> HomeLayoutSnapshot, after: () -> Unit = {}) {
        val current = state ?: return
        if (dataFailure.isNotBlank() || layoutBusy || widgetCoordinator?.busy == true) { toast("布局正在处理，请稍后重试"); return }
        rememberScroll(); layoutBusy = true; dataGeneration++
        HomeIo.executor.execute {
            val result = runCatching { layout.mutate(current.revision, change) }
            main.post {
                layoutBusy = false
                if (!alive()) return@post
                result.onSuccess { next ->
                    state = next; after(); render()
                    if (!journalFailure && next.releaseWidgetIds.isNotEmpty()) coordinator().drainReleases()
                }.onFailure { error -> toast(readableFailure(error)); reloadState() }
            }
        }
    }
    private fun rememberScroll() {
        if (screen == Screen.HOME) renderedPageId?.let { id -> scroll?.let { scrollAnchors[id] = it.scrollY } }
    }
    private fun selectPage(id: String) {
        if (state?.activePageId == id) return
        mutate({ HomeLayoutPolicy.select(it, id) })
    }
    private fun gesture(action: HomeGesture) {
        val s = state ?: return
        if (action == HomeGesture.SEARCH) { openRouter(); return }
        val index = s.pages.indexOfFirst { it.id == s.activePageId }
        val next = index + if (action == HomeGesture.NEXT) 1 else if (action == HomeGesture.PREVIOUS) -1 else 0
        s.pages.getOrNull(next)?.let { selectPage(it.id) }
    }
    private fun openRouter() {
        rememberScroll()
        try { startActivity(Intent(this, RouterEntryActivity::class.java)) }
        catch (_: Exception) { toast("无法打开快速搜索") }
        // Do not finish HOME; its page, scroll and existing hosted views remain owned here.
    }
    private fun openInfoHub() {
        val found = ModulePreferences.resolveCapability(this, "feeds.read", ModuleCapabilityProtocolV1.VERSION)
        if (!found.available || found.moduleId != "rss") {
            toast("RSS 模块未安装、已停用或不兼容，请从模块中心检查")
            return
        }
        try {
            if (ModuleBuildProfile.isCoreOnlyHost(this))
                startActivity(ModuleHostActivity.intentFor(this, "rss", "feeds"))
            else startActivity(Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_DESTINATION, "info_hub")
            })
        } catch (_: Exception) { toast("无法打开 RSS 信息面板") }
    }
    /** Core owns route allowlists and capability readiness. No optional code is imported here. */
    private fun openOptionalWorkspace(moduleId: String, capability: String, route: String, destination: String?) {
        val found = ModulePreferences.resolveCapability(this, capability, ModuleCapabilityProtocolV1.VERSION)
        if (!found.available || found.moduleId != moduleId) {
            toast("模块未安装、已停用或接口不兼容，请从模块中心检查")
            return
        }
        try {
            if (ModuleBuildProfile.isCoreOnlyHost(this))
                startActivity(ModuleHostActivity.intentFor(this, moduleId, route))
            else if (destination != null)
                startActivity(Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_DESTINATION, destination)
                })
            else toast("该模块当前没有独立页面入口")
        } catch (_: Exception) { toast("模块页面暂时无法打开") }
    }
    private fun openSettings() {
        try { startActivity(Intent(this, MainActivity::class.java).apply { putExtra(MainActivity.EXTRA_DESTINATION, "settings") }) }
        catch (_: Exception) { toast("无法打开设置") }
    }
    private fun openBrowser() {
        if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
            toast("浏览器模块已关闭，请在模块中心启用"); return
        }
        if (!FeatureEntryPoints.isAvailable(this, FeatureEntryPoints.BROWSER)) {
            toast("浏览器模块尚未安装")
            return
        }
        try { startActivity(FeatureEntryPoints.browser(this, newDocument = false)) }
        catch (_: Exception) { toast("无法打开浏览器") }
    }
    private fun render() {
        if (!alive()) return
        rememberScroll(); themeWindow(); root.removeAllViews(); pinsHost = null; scroll = null; adapter = null
        root.tag = if (state == null) "loading" else "loaded"
        when (screen) { Screen.HOME -> showHome(); Screen.DRAWER -> showDrawer(); Screen.CUSTOMIZE -> showCustomization() }
    }
    private fun showHome() {
        val u = ui; val s = state
        val header = u.row().apply { setPadding(dp(24), dp(14), dp(16), dp(8)) }
        header.addView(u.vertical().apply {
            addView(TextClock(this@OmniHomeActivity).apply {
                format12Hour = "EEEE · M月d日"; format24Hour = "EEEE · M月d日"; textSize = 13f; setTextColor(palette.secondary)
            })
            if (s?.showClock != false) addView(TextClock(this@OmniHomeActivity).apply {
                format12Hour = "HH:mm"; format24Hour = "HH:mm"; textSize = 58f
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); setTextColor(palette.text)
            })
            addView(u.text("留一点空间，给重要的事。", 12f, true))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(OmniNativeUi.iconButton(this, "sliders", "编辑桌面", palette) {
            rememberScroll(); screen = Screen.CUSTOMIZE; render()
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header)
        val gestures = HomeGestureLayout(this, ::gesture)
        val contentScroll = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        scroll = contentScroll; renderedPageId = s?.activePageId
        val body = u.vertical().apply { setPadding(dp(18), dp(4), dp(18), dp(8)) }
        contentScroll.addView(body)
        gestures.contentScroll = contentScroll
        gestures.addView(contentScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (dataFailure.isNotBlank()) {
            body.addView(u.card().apply {
                addView(u.text(dataFailure, 14f)); addView(u.action("重试读取") { reloadState() })
            })
        } else if (s == null) body.addView(u.text("正在读取本地桌面配置…", 13f, true))
        else {
            pendingBanner(body)
            if (s.activePageId == s.pages.first().id && ModulePreferences.isEnabled(this, "rss")) body.addView(u.row().apply {
                gravity = Gravity.TOP
                addView(u.card().apply {
                    minimumHeight = dp(132)
                    addView(u.row().apply { addView(u.icon("rss", 16)); addView(u.text("今日订阅", 12f).apply { setPadding(dp(6),0,0,0) }) })
                    addView(u.text(if (summary.rss.isBlank()) "暂无缓存" else "最近订阅", 20f).apply { setPadding(0, dp(9), 0, dp(6)) })
                    addView(u.text(if (summary.rss.isBlank()) "打开信息中心后按需刷新" else summary.rss, 12f, true).apply {
                        maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (summary.lastUpdate > 0) addView(u.text("本地快照 · " + android.text.format.DateFormat.format("MM-dd HH:mm", summary.lastUpdate), 12f, true))
                    contentDescription = "RSS 订阅本地快照，打开信息中心"
                    isFocusable = true; setOnClickListener { openInfoHub() }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
                addView(u.card().apply {
                    minimumHeight = dp(132)
                    val info = summary.infoCards.firstOrNull()
                    addView(u.row().apply { addView(u.icon("sliders", 16)); addView(u.text("信息卡片", 12f).apply { setPadding(dp(6),0,0,0) }) })
                    addView(u.text(info?.title ?: "暂无缓存", 20f).apply {
                        setPadding(0, dp(9), 0, dp(6))
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (info == null) {
                        addView(u.text("打开信息中心后按需刷新", 12f, true))
                        contentDescription = "暂无信息卡片本地快照；打开信息中心"
                    } else {
                        val detail = listOf(info.primary, info.secondary)
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        addView(u.text(detail.ifBlank { "暂无展示数据" }, 12f, true).apply {
                            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        // Evaluate expiry from the local timestamp even if
                        // the information workspace has not been reopened.
                        val freshness = when {
                            info.isStaleAt(System.currentTimeMillis()) &&
                                info.updatedAt > 0L ->
                                "已过期 · 上次成功 " + android.text.format.DateFormat.format("MM-dd HH:mm", info.updatedAt)
                            info.status == "ready" && info.updatedAt > 0L ->
                                "本地快照 · " + android.text.format.DateFormat.format("MM-dd HH:mm", info.updatedAt)
                            else -> "尚未成功同步"
                        }
                        addView(u.text(
                            freshness + if (summary.infoCards.size > 1)
                                " · 另有 ${summary.infoCards.size - 1} 张" else "",
                            12f, true
                        ))
                        contentDescription = "信息卡片 ${info.title}，${info.primary}；打开信息中心"
                    }
                    isFocusable = true; setOnClickListener { openInfoHub() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            renderFocusCards(body, s.page(s.activePageId)!!)
            renderWidgets(body, s.page(s.activePageId)!!)
            val label = u.row()
            label.addView(u.text("常用功能", 12f, true), LinearLayout.LayoutParams(0, -2, 1f))
            label.addView(u.text("第 ${s.pages.indexOfFirst { it.id == s.activePageId } + 1} / ${s.pages.size} 页", 12f, true))
            body.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16); bottomMargin = dp(6) })
            body.addView(u.grid(moduleTiles(), s.columns))
            body.addView(u.section("固定应用"))
            pinsHost = u.vertical().also { body.addView(it) }
            paintPins()
        }
        val zone = u.text("从中部上滑，开始搜索", 12f, true).apply {
            gravity = Gravity.CENTER; minimumHeight = dp(64); isFocusable = true
            contentDescription = "从中部上滑打开快速搜索；辅助功能或键盘也可激活"
            setOnKeyListener { _, key, event ->
                if (event.action == KeyEvent.ACTION_UP && key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE)) {
                    openRouter(); true
                } else false
            }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Button"
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }
                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                    if (action == AccessibilityNodeInfo.ACTION_CLICK) { openRouter(); return true }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        gestures.searchZone = zone; gestures.addView(zone, LinearLayout.LayoutParams(-1, dp(64)))
        root.addView(gestures, LinearLayout.LayoutParams(-1, 0, 1f))
        val dots = u.row().apply { gravity = Gravity.CENTER }
        s?.pages?.forEachIndexed { i, page ->
            val cell = FrameLayout(this).apply {
                isFocusable = true; contentDescription = "第 ${i + 1} 页"; isSelected = page.id == s.activePageId
                addView(View(this@OmniHomeActivity).apply {
                    background = OmniNativeUi.background(this@OmniHomeActivity,
                        if (page.id == s.activePageId) palette.accent else palette.muted, 4)
                }, FrameLayout.LayoutParams(dp(if (page.id == s.activePageId) 20 else 6), dp(6), Gravity.CENTER))
                setOnClickListener { selectPage(page.id) }
            }
            dots.addView(cell, LinearLayout.LayoutParams(dp(48), dp(44)))
        }
        root.addView(dots, LinearLayout.LayoutParams(-1, dp(44)))
        val dock = u.row().apply {
            setPadding(dp(5), dp(6), dp(5), dp(6))
            background = OmniNativeUi.background(this@OmniHomeActivity, palette.glass, 23, palette.line)
        }
        listOf(Triple("应用", "grid", { rememberScroll(); screen = Screen.DRAWER; hideIme(); render() }),
            Triple("浏览器", "globe", { openBrowser() }), Triple("信息", "rss", { openInfoHub() }),
            Triple("助手", "sparkle", {})).forEach { (name, glyph, run) ->
            dock.addView(u.vertical().apply {
                gravity = Gravity.CENTER; isFocusable = true; addView(u.icon(glyph, 22)); addView(u.text(name, 12f))
                if (name == "助手") {
                    contentDescription = "AI 助手，尚未接入"; isEnabled = false; alpha = .48f
                } else { contentDescription = name; setOnClickListener { run() } }
            }, LinearLayout.LayoutParams(0, dp(58), 1f))
        }
        root.addView(dock, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(15), dp(2), dp(15), dp(12))
        })
        s?.activePageId?.let { id -> contentScroll.post {
            if (alive() && screen == Screen.HOME && renderedPageId == id) contentScroll.scrollTo(0, scrollAnchors[id] ?: 0)
        } }
    }
    private fun moduleTiles(): List<View> {
        val u = ui
        return listOf(
            u.tile("浏览器", "globe", onClick = ::openBrowser),
            u.tile("信息中心", "rss", onClick = ::openInfoHub),
            u.tile("文件笔记", "folder", onClick = {
                openOptionalWorkspace("notes", "notes.edit", "library", null)
            }),
            u.tile("AI 助手", "sparkle", onClick = {
                openOptionalWorkspace("ai", "ai.chat", "chat", "ai_handoff")
            }),
            u.tile("任务中心", "list", onClick = {
                openOptionalWorkspace("todo", "tasks.manage", "list", "todos")
            }),
            u.tile("动作中心", "puzzle", onClick = {
                openOptionalWorkspace("actions", "actions.review", "review", "action_hub")
            }),
            u.tile("桌面定制", "sliders") { rememberScroll(); screen = Screen.CUSTOMIZE; render() },
            u.tile("设置", "settings", onClick = ::openSettings)
        )
    }
    /** Native Home only reads an already-written, bounded projection.
     * Card taps only manage placement until exact-item workspace routes exist.
     */
    private fun renderFocusCards(body: LinearLayout, page: HomePage) {
        if (page.cards.isEmpty()) return
        body.addView(ui.section("我的卡片"))
        var index = 0
        while (index < page.cards.size) {
            val current = page.cards[index]
            if (current.widthUnits == 2) {
                body.addView(focusCardView(current), LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                })
                index++
            } else {
                val row = ui.row().apply { gravity = Gravity.TOP }
                row.addView(focusCardView(current), LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginEnd = dp(5)
                })
                val next = page.cards.getOrNull(index + 1)
                if (next?.widthUnits == 1) {
                    row.addView(focusCardView(next), LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginStart = dp(5)
                    })
                    index += 2
                } else {
                    row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
                    index++
                }
                body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }
    }

    private fun focusCardTitle(card: HomeCard): String = when (card.kind) {
        HomeCardKind.TODAY_TODO -> "今日待办"
        HomeCardKind.NEXT_REMINDER -> "下次提醒"
        HomeCardKind.PINNED_MEMO -> "固定备忘录"
    }

    private fun focusStatus(status: String): String = when (status) {
        "missing" -> "来源项目不存在或尚无记录"
        "deleted" -> "来源项目已删除"
        "permission_lost" -> "存储授权已失效，请重新授权"
        else -> "来源状态异常，请重新同步"
    }

    private fun focusCardView(card: HomeCard): View = ui.card().apply {
        val u = ui
        minimumHeight = dp(card.heightDp)
        val title = focusCardTitle(card)
        addView(u.text(title, 13f).apply { setTypeface(null, Typeface.BOLD) })
        if (card.kind == HomeCardKind.PINNED_MEMO) {
            // An existing layout can contain a pre-F0 pinned B05 UUID.
            // Never render cached old title/excerpt or open its Room detail.
            addView(u.text("旧备忘录卡片已停用，可长按移除；新文件卡片稍后接入。", 12f, true))
            setOnLongClickListener { focusCardOptions(card); true }
            return@apply
        }
        val focus = summary.focus
        val now = System.currentTimeMillis()
        val stale = focus != null && if (card.kind == HomeCardKind.PINNED_MEMO)
            focus.isMemoStaleAt(now) else focus.isTodoStaleAt(now)
        val verified = if (card.kind == HomeCardKind.PINNED_MEMO) summary.memoVerified else summary.todoVerified
        if (focus == null || !verified || stale) {
            addView(u.text(if (focus == null) "尚未同步内容，请先进入对应工作区"
                else if (!verified) "摘要暂不可用，请进入对应工作区查看"
                else "本地快照已过期，请进入对应工作区更新", 12f, true))
        } else when (card.kind) {
            HomeCardKind.TODAY_TODO -> {
                val todo = focus.todo
                if (todo.status != "ready") addView(u.text(focusStatus(todo.status), 12f, true))
                else {
                    addView(u.text("今日及逾期 ${todo.incompleteCount} 项", 21f).apply {
                        setPadding(0, dp(8), 0, dp(4))
                    })
                    if (todo.overdueCount > 0)
                        addView(u.text("${todo.overdueCount} 项已逾期", 12f, true))
                    todo.upcoming.take(if (card.heightDp < 190) 1 else 3).forEach { item ->
                        addView(u.text("· $item", 12f, true).apply {
                            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                    }
                }
            }
            HomeCardKind.NEXT_REMINDER -> {
                val reminder = focus.nextReminder
                if (!HomeFocusNativePublisher.reminderAvailable(applicationContext, focus, now))
                    addView(u.text("暂无待触发的提醒；可在待办中设置", 12f, true))
                else {
                    addView(u.text(reminder.title, 17f).apply {
                        setPadding(0, dp(8), 0, dp(4))
                        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    val past = reminder.dueAt < System.currentTimeMillis()
                    addView(u.text(
                        (if (past) "已逾期 · " else "提醒时间 · ") +
                        android.text.format.DateFormat.format("MM-dd HH:mm", reminder.dueAt), 12f, past
                    ))
                }
            }
            HomeCardKind.PINNED_MEMO -> {
                val memo = focus.memos.firstOrNull { it.itemId == card.itemId }
                if (memo == null) addView(u.text("该备忘录已移除收藏、归档、删除或尚未同步", 12f, true))
                else if (memo.status != "ready") addView(u.text(focusStatus(memo.status), 12f, true))
                else {
                    addView(u.text(memo.title, 17f).apply {
                        setPadding(0, dp(8), 0, dp(4))
                        maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    if (memo.excerpt.isNotBlank()) addView(u.text(memo.excerpt, 12f, true).apply {
                        maxLines = if (card.heightDp < 190) 2 else 5
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
            }
        }
        addView(u.text(if (card.kind == HomeCardKind.TODAY_TODO)
            "点击打开首项 · 长按管理布局" else "点击打开来源 · 长按管理布局", 11f, true).apply {
            setPadding(0, dp(10), 0, 0)
        })
        isFocusable = true
        contentDescription = "$title，点击打开来源，长按管理布局"
        setOnClickListener { openFocusCard(card) }
        setOnLongClickListener { focusCardOptions(card); true }
    }

    private fun openFocusCard(card: HomeCard) {
        if (focusOpening) return
        focusOpening = true
        val cached = summary.focus
        HomeIo.executor.execute {
            val target = runCatching {
                HomeFocusNativePublisher.resolveClick(applicationContext, card, cached)
            }.getOrNull()
            main.post {
                focusOpening = false
                if (!alive() || !foreground) return@post
                if (target == null) {
                    toast("来源已变化、快照已过期或暂无可打开事项，请进入对应工作区更新")
                    reloadState()
                    return@post
                }
                // The old Room content_detail target is gone. Never forward its UUID
                // into a new workspace or accidentally reinterpret it as a Todo ID.
                if (target.destination != "todos") {
                    toast("该旧内容入口已移除；新文件笔记入口独立开发")
                    return@post
                }
                try {
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        putExtra(MainActivity.EXTRA_DESTINATION, "todos")
                        putExtra(WorkspaceIntentContracts.TODO_ITEM, target.itemId)
                    })
                } catch (_: ActivityNotFoundException) { toast("工作区暂时无法打开") }
            }
        }
    }

    private fun addFocusCard(kind: HomeCardKind) {
        val s = state ?: return
        if (kind == HomeCardKind.PINNED_MEMO) {
            toast("新文件笔记固定卡片尚未接入；旧 Room 备忘录不再列出")
            return
        }
        if (kind != HomeCardKind.PINNED_MEMO) {
            mutate({ HomeLayoutPolicy.addCard(it, s.activePageId,
                HomeCard("focus-" + UUID.randomUUID(), kind)) })
            return
        }
        val focus = summary.focus
        if (focus == null || focus.isMemoStaleAt(System.currentTimeMillis())) {
            toast("备忘录索引尚未同步，无法选择具体备忘录"); return
        }
        val memos = focus.memos.filter { it.status == "ready" }
        if (memos.isEmpty()) { toast("请先在笔记中收藏未归档的备忘录，再打开笔记列表同步"); return }
        showSheet("选择要固定的备忘录", memos.map { memo ->
            memo.title to {
                mutate({ HomeLayoutPolicy.addCard(it, s.activePageId,
                    HomeCard("focus-" + UUID.randomUUID(), kind, itemId = memo.itemId)) })
            }
        }, "候选来自已收藏且未归档的笔记；只固定原ID，不复制正文。取消收藏后卡片失效。")
    }

    private fun focusCardOptions(card: HomeCard) {
        val s = state ?: return
        val page = s.pages.firstOrNull { p -> p.cards.any { it.id == card.id } } ?: return
        showSheet(focusCardTitle(card), listOf(
            "向前移动" to { mutate({ HomeLayoutPolicy.moveCard(it, card.id, page.id, -1) }) },
            "向后移动" to { mutate({ HomeLayoutPolicy.moveCard(it, card.id, page.id, 1) }) },
            "移动到其他页面" to { choosePage { id ->
                mutate({ HomeLayoutPolicy.moveCard(it, card.id, id) })
            } },
            "调整宽度" to { showSheet("卡片宽度", listOf(
                "半宽" to { mutate({ HomeLayoutPolicy.resizeCard(it, card.id, 1, card.heightDp) }) },
                "整行" to { mutate({ HomeLayoutPolicy.resizeCard(it, card.id, 2, card.heightDp) }) },
            )) },
            "调整高度" to { showSheet("卡片最小高度", listOf(112, 152, 192, 256, 320, 400).map { h ->
                "$h dp" to { mutate({ HomeLayoutPolicy.resizeCard(it, card.id, card.widthUnits, h) }) }
            }) },
            "从桌面移除" to { confirm("移除此卡片？", "只移除桌面展示，不删除来源待办、提醒或备忘录。") {
                mutate({ HomeLayoutPolicy.removeCard(it, card.id) })
            } },
        ))
    }

    private fun pendingBanner(body: LinearLayout) {
        val t = widgetCoordinator?.pending ?: pendingJournal
        if (journalFailure) body.addView(ui.card().apply { addView(ui.text("组件恢复记录无法读取，已停止添加/回收；其他布局不重置", 13f)) })
        else if (t != null) body.addView(ui.card().apply {
            addView(ui.text("有一项未完成的组件添加", 14f))
            addView(ui.text("保留原页面和编号；授权或配置不会自动视为成功", 12f, true))
            addView(ui.row().apply {
                addView(ui.action("继续处理") { coordinator().resumePending() }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ui.action("取消添加") { confirm("取消这次组件添加？", "只回收本次记录中的未提交编号。") { coordinator().cancel() } },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
    private fun paintPins() {
        val host = pinsHost ?: return; val s = state ?: return; val page = s.page(s.activePageId) ?: return
        host.removeAllViews()
        val indexed = apps.associateBy { it.key }
        val tiles = page.pins.map { pin ->
            val app = indexed["${pin.userSerial}|${pin.component}"]
            if (app == null) ui.tile(if (appsLoading) "正在读取" else pin.label.ifBlank { "应用不可用" }, "app") {
                showPinMenu(pin, null)
            }.apply { contentDescription = "固定应用：${pin.label.ifBlank { pin.component.substringBefore('/') }}，点击管理" }
            else appTile(app, pin)
        }
        if (tiles.isEmpty()) host.addView(ui.text(if (appsLoading) "正在读取应用入口…" else
            "在“应用”中长按入口，即可固定到这一页", 12f, true))
        else host.addView(ui.grid(tiles, s.columns))
        if (appError.isNotBlank()) host.addView(ui.text(appError, 12f, true))
    }
    private fun appTile(app: HomeApp, pin: HomePin): View = ui.vertical().apply {
        gravity = Gravity.CENTER; minimumHeight = dp(86); isFocusable = true
        setPadding(dp(2), dp(8), dp(2), dp(8))
        addView(ImageView(this@OmniHomeActivity).apply { bindIcon(this, app) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(ui.text(pin.label.ifBlank { app.label }, 12f).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        })
        contentDescription = pin.label.ifBlank { app.label }
        setOnClickListener { if (pin.shortcutId == null) launch(app) else launchShortcut(app.info.componentName.packageName, pin.shortcutId, app.info.user) }
        setOnLongClickListener { showPinMenu(pin, app); true }
    }
    private fun showPinMenu(pin: HomePin, app: HomeApp?) {
        val s = state ?: return
        val page = s.pages.firstOrNull { it.pins.any { p -> p.id == pin.id } } ?: return
        val rows = mutableListOf<Pair<String, () -> Unit>>()
        rows += "向前移动" to { mutate({ HomeLayoutPolicy.movePin(it, pin.id, page.id, -1) }) }
        rows += "向后移动" to { mutate({ HomeLayoutPolicy.movePin(it, pin.id, page.id, 1) }) }
        rows += "移动到其他页面" to { choosePage { target -> mutate({ HomeLayoutPolicy.movePin(it, pin.id, target) }) } }
        rows += "修改显示名称" to { renamePinnedApp(pin) }
        rows += "从桌面移除" to { confirm("移除此应用入口？", "只移除固定入口，不卸载应用。") { mutate({ HomeLayoutPolicy.unpin(it, pin.id) }) } }
        if (app != null) rows += "查看公开快捷方式" to { showShortcuts(app) }
        showSheet(pin.label.ifBlank { app?.label ?: "固定入口" }, rows)
    }
    private fun renamePinnedApp(pin: HomePin) {
        val editor = EditText(this).apply {
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(120))
            setText(pin.label)
            hint = "留空使用应用原名"
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("应用图标名称")
            .setView(editor)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val label = editor.text.toString().trim()
                if (label.length > 120 || label.any(Char::isISOControl))
                    toast("名称含有不支持的字符")
                else mutate({ HomeLayoutPolicy.renamePin(it, pin.id, label) })
            }
            .show()
    }
    private fun choosePage(selected: (String) -> Unit) {
        val s = state ?: return
        showSheet("选择目标页面", s.pages.mapIndexed { i, page -> "第 ${i + 1} 页" to { selected(page.id) } })
    }
    private fun startWidgetListening() {
        if (!foreground || widgetListening) return
        runCatching { widgetHost.startListening() }.onSuccess { widgetListening = true }
            .onFailure { toast("系统组件暂时无法接收更新") }
    }
    private fun renderWidgets(body: LinearLayout, page: HomePage) {
        page.widgets.forEach { item ->
            val info = runCatching { widgetManager.getAppWidgetInfo(item.widgetId) }.getOrNull()
            val allowed = info != null && (item.provider == null || item.provider == info.provider.flattenToString()) &&
                (item.userSerial == null || item.userSerial == users.getSerialNumberForUser(info.profile))
            val box = ui.card()
            val header = ui.row()
            header.addView(ui.text(if (allowed) info!!.label else "组件暂时不可用", 14f), LinearLayout.LayoutParams(0, -2, 1f))
            header.addView(OmniNativeUi.iconButton(this, "sliders", "管理组件", palette) { widgetOptions(item, info) },
                LinearLayout.LayoutParams(dp(48), dp(48)))
            box.addView(header)
            if (allowed) {
                val view = hosted[item.widgetId] ?: runCatching { widgetHost.createView(this, item.widgetId, info!!) }.getOrNull()
                    ?.also { hosted[item.widgetId] = it }
                if (view != null) {
                    (view.parent as? ViewGroup)?.removeView(view)
                    val minimumPx = if (info!!.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0 && info.minResizeHeight > 0)
                        info.minResizeHeight else info.minHeight
                    val minHeight = ((minimumPx / resources.displayMetrics.density) + .5f).toInt()
                    val actualHeight = maxOf(item.heightDp, minHeight)
                    if (actualHeight > 1200) box.addView(ui.text("组件最小高度超出当前布局范围，请保留或移除该组件", 12f, true))
                    else {
                        box.addView(view, LinearLayout.LayoutParams(-1, dp(actualHeight)))
                        widgetSizeListeners.remove(item.widgetId)?.let(view::removeOnLayoutChangeListener)
                        val sizeListener = View.OnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ ->
                            if (r - l > 0 && (r - l != oldR - oldL || v.tag != actualHeight)) {
                                v.tag = actualHeight
                                val density = resources.displayMetrics.density
                                // The framework subtracts its own Widget padding exactly once.
                                val width = ((r - l) / density).toInt().coerceAtLeast(1)
                                val height = actualHeight
                                runCatching {
                                    @Suppress("DEPRECATION")
                                    view.updateAppWidgetSize(null, width, height, width, height)
                                }
                            }
                        }
                        widgetSizeListeners[item.widgetId] = sizeListener
                        view.addOnLayoutChangeListener(sizeListener)
                    }
                } else box.addView(ui.text("组件暂时无法加载；记录仍保留", 12f, true))
            } else box.addView(ui.text("来源应用已移除、资料空间不可用或尚未恢复。不会自动删除组件。", 12f, true))
            body.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }
    private fun detachHostedWidget(id: Int) {
        hosted.remove(id)?.let { view ->
            widgetSizeListeners.remove(id)?.let(view::removeOnLayoutChangeListener)
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }
    private fun widgetOptions(item: HomeWidget, info: AppWidgetProviderInfo?) {
        showSheet(info?.label ?: "组件管理", listOf(
            "调整高度" to { showSheet("组件高度", listOf(120, 180, 240, 320, 480, 640).map { h ->
                "$h dp" to { mutate({ HomeLayoutPolicy.resizeWidget(it, item.widgetId, h) }) }
            }, "实际布局不会低于组件声明的最小高度。") },
            "移动到其他页面" to { choosePage { target -> mutate({ HomeLayoutPolicy.moveWidget(it, item.widgetId, target) }) } },
            "移除组件" to { confirm("移除桌面组件？", "先保存布局移除，再回收此组件编号；不卸载来源应用。") {
                mutate({ HomeLayoutPolicy.removeWidget(it, item.widgetId) }) { detachHostedWidget(item.widgetId) }
            } }
        ))
    }
    private fun selectWidget() {
        val s = state ?: return
        if (dataFailure.isNotBlank() || layoutBusy) { toast("布局未就绪，未申请组件编号"); return }
        if (journalFailure) { toast("恢复记录异常，未申请新的组件编号"); return }
        if (widgetCoordinator?.pending != null || pendingJournal != null || widgetCoordinator?.busy == true) {
            toast("请先处理未完成的组件添加"); return
        }
        if (s.page(s.activePageId)!!.widgets.size >= 3) { toast("当前页最多 3 个组件"); return }
        val targetPage = s.activePageId
        loader.execute {
            val options = runCatching {
                users.userProfiles.flatMap { profile -> runCatching {
                    widgetManager.getInstalledProvidersForProfile(profile)
                }.getOrDefault(emptyList()) }.sortedBy { it.label.lowercase() }
            }
            main.post {
                if (!alive()) return@post
                val list = options.getOrNull().orEmpty()
                if (list.isEmpty()) { toast("没有可读取的组件来源，请检查资料空间状态"); return@post }
                showSheet("添加第三方 Widget", list.map { provider ->
                    val badge = if (provider.profile == Process.myUserHandle()) "" else " · 其他资料空间"
                    (provider.label + badge) to {
                        val availableWidth = root.width - root.paddingLeft - root.paddingRight - dp(64)
                        val minimumWidth = if (provider.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0 && provider.minResizeWidth > 0)
                            provider.minResizeWidth else provider.minWidth
                        if (minimumWidth > availableWidth) {
                            toast("此组件的最小宽度超出当前窗口，未分配编号")
                        } else {
                            val height = maxOf(180, (provider.minHeight / resources.displayMetrics.density + .5f).toInt())
                            if (height > 1200) toast("组件最小高度超出支持范围，未分配编号")
                            else coordinator().begin(provider, targetPage, height)
                        }
                    }
                }, "内容由组件所属应用提供。绑定和配置均使用系统页面。")
            }
        }
    }
    private fun deliverQueuedResults() {
        if (!alive() || state == null || widgetCoordinator?.busy == true) return
        val controller = widgetCoordinator ?: return
        while (queuedResults.isNotEmpty() && !controller.busy) {
            val event = queuedResults.removeAt(0)
            controller.onResult(event.request, event.result, event.id)
        }
    }
    @Deprecated("Platform Widget/role result API retained for minSdk24.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_HOME) { if (screen == Screen.CUSTOMIZE) render(); return }
        if (requestCode !in 8000..60001) return
        val id = if (data?.hasExtra(AppWidgetManager.EXTRA_APPWIDGET_ID) == true)
            data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) else null
        if (state == null || widgetCoordinator?.busy == true || widgetCoordinator == null) {
            if (queuedResults.size < 2) queuedResults.add(ResultEvent(requestCode, resultCode, id))
            reloadState(); return
        }
        widgetCoordinator?.onResult(requestCode, resultCode, id)
    }
    private fun showCustomization() {
        val u = ui; val s = state
        val header = u.row().apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
        header.addView(OmniNativeUi.iconButton(this, "back", "返回桌面", palette) { screen = Screen.HOME; render() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(u.vertical().apply {
            addView(u.text("桌面定制", 21f).apply { setTypeface(null, Typeface.BOLD) })
            addView(u.text("布局变化可以即时预览", 12f, true))
        }, LinearLayout.LayoutParams(0, -2, 1f)); root.addView(header)
        val sc = ScrollView(this); val body = u.vertical().apply { setPadding(dp(18), dp(8), dp(18), dp(18)) }; sc.addView(body)
        root.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        if (s == null || dataFailure.isNotBlank()) body.addView(u.text(dataFailure.ifBlank { "正在读取布局…" }, 14f))
        else {
            body.addView(u.preview(s.columns, s.showClock)); body.addView(u.section("应用网格"))
            body.addView(u.row().apply {
                (3..6).forEach { n -> addView(u.action("$n 列", n == s.columns) {
                    mutate({ HomeLayoutPolicy.appearance(it, columns = n) })
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(3) }) }
            })
            body.addView(u.card().apply {
                addView(u.row().apply {
                    addView(u.vertical().apply { addView(u.text("桌面页面", 14f)); addView(u.text("最多 5 页", 12f, true)) }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(u.action("−") { mutate({ HomeLayoutPolicy.removeLastPage(it) }) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(u.text(s.pages.size.toString(), 17f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(34), -2))
                    addView(u.action("＋") { mutate({ HomeLayoutPolicy.addPage(it, "page-" + UUID.randomUUID()) }) }, LinearLayout.LayoutParams(dp(48), dp(48)))
                })
                addView(u.action(if (s.showClock) "大时钟：已显示" else "大时钟：已隐藏") {
                    mutate({ HomeLayoutPolicy.appearance(it, showClock = !s.showClock) })
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            val pinned = s.page(s.activePageId)?.pins.orEmpty()
            if (pinned.size > 1) {
                body.addView(u.section("固定应用 · 长按拖动排序"))
                body.addView(u.grid(pinned.map { pin ->
                    u.tile(pin.label.ifBlank { pin.component.substringBefore('/') }, "app", onClick = {
                        showPinMenu(pin, apps.firstOrNull { it.key == "${pin.userSerial}|${pin.component}" })
                    }).apply {
                        contentDescription = "${pin.label.ifBlank { pin.component.substringBefore('/') }}，长按拖动以排序"
                        setOnLongClickListener {
                            val drag = ClipData.newPlainText("omniflow.home.pin", pin.id)
                            if (!startDragAndDrop(drag, View.DragShadowBuilder(this), pin.id, 0))
                                toast("当前系统暂时无法开始拖动")
                            true
                        }
                        setOnDragListener { _, event ->
                            when (event.action) {
                                android.view.DragEvent.ACTION_DRAG_STARTED ->
                                    event.localState is String && pinned.any { it.id == event.localState }
                                android.view.DragEvent.ACTION_DROP -> {
                                    val from = event.localState as? String
                                    if (from != null && from != pin.id)
                                        mutate({ HomeLayoutPolicy.reorderPinBefore(it, from, pin.id) })
                                    true
                                }
                                else -> true
                            }
                        }
                    }
                }, s.columns))
                body.addView(u.text("将图标拖到目标图标前；跨页面移动请在项目管理中操作。", 12f, true))
            }
            pendingBanner(body)
            body.addView(u.section("卡片与组件"))
            body.addView(u.listRow("添加今日待办卡", "本地只读摘要；不将下载任务算作待办", "list") {
                addFocusCard(HomeCardKind.TODAY_TODO)
            })
            body.addView(u.listRow("添加下次提醒卡", "只展示实际同步的提醒状态", "list") {
                addFocusCard(HomeCardKind.NEXT_REMINDER)
            })
            body.addView(u.listRow("信息卡片", "打开现有信息中心；通用桌面卡片待信息中心 2.0 接入", "sliders", ::openInfoHub))
            body.addView(u.listRow("添加第三方 Widget", "系统授权与配置，不读取组件内部内容", "grid", ::selectWidget),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            body.addView(u.listRow("管理应用、卡片与组件",
                "${s.pages.sumOf { it.pins.size }} 个固定应用 · ${s.pages.sumOf { it.cards.size }} 张卡片 · ${s.pages.sumOf { it.widgets.size }} 个 Widget",
                "list", ::manageItems),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            body.addView(u.section("系统桌面"))
            body.addView(u.listRow("设为默认桌面", if (isDefaultHome()) "当前已是默认桌面" else "由 Android 系统确认选择", "home", ::requestHomeRole))
            body.addView(u.listRow("选择其他桌面", "只打开系统选择，不自动修改默认应用", "settings", ::openHomeSettings),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            if (!journalFailure && s.releaseWidgetIds.isNotEmpty()) body.addView(u.action("重试回收已移除组件的编号") { coordinator().drainReleases() })
            body.addView(u.text("更改布局不会重置 RSS、搜索规则或媒体数据。新布局保留旧配置备份。", 12f, true).apply { setPadding(0, dp(16), 0, 0) })
        }
        root.addView(u.action("查看桌面", true) { screen = Screen.HOME; render() },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(18), dp(12), dp(18), dp(14)) })
    }
    private fun manageItems() {
        val s = state ?: return
        val rows = s.pages.flatMapIndexed { index, page ->
            page.pins.map { pin -> "第 ${index + 1} 页 · ${pin.label.ifBlank { pin.component.substringBefore('/') }}" to {
                showPinMenu(pin, apps.firstOrNull { it.key == "${pin.userSerial}|${pin.component}" })
            } } + page.widgets.map { w -> "第 ${index + 1} 页 · Widget ${w.widgetId}" to {
                widgetOptions(w, runCatching { widgetManager.getAppWidgetInfo(w.widgetId) }.getOrNull())
            } } + page.cards.map { card -> "第 ${index + 1} 页 · ${focusCardTitle(card)}" to {
                focusCardOptions(card)
            } }
        }
        showSheet("已添加的桌面项目", rows, if (rows.isEmpty()) "尚未添加桌面项目。" else "删除非空页面前，请先移动或移除该页内容。")
    }
    private fun showSheet(title: String, rows: List<Pair<String, () -> Unit>>, description: String = "") {
        sheet?.dismiss(); sheet = ui.sheet(this, title, rows, description)
    }
    private fun confirm(title: String, message: String, action: () -> Unit) =
        showSheet(title, listOf("取消" to {}, "确认" to action), message)
    private fun isDefaultHome(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        else packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    }.getOrDefault(false)
    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (roles.isRoleHeld(RoleManager.ROLE_HOME)) { toast("已是默认桌面"); return }
                try { startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), REQUEST_HOME); return }
                catch (_: ActivityNotFoundException) { toast("系统选择器不可用，请在系统设置中选择") }
            }
        }
        openHomeSettings()
    }
    private fun openHomeSettings() {
        try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        catch (_: Exception) { toast("系统未提供桌面选择页面，请在系统设置中手动选择") }
    }
    private fun showDrawer() {
        val top = ui.row()
        top.addView(OmniNativeUi.iconButton(this, "back", "返回桌面", palette) { hideIme(); screen = Screen.HOME; render() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        top.addView(ui.text("全部应用", 21f)); root.addView(top)
        val input = EditText(this).apply {
            hint = "查找应用"; setSingleLine(true); textSize = 15f
            setTextColor(palette.text); setHintTextColor(palette.secondary)
            background = OmniNativeUi.background(this@OmniHomeActivity, palette.panel, 14, palette.line)
            setPadding(dp(14), dp(10), dp(14), dp(10)); setText(drawerQuery)
        }
        root.addView(input, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(dp(16), dp(8), dp(16), dp(10)) })
        val fresh = AppListAdapter(); adapter = fresh
        val list = ListView(this).apply {
            dividerHeight = 0; adapter = fresh
            setOnItemClickListener { _, _, pos, _ -> fresh.getItem(pos)?.let(::launch) }
            setOnItemLongClickListener { _, _, pos, _ -> fresh.getItem(pos)?.let(::drawerActions); true }
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                drawerQuery = s?.toString().orEmpty().take(120); fresh.refresh()
            }
        })
    }
    private fun drawerActions(app: HomeApp) {
        val pageId = state?.activePageId ?: return
        showSheet(app.label, listOf(
            "固定到当前桌面" to { mutate({ HomeLayoutPolicy.pin(it, pageId, HomePin("pin-" + UUID.randomUUID(),
                app.info.componentName.flattenToString(), app.serial, label = app.label.take(120).filterNot(Char::isISOControl))) }) {
                val index = state?.pages?.indexOfFirst { it.id == pageId } ?: -1
                toast("已固定至第 ${index + 1} 页")
            } },
            "查看公开快捷方式" to { showShortcuts(app) }
        ))
    }
    private inner class AppListAdapter : BaseAdapter() {
        private var filtered = filteredApps()
        private fun filteredApps() = apps.filter { drawerQuery.isBlank() || it.label.contains(drawerQuery, true) ||
            it.info.componentName.packageName.contains(drawerQuery, true) }
        fun refresh() { filtered = filteredApps(); notifyDataSetChanged() }
        override fun getCount() = filtered.size
        override fun getItem(position: Int) = filtered.getOrNull(position)
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: ui.row().apply {
                minimumHeight = dp(68); setPadding(dp(18), dp(10), dp(18), dp(10))
                addView(ImageView(this@OmniHomeActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
                addView(ui.text("", 15f), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })
            }
            val app = filtered[position]; bindIcon(row.getChildAt(0) as ImageView, app)
            (row.getChildAt(1) as TextView).text = app.label + if (app.info.user == Process.myUserHandle()) "" else " · 其他资料空间"
            return row
        }
    }
    private fun loadApps() {
        if (!alive()) return
        val token = ++appGeneration; lastRefreshAt = SystemClock.elapsedRealtime(); appsLoading = true
        loader.execute {
            val loaded = runCatching {
                val profiles = if (Build.VERSION.SDK_INT >= 26) launcher.profiles else users.userProfiles
                profiles.flatMap { profile -> runCatching {
                    val serial = users.getSerialNumberForUser(profile)
                    if (serial < 0) emptyList() else launcher.getActivityList(null, profile)
                        .filter { it.componentName.packageName != packageName }
                        .map { HomeApp(it, it.label.toString(), serial) }
                }.getOrDefault(emptyList()) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            }
            main.post {
                if (!alive() || token != appGeneration) return@post
                appsLoading = false
                loaded.onSuccess { list ->
                    if (apps.map { it.key to it.label } != list.map { it.key to it.label }) iconCache.evictAll()
                    apps = list; appError = ""
                }.onFailure { appError = "部分应用暂时不可读取；固定入口仍保留" }
                if (screen == Screen.DRAWER) adapter?.refresh() else if (screen == Screen.HOME) paintPins()
                // Do not recreate WidgetHostViews when an app label or icon changes.
            }
        }
    }
    private fun bindIcon(target: ImageView, app: HomeApp) {
        target.tag = app.key
        iconCache.get(app.key)?.let { target.setImageDrawable(it.constantState?.newDrawable(resources) ?: it); return }
        target.setImageResource(android.R.drawable.sym_def_app_icon)
        if (loader.isShutdown) return
        loader.execute {
            val icon = runCatching { app.info.getBadgedIcon(0) }.getOrNull()
            main.post {
                if (!alive()) return@post
                if (icon != null) iconCache.put(app.key, icon)
                if (target.tag == app.key && icon != null) target.setImageDrawable(icon.constantState?.newDrawable(resources) ?: icon)
            }
        }
    }
    private fun launch(app: HomeApp) {
        try { launcher.startMainActivity(app.info.componentName, app.info.user, null, null) }
        catch (_: Exception) { toast("无法打开指定应用，不会改用其他应用"); loadApps() }
    }
    private fun showShortcuts(app: HomeApp) {
        if (Build.VERSION.SDK_INT < 25) { toast("此系统不支持应用快捷方式查询"); return }
        if (!runCatching { launcher.hasShortcutHostPermission() }.getOrDefault(false)) {
            showSheet("快捷方式需要桌面访问能力", listOf("查看默认桌面设置" to ::requestHomeRole),
                "未获得系统允许，不能查询其他应用的快捷方式；普通应用入口仍可使用。")
            return
        }
        loader.execute {
            val loaded = runCatching { launcher.getShortcuts(LauncherApps.ShortcutQuery()
                .setPackage(app.info.componentName.packageName)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), app.info.user).orEmpty().filter { it.isEnabled } }
            main.post {
                if (!alive()) return@post
                val entries = loaded.getOrNull().orEmpty()
                showSheet(app.label + " · 公开快捷方式", entries.map { info ->
                    info.shortLabel?.toString().orEmpty().ifBlank { "应用快捷入口" } to {
                        launchShortcut(info.`package`, info.id, app.info.user)
                    }
                }, if (loaded.isFailure) "系统未允许本次查询，未读取私有入口。" else if (entries.isEmpty()) "此应用未提供当前可用的公开快捷方式。" else
                    "只打开应用实际公开的入口；本批不持久固定 Shortcut ID。")
            }
        }
    }
    private fun launchShortcut(packageName: String, id: String, user: UserHandle) {
        if (Build.VERSION.SDK_INT < 25) { toast("系统不支持此入口"); return }
        try {
            if (!launcher.hasShortcutHostPermission()) { toast("快捷方式权限已不可用"); return }
            launcher.startShortcut(packageName, id, null, null, user)
        } catch (_: Exception) { toast("指定快捷入口不可用，不会自动更换目标") }
    }
}
