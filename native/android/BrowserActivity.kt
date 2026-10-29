package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Independent, document-style Browser workspace.
 *
 * RouterEntry never references WebView. Only an explicit internal-browser
 * routing action starts this Activity. Each workspace is its own recent task;
 * tabs inside a workspace are created lazily (max 8).
 */
class BrowserActivity : BrowserHostActivity() {
    override fun builtInScreen(): HostedBrowserScreen = BrowserScreen(this)
}

class BrowserZipEntry : ZipBrowserEntrypoint {
    override fun selfTest(): String = "OMNIFLOW_BROWSER_OK"
    override fun create(host: BrowserHostActivity): HostedBrowserScreen =
        if (host.intent.getStringExtra("browserScreen") == "subscriptions") BrowserSubscriptionsScreen(host)
        else BrowserScreen(host)
}


/**
 * Browser-owned request construction for Core 13. No private Media or Media3
 * type crosses the ZIP boundary. Only the explicit user download confirmation
 * creates a mutation with confirmed=true. Private headers are never forwarded.
 */
internal object BrowserMediaHandoff {
    private val capability = MediaCapabilityProtocolV1.Capability

    private fun request(
        id: String, arguments: Map<String, Any?>,
        idempotencyKey: String? = null
    ) = MediaCapabilityProtocolV1.Request(
        MediaCapabilityProtocolV1.VERSION, UUID.randomUUID().toString(),
        id, idempotencyKey, arguments
    )

    private fun validOrigin(value: String): Boolean = try {
        val uri = java.net.URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawPath == "/" &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.port != 0 && uri.port <= 65535 && value.length <= 512 &&
            value.none { it.code < 32 || it.code == 127 }
    } catch (_: Exception) { false }

    private fun linkArguments(
        url: String, kind: String, title: String, headers: Map<String, String>
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "url" to url,
        "kind" to kind
    ).apply {
        title.take(120).filter { it.code >= 32 && it.code != 127 }
            .trim().takeIf { it.isNotEmpty() }?.let { put("title", it) }
        headers["User-Agent"]?.takeIf {
            it.length in 1..384 && it.none { char -> char.code < 32 || char.code == 127 }
        }?.let { put("userAgent", it) }
        headers["Referer"]?.takeIf {
            url.startsWith("https://", ignoreCase = true) && validOrigin(it)
        }?.let { put("refererOrigin", it) }
    }

    fun playRequest(
        url: String, kind: String, title: String, headers: Map<String, String>
    ): MediaCapabilityProtocolV1.Request =
        request(capability.PLAY, linkArguments(url, kind, title, headers),
            UUID.randomUUID().toString())

    fun downloadRequest(
        url: String, kind: String, title: String,
        headers: Map<String, String>, sessionId: String
    ): MediaCapabilityProtocolV1.Request {
        val args = linkedMapOf<String, Any?>(
            "action" to "start", "confirmed" to true
        ).apply { putAll(linkArguments(url, kind, title, headers)) }
        // Stable for a repeated click in this Browser session; the Media ledger
        // still owns global URL/task deduplication, completion and recovery.
        val canonical = args.toSortedMap().entries.joinToString("\n") {
            it.key + "=" + it.value
        }
        val key = UUID.nameUUIDFromBytes(
            (sessionId + "\nmedia.download\n" + canonical).toByteArray(Charsets.UTF_8)
        ).toString()
        return request(capability.DOWNLOAD, args, key)
    }

    fun savedCandidatesRequest(url: String, kind: String) =
        request(capability.SAVED_CANDIDATES,
            mapOf("url" to url, "kind" to kind, "limit" to 10))

    fun libraryRequest() = request(capability.LIBRARY, mapOf("action" to "open"),
        UUID.randomUUID().toString())

    fun isUnavailable(code: String): Boolean = code in setOf(
        MediaCapabilityProtocolV1.Code.MODULE_NOT_INSTALLED,
        MediaCapabilityProtocolV1.Code.MODULE_DISABLED,
        MediaCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE,
        MediaCapabilityProtocolV1.Code.ACTIVITY_UNAVAILABLE,
        "MODULE_CAPABILITY_UNAVAILABLE", "MODULE_CHANGED", "MODULE_INIT_FAILED"
    )

    fun hasVerifiedSavedCopy(reply: MediaCapabilityProtocolV1.Receipt): Boolean =
        reply.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED &&
            (reply.data["matches"] as? List<*>)?.any { raw ->
                val item = raw as? Map<*, *> ?: return@any false
                item["matchType"] == "exact" && item["taskState"] == "completed" &&
                    item["cacheEvidence"] == "complete"
            } == true

    fun hasExistingTask(reply: MediaCapabilityProtocolV1.Receipt): Boolean =
        reply.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED &&
            (reply.data["matches"] as? List<*>)?.any { raw ->
                (raw as? Map<*, *>)?.get("matchType") == "exact"
            } == true
}

/** API 33+ dispatcher isolated from the minSdk24 BrowserScreen class verifier. */
@android.annotation.TargetApi(33)
private object BrowserSystemBack {
    fun register(host: BrowserHostActivity, goBack: () -> Unit): Any {
        val callback = android.window.OnBackInvokedCallback { goBack() }
        host.onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback
        )
        return callback
    }
    fun unregister(host: BrowserHostActivity, token: Any) {
        host.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(
            token as android.window.OnBackInvokedCallback
        )
    }
}

class BrowserScreen(host: BrowserHostActivity) : HostedBrowserScreen(host) {
    companion object {
        const val EXTRA_URL = "omniflow.browserUrl"
        const val EXTRA_OPEN_READER = "omniflow.browser.openReader"
        private const val STATE_URLS = "omniflow.browser.tabs"
        private const val STATE_TITLES = "omniflow.browser.titles"
        private const val STATE_ACTIVE = "omniflow.browser.active"
        private const val MAX_TABS = 8
        private const val PICK_USER_SCRIPT = 5214
        private const val EXPORT_USER_SCRIPT = 5215
        private const val STATE_PENDING_EXPORT_ID = "omniflow.b08.pendingExportId"
        private const val STATE_PENDING_EXPORT_HASH = "omniflow.b08.pendingExportHash"
    }

    private data class Tab(
        @Volatile var url: String,
        var title: String = "",
        var browser: WebView? = null,
        var loadFailed: Boolean = false,
        val blockedCount: AtomicInteger = AtomicInteger(),
        val sniffer: MediaSniffer = MediaSniffer(),
        var navigationGeneration: Long = 0L,
        val userScriptHandlers: MutableList<Any> = mutableListOf(),
        val userScriptResults: MutableMap<String, String> = linkedMapOf()
    )

    private val tabs = ArrayList<Tab>()
    private var active = 0
    private lateinit var root: FrameLayout
    private lateinit var mainLayout: LinearLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var browserUi: BrowserChromePanel
    private lateinit var browserGestures: BrowserGestureController
    private lateinit var bookmarks: BrowserBookmarkStore
    private var browserRules = emptyList<NativeRouteStore.Rule>()
    private var browserPreferences = SearchUiPreferences()
    private var browserRulesLoading = false
    private var browserSourceGeneration = 0
    private var browserQueryGeneration = 0
    private var browserSearchWorker: ExecutorService? = null
    private val browserSearchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var browserSearchTask: Runnable? = null
    private var browserSearchCancellation: android.os.CancellationSignal? = null
    private val mediaUiQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private lateinit var history: BrowserHistoryStore
    private lateinit var sitePreferences: BrowserSitePreferences
    private lateinit var userScripts: BrowserUserScriptStore
    private var userScriptManagerDialog: AlertDialog? = null
    private var pendingUserScriptExportId: String? = null
    private var pendingUserScriptExportHash: String? = null
    private var userScriptFetchWorker: ExecutorService? = null
    private var userScriptFetchTask: java.util.concurrent.Future<*>? = null
    private var userScriptFetchGeneration = 0L
    private lateinit var subscriptions: BrowserSubscriptionManager
    private var filterGeneration: Long = 0L
    private var mediaScanGeneration = 0
    private var mediaProbing = false
    private var lastMediaFailure = ""
    private val mediaSessionId = UUID.randomUUID().toString()
    private val mediaMutationsInFlight = hashSetOf<String>()
    // Created only after explicit deep sniff, never by Router or browser startup.
    private var mediaProbeWorkers: ExecutorService? = null
    private var readerPanel: View? = null
    private var readerRequestId = 0
    private var captureRequestId = 0
    // Created only on an explicit Save action; never on browser/Router startup.
    private var contentSaveWorker: ExecutorService? = null
    private data class BrowserCaptureAttempt(
        val title: String, val url: String, val body: String?,
        val selectedText: Boolean, val itemId: String, val createdAt: Long
    )
    private var captureAttempt: BrowserCaptureAttempt? = null
    private var contentSaveInFlight = false
    private var pendingExplicitReader = false
    private var readerFontSp = 18f
    private var fullScreenView: View? = null
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null
    private var systemBackRegistration: Any? = null

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Guard even direct internal intents before creating a WebView or worker.
        if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
            Toast.makeText(this, "内置浏览器模块已关闭", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        window.statusBarColor = Color.rgb(244, 249, 248)
        window.navigationBarColor = Color.rgb(244, 249, 248)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        history = BrowserHistoryStore(this)
        sitePreferences = BrowserSitePreferences(this)
        userScripts = BrowserUserScriptStore(this)
        pendingUserScriptExportId = savedInstanceState?.getString(STATE_PENDING_EXPORT_ID)
        pendingUserScriptExportHash = savedInstanceState?.getString(STATE_PENDING_EXPORT_HASH)
        subscriptions = BrowserSubscriptionManager.get(this)
        subscriptions.screenOpened()
        filterGeneration = subscriptions.snapshotGeneration()
        buildChrome()
        if (Build.VERSION.SDK_INT >= 33) {
            // Android 13+ predictive/system gesture backs go through the same
            // Browser history/Reader/fullscreen decision as legacy onBackPressed.
            systemBackRegistration = runCatching {
                BrowserSystemBack.register(host) { onBackPressed() }
            }.getOrNull()
        }

        val restoredUrls = savedInstanceState?.getStringArrayList(STATE_URLS)
        val restoredTitles = savedInstanceState?.getStringArrayList(STATE_TITLES)
        if (!restoredUrls.isNullOrEmpty()) {
            for ((index, url) in restoredUrls.take(MAX_TABS).withIndex()) {
                val normalized = BrowserUrlPolicy.normalize(url) ?: BrowserUrlPolicy.BLANK
                tabs.add(Tab(normalized, restoredTitles?.getOrNull(index).orEmpty()))
            }
            active = (savedInstanceState.getInt(STATE_ACTIVE, 0)).coerceIn(0, tabs.lastIndex)
            activate(active)
        } else {
            val incoming = intent?.getStringExtra(EXTRA_URL)
            pendingExplicitReader = intent?.getBooleanExtra(EXTRA_OPEN_READER, false) == true
            addTab(incoming, showInvalid = true)
        }
    }

    override fun onNewIntent(incoming: Intent) {
        super.onNewIntent(incoming)
        if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
            finish()
            return
        }
        setIntent(incoming)
        pendingExplicitReader = incoming.getBooleanExtra(EXTRA_OPEN_READER, false)
        addTab(incoming.getStringExtra(EXTRA_URL), showInvalid = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_URLS,
            ArrayList(tabs.map { it.browser?.url ?: it.url }))
        outState.putStringArrayList(STATE_TITLES, ArrayList(tabs.map { it.title }))
        outState.putInt(STATE_ACTIVE, active)
        outState.putString(STATE_PENDING_EXPORT_ID, pendingUserScriptExportId)
        outState.putString(STATE_PENDING_EXPORT_HASH, pendingUserScriptExportHash)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (!ModulePreferences.isEnabled(this, ModuleCatalog.BROWSER)) {
            // A module disabled while the browser was in Recents must not resume WebView.
            finish()
            return
        }
        currentBrowser()?.onResume()
        // Browser only: load appearance without constructing a second WebView.
        browserWorker().execute {
            val outcome = runCatching { OmniUiPreferences.read(applicationContext) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                outcome.onSuccess { preferences ->
                    browserPreferences = preferences
                    browserUi.setSources(browserRules.map { it.id to it.name },
                        preferences.showSourceLabels, preferences.sourceIcons)
                    browserUi.refreshPalette()
                    val palette = OmniPalette.current(this, preferences.theme)
                    root.setBackgroundColor(palette.screen)
                    status.setTextColor(palette.text)
                    status.setBackgroundColor(palette.wash)
                    window.statusBarColor = palette.screen
                    window.navigationBarColor = palette.screen
                    if (fullScreenView == null) window.decorView.systemUiVisibility =
                        if (palette.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                }.onFailure { showMessage("外观读取未完成，保留当前界面；原配置未重置。") }
            }
        }
        subscriptions.checkOnBrowserOpened()
        val latest = subscriptions.snapshotGeneration()
        if (filterGeneration != latest) {
            filterGeneration = latest
            currentBrowser()?.let { browser ->
                if (BrowserUrlPolicy.isNetworkUrl(browser.url)) browser.reload()
            }
        }
    }

    override fun onPause() {
        currentBrowser()?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 33) {
            systemBackRegistration?.let { token ->
                runCatching { BrowserSystemBack.unregister(host, token) }
            }
            systemBackRegistration = null
        }
        browserSourceGeneration++
        browserQueryGeneration++
        browserSearchCancellation?.cancel()
        browserSearchHandler.removeCallbacksAndMessages(null)
        browserSearchWorker?.shutdownNow()
        if (this::browserGestures.isInitialized) browserGestures.cancel()
        mediaScanGeneration++
        mediaProbeWorkers?.shutdownNow()
        mediaProbeWorkers = null
        // Do not cancel a committed or in-flight user save when the UI closes.
        contentSaveWorker?.shutdown()
        contentSaveWorker = null
        dismissReader()
        leaveFullscreen()
        userScriptManagerDialog?.dismiss()
        userScriptManagerDialog = null
        userScriptFetchGeneration++
        userScriptFetchTask?.cancel(true)
        userScriptFetchTask = null
        userScriptFetchWorker?.shutdownNow()
        userScriptFetchWorker = null
        tabs.forEach(::releaseWebView)
        tabs.clear()
        mediaMutationsInFlight.clear()
        if (this::subscriptions.isInitialized) subscriptions.screenClosed()
        super.onDestroy()
    }

    @Deprecated("Android back is deliberately mapped to browser history.")
    override fun onBackPressed() {
        if (fullScreenView != null) {
            leaveFullscreen()
        } else if (this::browserUi.isInitialized && browserUi.back()) {
            // Menu -> search -> existing webpage. No WebView recreation.
        } else if (readerPanel != null) {
            dismissReader()
        } else {
            val browser = currentBrowser()
            if (browser?.canGoBack() == true) browser.goBack() else super.onBackPressed()
        }
    }

    private fun chromeButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.rgb(21, 78, 77))
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(10), dp(9), dp(10))
            setOnClickListener { onClick() }
        }

    private fun buildChrome() {
        val palette = OmniPalette.current(this)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root = FrameLayout(this).apply { setBackgroundColor(palette.screen) }
        mainLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
        }
        mainLayout.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
        status = TextView(this).apply {
            textSize = 13f; setPadding(dp(13), dp(8), dp(13), dp(8))
            setBackgroundColor(palette.wash); setTextColor(palette.text)
            visibility = View.GONE; setOnClickListener { visibility = View.GONE }
        }
        mainLayout.addView(status)
        webContainer = FrameLayout(this)
        mainLayout.addView(webContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(mainLayout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        browserUi = BrowserChromePanel(host, ::browserUiCommand, ::submitBrowserSearch,
            ::queryBrowserSuggestions, ::loadBrowserSources)
        address = browserUi.input
        root.addView(browserUi, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        browserGestures = BrowserGestureController(this)
        bookmarks = BrowserBookmarkStore(this)
        setContentView(root)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (this::browserGestures.isInitialized && this::browserUi.isInitialized) {
            val outcome = browserGestures.accept(event, currentBrowser(), browserUi.footerBounds(),
                fullScreenView == null && readerPanel == null && !browserUi.overlayOpen)
            if (outcome.consume) {
                if (outcome.direction != null) {
                    val cancel = android.view.MotionEvent.obtain(event)
                    cancel.action = android.view.MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                    when (val action = browserGestures.settings.action(outcome.direction)) {
                        "search" -> browserUi.openSearch(true)
                        "prev" -> browserUiCommand("back")
                        "next" -> browserUiCommand("forward")
                        else -> browserUiCommand(action)
                    }
                }
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun browserUiCommand(command: String) {
        when (command) {
            "back" -> currentBrowser()?.let { if (it.canGoBack()) it.goBack() }
            "forward" -> currentBrowser()?.let { if (it.canGoForward()) it.goForward() }
            "refresh" -> currentBrowser()?.reload()
            "home" -> { browserUi.closeSearch(); address.setText(BrowserUrlPolicy.BLANK); navigateTyped() }
            "tabs" -> showTabs()
            "history" -> showHistory()
            "reader" -> { browserUi.closeSearch(); if (readerPanel != null) dismissReader() else extractReaderText() }
            "media" -> { browserUi.closeSearch(); showMediaCandidates() }
            "downloads" -> openMediaLibrary()
            "adblock" -> showCleanupMenu()
            "bookmark" -> showBookmarkActions()
            "gestures" -> showBrowserGestures()
        }
    }

    private fun browserWorker(): ExecutorService = browserSearchWorker ?: Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-browser-search").apply { isDaemon = true }
    }.also { browserSearchWorker = it }

    private fun loadBrowserSources() {
        browserRulesLoading = true
        val generation = ++browserSourceGeneration
        browserWorker().execute {
            val outcome = runCatching { NativeRouteStore.loadCached(applicationContext) to OmniUiPreferences.read(applicationContext) }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != browserSourceGeneration) return@runOnUiThread
                browserRulesLoading = false
                outcome.onSuccess { (rules, ui) ->
                    browserRules = rules; browserPreferences = ui
                    browserUi.setSources(rules.map { it.id to it.name },
                        ui.showSourceLabels, ui.sourceIcons)
                    queryBrowserSuggestions(address.text.toString().takeUnless { it == currentBrowser()?.url }.orEmpty())
                }.onFailure { browserRules = emptyList(); showMessage("搜索来源读取失败；未覆盖配置或自动改用其他来源。") }
            }
        }
    }

    private fun queryBrowserSuggestions(query: String) {
        val generation = ++browserQueryGeneration
        browserSearchCancellation?.cancel()
        browserSearchTask?.let { browserSearchHandler.removeCallbacks(it) }
        val cancel = android.os.CancellationSignal(); browserSearchCancellation = cancel
        val task = Runnable {
            browserWorker().execute {
                val outcome = runCatching {
                    val entries = history.list().filter { query.isBlank() ||
                        it.title.contains(query, true) || it.url.contains(query, true) }.take(4)
                    val local = if (NativeLocalSearch.shouldSearchLocal(query))
                        NativeLocalSearch.search(applicationContext, query, cancel, browserPreferences.scopes).items else emptyList()
                    entries to local
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != browserQueryGeneration || !browserUi.isSearching) return@runOnUiThread
                    val rows = mutableListOf<Triple<String, String, () -> Unit>>()
                    if (query.isNotBlank()) rows.add(Triple("在当前标签页搜索", query) { submitBrowserSearch(query, null) })
                    outcome.onSuccess { (entries, local) ->
                        entries.forEach { item -> rows.add(Triple(item.title, item.url) {
                            browserUi.closeSearch(); address.setText(item.url); navigateTyped()
                        }) }
                        local.take(8).forEach { item -> rows.add(Triple(item.title, item.subtitle) {
                            try { NativeLocalSearch.open(host, item) }
                            catch (_: Exception) { showMessage("无法打开此结果；没有自动改用其他目标。") }
                        }) }
                    }.onFailure { showMessage("本机建议暂不可用；可继续访问网址。") }
                    browserUi.replaceSuggestions(rows)
                }
            }
        }
        browserSearchTask = task
        browserSearchHandler.postDelayed(task, 180)
    }

    private fun submitBrowserSearch(raw: String, ruleId: String?) {
        val text = raw.trim()
        if (text.isEmpty()) { showMessage("请输入网址或搜索词"); return }
        try {
            if (ruleId == null && BrowserUrlPolicy.isNetworkUrl(text)) {
                browserUi.closeSearch(); address.setText(text); navigateTyped(); return
            }
            // Do not convert a forbidden scheme or malformed URL into a network search.
            require(BrowserUrlPolicy.isNetworkUrl(text) || (!Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(text) &&
                !(text.none(Char::isWhitespace) && (text.contains("/") || text.contains("@"))))) {
                "此输入不是支持的网页地址，未执行搜索或打开外部应用"
            }
            check(!browserRulesLoading) { "来源仍在读取，请重试" }
            val id = ruleId ?: SearchSelectionPolicy.initial(browserPreferences.defaultRuleId, null, browserRules.map { it.id })
            val rule = browserRules.firstOrNull { it.id == id } ?: throw IllegalArgumentException("搜索来源不可用，请手动选择或修改配置")
            val route = NativeRouteStore.resolve(text, rule, browserRules, false)
            if (ruleId == null) {
                require(rule.actionType == "url" && BrowserUrlPolicy.isNetworkUrl(route.url)) { "当前浏览器搜索需要 HTTP/HTTPS URL 来源" }
                browserUi.closeSearch(); address.setText(route.url); navigateTyped()
            } else {
                NativeRouteDispatch.execute(host, route) { url ->
                    require(BrowserUrlPolicy.isNetworkUrl(url))
                    browserUi.closeSearch(); address.setText(url); navigateTyped()
                }
                browserUi.closeSearch()
            }
        } catch (error: Exception) { showMessage((error.message ?: "执行失败") + "；没有自动切换目标。") }
    }

    private fun showBookmarkActions() {
        val page = currentBrowser()?.url.orEmpty()
        AlertDialog.Builder(this).setTitle("网页收藏")
            .setItems(arrayOf("收藏／取消收藏当前页", "查看收藏")) { _, index ->
                try {
                    if (index == 0) showMessage(if (bookmarks.toggle(page, currentTab()?.title.orEmpty())) "已收藏当前网页" else "已取消收藏")
                    else {
                        val list = bookmarks.list()
                        if (list.isEmpty()) showMessage("尚无网页收藏")
                        else AlertDialog.Builder(this).setTitle("网页收藏")
                            .setItems(list.map { it.title.ifBlank { it.url } }.toTypedArray()) { _, i ->
                                browserUi.closeSearch(); address.setText(list[i].url); navigateTyped()
                            }.setNegativeButton("关闭", null).show()
                    }
                } catch (_: Exception) { showMessage("收藏操作未完成；原记录未清空。") }
            }.setNegativeButton("关闭", null).show()
    }

    private fun showBrowserGestures() {
        val value = browserGestures.settings
        val codes = BrowserGestureSettings.actions.toList()
        val names = mapOf("refresh" to "刷新", "prev" to "历史后退", "next" to "历史前进",
            "search" to "搜索与全部操作", "reader" to "净化阅读", "media" to "媒体嗅探", "tabs" to "标签页", "none" to "无操作")
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(8)) }
        val selectors = listOf("下滑 · 网页顶部" to value.down, "右滑 · 左内缘" to value.right,
            "左滑 · 右内缘" to value.left, "上滑 · 底栏" to value.up).map { (label, selected) ->
            form.addView(TextView(this).apply { text = label; textSize = 13f })
            Spinner(this).apply {
                adapter = ArrayAdapter(this@BrowserScreen, android.R.layout.simple_spinner_dropdown_item, codes.map { names[it]!! })
                setSelection(codes.indexOf(selected)); form.addView(this)
            }
        }
        val distance = SeekBar(this).apply { max = 65; progress = value.distanceDp - 45 }
        val edge = SeekBar(this).apply { max = 50; progress = value.edgeDp - 60 }
        form.addView(TextView(this).apply { text = "识别距离 45–110 dp" }); form.addView(distance)
        form.addView(TextView(this).apply { text = "内缘区域 60–110 dp（避开系统手势边缘）" }); form.addView(edge)
        val scroll = ScrollView(this).apply { addView(form) }
        AlertDialog.Builder(this).setTitle("手势设置").setView(scroll)
            .setPositiveButton("保存") { _, _ -> browserGestures.save(BrowserGestureSettings(distance.progress + 45,
                edge.progress + 60, codes[selectors[0].selectedItemPosition], codes[selectors[1].selectedItemPosition],
                codes[selectors[2].selectedItemPosition], codes[selectors[3].selectedItemPosition])) }
            .setNeutralButton("恢复默认") { _, _ -> browserGestures.save(BrowserGestureSettings()) }
            .setNegativeButton("取消", null).show()
    }

    private fun currentTab(): Tab? = tabs.getOrNull(active)
    private fun currentBrowser(): WebView? = currentTab()?.browser

    /** Detach all Browser-owned listeners before destroy to break Activity references. */
    private fun releaseWebView(tab: Tab) {
        val browser = tab.browser ?: return
        clearDocumentStart(tab)
        tab.browser = null
        browser.stopLoading()
        browser.setDownloadListener(null)
        browser.setOnScrollChangeListener(null)
        browser.webChromeClient = null
        browser.webViewClient = WebViewClient()
        if (browser.parent === webContainer) webContainer.removeView(browser)
        browser.removeAllViews()
        browser.destroy()
        tab.sniffer.clear()
        tab.userScriptResults.clear()
    }

    private fun addTab(rawUrl: String?, showInvalid: Boolean = false) {
        val normalized = BrowserUrlPolicy.normalize(rawUrl)
        if (tabs.size >= MAX_TABS) {
            showMessage("最多保留 8 个标签页，请先关闭一个标签页。")
            return
        }
        tabs.add(Tab(normalized ?: BrowserUrlPolicy.BLANK))
        activate(tabs.lastIndex)
        if (normalized == null && showInvalid) {
            showMessage("内置浏览器仅支持 HTTP/HTTPS 网页，已阻止不支持的链接。")
        }
    }

    private fun activate(index: Int) {
        if (index !in tabs.indices) return
        if (this::browserUi.isInitialized && browserUi.isSearching) browserUi.closeSearch()
        dismissReader()
        if (active in tabs.indices) tabs[active].browser?.onPause()
        active = index
        tabs.forEachIndexed { position, tab ->
            tab.browser?.visibility = if (position == active) View.VISIBLE else View.GONE
        }
        val tab = tabs[active]
        if (tab.browser == null) createWebView(tab)
        tab.browser?.apply {
            visibility = View.VISIBLE
            onResume()
        }
        if (!browserUi.isSearching) address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
        status.visibility = View.GONE
        warnIfCleartext(tab.url)
        updateChrome()
    }

    private fun createWebView(tab: Tab) {
        val browser = WebView(this)
        browser.setOnScrollChangeListener { _, _, scrollY, _, oldY ->
            if (currentTab() === tab && fullScreenView == null && readerPanel == null) {
                browserUi.onScroll(scrollY - oldY, !browser.canScrollVertically(-1))
            }
        }
        tab.browser = browser
        browser.visibility = View.GONE
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, false)
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            builtInZoomControls = true
            displayZoomControls = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = true
            }
        }
        installDocumentStart(tab)
        val mediaUserAgent = browser.settings.userAgentString.orEmpty()
        browser.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? {
                // Called on WebView IO threads: never access Views or disk.
                val documentUrl = tab.url
                val requestUrl = request.url.toString()
                val accept = request.requestHeaders.entries.firstOrNull {
                    it.key.equals("accept", ignoreCase = true)
                }?.value
                fun recordCandidate() {
                    val recognized = MediaSniffer.detectKind(requestUrl) != null ||
                        MediaSniffer.kindFromAccept(accept) != null
                    val potential = MediaProbePolicy.couldContainMedia(
                        requestUrl, request.method, request.isForMainFrame
                    )
                    if (!recognized && !potential) return
                    val safeHeaders = MediaRequestContext.forCandidate(
                        documentUrl, requestUrl, request.requestHeaders, mediaUserAgent
                    )
                    if (recognized && request.method.equals("GET", ignoreCase = true)) {
                        tab.sniffer.observeRequest(
                            requestUrl, request.isForMainFrame, safeHeaders, accept
                        )
                        scheduleMediaIndicatorUpdate(tab)
                    }
                    if (potential) {
                        tab.sniffer.observePotentialRequest(
                            requestUrl, request.isForMainFrame, request.method, safeHeaders
                        )
                    }
                }
                val enabled = sitePreferences.filteringEnabled(documentUrl)
                if (!enabled) {
                    recordCandidate()
                    return null
                }
                val decision = subscriptions.decide(
                    documentUrl, request.url.toString(), request.isForMainFrame
                )
                val blocked = when (decision) {
                    BrowserAbpRules.Decision.ALLOW -> false
                    BrowserAbpRules.Decision.BLOCK -> true
                    BrowserAbpRules.Decision.NONE -> BrowserAdBlockPolicy.shouldBlock(
                        documentUrl,
                        request.url.toString(),
                        request.isForMainFrame,
                        true
                    )
                }
                if (!blocked) {
                    recordCandidate()
                    return null
                }
                tab.blockedCount.incrementAndGet()
                return WebResourceResponse(
                    "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                )
            }

            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest
            ): Boolean {
                val link = request.url.toString()
                val installLink = BrowserUserScriptRemotePolicy.installUrl(link)
                if (installLink != null && request.isForMainFrame &&
                    request.method.equals("GET", ignoreCase = true) && request.hasGesture()) {
                    if (tabs.getOrNull(active) === tab) requestRemoteUserScriptInstall(installLink)
                    return true
                }
                if (BrowserUrlPolicy.isNetworkUrl(link)) return false
                if (tabs.getOrNull(active) === tab) {
                    showMessage("此链接不属于 HTTP/HTTPS 网页，未自动调用外部应用。")
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                tab.navigationGeneration++
                tab.userScriptResults.clear()
                if (currentTab() === tab) dismissReader()
                tab.blockedCount.set(0)
                tab.sniffer.clear()
                mediaScanGeneration++
                tab.loadFailed = false
                tab.url = url ?: tab.url
                if (currentTab() === tab) {
                    progress.visibility = View.VISIBLE
                    progress.progress = 0
                    if (!browserUi.isSearching) address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
                    status.visibility = View.GONE
                    warnIfCleartext(tab.url)
                    updateChrome()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                val loadedUrl = url ?: return
                // Redirects and a destroyed tab must not inject into a newer document.
                if (isFinishing || isDestroyed || tab.browser !== view ||
                    view.url != loadedUrl) return
                if (sitePreferences.filteringEnabled(loadedUrl)) {
                    // Cosmetic cleanup is opt-out per site. All subscription
                    // selectors are validated, then JSON-escaped into textContent
                    // (never interpreted as executable JavaScript).
                    view.evaluateJavascript(BrowserContentScripts.cosmeticCss, null)
                    val selectors = subscriptions.selectors(loadedUrl)
                    if (selectors.isNotEmpty()) {
                        val css = selectors.joinToString(",") +
                            " {display:none !important;}"
                        val script = "(function(){try{" +
                            "var old=document.getElementById('omniflow-b21-style');" +
                            "if(old)old.remove();" +
                            "var node=document.createElement('style');" +
                            "node.id='omniflow-b21-style';" +
                            "node.textContent=" + JSONObject.quote(css) + ";" +
                            "(document.head||document.documentElement).appendChild(node);" +
                            "}catch(e){}})();"
                        view.evaluateJavascript(script, null)
                    }
                }
                tab.url = loadedUrl
                tab.title = view.title ?: loadedUrl
                runUserScripts(tab, view, loadedUrl)
                if (!tab.loadFailed && BrowserUrlPolicy.isNetworkUrl(loadedUrl)) {
                    history.record(loadedUrl, tab.title)
                }
                if (currentTab() === tab) {
                    progress.visibility = View.GONE
                    if (!browserUi.isSearching) address.setText(if (loadedUrl == BrowserUrlPolicy.BLANK) "" else loadedUrl)
                    updateChrome()
                    if (pendingExplicitReader && !tab.loadFailed &&
                        loadedUrl.startsWith("https://")) {
                        pendingExplicitReader = false
                        view.postDelayed({
                            if (!isFinishing && !isDestroyed &&
                                currentTab() === tab && view.url == loadedUrl) {
                                extractReaderText()
                            }
                        }, 650)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    tab.loadFailed = true
                    if (currentTab() === tab) {
                        showMessage("页面加载失败：" + error.description)
                    }
                }
            }
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) {
                if (currentTab() !== tab) return
                progress.progress = value
                progress.visibility = if (value in 0..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!title.isNullOrBlank()) tab.title = title
                if (currentTab() === tab) updateChrome()
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || callback == null || fullScreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                fullScreenView = view
                fullScreenCallback = callback
                browserUi.closeSearch()
                browserUi.visibility = View.GONE
                mainLayout.visibility = View.GONE
                root.addView(view, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                window.decorView.systemUiVisibility =
                    (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                     View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
            }

            override fun onHideCustomView() { leaveFullscreen() }
        }
        browser.setDownloadListener(DownloadListener { url, userAgent, disposition, mime, _ ->
            requestDownload(url, userAgent, disposition, mime)
        })
        webContainer.addView(browser, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        browser.loadUrl(tab.url)
    }

    private fun navigateTyped() {
        val normalized = BrowserUrlPolicy.normalize(address.text.toString())
        if (normalized == null) {
            showMessage("请输入 HTTP/HTTPS 网址，例如 https://example.org")
            return
        }
        val inputMethod = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        inputMethod.hideSoftInputFromWindow(address.windowToken, 0)
        address.clearFocus()
        dismissReader()
        BrowserUserScriptRemotePolicy.installUrl(normalized)?.let {
            requestRemoteUserScriptInstall(it)
            return
        }
        currentTab()?.let { tab ->
            tab.url = normalized
            (tab.browser ?: run { createWebView(tab); tab.browser })?.loadUrl(normalized)
        }
    }

    private fun updateChrome() {
        val browser = currentBrowser()
        browserUi.update(browser?.url?.takeUnless { it == BrowserUrlPolicy.BLANK }.orEmpty(),
            browser?.canGoBack() == true, browser?.canGoForward() == true, tabs.size,
            currentTab()?.sniffer?.rankedSnapshot()?.size ?: 0)
        val title = currentTab()?.title?.take(42).orEmpty()
        setTaskDescription(ActivityManager.TaskDescription(
            if (title.isBlank()) "OmniFlow 浏览器" else "OmniFlow · " + title
        ))
    }

    private fun showTabs() {
        val labels = tabs.mapIndexed { index, tab ->
            (if (index == active) "● " else "   ") +
                (tab.title.ifBlank { tab.url }.ifBlank { "新标签页" }).take(70)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("浏览器标签页")
            .setItems(labels) { _, index -> activate(index) }
            .setNeutralButton("新建标签") { _, _ -> addTab(null) }
            .setNegativeButton("关闭当前") { _, _ -> closeCurrentTab() }
            .setPositiveButton("返回", null)
            .show()
    }

    private fun closeCurrentTab() {
        val tab = tabs.getOrNull(active) ?: return
        dismissReader()
        if (tabs.size == 1) {
            finish()
            return
        }
        val index = active
        mediaScanGeneration++
        mediaProbeWorkers?.shutdownNow()
        mediaProbeWorkers = null
        mediaProbing = false
        releaseWebView(tab)
        tabs.removeAt(index)
        active = -1
        activate(index.coerceAtMost(tabs.lastIndex))
    }

    /**
     * B3: user-triggered DOM scan merged with passive, per-tab request candidates.
     * Does not load remote scripts, fetch manifests, inspect blob/MSE or read cookies.
     */
    private fun showMediaCandidates() {
        val tab = currentTab() ?: return
        val browser = tab.browser ?: return
        val initialUrl = browser.url ?: tab.url
        if (!BrowserUrlPolicy.isNetworkUrl(initialUrl)) {
            showMessage("请先打开网页，再使用媒体嗅探")
            return
        }
        val generation = ++mediaScanGeneration
        browser.evaluateJavascript(MediaSniffer.DOM_SCAN_JS) { raw ->
            if (currentTab() !== tab || tab.browser !== browser ||
                generation != mediaScanGeneration || (browser.url ?: tab.url) != initialUrl) {
                return@evaluateJavascript
            }
            // evaluateJavascript returns a JSON-encoded JS string, not raw JSON.
            try {
                val payload = JSONTokener(raw).nextValue() as? String ?: "[]"
                val array = JSONArray(payload)
                for (i in 0 until minOf(array.length(), MediaSniffer.MAX_CANDIDATES)) {
                    val entry = array.optJSONObject(i) ?: continue
                    val mediaUrl = entry.optString("url")
                    tab.sniffer.observeDom(
                        mediaUrl, entry.optString("hint"),
                        MediaRequestContext.forCandidate(
                            initialUrl, mediaUrl, emptyMap(),
                            browser.settings.userAgentString.orEmpty()
                        )
                    )
                }
            } catch (_: Exception) {
                // Passive observations are still useful when the DOM is inaccessible.
            }
            showMediaList(tab)
        }
    }

    private fun scheduleMediaIndicatorUpdate(tab: Tab) {
        if (!mediaUiQueued.compareAndSet(false, true)) return
        browserSearchHandler.postDelayed({
            mediaUiQueued.set(false)
            if (!isFinishing && !isDestroyed) updateChrome()
        }, 200)
    }

    private fun showMediaList(tab: Tab) {
        if (currentTab() !== tab) return
        updateChrome()
        val found = tab.sniffer.rankedSnapshot()
        val possible = tab.sniffer.probeTargets()
        if (found.isEmpty() && possible.isEmpty()) {
            showMessage("暂无可识别媒体；当前网页的请求中也没有找到待探测的媒体线索")
            return
        }
        val labels = found.map { candidate ->
            val uri = Uri.parse(candidate.url)
            val path = uri.lastPathSegment.orEmpty().take(55)
            val from = when (candidate.source) {
                MediaSniffer.Source.DOM -> "网页播放器"
                MediaSniffer.Source.PROBE -> "网络验证"
                else -> "网络请求"
            }
            candidate.kind + " · " + from +
                (if (candidate.evidence.isNotEmpty()) " · " + candidate.evidence else "") +
                "\n" + (uri.host.orEmpty() + "/" + path).take(95)
        }.toTypedArray()
        // AlertDialog cannot display setMessage() and setItems() together:
        // its message ScrollView replaces the items ListView. Keep the compact
        // diagnostic in a custom TITLE, leaving the ListView visible/tappable.
        val summary = buildString {
            if (lastMediaFailure.isNotEmpty()) {
                append("上次播放：")
                append(lastMediaFailure)
                append("\n")
            }
            append("已发现 ${found.size} 条候选 · ${possible.size} 条待探测")
            append("\n候选不保证可播；探测不携带 Cookie")
            val issues = tab.sniffer.diagnostics().take(1).joinToString("；") {
                it.host + "：" + it.reason
            }
            if (issues.isNotEmpty()) {
                append("\n")
                append(issues.take(90))
            }
        }
        val mediaHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(TextView(this@BrowserScreen).apply {
                text = "媒体资源（${found.size}）"
                textSize = 20f
                setTextColor(Color.rgb(28, 38, 39))
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@BrowserScreen).apply {
                text = summary
                textSize = 13f
                setTextColor(Color.rgb(88, 98, 100))
                maxLines = 5
                setPadding(0, dp(8), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setCustomTitle(mediaHeader)
            .setItems(labels) { _, index ->
                val chosen = found[index]
                AlertDialog.Builder(this)
                    .setTitle(chosen.kind + " · " + (Uri.parse(chosen.url).host ?: "媒体"))
                    .setItems(arrayOf("OmniFlow 内部播放", "在 Media 中下载或复用",
                        "复制资源链接", "查看 Media 下载管理",
                        "使用第三方播放器（MX Player / VLC 等）", "分享链接给外部下载 App")) { _, which ->
                        when (which) {
                            0 -> openMediaPlayer(chosen, tab.title)
                            1 -> confirmMediaSave(chosen, tab.title)
                            2 -> {
                                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow 媒体", chosen.url))
                                Toast.makeText(this, "媒体链接已复制", Toast.LENGTH_SHORT).show()
                            }
                            3 -> openMediaLibrary()
                            4 -> confirmExternalMediaPlayer(chosen)
                            5 -> confirmExternalMediaDownloadShare(chosen)
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNeutralButton("深度识别") { _, _ -> confirmDeepProbe(tab) }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** Browser discovers URLs; Core owns the optional third-party handoff. */
    private fun confirmExternalMediaPlayer(candidate: MediaSniffer.Candidate) {
        val request = ExternalMediaRoutePolicy.prepare(candidate.url, candidate.kind)
        if (request == null) {
            showMessage("此资源不是可交给第三方播放器的 HTTP/HTTPS 链接")
            return
        }
        val note = if (request.hasQuery)
            "该媒体链接含有查询参数，可能包含临时签名或访问令牌。"
        else "媒体链接可能包含可访问该资源的地址信息。"
        AlertDialog.Builder(this)
            .setTitle("使用第三方播放器？")
            .setMessage("将当前媒体链接交给用户选择的其他应用（域名：" +
                request.host.take(120) + "）。" + note +
                "不会发送 Cookie、Authorization、Referer 或 User-Agent；" +
                "需要网页登录凭据的资源可能播放失败。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择播放器") { _, _ ->
                when (ExternalMediaLauncher.launch(host, request.url, candidate.kind)) {
                    ExternalMediaLauncher.Result.STARTED_CHOOSER -> Unit
                    ExternalMediaLauncher.Result.NO_HANDLER -> showMessage("未找到可处理此资源的播放器")
                    ExternalMediaLauncher.Result.INVALID_URL -> showMessage("媒体链接已失效或不支持")
                    ExternalMediaLauncher.Result.BLOCKED -> showMessage("Android 拒绝打开第三方播放器")
                }
            }.show()
    }

    /** User consent required before every bounded set of external HEAD/Range GET calls. */
    /** A user-selected external app receives only the link, never Browser credentials. */
    private fun confirmExternalMediaDownloadShare(candidate: MediaSniffer.Candidate) {
        val request = ExternalMediaRoutePolicy.prepare(candidate.url, candidate.kind)
        if (request == null) {
            showMessage("仅能分享有效的 HTTP/HTTPS 媒体链接")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("分享给外部下载工具？")
            .setMessage("仅分享当前媒体 URL（" + request.host.take(120) + "）。" +
                (if (request.hasQuery) "查询参数可能含有临时签名或访问令牌；" else "") +
                "不会分享 Cookie、Authorization、请求头、私有缓存或文件。" +
                "打开分享选择器不代表对方接收成功，更不代表下载成功。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择应用") { _, _ ->
                try {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, request.url)
                    }
                    startActivity(Intent.createChooser(send, "选择下载应用"))
                    showMessage("已打开分享选择器；无法确认外部下载是否成功")
                } catch (_: android.content.ActivityNotFoundException) {
                    showMessage("未找到可接收媒体链接的应用")
                } catch (_: SecurityException) {
                    showMessage("系统拒绝分享该媒体链接")
                }
            }.show()
    }

    private fun confirmDeepProbe(tab: Tab) {
        val count = tab.sniffer.probeTargets().size
        if (count == 0) {
            showMessage("没有可探测的公网 HTTPS 媒体请求")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("深度识别媒体？")
            .setMessage("将对当前网页已观察到的最多 $count 条公网 HTTPS 线索" +
                " 发起限量 HEAD/Range GET，最多读取每条 2 KiB 内容。" +
                "不携带 Cookie、登录凭证；不自动跳转或下载完整视频。")
            .setNegativeButton("取消", null)
            .setPositiveButton("开始") { _, _ -> runDeepProbe(tab) }
            .show()
    }

    private fun runDeepProbe(tab: Tab) {
        if (mediaProbing) { showMessage("上一批媒体探测仍在进行"); return }
        val browser = tab.browser ?: return
        val page = browser.url ?: tab.url
        val generation = mediaScanGeneration
        val targets = tab.sniffer.probeTargets()
        if (targets.isEmpty()) { showMessage("没有符合安全策略的媒体线索"); return }
        mediaProbing = true
        val executor = mediaProbeWorkers ?: Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "omniflow-user-media-probe").apply { isDaemon = true }
        }.also { mediaProbeWorkers = it }
        val verifier = MediaProbeVerifier()
        val remaining = AtomicInteger(targets.size)
        showMessage("正在识别 ${targets.size} 条媒体线索，限量请求中…")
        for (entry in targets) {
            executor.execute {
                val outcome = verifier.verify(entry.url, entry.safeHeaders)
                runOnUiThread {
                    val valid = !isFinishing && !isDestroyed &&
                        currentTab() === tab && tab.browser === browser &&
                        generation == mediaScanGeneration &&
                        (browser.url ?: tab.url) == page
                    if (valid) tab.sniffer.observeProbeResult(entry.url, outcome)
                    if (remaining.decrementAndGet() == 0 &&
                        generation == mediaScanGeneration) {
                        mediaProbing = false
                        if (valid) showMediaList(tab)
                    }
                }
            }
        }
    }

    @Deprecated("Returning from explicit media playback to current browser workspace.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_USER_SCRIPT) {
            if (resultCode == RESULT_OK) importUserScript(data?.data)
            return
        }
        if (requestCode == EXPORT_USER_SCRIPT) {
            val scriptId = pendingUserScriptExportId
            val checksum = pendingUserScriptExportHash
            pendingUserScriptExportId = null
            pendingUserScriptExportHash = null
            if (resultCode == RESULT_OK) finishUserScriptExport(data?.data, scriptId, checksum)
            if (!isFinishing && !isDestroyed) showUserScriptManager()
            return
        }
    }


    /**
     * All Media operations use Core 13's typed, signed-ZIP capability gateway.
     * Core dispatches asynchronously; the UI never assumes that opening a
     * chooser or receiving an ACCEPTED receipt means playback/download finished.
     */
    private fun mediaReady(): Boolean {
        if (!ModulePreferences.isEnabled(this, "media")) {
            showMessage("Media 未安装或已停用；可以明确选择外部播放器或分享资源链接")
            return false
        }
        return true
    }

    private fun invokeMedia(
        request: MediaCapabilityProtocolV1.Request,
        onResult: (MediaCapabilityProtocolV1.Receipt) -> Unit
    ) {
        val invalid = MediaCapabilityProtocolV1.validateRequest(request)
        if (invalid != null) {
            lastMediaFailure = invalid
            showMessage("媒体请求未发送：" + invalid)
            return
        }
        MediaCapabilityRouter.invoke(applicationContext, request) { receipt ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (receipt.outcome == MediaCapabilityProtocolV1.Outcome.REJECTED ||
                    receipt.outcome == MediaCapabilityProtocolV1.Outcome.UNKNOWN) {
                    lastMediaFailure = receipt.code.take(90)
                } else lastMediaFailure = ""
                onResult(receipt)
            }
        }
    }

    private fun mediaFailure(
        receipt: MediaCapabilityProtocolV1.Receipt,
        candidate: MediaSniffer.Candidate? = null
    ) {
        if (receipt.outcome == MediaCapabilityProtocolV1.Outcome.UNKNOWN) {
            showMessage("Media 结果不确定（" + receipt.code +
                "）；请核对媒体任务，不要自动重复操作")
        } else if (candidate != null && BrowserMediaHandoff.isUnavailable(receipt.code)) {
            showMessage("Media 当前不可用（" + receipt.code + "），未启动内部媒体操作")
            offerExternalMediaActions(candidate)
        } else {
            showMessage("Media 未接受操作（" + receipt.code + "），未确认有新任务")
        }
    }

    private fun openMediaLibrary() {
        if (!mediaReady()) return
        invokeMedia(BrowserMediaHandoff.libraryRequest()) { receipt ->
            when (receipt.outcome) {
                MediaCapabilityProtocolV1.Outcome.COMPLETED ->
                    showMessage("Media 已确认打开媒体库")
                MediaCapabilityProtocolV1.Outcome.ACCEPTED ->
                    showMessage("Media 已接收打开媒体库的请求")
                else -> mediaFailure(receipt)
            }
        }
    }

    /** Browser sends a typed request; Media alone owns the player and its session. */
    private fun openMediaPlayer(candidate: MediaSniffer.Candidate, pageTitle: String) {
        val link = ExternalMediaRoutePolicy.prepare(candidate.url, candidate.kind)
        if (link == null) {
            showMessage("拒绝非 HTTP/HTTPS 媒体链接")
            return
        }
        if (!mediaReady()) {
            offerExternalMediaActions(candidate)
            return
        }
        val request = BrowserMediaHandoff.playRequest(
            link.url, candidate.kind, pageTitle, candidate.safeHeaders
        )
        invokeMedia(request) { receipt ->
            when (receipt.outcome) {
                MediaCapabilityProtocolV1.Outcome.ACCEPTED ->
                    showMessage("Media 已接收播放请求；实际播放状态由 Media 决定")
                MediaCapabilityProtocolV1.Outcome.COMPLETED ->
                    showMessage("Media 已处理播放请求")
                else -> mediaFailure(receipt, candidate)
            }
        }
    }

    private fun offerExternalMediaActions(candidate: MediaSniffer.Candidate) {
        AlertDialog.Builder(this)
            .setTitle("Media 模块不可用")
            .setMessage("Browser 嗅探仍可使用。请选择第三方播放器，" +
                "或把链接分享给外部下载 App；两种操作都需再次确认。")
            .setNegativeButton("取消", null)
            .setNeutralButton("外部下载 App") { _, _ ->
                confirmExternalMediaDownloadShare(candidate)
            }
            .setPositiveButton("选择播放器") { _, _ ->
                confirmExternalMediaPlayer(candidate)
            }.show()
    }

    private fun confirmMediaSave(candidate: MediaSniffer.Candidate, pageTitle: String) {
        if (!mediaReady()) {
            offerExternalMediaActions(candidate)
            return
        }
        showMessage("正在向 Media 核对已保存候选，不会自动下载…")
        invokeMedia(BrowserMediaHandoff.savedCandidatesRequest(
            candidate.url, candidate.kind
        )) { receipt ->
            if (BrowserMediaHandoff.isUnavailable(receipt.code)) {
                mediaFailure(receipt, candidate)
                return@invokeMedia
            }
            val verified = BrowserMediaHandoff.hasVerifiedSavedCopy(receipt)
            val existing = BrowserMediaHandoff.hasExistingTask(receipt)
            val finding = when {
                verified -> "Media 已确认同一资源存在完整缓存。"
                existing -> "Media 找到相同资源的任务，但完整缓存尚未确认。"
                receipt.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED ->
                    "Media 未报告相同资源的已完成任务。"
                else -> "无法核对已有任务（" + receipt.code +
                    "），可能存在正在下载或状态不明的任务。"
            }
            AlertDialog.Builder(this)
                .setTitle("确认交给 Media 处理")
                .setMessage(finding + "\n\n" +
                    "Media 会按资源身份检查原下载任务、完整缓存或续传状态。" +
                    "只有本次明确确认才发送下载请求；已完成的文件不应重新下载。" +
                    "\n\n回执若为不确定，须先在媒体库核对，不能自动重试。")
                .setNegativeButton("取消", null)
                .setPositiveButton(if (verified) "核对并复用" else "确认下载或复用") { _, _ ->
                    startMediaDownload(candidate, pageTitle)
                }.show()
        }
    }

    private fun startMediaDownload(candidate: MediaSniffer.Candidate, pageTitle: String) {
        if (!mediaReady()) {
            offerExternalMediaActions(candidate)
            return
        }
        val request = BrowserMediaHandoff.downloadRequest(
            candidate.url, candidate.kind, pageTitle,
            candidate.safeHeaders, mediaSessionId
        )
        val key = request.idempotencyKey ?: return
        if (!mediaMutationsInFlight.add(key)) {
            showMessage("同一媒体下载请求仍在处理，未重复提交")
            return
        }
        showMessage("已向 Media 发送用户确认的下载请求，等待回执…")
        invokeMedia(request) { receipt ->
            mediaMutationsInFlight.remove(key)
            when {
                receipt.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED &&
                    receipt.code == MediaCapabilityProtocolV1.Code.ALREADY_COMPLETE ->
                    showMessage("Media 确认原任务已完成，未创建重复下载")
                receipt.outcome == MediaCapabilityProtocolV1.Outcome.ACCEPTED &&
                    receipt.code == MediaCapabilityProtocolV1.Code.ALREADY_IN_PROGRESS ->
                    showMessage("Media 确认原下载任务仍在进行，未重复创建")
                receipt.outcome == MediaCapabilityProtocolV1.Outcome.ACCEPTED ->
                    showMessage("Media 已接受下载任务；实际保存状态以 Media 为准")
                receipt.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED ->
                    showMessage("Media 已确认处理下载请求")
                else -> mediaFailure(receipt, candidate)
            }
        }
    }

    /** Each WebView owns its own handlers; never share across tabs. */
    private fun clearDocumentStart(tab: Tab) {
        tab.userScriptHandlers.forEach(BrowserUserScriptInjection::uninstallStart)
        tab.userScriptHandlers.clear()
    }

    private fun installDocumentStart(tab: Tab) {
        val browser = tab.browser ?: return
        clearDocumentStart(tab)
        if (userScripts.loadError != null) return
        val paused = userScripts.disabledHosts()
        for (script in userScripts.entries()) {
            if (!script.enabled || script.runAt != "document-start" ||
                BrowserUserScriptRules.compatibilityIssues(script.source).isNotEmpty()) continue
            val origins = BrowserUserScriptRules.documentStartOrigins(script)
            val handler = BrowserUserScriptInjection.installStart(
                browser, BrowserUserScriptInjection.wrap(script, paused), origins)
            if (handler != null) tab.userScriptHandlers.add(handler)
        }
    }

    /** Editing settings changes *future* loads; reloading drops old DOM effects. */
    private fun userScriptsChanged() {
        tabs.forEach(::installDocumentStart)
        currentBrowser()?.let {
            if (BrowserUrlPolicy.isNetworkUrl(it.url)) it.reload()
        }
    }

    private fun runUserScripts(tab: Tab, view: WebView, loadedUrl: String) {
        if (tab.loadFailed || !BrowserUrlPolicy.isNetworkUrl(loadedUrl)) return
        if (tab.browser !== view || tab.url != loadedUrl || view.url != loadedUrl) return
        val generation = tab.navigationGeneration
        val scriptRevision = userScripts.revision
        fun stillCurrentDocument(): Boolean =
            !isFinishing && !isDestroyed && tab.browser === view &&
                tab.navigationGeneration == generation &&
                userScripts.revision == scriptRevision &&
                tab.url == loadedUrl && view.url == loadedUrl

        val paused = userScripts.disabledHosts()
        for (script in userScripts.entries()) {
            if (!BrowserUserScriptRules.applies(script, loadedUrl, paused)) continue
            tab.userScriptResults[script.id] = "等待执行"
            val inject = Runnable {
                if (!stillCurrentDocument()) return@Runnable
                // Neither a later navigation nor a different tab can consume this
                // callback. The JS wrapper also checks its own document URL.
                view.evaluateJavascript(
                    BrowserUserScriptInjection.wrap(script, paused, loadedUrl)
                ) { raw ->
                    if (!stillCurrentDocument() || currentTab() !== tab) return@evaluateJavascript
                    val value = try { JSONTokener(raw).nextValue()?.toString() }
                        catch (_: Exception) { null }
                    if (value == null || value == "null" || value.startsWith("error:")) {
                        val detail = if (value == null || value == "null")
                            "JavaScript 语法错误或执行未返回结果"
                            else value.removePrefix("error:")
                        tab.userScriptResults[script.id] = "错误：" + detail.take(180)
                        showMessage("用户脚本「" + script.name.take(40) + "」执行失败：" + detail)
                    } else {
                        tab.userScriptResults[script.id] =
                            if (value == "skip") "已跳过" else "已执行"
                    }
                }
            }
            if (script.runAt == "document-idle") view.postDelayed(inject, 350)
            else inject.run() // document-start falls back here if unsupported.
        }
    }

    private fun userScriptButton(label: String, action: () -> Unit): android.widget.Button =
        android.widget.Button(this).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            setOnClickListener { action() }
        }

    private fun userScriptField(
        hintText: String, value: String, lines: Int = 1
    ): EditText = EditText(this).apply {
        hint = hintText
        setText(value)
        textSize = 13f
        setSingleLine(lines == 1)
        if (lines > 1) {
            minLines = lines
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            gravity = Gravity.TOP
        }
    }

    private fun showUserScriptManager() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        content.addView(TextView(this).apply {
            text = "仅添加可信脚本。脚本可读取和更改匹配网站的页面内容；" +
                "不支持 GM_*、@require、自动更新或跨域权限。新脚本默认关闭，需手动启用。" +
                "document-start 不可用时在页面加载完成后执行。"
            textSize = 12f
            setPadding(dp(5), dp(5), dp(5), dp(12))
        })
        val actionRow = LinearLayout(this)
        val listing = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun refresh() {
            listing.removeAllViews()
            userScripts.loadError?.let {
                listing.addView(TextView(this).apply { text = it; textSize = 14f })
                return
            }
            val entries = userScripts.entries()
            if (entries.isEmpty()) listing.addView(TextView(this).apply {
                text = "还没有脚本。可以粘贴 JavaScript，或导入含 UserScript 元数据的本地 .js 文件。"
                textSize = 13f
                setPadding(dp(4), dp(14), dp(4), dp(14))
            })
            for (script in entries) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(5), dp(8), dp(5), dp(10))
                }
                val toggle = android.widget.CheckBox(this).apply {
                    text = script.name + " · v" + script.version +
                        " · " + script.runAt
                    textSize = 14f
                    isChecked = script.enabled
                    setOnCheckedChangeListener { _, checked ->
                        val failure = userScripts.setEnabled(script.id, checked)
                        if (failure != null) {
                            showMessage(failure)
                            Toast.makeText(this@BrowserScreen, failure, Toast.LENGTH_LONG).show()
                        } else userScriptsChanged()
                        refresh()
                    }
                }
                row.addView(toggle)
                row.addView(TextView(this).apply {
                    text = script.matches.joinToString("，").take(220) +
                        if (script.excludes.isNotEmpty()) "\n排除：" +
                            script.excludes.joinToString("，").take(200) else ""
                    textSize = 12f
                    setPadding(dp(6), 0, dp(6), dp(5))
                })
                val actions = LinearLayout(this)
                actions.addView(userScriptButton("编辑") {
                    showUserScriptEditor(script) { refresh() }
                }, LinearLayout.LayoutParams(0, dp(44), 1f))
                actions.addView(userScriptButton("更多") {
                    showUserScriptMore(script.id) { refresh() }
                }, LinearLayout.LayoutParams(0, dp(44), 1f))
                row.addView(actions)
                listing.addView(row)
            }
        }
        actionRow.addView(userScriptButton("新建脚本") {
            showUserScriptEditor(null) { refresh() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actionRow.addView(userScriptButton("导入本地 .js") {
            val choose = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            userScriptManagerDialog?.dismiss()
            userScriptManagerDialog = null
            startActivityForResult(choose, PICK_USER_SCRIPT)
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(actionRow)
        val scroll = ScrollView(this)
        scroll.addView(listing)
        content.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(340)))
        refresh()
        userScriptManagerDialog = AlertDialog.Builder(this).setTitle("用户脚本管理 · B08")
            .setView(content).setPositiveButton("关闭", null).show().also { dialog ->
                dialog.setOnDismissListener { if (userScriptManagerDialog === dialog) userScriptManagerDialog = null }
            }
    }

    /** UI actions use script IDs, not stale copies of mutable library state. */
    private fun showUserScriptMore(id: String, refresh: () -> Unit) {
        val script = userScripts.entries().firstOrNull { it.id == id }
            ?: run { showMessage("脚本已不存在"); return }
        val hasPrevious = userScripts.previousVersion(id) != null
        AlertDialog.Builder(this)
            .setTitle(script.name.take(80))
            .setItems(arrayOf("复制为新脚本（默认关闭）", "导出 .user.js",
                if (hasPrevious) "回退到上一有效版本" else "回退（暂无备份）",
                "删除脚本")) { _, action ->
                when (action) {
                    0 -> {
                        val failure = userScripts.duplicate(id)
                        if (failure != null) showMessage(failure)
                        else {
                            showMessage("已复制脚本；副本默认关闭")
                            refresh()
                        }
                    }
                    1 -> startUserScriptExport(id)
                    2 -> {
                        val previous = userScripts.previousVersion(id)
                        if (previous == null) {
                            showMessage("没有可回退的有效版本")
                        } else {
                            val currentRevision = userScripts.revision
                            AlertDialog.Builder(this)
                                .setTitle("确认回退脚本？")
                                .setMessage(
                                    "当前：「" + script.name.take(50) + "」v" + script.version +
                                        "\n匹配：" + script.matches.joinToString("，").take(200) +
                                        "\n排除：" + script.excludes.joinToString("，").take(160) +
                                        "\n运行：" + script.runAt +
                                        "\n\n回退至：「" + previous.name.take(50) + "」v" +
                                        previous.version +
                                        "\n匹配：" + previous.matches.joinToString("，").take(200) +
                                        "\n排除：" + previous.excludes.joinToString("，").take(160) +
                                        "\n运行：" + previous.runAt +
                                        "\n源码：" + (if (script.source == previous.source)
                                            "与当前相同" else "将恢复上次源码") +
                                        "\n\n保持当前启停开关，并重新加载当前网页。" +
                                        "回退版本经静态校验，但不保证实站运行成功；可再次切回。"
                                )
                                .setNegativeButton("取消", null)
                                .setPositiveButton("确认回退") { _, _ ->
                                    if (currentRevision != userScripts.revision) {
                                        showMessage("脚本配置已变化，请重新打开回退预览")
                                    } else {
                                        val failure = userScripts.restorePrevious(id)
                                        if (failure != null) showMessage(failure)
                                        else {
                                            userScriptsChanged()
                                            showMessage("已恢复上一有效版本")
                                            refresh()
                                        }
                                    }
                                }.show()
                        }
                    }
                    3 -> AlertDialog.Builder(this)
                        .setTitle("删除用户脚本？")
                        .setMessage("确定删除「" + script.name.take(80) +
                            "」及其回退版本？此操作无法撤销。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认删除") { _, _ ->
                            val failure = userScripts.delete(id)
                            if (failure != null) showMessage(failure)
                            else {
                                userScriptsChanged()
                                showMessage("脚本已删除")
                            }
                            refresh()
                        }.show()
                }
            }.show()
    }

    private fun userScriptExportHash(source: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
    }

    private fun startUserScriptExport(id: String) {
        if (pendingUserScriptExportId != null) {
            showMessage("已有脚本导出请求，请先完成或取消")
            return
        }
        val script = userScripts.entries().firstOrNull { it.id == id }
            ?: run { showMessage("脚本已不存在"); return }
        val exported = BrowserUserScriptExport.source(script)
        if (exported.toByteArray(Charsets.UTF_8).size > BrowserUserScriptRules.MAX_SOURCE_BYTES) {
            showMessage("导出后的元数据使文件超过 64 KiB；请先缩短代码")
            return
        }
        pendingUserScriptExportId = id
        pendingUserScriptExportHash = userScriptExportHash(exported)
        val choose = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, BrowserUserScriptExport.fileName(script.name))
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try {
            userScriptManagerDialog?.dismiss()
            userScriptManagerDialog = null
            startActivityForResult(choose, EXPORT_USER_SCRIPT)
        } catch (error: Exception) {
            pendingUserScriptExportId = null
            pendingUserScriptExportHash = null
            showMessage("无法打开文档保存器：" + (error.message ?: "目标不可用").take(100))
            showUserScriptManager()
        }
    }

    private fun finishUserScriptExport(uri: Uri?, id: String?, expectedHash: String?) {
        if (uri == null || id.isNullOrBlank() || expectedHash.isNullOrBlank()) {
            showMessage("导出未完成，请重新选择脚本")
            return
        }
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) {
            showMessage("文件选择器未返回受支持的 content URI；拒绝直接写入文件路径")
            return
        }
        val script = userScripts.entries().firstOrNull { it.id == id }
        if (script == null) {
            showMessage("脚本已删除；未写入导出文件")
            return
        }
        val exported = BrowserUserScriptExport.source(script)
        if (userScriptExportHash(exported) != expectedHash) {
            showMessage("导出期间脚本已改变；未写入旧预览内容，请重新导出")
            return
        }
        val outcome = runCatching {
            val stream = contentResolver.openOutputStream(uri, "wt")
                ?: error("文件无法写入")
            stream.use {
                it.write(exported.toByteArray(Charsets.UTF_8))
                it.flush()
            }
        }
        outcome.onSuccess { showMessage("脚本已导出到所选文档") }
            .onFailure { error ->
                showMessage("脚本导出失败；所选文档可能不完整：" +
                    (error.message ?: "写入失败").take(100))
            }
    }

    private fun showUserScriptEditor(
        existing: BrowserUserScriptRules.Entry?,
        imported: BrowserUserScriptRules.Imported? = null,
        afterSaved: () -> Unit = {}
    ) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(16))
        }
        val title = userScriptField("脚本名称", existing?.name ?: imported?.name ?: "新脚本")
        val version = userScriptField("版本", existing?.version ?: imported?.version ?: "1.0")
        val match = userScriptField("每行一条 @match；例如 https://example.org/*",
            (existing?.matches ?: imported?.matches ?: emptyList()).joinToString("\n"), 3)
        val exclude = userScriptField("可选，每行一条 @exclude",
            (existing?.excludes ?: imported?.excludes ?: emptyList()).joinToString("\n"), 2)
        val options = listOf("document-end", "document-idle", "document-start")
        val runAt = Spinner(this)
        runAt.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        runAt.setSelection(options.indexOf(
            existing?.runAt ?: imported?.runAt ?: "document-end").coerceAtLeast(0))
        val source = userScriptField("JavaScript 源代码（不包含远程引用）",
            existing?.source ?: imported?.source ?: "", 8)
        for (field in listOf(title, version, match, exclude)) form.addView(field)
        form.addView(TextView(this).apply { text = "@run-at"; textSize = 13f })
        form.addView(runAt)
        form.addView(source)
        val scroll = ScrollView(this)
        scroll.addView(form)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "添加本地脚本" else "编辑脚本")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                fun patterns(value: CharSequence): List<String> = value.lineSequence()
                    .map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val entry = BrowserUserScriptRules.Entry(
                    id = existing?.id.orEmpty(),
                    name = title.text.toString().trim(),
                    version = version.text.toString().trim(),
                    matches = patterns(match.text),
                    excludes = patterns(exclude.text),
                    runAt = options[runAt.selectedItemPosition.coerceIn(0, options.lastIndex)],
                    source = source.text.toString(),
                    enabled = existing?.enabled ?: false
                )
                val failure = userScripts.upsert(entry)
                if (failure != null) {
                    match.error = failure
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show()
                } else {
                    userScriptsChanged()
                    dialog.dismiss()
                    afterSaved()
                    showMessage("脚本已保存。" +
                        if (existing == null) "新脚本默认关闭，请在管理页勾选启用。" else "")
                }
            }
        }
        dialog.show()
    }

    private fun showUserScriptInstallPreview(
        imported: BrowserUserScriptRules.Imported,
        sourceLabel: String
    ) {
        val candidate = BrowserUserScriptRules.Entry(
            name = imported.name,
            version = imported.version,
            matches = imported.matches,
            excludes = imported.excludes,
            runAt = imported.runAt,
            source = imported.source,
            enabled = true
        )
        val blockers = linkedSetOf<String>()
        BrowserUserScriptRules.validate(candidate)?.let { blockers.add(it) }
        blockers.addAll(imported.compatibilityIssues)
        val warnings = mutableListOf<String>()
        if (imported.runAt == "document-start") {
            when {
                !BrowserUserScriptInjection.supportsDocumentStart() ->
                    warnings.add("当前 WebView 不支持真正的 document-start；确认安装即接受延迟到页面完成阶段执行")
                BrowserUserScriptRules.documentStartOrigins(candidate).isEmpty() ->
                    warnings.add("当前 @match 含通配主机，无法安全注册 document-start origin；确认安装即接受页面完成阶段执行")
            }
        }
        if (!imported.noframes) {
            warnings.add("当前 S1 仅在顶层页面执行；iframe 不会运行此脚本")
        }
        if (imported.grants.isEmpty()) {
            warnings.add("未声明 @grant：GM_addStyle / GM_info 不会注入；脚本仍能读写当前网页")
        } else if (imported.grants.any { it == "GM_addStyle" || it == "GM_info" }) {
            warnings.add("GM_addStyle / GM_info 仅作用于当前网页，不提供跨域请求或原生数据访问")
        }
        if (imported.matches.any { it.startsWith("http://", ignoreCase = true) }) {
            warnings.add("出于安全限制，用户脚本只在 HTTPS 页面执行；HTTP @match 不生效")
        }

        val capability = when {
            imported.grants.isEmpty() -> "普通页面脚本（未声明 @grant）"
            imported.grants.all { it.equals("none", ignoreCase = true) } -> "@grant none"
            else -> imported.grants.joinToString("，")
        }
        val summary = buildString {
            append("来源：").append(sourceLabel).append('\n')
            append("名称：").append(imported.name).append('\n')
            if (imported.namespace.isNotBlank()) append("namespace：").append(imported.namespace).append('\n')
            if (imported.author.isNotBlank()) append("作者：").append(imported.author).append('\n')
            append("版本：").append(imported.version).append('\n')
            if (imported.description.isNotBlank()) append("说明：").append(imported.description).append('\n')
            append("时机：").append(imported.runAt).append('\n')
            append("frame：").append(if (imported.noframes) "@noframes" else "当前版本仍只执行主页面").append('\n')
            append("能力：").append(capability).append('\n')
            append("站点：\n").append(imported.matches.joinToString("\n").ifBlank { "（未声明 @match）" })
            if (imported.excludes.isNotEmpty()) {
                append("\n排除：\n").append(imported.excludes.joinToString("\n"))
            }
            if (warnings.isNotEmpty()) {
                append("\n\n有限兼容提示：\n- ").append(warnings.joinToString("\n- "))
            }
            if (blockers.isNotEmpty()) {
                append("\n\n不兼容，不能安装：\n- ").append(blockers.joinToString("\n- "))
            } else {
                append("\n\n确认后将安装并启用；当前页面如匹配会重新加载后执行。")
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("确认安装用户脚本")
            .setMessage(summary.take(4000))
            .setNegativeButton("取消", null)
            .setNeutralButton("编辑源码") { _, _ ->
                showUserScriptEditor(null, imported) { showUserScriptManager() }
            }
            .setPositiveButton("安装并启用", null)
            .create()
        dialog.setOnShowListener {
            val install = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            install.isEnabled = blockers.isEmpty()
            install.setOnClickListener {
                if (blockers.isNotEmpty()) return@setOnClickListener
                val failure = userScripts.upsert(candidate)
                if (failure != null) {
                    showMessage(failure)
                    Toast.makeText(this, failure, Toast.LENGTH_LONG).show()
                } else {
                    dialog.dismiss()
                    userScriptsChanged()
                    showMessage("脚本「" + candidate.name.take(60) + "」已安装并启用")
                    showUserScriptManager()
                }
            }
        }
        dialog.show()
    }

    private fun userScriptFileName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private data class RemoteUserScriptDownload(
        val originalUrl: String,
        val finalUrl: String,
        val source: String,
        val redirects: Int
    )

    private fun userScriptNetworkWorker(): ExecutorService =
        userScriptFetchWorker ?: Executors.newSingleThreadExecutor { job ->
            Thread(job, "omniflow-userscript-fetch").apply { isDaemon = true }
        }.also { userScriptFetchWorker = it }

    private fun requestRemoteUserScriptInstall(rawUrl: String) {
        val installUrl = BrowserUserScriptRemotePolicy.installUrl(rawUrl)
        if (installUrl == null) {
            showMessage("远程脚本只接受 HTTPS 的 .user.js 安装链接")
            return
        }
        val host = runCatching { java.net.URI(installUrl).host }.getOrNull().orEmpty()
        AlertDialog.Builder(this)
            .setTitle("获取用户脚本？")
            .setMessage(
                "将从 " + host.take(120) + " 获取并检查此 .user.js。\n\n" +
                    installUrl.take(1200) +
                    "\n\n不会读取或转发 WebView Cookie / Authorization；最多允许 " +
                    BrowserUserScriptRemotePolicy.MAX_REDIRECTS + " 次 HTTPS 重定向。获取后仍需再次确认安装。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("获取并检查") { _, _ -> fetchRemoteUserScript(installUrl) }
            .show()
    }

    private fun fetchRemoteUserScript(initialUrl: String) {
        userScriptFetchTask?.cancel(true)
        val generation = ++userScriptFetchGeneration
        showMessage("正在获取用户脚本…")
        userScriptFetchTask = userScriptNetworkWorker().submit {
            val outcome = runCatching { downloadRemoteUserScript(initialUrl) }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != userScriptFetchGeneration) {
                    return@runOnUiThread
                }
                userScriptFetchTask = null
                outcome.onSuccess { downloaded ->
                    val imported = BrowserUserScriptRules.importSource(downloaded.source)
                    val sourceLabel = buildString {
                        append("HTTPS · ").append(downloaded.finalUrl)
                        if (downloaded.redirects > 0) {
                            append("\n原链接：").append(downloaded.originalUrl)
                            append("\n重定向：").append(downloaded.redirects).append(" 次")
                        }
                    }
                    showUserScriptInstallPreview(imported, sourceLabel)
                }.onFailure { error ->
                    if (error !is InterruptedException) {
                        showMessage("脚本获取失败：" + (error.message ?: "网络或格式不受支持").take(180))
                    }
                }
            }
        }
    }

    private fun downloadRemoteUserScript(initialUrl: String): RemoteUserScriptDownload {
        val original = BrowserUserScriptRemotePolicy.installUrl(initialUrl)
            ?: throw IllegalArgumentException("只接受 HTTPS .user.js 链接")
        var current = original
        var redirects = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("已取消")
            val connection = (java.net.URL(current).openConnection() as? javax.net.ssl.HttpsURLConnection)
                ?: throw IllegalArgumentException("只允许 HTTPS")
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = BrowserUserScriptRemotePolicy.CONNECT_TIMEOUT_MS
                connection.readTimeout = BrowserUserScriptRemotePolicy.READ_TIMEOUT_MS
                connection.requestMethod = "GET"
                connection.useCaches = false
                connection.setRequestProperty(
                    "Accept",
                    "text/javascript, application/javascript, text/plain;q=0.9"
                )
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Cookie", "")
                connection.setRequestProperty("User-Agent", "OmniFlow-Userscript/1")
                connection.connect()

                val code = connection.responseCode
                if (code in 300..399) {
                    if (redirects >= BrowserUserScriptRemotePolicy.MAX_REDIRECTS)
                        throw IllegalArgumentException("重定向次数超过限制")
                    val next = BrowserUserScriptRemotePolicy.redirectUrl(
                        current, connection.getHeaderField("Location")
                    ) ?: throw IllegalArgumentException("重定向目标不是安全 HTTPS")
                    current = next
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IllegalArgumentException("服务器返回 HTTP " + code)
                if (!BrowserUserScriptRemotePolicy.acceptsContentType(connection.contentType))
                    throw IllegalArgumentException("脚本 Content-Type/字符集不受支持")
                val contentEncoding = connection.contentEncoding
                if (!contentEncoding.isNullOrBlank() &&
                    !contentEncoding.equals("identity", ignoreCase = true)) {
                    throw IllegalArgumentException("脚本传输编码不受支持")
                }
                val declaredLength = connection.getHeaderField("Content-Length")?.toLongOrNull()
                if (declaredLength != null &&
                    declaredLength > BrowserUserScriptRules.MAX_SOURCE_BYTES) {
                    throw IllegalArgumentException("远程脚本超过 64 KiB")
                }

                val bytes = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException("已取消")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (bytes.size() + count > BrowserUserScriptRules.MAX_SOURCE_BYTES)
                            throw IllegalArgumentException("远程脚本超过 64 KiB")
                        bytes.write(buffer, 0, count)
                    }
                }
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                val source = decoder.decode(
                    java.nio.ByteBuffer.wrap(bytes.toByteArray())
                ).toString()
                return RemoteUserScriptDownload(original, current, source, redirects)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun importUserScript(uri: Uri?) {
        if (uri == null) { showMessage("未选择脚本文件"); return }
        try {
            val fileName = (userScriptFileName(uri) ?: uri.lastPathSegment)
                ?.take(160) ?: throw IllegalArgumentException("无法确认文件名；只接受 .js / .user.js")
            if (!fileName.lowercase(java.util.Locale.ROOT).endsWith(".js"))
                throw IllegalArgumentException("只接受 .js / .user.js 文件")
            val stream = contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取文件")
            val bytes = ByteArrayOutputStream()
            stream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > BrowserUserScriptRules.MAX_SOURCE_BYTES)
                        throw IllegalArgumentException("文件超过 64 KiB")
                    bytes.write(buffer, 0, count)
                }
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            val raw = decoder.decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString()
            val imported = BrowserUserScriptRules.importSource(raw)
            showUserScriptInstallPreview(imported, "本地文件 · " + fileName)
        } catch (error: Exception) {
            showMessage("导入失败：" + (error.message ?: "格式不受支持").take(120))
        }
    }

    /** The single B2 toolbar entry: opt-out, counters and reader extraction. */
    private fun showCleanupMenu() {
        val tab = currentTab() ?: return
        val documentUrl = tab.browser?.url ?: tab.url
        val filterEnabled = sitePreferences.filteringEnabled(documentUrl)
        val menu = PopupMenu(this, browserUi.menuAnchor)
        menu.menu.add(0, 1, 0, "提取正文/对话 · 阅读模式")
            .isEnabled = BrowserAdBlockPolicy.hostOf(documentUrl) != null
        val siteName = BrowserAdBlockPolicy.hostOf(documentUrl)
        menu.menu.add(0, 2, 1,
            if (filterEnabled) "在此网站关闭广告拦截" else "在此网站开启广告拦截")
            .isEnabled = siteName != null
        menu.menu.add(0, 3, 2, "已拦截请求：${tab.blockedCount.get()} 条")
            .isEnabled = false
        menu.menu.add(0, 5, 4, "管理 Adblock 订阅")
        menu.menu.add(0, 6, 5, "媒体下载管理")
        menu.menu.add(0, 7, 6, "管理用户脚本")
        val userScriptSite = BrowserUserScriptRules.hostOf(documentUrl)
        menu.menu.add(0, 8, 7,
            if (userScripts.siteEnabled(documentUrl)) "在此网站暂停用户脚本" else "在此网站启用用户脚本")
            .isEnabled = userScriptSite != null
        menu.menu.add(0, 10, 9, "保存网页到笔记 / 分享")
            .isEnabled = BrowserUrlPolicy.isNetworkUrl(documentUrl)
        menu.menu.add(0, 11, 10, "保存网页选中文字")
            .isEnabled = BrowserUrlPolicy.isNetworkUrl(documentUrl)
        val pageScriptCount = userScripts.entries().count {
            BrowserUserScriptRules.applies(it, documentUrl, userScripts.disabledHosts())
        }
        menu.menu.add(0, 9, 8, "本页脚本：匹配 " + pageScriptCount + " 个")
        if (readerPanel != null) {
            menu.menu.add(0, 4, 3, "退出阅读模式")
        }
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { extractReaderText(); true }
                2 -> {
                    if (!sitePreferences.setFilteringEnabled(documentUrl, !filterEnabled)) {
                        showMessage("暂时无法保存此网站的广告拦截设置")
                    } else {
                        dismissReader()
                        tab.browser?.reload()
                        showMessage(
                            if (filterEnabled) "此网站已关闭广告拦截，可随时在净化菜单重新开启"
                            else "此网站已开启广告拦截"
                        )
                    }
                    true
                }
                4 -> { dismissReader(); true }
                10 -> { captureCurrentPage(); true }
                11 -> { captureSelectedText(); true }
                5 -> {
                    startActivity(if (ModuleBuildProfile.isCoreOnlyHost(this))
                        Intent(this, BrowserHostActivity::class.java).putExtra("browserScreen", "subscriptions")
                        else Intent(this, BrowserSubscriptionsActivity::class.java))
                    true
                }
                6 -> {
                    openMediaLibrary()
                    true
                }
                7 -> { showUserScriptManager(); true }
                8 -> {
                    val nextEnabled = !userScripts.siteEnabled(documentUrl)
                    val failure = userScripts.setSiteEnabled(documentUrl, nextEnabled)
                    if (failure != null) showMessage(failure)
                    else {
                        userScriptsChanged()
                        showMessage(if (nextEnabled) "此网站已启用用户脚本" else "此网站已暂停用户脚本")
                    }
                    true
                }
                9 -> { showCurrentPageUserScripts(tab, documentUrl); true }
                else -> false
            }
        }
        menu.show()
    }

    /**
     * B05 explicit capture: reuse the same Reader script, never a second DOM
     * extractor. A callback is bound to its tab, WebView, URL and navigation
     * generation; no request can be saved after a different document loads.
     */
    /** Selection is read only after the user requests it; stale tabs are rejected. */
    private fun captureSelectedText() {
        val tab = currentTab() ?: return
        val browser = tab.browser ?: return
        val url = browser.url ?: tab.url
        if (!BrowserUrlPolicy.isNetworkUrl(url)) {
            showMessage("当前网页无法保存所选文字")
            return
        }
        val generation = tab.navigationGeneration
        val request = ++captureRequestId
        browser.evaluateJavascript(
            "(function(){var s=window.getSelection();return s?s.toString().slice(0,10000):'';})()"
        ) { raw ->
            if (isFinishing || isDestroyed || request != captureRequestId ||
                currentTab() !== tab || tab.browser !== browser ||
                tab.navigationGeneration != generation || browser.url != url) {
                return@evaluateJavascript
            }
            val selected = try { JSONTokener(raw).nextValue() as? String }
                catch (_: Exception) { null }
            if (selected.isNullOrBlank()) {
                showMessage("请先在网页中选择文字，再选择保存")
                return@evaluateJavascript
            }
            showCapturePreview(tab.title.ifBlank { url }.take(240), url,
                selected, selectedText = true) {
                currentTab() === tab && tab.browser === browser &&
                    tab.navigationGeneration == generation && browser.url == url &&
                    !isFinishing && !isDestroyed
            }
        }
    }

    private fun captureCurrentPage() {
        val tab = currentTab() ?: return
        val browser = tab.browser ?: return
        val url = browser.url ?: tab.url
        if (!BrowserUrlPolicy.isNetworkUrl(url)) {
            showMessage("当前页面不是可保存的 HTTP/HTTPS 网页")
            return
        }
        val generation = tab.navigationGeneration
        val request = ++captureRequestId
        val title = tab.title.ifBlank { url }.take(240)
        showMessage("正在准备采集预览…")
        browser.evaluateJavascript(BrowserContentScripts.extractReaderText) { raw ->
            if (isFinishing || isDestroyed || request != captureRequestId ||
                currentTab() !== tab || tab.browser !== browser ||
                tab.navigationGeneration != generation || browser.url != url) {
                return@evaluateJavascript
            }
            // Extraction failure is not silently replaced with invented body.
            val text = try {
                val payload = JSONTokener(raw).nextValue() as? String
                val json = JSONObject(payload ?: "")
                if (json.optString("error").isNotBlank()) null else
                    json.optString("text").take(100000).takeIf { it.length >= 40 }
            } catch (_: Exception) { null }
            val cleanedTitle = try {
                val payload = JSONTokener(raw).nextValue() as? String
                JSONObject(payload ?: "").optString("title").takeIf { it.isNotBlank() }
                    ?.take(240) ?: title
            } catch (_: Exception) { title }
            showCapturePreview(cleanedTitle, url, text) {
                currentTab() === tab && tab.browser === browser &&
                    tab.navigationGeneration == generation && browser.url == url &&
                    !isFinishing && !isDestroyed
            }
        }
    }

    private fun showCapturePreview(
        title: String, url: String, extracted: String?,
        selectedText: Boolean = false, stillCurrent: () -> Boolean
    ) {
        val preview = if (extracted == null)
            "Reader 未能提取有效正文，可手动确认仅保存来源链接。"
        else extracted.take(350) + if (extracted.length > 350) "…" else ""
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(column) }
        column.addView(TextView(this).apply {
            text = "标题：" + title.take(130) + "\n来源：" + url.take(300) +
                "\n\n预览：\n" + preview
            setTextIsSelectable(true)
        })
        val choices = android.widget.RadioGroup(this)
        val excerpt = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            text = if (selectedText) "保存用户选中的文字" else "保存 Reader 提取的正文摘录"
        }
        val link = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            text = "仅保存链接"
        }
        if (extracted != null) choices.addView(excerpt)
        choices.addView(link)
        choices.check(if (extracted != null) excerpt.id else link.id)
        column.addView(choices)
        AlertDialog.Builder(this)
            .setTitle(if (selectedText) "保存网页选中文字？" else "保存网页到文件笔记？")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认保存") { _, _ ->
                if (!stillCurrent()) {
                    showMessage("页面已导航或标签已切换，请重新采集")
                    return@setPositiveButton
                }
                val body = if (extracted != null &&
                    choices.checkedRadioButtonId == excerpt.id) extracted else null
                persistBrowserCapture(title, url, body, selectedText)
            }
            .setNeutralButton("分享给其他 App") { _, _ ->
                if (!stillCurrent()) {
                    showMessage("页面已变化，请重新采集后分享")
                } else confirmExternalNoteShare(title, url,
                    if (extracted != null &&
                        choices.checkedRadioButtonId == excerpt.id) extracted else null,
                    selectedText)
            }.show()
    }

    private fun browserCaptureText(url: String, body: String?, selectedText: Boolean): String =
        if (body == null) url else "原始网页链接：$url\n\n" +
            if (selectedText) "以下为用户选中的网页文字，并非完整网页归档：\n\n$body"
            else "以下为浏览器 Reader 提取的摘录，并非完整网页归档：\n\n$body"

    private fun persistBrowserCapture(
        title: String, url: String, body: String?, selectedText: Boolean = false
    ) {
        if (!BrowserUrlPolicy.isNetworkUrl(url)) {
            showMessage("来源网页地址无效，未保存或分享")
            return
        }
        if (!ModulePreferences.isEnabled(this, "notes")) {
            AlertDialog.Builder(this)
                .setTitle("Notes 模块未安装或已停用")
                .setMessage("当前无法保存为 OmniFlow Markdown 文件笔记。" +
                    "可以复制内容或选择第三方笔记 App；这两项都不是已保存回执。")
                .setNegativeButton("取消", null)
                .setNeutralButton("复制内容") { _, _ ->
                    val clip = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clip.setPrimaryClip(ClipData.newPlainText(
                        "OmniFlow 网页摘录",
                        title.take(240) + "\n\n" +
                            browserCaptureText(url, body, selectedText).take(100000)
                    ))
                    showMessage("已复制到剪贴板，未写入 Notes")
                }
                .setPositiveButton("选择其他笔记 App") { _, _ ->
                    confirmExternalNoteShare(title, url, body, selectedText)
                }.show()
            return
        }
        if (contentSaveInFlight) {
            showMessage("已有笔记保存请求正在处理，请等待结果再操作")
            return
        }
        // Retain identity after an uncertain write; a retry of the SAME body
        // never creates a second note. A confirmed success clears the attempt.
        val previous = captureAttempt
        val attempt = if (previous != null &&
            previous.title == title && previous.url == url &&
            previous.body == body && previous.selectedText == selectedText) previous
        else BrowserCaptureAttempt(
            title, url, body, selectedText, UUID.randomUUID().toString(),
            System.currentTimeMillis()
        ).also { captureAttempt = it }
        val worker = contentSaveWorker ?: Executors.newSingleThreadExecutor { job ->
            Thread(job, "omniflow-browser-content-save").apply { isDaemon = true }
        }.also { contentSaveWorker = it }
        contentSaveInFlight = true
        try {
            worker.execute {
                var confirmed = false
                val message = try {
                    val rawText = browserCaptureText(url, body, selectedText)
                    OptionalFeaturePorts.notes(applicationContext).saveUserConfirmed(
                        applicationContext, attempt.itemId, attempt.createdAt, title,
                        rawText, webLink = body == null
                    )
                    confirmed = true
                    "Notes 已确认写入新 Markdown 文件笔记"
                } catch (error: ModulePortFailure) {
                    val prefix = when (error.code) {
                        "MODULE_NOT_INSTALLED", "MODULE_DISABLED" ->
                            "Notes 当前不可用，未保存："
                        "WRITE_UNCERTAIN", "STATE_NOT_SAVED", "PRIMARY_PENDING_CONFLICT" ->
                            "保存结果不确定，请核对同一条笔记后再重试（ID：" +
                                attempt.itemId + "）："
                        else -> "Notes 未确认文件保存："
                    }
                    prefix + error.code.take(90)
                } catch (_: Exception) {
                    "Notes 保存结果未确认，请先核对文件（ID：" + attempt.itemId + "）"
                }
                runOnUiThread {
                    contentSaveInFlight = false
                    if (confirmed && captureAttempt === attempt) captureAttempt = null
                    if (!isFinishing && !isDestroyed) showMessage(message)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            contentSaveInFlight = false
            showMessage("工作区正在关闭，未能启动保存")
        }
    }

    private fun confirmExternalNoteShare(
        title: String, url: String, body: String?, selectedText: Boolean = false
    ) {
        if (!BrowserUrlPolicy.isNetworkUrl(url)) {
            showMessage("来源网页地址无效，未分享")
            return
        }
        val warning = if (!Uri.parse(url).query.isNullOrEmpty())
            "链接含有查询参数，可能包含临时令牌；" else ""
        AlertDialog.Builder(this)
            .setTitle("分享到其他笔记 App？")
            .setMessage("将标题、来源 URL 和" +
                (if (body == null) "来源链接" else if (selectedText) "网页选中文字" else "Reader 正文摘录") +
                "发送给用户选择的应用。" + warning +
                "不会发送 Cookie、Authorization 或私有缓存。" +
                "分享选择器打开不代表对方已接收、创建或持久保存笔记。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择应用") { _, _ ->
                val text = title.take(240) + "\n\n" +
                    browserCaptureText(url, body, selectedText).take(100000)
                try {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                        putExtra(Intent.EXTRA_SUBJECT, title.take(240))
                    }
                    startActivity(Intent.createChooser(send, "选择笔记应用"))
                    showMessage("已打开分享选择器；外部保存状态未知")
                } catch (_: android.content.ActivityNotFoundException) {
                    showMessage("未找到能接收文字的笔记应用")
                } catch (_: SecurityException) {
                    showMessage("系统拒绝分享网页内容")
                }
            }.show()
    }

    private fun showCurrentPageUserScripts(tab: Tab, documentUrl: String) {
        val siteEnabled = userScripts.siteEnabled(documentUrl)
        val rows = userScripts.entries().map { script ->
            val imported = BrowserUserScriptRules.importSource(script.source)
            val issues = imported.compatibilityIssues
            val wouldMatch = BrowserUserScriptRules.applies(
                script.copy(enabled = true),
                documentUrl,
                emptySet()
            )
            val state = when {
                issues.isNotEmpty() -> "不兼容：" + issues.first()
                !script.enabled -> "已关闭"
                !siteEnabled -> "被本站开关禁用"
                !wouldMatch -> "不匹配当前页"
                else -> tab.userScriptResults[script.id] ?: "匹配；等待页面执行"
            }
            script.name.take(80) + " · " + script.runAt + "\n" + state
        }
        val message = if (rows.isEmpty()) "当前没有已安装脚本"
            else rows.joinToString("\n\n")
        AlertDialog.Builder(this)
            .setTitle("本页脚本")
            .setMessage(message.take(5000))
            .setNegativeButton("关闭", null)
            .setPositiveButton(if (siteEnabled) "本站暂停" else "本站启用") { _, _ ->
                val failure = userScripts.setSiteEnabled(documentUrl, !siteEnabled)
                if (failure != null) showMessage(failure) else userScriptsChanged()
            }
            .show()
    }

    /**
     * Explicit user action only. evaluateJavascript returns a JSON-encoded
     * string; never render remote HTML or execute returned page content.
     */
    private fun extractReaderText() {
        val tab = currentTab() ?: return
        val browser = tab.browser ?: return
        val startUrl = browser.url ?: tab.url
        if (!BrowserUrlPolicy.isNetworkUrl(startUrl)) {
            showMessage("请先打开网页后再提取正文")
            return
        }
        val request = ++readerRequestId
        showMessage("正在提取正文与对话内容…")
        browser.evaluateJavascript(BrowserContentScripts.extractReaderText) { raw ->
            if (isFinishing || isDestroyed || readerRequestId != request ||
                currentTab() !== tab || browser.url != startUrl) return@evaluateJavascript
            try {
                // WebView JSON-encodes the JavaScript string return value.
                val payload = JSONTokener(raw).nextValue() as? String
                    ?: throw IllegalArgumentException("网页未返回可识别文本")
                val json = JSONObject(payload)
                val error = json.optString("error")
                if (error.isNotBlank()) {
                    showMessage(error.take(160))
                    return@evaluateJavascript
                }
                val text = json.optString("text").take(100000)
                if (text.length < 40) {
                    showMessage("当前页面没有足够的正文内容")
                    return@evaluateJavascript
                }
                val title = json.optString("title").ifBlank { tab.title }.take(300)
                presentReader(title, text)
            } catch (error: Exception) {
                showMessage("阅读模式不可用：" + (error.message ?: "网页返回格式无效"))
            }
        }
    }

    private fun presentReader(title: String, plainText: String) {
        dismissReader()
        val panel = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(251, 249, 242))
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(30))
        }
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        menu.addView(chromeButton("返回网页") { dismissReader() },
            LinearLayout.LayoutParams(0, dp(48), 2f))
        val body = TextView(this).apply {
            text = plainText
            textSize = readerFontSp
            setTextColor(Color.rgb(42, 42, 37))
            setTextIsSelectable(true)
            setLineSpacing(dp(5).toFloat(), 1.13f)
        }
        menu.addView(chromeButton("A−") {
            readerFontSp = (readerFontSp - 2f).coerceAtLeast(12f)
            body.textSize = readerFontSp
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        menu.addView(chromeButton("A+") {
            readerFontSp = (readerFontSp + 2f).coerceAtMost(32f)
            body.textSize = readerFontSp
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        menu.addView(chromeButton("复制") {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText("OmniFlow 提取正文", plainText)
            )
            Toast.makeText(this, "正文已复制", Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        val readerTab = currentTab()
        val readerWebView = readerTab?.browser
        val readerUrl = readerWebView?.url ?: readerTab?.url
        val readerGeneration = readerTab?.navigationGeneration
        menu.addView(chromeButton("保存") {
            if (readerTab == null || readerWebView == null ||
                readerUrl == null || !BrowserUrlPolicy.isNetworkUrl(readerUrl)) {
                showMessage("当前 Reader 页面没有可保存的来源链接")
            } else showCapturePreview(title, readerUrl, plainText) {
                readerPanel === panel && currentTab() === readerTab &&
                    readerTab.browser === readerWebView &&
                    readerTab.navigationGeneration == readerGeneration &&
                    readerWebView.url == readerUrl &&
                    !isFinishing && !isDestroyed
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        content.addView(menu)
        content.addView(TextView(this).apply {
            text = title
            textSize = 22f
            setTextColor(Color.rgb(23, 72, 71))
            setPadding(0, dp(16), 0, dp(16))
        })
        content.addView(body)
        panel.addView(content)
        webContainer.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        readerPanel = panel
        status.visibility = View.GONE
    }

    private fun dismissReader() {
        readerRequestId++
        val panel = readerPanel ?: return
        if (this::webContainer.isInitialized) webContainer.removeView(panel)
        readerPanel = null
    }

    private fun showHistory() {
        val entries = history.list()
        if (entries.isEmpty()) {
            showMessage("尚无浏览历史")
            return
        }
        val labels = entries.take(40).map { it.title.take(55) + "\n" + it.url.take(100) }
            .toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("浏览历史（最近 40 条）")
            .setItems(labels) { _, position ->
                browserUi.closeSearch()
                dismissReader()
                currentBrowser()?.loadUrl(entries[position].url)
            }
            .setNeutralButton("清空历史") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("清空全部浏览历史？")
                    .setMessage("只删除 OmniFlow 的浏览历史列表，不清除浏览器 Cookie。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空") { _, _ ->
                        history.clear()
                        showMessage("浏览历史已清空")
                    }.show()
            }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun requestDownload(
        rawUrl: String?, userAgent: String?, contentDisposition: String?, mime: String?
    ) {
        val normalized = BrowserUrlPolicy.normalize(rawUrl)
        if (normalized == null || normalized == BrowserUrlPolicy.BLANK) {
            showMessage("拒绝下载非 HTTP/HTTPS 链接")
            return
        }
        val suggested = URLUtil.guessFileName(normalized, contentDisposition, mime)
        val fileName = suggested.filter { it.isLetterOrDigit() || it in ".-_ ()" }
            .trim('.', ' ').take(96).ifEmpty { "download" }
        val host = Uri.parse(normalized).host ?: "网站"
        AlertDialog.Builder(this)
            .setTitle("下载文件？")
            .setMessage("来源：" + host + "\n文件：" + fileName +
                "\n下载将由 Android 系统管理。需要登录的文件可能下载失败。")
            .setNegativeButton("取消", null)
            .setPositiveButton("下载") { _, _ ->
                try {
                    val request = DownloadManager.Request(Uri.parse(normalized))
                        .setTitle(fileName)
                        .setDescription("OmniFlow 浏览器")
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                    val safeMime = mime?.takeIf {
                        it.length in 1..120 && it.matches(
                            Regex("[A-Za-z0-9!#&^_.+-]+/[A-Za-z0-9!#&^_.+-]+")
                        )
                    }
                    if (safeMime != null) request.setMimeType(safeMime)
                    val safeUserAgent = userAgent?.takeIf {
                        it.length in 1..384 &&
                            it.none { char -> char.code < 32 || char.code == 127 }
                    }
                    if (safeUserAgent != null) request.addRequestHeader(
                        "User-Agent", safeUserAgent
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        request.setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS, fileName)
                    } else {
                        request.setDestinationInExternalFilesDir(
                            this, Environment.DIRECTORY_DOWNLOADS, fileName)
                    }
                    val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                    manager.enqueue(request)
                    Toast.makeText(this, "已交给系统下载管理器", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    // Exception text may contain signed URLs or server data.
                    showMessage("系统下载任务创建失败；请检查权限与下载目录")
                }
            }.show()
    }

    private fun leaveFullscreen() {
        val view = fullScreenView ?: return
        root.removeView(view)
        fullScreenView = null
        browserUi.visibility = View.VISIBLE
        mainLayout.visibility = View.VISIBLE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val callback = fullScreenCallback
        fullScreenCallback = null
        callback?.onCustomViewHidden()
    }

    private fun warnIfCleartext(url: String) {
        if (url.startsWith("http://", ignoreCase = true)) {
            showMessage("HTTP 未加密连接，请勿在此网页输入密码或敏感信息。")
        }
    }

    private fun showMessage(message: String) {
        if (this::browserUi.isInitialized) browserUi.showNotice(message)
        status.text = message
        status.visibility = View.VISIBLE
    }
}
