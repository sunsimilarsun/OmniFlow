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
import dev.omniflow.browser.BuildConfig
import dev.omniflow.browser.R

/** Standalone extraction of the existing native browser, with no host runtime. */
class BrowserActivity : Activity() {
    companion object {
        const val EXTRA_URL = "omniflow.browserUrl"
        const val EXTRA_OPEN_READER = "omniflow.browser.openReader"
        private const val STATE_URLS = "omniflow.browser.tabs"
        private const val STATE_TITLES = "omniflow.browser.titles"
        private const val STATE_ACTIVE = "omniflow.browser.active"
        private const val STATE_SESSION_PAUSED = "omniflow.browser.sessionPaused"
        private const val STATE_RECOVERY_OPEN = "omniflow.browser.recoveryOpen"
        private const val STATE_RENDERER_FAILURES = "omniflow.browser.rendererFailures"
        private const val MAX_TABS = 8
        private const val MEDIA_PLAYER_REQUEST = 5201
        private const val MEDIA_TRIAL_REQUEST = 5203
        private const val MEDIA_LIBRARY_REQUEST = 5202
        private const val PICK_USER_SCRIPT = 5214
        private const val EXPORT_USER_SCRIPT = 5215
        private const val STATE_PENDING_EXPORT_ID = "omniflow.b08.pendingExportId"
        private const val STATE_PENDING_EXPORT_HASH = "omniflow.b08.pendingExportHash"
        // A slow document provider must not block UI or spawn another worker on each rotation.
        private val scriptDocumentWorker by lazy {
            java.util.concurrent.ThreadPoolExecutor(0, 1, 15L,
                java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue<Runnable>(),
                { task -> Thread(task, "browser-script-document").apply { isDaemon = true } },
                java.util.concurrent.ThreadPoolExecutor.AbortPolicy())
        }
    }

    private data class DocumentSnapshot(val url: String, val context: String, val epoch: Long)
    private data class IncomingRequest(val result: BrowserIncomingPolicy.Result, val openReader: Boolean)
    private data class Tab(
        @Volatile var url: String,
        var title: String = "",
        @Volatile var browser: WebView? = null,
        var loadFailed: Boolean = false,
        var rendererFailed: Boolean = false,
        val blockedCount: AtomicInteger = AtomicInteger(),
        val sniffer: MediaSniffer = MediaSniffer(),
        val playbackContexts: BrowserPlaybackContext.Store = BrowserPlaybackContext.Store(),
        val frameSources: BrowserMediaFrameSources = BrowserMediaFrameSources(),
        val pageLinks: BrowserMediaPageLinks = BrowserMediaPageLinks(),
        val mainMediaNavigation: BrowserMainMediaNavigation = BrowserMainMediaNavigation(),
        val domScanGate: BrowserDomScanGate = BrowserDomScanGate(),
        val frameScanScheduled: java.util.concurrent.atomic.AtomicLong = java.util.concurrent.atomic.AtomicLong(-1L),
        var nextFrameScanAt: Long = 0L,
        var blobFollowupStarted: Boolean = false,
        var allowMediaResourceHistory: Boolean = true,
        @Volatile var navigationGeneration: Long = 0L,
        @Volatile var document: DocumentSnapshot = DocumentSnapshot(url, UUID.randomUUID().toString(), 0L),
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
    private lateinit var preferences: BrowserPreferences
    private lateinit var sessionStore: BrowserSessionStore
    private lateinit var homePanel: BrowserHomePanel
    private var sessionWritesPaused = false
    private var sessionClosed = false
    private var sessionFailureShown = false
    private var sessionSaveTask: Runnable? = null
    private var lastRestoreEnabled = true
    private var sessionRecoveryDialog: AlertDialog? = null
    private var recoveryIncomingRequest: IncomingRequest? = null
    private var browserQueryGeneration = 0
    private var browserSearchWorker: ExecutorService? = null
    private val browserSearchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var browserSearchTask: Runnable? = null
    private val mediaUiQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val noFooterBounds = android.graphics.Rect()
    @Volatile private var observedActiveTab: Tab? = null
    private var taskLabel = ""
    private lateinit var history: BrowserHistoryStore
    private lateinit var sitePreferences: BrowserSitePreferences
    private lateinit var userScripts: BrowserUserScriptStore
    private var userScriptManagerDialog: AlertDialog? = null
    private var pendingUserScriptExportId: String? = null
    private var pendingUserScriptExportHash: String? = null
    private var userScriptFetchWorker: ExecutorService? = null
    private var userScriptFetchTask: java.util.concurrent.Future<*>? = null
    private var userScriptFetchGeneration = 0L
    private var scriptDocumentTask: java.util.concurrent.Future<*>? = null
    private var scriptDocumentGeneration = 0L
    private lateinit var subscriptions: BrowserSubscriptionManager
    private var subscriptionLease: AutoCloseable? = null
    private var filterGeneration: Long = 0L
    private var mediaProbing = false
    private val mediaAutoVerifier by lazy { BrowserMediaAutoVerifier(java.util.concurrent.Executor { runOnUiThread(it) }) }
    private var mediaPanel: BrowserMediaPanel? = null
    private var mediaPanelTab: Tab? = null
    private var mediaPanelGeneration = -1L
    // Manual retries share the same limited network verifier as automatic discovery.
    private var mediaProbeWorkers: ExecutorService? = null
    private var manualProbeCancellation: MediaProbeVerifier.Cancellation? = null
    private var manualProbeGeneration = 0L
    private val mediaSaveVerifier by lazy { MediaProbeVerifier.forSaving() }
    private class PendingMediaSave(val tab: Tab, val candidate: MediaSniffer.Candidate, val operation: String)
    private var pendingMediaSave: PendingMediaSave? = null
    private var mediaSaveProgress: AlertDialog? = null
    private var readerPanel: View? = null
    private val readerExport = BrowserReaderExport(this, ::showMessage, ::saveReaderClip)
    private var readerRequestId = 0
    private var pendingExplicitReader = false
    private var readerFontSp = 18f
    private lateinit var siteAccess: BrowserSiteAccess
    @Volatile private var sniffingEnabled = true
    @Volatile private var resumed = false
    private var stopped = true
    private var domAssistEnabled = false
    private var domObservation: Runnable? = null
    private var lateMediaObservation: Runnable? = null
    private var lateMediaTab: Tab? = null
    private var lateMediaDeadline = 0L
    private var pendingFileCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingFileTab: Tab? = null
    private var pendingFileGeneration = 0L
    private var pendingFileRequestCode: Int? = null
    private var fileRequestSequence = 5500
    private var pendingMediaRequestId: String? = null
    private var pendingTrialRequestId: String? = null
    private var pendingTrialOperation: String = "play"
    private var trialSelectionDialog: AlertDialog? = null
    private var pendingLibraryRequestId: String? = null
    private var fullScreenView: View? = null
    private var fullScreenTab: Tab? = null
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(244, 249, 248)
        window.navigationBarColor = Color.rgb(244, 249, 248)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        sniffingEnabled = getPreferences(MODE_PRIVATE).getBoolean("mediaDiscovery", true)
        if (BuildConfig.DEBUG && runCatching { intent.hasExtra("omniflow.browser.test.sniffing") }.getOrDefault(false)) {
            sniffingEnabled = runCatching { intent.getBooleanExtra("omniflow.browser.test.sniffing", true) }.getOrDefault(true)
        }
        domAssistEnabled = getPreferences(MODE_PRIVATE).getBoolean("mediaDomAssist", false)
        pendingMediaRequestId = savedInstanceState?.getString("browser.pendingMediaRequest")
        pendingTrialRequestId = savedInstanceState?.getString("browser.pendingTrialRequest")
        pendingTrialOperation = savedInstanceState?.getString("browser.pendingTrialOperation").takeIf { it == "save" } ?: "play"
        pendingLibraryRequestId = savedInstanceState?.getString("browser.pendingLibraryRequest")
        fileRequestSequence = savedInstanceState?.getInt("browser.fileRequestSequence", 5500) ?: 5500
        siteAccess = BrowserSiteAccess(this) { if (stopped) null else currentBrowser()?.url }
        history = BrowserHistoryStore(this)
        sitePreferences = BrowserSitePreferences(this)
        userScripts = BrowserUserScriptStore(this)
        pendingUserScriptExportId = savedInstanceState?.getString(STATE_PENDING_EXPORT_ID)
        pendingUserScriptExportHash = savedInstanceState?.getString(STATE_PENDING_EXPORT_HASH)
        subscriptions = BrowserSubscriptionManager.get(this)
        filterGeneration = subscriptions.snapshotGeneration()
        preferences = BrowserPreferences(this)
        sessionStore = BrowserSessionStore(this)
        lastRestoreEnabled = preferences.restoreSession
        val savedSession = if (preferences.restoreSession) sessionStore.load() else null
        sessionWritesPaused = savedInstanceState?.getBoolean(STATE_SESSION_PAUSED, false) == true ||
            (preferences.restoreSession && sessionStore.loadError != null)
        buildChrome()

        val restoredUrls = savedInstanceState?.getStringArrayList(STATE_URLS)
        val restoredTitles = savedInstanceState?.getStringArrayList(STATE_TITLES)
        val rendererFailures = savedInstanceState?.getBooleanArray(STATE_RENDERER_FAILURES)
        if (!restoredUrls.isNullOrEmpty()) {
            for ((index, url) in restoredUrls.take(MAX_TABS).withIndex()) {
                val normalized = BrowserUrlPolicy.normalize(url) ?: BrowserUrlPolicy.BLANK
                tabs.add(Tab(normalized, restoredTitles?.getOrNull(index).orEmpty().take(300),
                    rendererFailed = rendererFailures?.getOrNull(index) == true))
            }
            active = (savedInstanceState.getInt(STATE_ACTIVE, 0)).coerceIn(0, tabs.lastIndex)
            activate(active)
        } else if (savedSession != null && !savedSession.wasActive) {
            restoreSession(savedSession)
            handleIncomingIntent(intent, replaceInitial = false)
        } else {
            sessionWritesPaused = sessionWritesPaused || savedSession?.wasActive == true
            addTab(if (hasIncomingRequest(intent) || sessionWritesPaused) BrowserUrlPolicy.BLANK else preferences.homepageUrl)
            if (!sessionWritesPaused) handleIncomingIntent(intent, replaceInitial = true)
        }
        if (sessionWritesPaused && (savedInstanceState == null || savedInstanceState.getBoolean(STATE_RECOVERY_OPEN))) {
            val pending = if (savedInstanceState == null) readIncomingRequest(intent)
                else if (savedInstanceState.getBoolean("browser.recoveryHasInput")) IncomingRequest(
                    BrowserIncomingPolicy.Result(savedInstanceState.getString("browser.recoveryUrl"),
                        savedInstanceState.getString("browser.recoveryText"), savedInstanceState.getString("browser.recoveryError")),
                    savedInstanceState.getBoolean("browser.recoveryReader")) else null
            showSessionRecovery(savedSession, pending)
        }
        refreshBrowserAppearance()
    }

    override fun onNewIntent(incoming: Intent) {
        super.onNewIntent(incoming)
        setIntent(incoming)
        if (incoming.action == Intent.ACTION_MAIN) return
        if (sessionRecoveryDialog?.isShowing == true) {
            recoveryIncomingRequest = readIncomingRequest(incoming)
            return
        }
        handleIncomingIntent(incoming, replaceInitial = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_URLS,
            ArrayList(tabs.map { BrowserUrlPolicy.normalize(it.browser?.url ?: it.url) ?: BrowserUrlPolicy.BLANK }))
        outState.putStringArrayList(STATE_TITLES, ArrayList(tabs.map { it.title.take(300) }))
        outState.putBooleanArray(STATE_RENDERER_FAILURES, tabs.map { it.rendererFailed }.toBooleanArray())
        outState.putInt(STATE_ACTIVE, active)
        outState.putBoolean(STATE_SESSION_PAUSED, sessionWritesPaused)
        outState.putBoolean(STATE_RECOVERY_OPEN, sessionRecoveryDialog?.isShowing == true)
        recoveryIncomingRequest?.let { request ->
            // Persist only our bounded parsed input, never arbitrary Intent extras.
            outState.putBoolean("browser.recoveryHasInput", true)
            outState.putString("browser.recoveryUrl", request.result.url)
            outState.putString("browser.recoveryText", request.result.searchText)
            outState.putString("browser.recoveryError", request.result.error)
            outState.putBoolean("browser.recoveryReader", request.openReader)
        }
        outState.putString(STATE_PENDING_EXPORT_ID, pendingUserScriptExportId)
        outState.putString(STATE_PENDING_EXPORT_HASH, pendingUserScriptExportHash)
        outState.putString("browser.pendingMediaRequest", pendingMediaRequestId)
        outState.putString("browser.pendingTrialRequest", pendingTrialRequestId)
        outState.putString("browser.pendingTrialOperation", pendingTrialOperation)
        outState.putString("browser.pendingLibraryRequest", pendingLibraryRequestId)
        outState.putInt("browser.fileRequestSequence", fileRequestSequence)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart(); stopped = false
        markSessionActive(true)
        if (this::subscriptions.isInitialized) subscriptionLease = subscriptions.attachScreen()
    }

    override fun onStop() {
        stopped = true
        saveSessionNow()
        markSessionActive(false)
        subscriptionLease?.close(); subscriptionLease = null
        if (this::siteAccess.isInitialized) siteAccess.cancelPending()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        currentBrowser()?.onResume()
        refreshBrowserAppearance()
        if (sniffingEnabled) scheduleDomObservation()
        scanMediaAutomatically()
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
        resumed = false
        mediaAutoVerifier.pause()
        cancelManualProbes()
        stopDomObservation()
        stopLateMediaObservation()
        dismissTrialSelection()
        tabs.forEach { it.domScanGate.invalidate() }
        currentBrowser()?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        observedActiveTab = null
        subscriptionLease?.close(); subscriptionLease = null
        resumed = false
        stopDomObservation()
        stopLateMediaObservation()
        dismissTrialSelection()
        if (this::siteAccess.isInitialized) siteAccess.cancelPending()
        cancelFileSelection()
        browserQueryGeneration++
        browserSearchHandler.removeCallbacksAndMessages(null)
        browserSearchWorker?.shutdownNow()
        sessionSaveTask = null
        sessionRecoveryDialog?.dismiss(); sessionRecoveryDialog = null
        if (this::browserGestures.isInitialized) browserGestures.cancel()
        mediaProbeWorkers?.shutdownNow()
        mediaProbeWorkers = null
        cancelManualProbes()
        mediaAutoVerifier.close()
        dismissMediaPanel()
        dismissReader()
        leaveFullscreen()
        userScriptManagerDialog?.dismiss()
        userScriptManagerDialog = null
        userScriptFetchGeneration++
        userScriptFetchTask?.cancel(true)
        userScriptFetchTask = null
        userScriptFetchWorker?.shutdownNow()
        userScriptFetchWorker = null
        scriptDocumentGeneration++
        scriptDocumentTask?.cancel(true)
        scriptDocumentTask = null
        for (tab in tabs) {
            tab.domScanGate.invalidate()
            tab.browser?.let { browser ->
                clearDocumentStart(tab)
                browser.stopLoading()
                webContainer.removeView(browser)
                browser.destroy()
            }
            tab.browser = null
        }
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
        homePanel = BrowserHomePanel(this, ::openPage, { browserUi.openSearch(false) },
            ::showBookmarkManager, ::showSettings).apply { visibility = View.GONE }
        webContainer.addView(homePanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mainLayout.addView(webContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(mainLayout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        browserUi = BrowserChromePanel(this, ::browserUiCommand, ::submitBrowserSearch,
            ::queryBrowserSuggestions, ::loadBrowserSources)
        address = browserUi.input
        root.addView(browserUi, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        browserGestures = BrowserGestureController(this)
        bookmarks = BrowserBookmarkStore(this)
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            } else view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (this::browserGestures.isInitialized && this::browserUi.isInitialized) {
            val footer = if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) browserUi.footerBounds() else noFooterBounds
            val gesturePage = if (homePanel.visibility == View.VISIBLE) null else currentBrowser()
            val outcome = browserGestures.accept(event, gesturePage, footer,
                fullScreenView == null && readerPanel == null && !browserUi.overlayOpen)
            if (outcome.consume) {
                if (outcome.cancelTouch) {
                    val cancel = android.view.MotionEvent.obtain(event)
                    cancel.action = android.view.MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel); cancel.recycle()
                }
                when (val direction = outcome.direction) {
                    "bar_back" -> browserUiCommand("back")
                    "bar_forward" -> browserUiCommand("forward")
                    "bar_menu" -> browserUi.openMenu()
                    null -> Unit
                    else -> when (val action = browserGestures.settings.action(direction)) {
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
            "refresh" -> reloadCurrentTab()
            "home" -> openPage(preferences.homepageUrl)
            "tabs" -> showTabs()
            "history" -> showHistory()
            "reader" -> { browserUi.closeSearch(); if (readerPanel != null) dismissReader() else extractReaderText() }
            "media" -> { browserUi.closeSearch(); showMediaCandidates() }
            "downloads" -> showDownloads()
            "settings" -> showSettings()
            "subscriptions" -> startActivity(Intent(this, BrowserSubscriptionsActivity::class.java))
            "about" -> showAbout()
            "adblock" -> showCleanupMenu()
            "bookmark" -> showBookmarkActions()
            "gestures" -> showBrowserGestures()
            "share" -> sharePage()
            "site" -> siteAccess.showControls(currentBrowser()?.url, tabs.mapNotNull { it.browser })
            "scripts" -> showUserScriptManager()
            "sniffing" -> showSniffingSettings()
        }
    }

    private fun browserWorker(): ExecutorService = browserSearchWorker ?: Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-browser-search").apply { isDaemon = true }
    }.also { browserSearchWorker = it }

    private fun loadBrowserSources() {
        val defaultEngine = BrowserSearchPolicy.engines.first { it.id == preferences.defaultEngine }
        browserUi.setAutomaticSourceLabel(getString(R.string.browser_default_search_source, defaultEngine.label))
        browserUi.setSources(BrowserSearchPolicy.engines.map { it.id to it.label })
    }

    private fun queryBrowserSuggestions(query: String) {
        val generation = ++browserQueryGeneration
        browserSearchTask?.let { browserSearchHandler.removeCallbacks(it) }
        val task = Runnable {
            browserWorker().execute {
                val outcome = runCatching { history.list().filter { query.isBlank() ||
                    it.title.contains(query, true) || it.url.contains(query, true) }.take(6) }
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != browserQueryGeneration || !browserUi.isSearching) return@runOnUiThread
                    val rows = mutableListOf<Triple<String, String, () -> Unit>>()
                    if (query.isNotBlank()) rows.add(Triple("打开网址或搜索", query) { submitBrowserSearch(query, null) })
                    outcome.getOrDefault(emptyList()).forEach { item -> rows.add(Triple(item.title, item.url) {
                        browserUi.closeSearch(); address.setText(item.url); navigateTyped()
                    }) }
                    browserUi.replaceSuggestions(rows)
                }
            }
        }
        browserSearchTask = task
        browserSearchHandler.postDelayed(task, 180)
    }

    private fun submitBrowserSearch(raw: String, engineId: String?) {
        if (raw.length > BrowserUrlPolicy.MAX_URL_LENGTH) {
            showMessage("输入超过 16,384 字符，请缩短后重试；原输入已保留")
            return
        }
        val url = BrowserSearchPolicy.resolve(raw, engineId, preferences.defaultEngine)
        if (url == null) { showMessage("请输入网页地址或关键词；不支持的协议已阻止"); return }
        if (url.length > BrowserUrlPolicy.MAX_URL_LENGTH) {
            showMessage("搜索文字编码后超过网址长度上限，请缩短关键词；原输入已保留")
            return
        }
        browserUi.closeSearch(); address.setText(url); navigateTyped()
    }

    private fun hasIncomingRequest(value: Intent?): Boolean = runCatching {
        value?.action in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND) || value?.hasExtra(EXTRA_URL) == true
    }.getOrDefault(false)

    private fun handleIncomingIntent(value: Intent?, replaceInitial: Boolean) {
        handleIncomingRequest(readIncomingRequest(value), replaceInitial)
    }

    private fun readIncomingRequest(value: Intent?): IncomingRequest? {
        if (!hasIncomingRequest(value)) return null
        val raw = runCatching { when (value?.action) {
            Intent.ACTION_VIEW -> value.dataString
            Intent.ACTION_SEND -> value.getStringExtra(Intent.EXTRA_TEXT)
            else -> value?.getStringExtra(EXTRA_URL)
        } }.getOrNull()
        return IncomingRequest(BrowserIncomingPolicy.parse(raw),
            runCatching { value?.getBooleanExtra(EXTRA_OPEN_READER, false) == true }.getOrDefault(false))
    }

    private fun handleIncomingRequest(request: IncomingRequest?, replaceInitial: Boolean) {
        request ?: return
        val result = request.result
        if (result.url != null) {
            pendingExplicitReader = request.openReader
            if (replaceInitial) openPage(result.url) else openIncomingTab(result.url)
        } else {
            pendingExplicitReader = false
            browserUi.openSearch(false)
            address.setText(result.searchText.orEmpty())
            address.setSelection(address.text.length)
            if (result.error != null) showMessage(result.error)
            else showMessage("已填入分享文字，确认后搜索")
        }
    }

    private fun openIncomingTab(url: String) {
        if (tabs.size < MAX_TABS) { addTab(url); return }
        AlertDialog.Builder(this).setTitle("标签已达上限")
            .setMessage("已打开 8 个标签。可在当前标签打开此链接，或先关闭其他标签。")
            .setPositiveButton("在当前标签打开") { _, _ -> openPage(url) }
            .setNegativeButton("取消") { _, _ -> pendingExplicitReader = false }
            .setNeutralButton("管理标签") { _, _ ->
                pendingExplicitReader = false
                browserUi.openSearch(false); address.setText(url); showTabs()
            }.setOnCancelListener { pendingExplicitReader = false }.show()
    }

    private fun openPage(url: String) {
        browserUi.closeSearch()
        address.setText(url)
        navigateTyped()
    }

    private fun showBookmarkActions() {
        val page = currentTab()?.url.orEmpty()
        val pageTitle = currentTab()?.title.orEmpty()
        AlertDialog.Builder(this).setTitle("网页收藏")
            .setItems(arrayOf("收藏／取消收藏当前页", "管理收藏")) { _, index ->
                try {
                    if (index == 0) {
                        if (!BrowserUrlPolicy.isNetworkUrl(page)) {
                            showMessage("请先打开 HTTP/HTTPS 网页，再收藏当前页")
                        } else {
                            showMessage(if (bookmarks.toggle(page, pageTitle)) "已收藏当前网页" else "已取消收藏")
                            refreshHome()
                        }
                    } else {
                        showBookmarkManager()
                    }
                } catch (error: Exception) { showMessage(error.message ?: "收藏操作未完成；原记录未清空。") }
            }.setNegativeButton("关闭", null).show()
    }

    private fun showBookmarkManager() {
        BrowserBookmarkManager(this, bookmarks, ::openPage, ::refreshHome).show()
    }

    private fun showSettings() {
        browserUi.closeSearch()
        BrowserSettingsPanel(this, preferences, ::browserUiCommand) {
            if (lastRestoreEnabled && !preferences.restoreSession) {
                sessionStore.clear()
                sessionWritesPaused = false
            }
            lastRestoreEnabled = preferences.restoreSession
            if (!preferences.mediaAutoVerify) {
                mediaAutoVerifier.pause(); stopLateMediaObservation()
            } else scanMediaAutomatically()
            refreshMediaPanel()
            refreshBrowserAppearance()
            if (preferences.restoreSession) { saveSessionNow(); markSessionActive(!stopped) }
        }.show()
    }

    private fun refreshBrowserAppearance() {
        if (!this::browserUi.isInitialized) return
        val palette = OmniPalette.current(this)
        root.setBackgroundColor(palette.screen)
        status.setBackgroundColor(palette.wash); status.setTextColor(palette.text)
        window.statusBarColor = palette.screen
        window.navigationBarColor = palette.screen
        if (fullScreenView == null) window.decorView.systemUiVisibility = if (palette.dark) 0 else {
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        }
        browserUi.refreshPalette()
        loadBrowserSources()
        refreshHome()
    }

    private fun refreshHome() {
        if (!this::homePanel.isInitialized || !this::bookmarks.isInitialized) return
        val showingHome = currentTab()?.url == BrowserUrlPolicy.BLANK && readerPanel == null
        homePanel.visibility = if (showingHome) View.VISIBLE else View.GONE
        if (!showingHome) return
        val saved = runCatching { bookmarks.list() }
        val recent = if (preferences.showRecent) history.list().take(6) else emptyList()
        homePanel.render(saved.getOrDefault(emptyList()).filter { it.pinned }
            .map { BrowserHomePanel.Item(it.title, it.url) },
            recent.map { BrowserHomePanel.Item(it.title, it.url) }, preferences.showRecent)
        homePanel.bringToFront()
        browserUi.revealChrome()
        if (saved.isFailure) showMessage("收藏暂不可读，首页未展示固定收藏；原数据保留")
        else if (preferences.showRecent && history.loadError != null) showMessage(history.loadError!!)
    }

    private fun showDownloads() {
        AlertDialog.Builder(this).setTitle("下载")
            .setItems(arrayOf("普通文件 · 系统下载管理器", "媒体任务 · OmniFlow Media")) { _, choice ->
                if (choice == 1) openMediaLibrary()
                else try { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }
                catch (_: RuntimeException) {
                    showMessage("系统未提供下载列表入口，请在系统文件管理器的下载目录查看")
                }
            }.setNegativeButton("关闭", null).show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this).setTitle("关于 OmniFlow Browser")
            .setMessage(getString(R.string.browser_about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) +
                "\n独立浏览器，使用系统 WebView。\n普通文件由系统管理，媒体任务由 Media 管理。\n" +
                "会话只恢复标签网址，不保存页面表单、滚动位置或完整前进后退记录。")
            .setPositiveButton("知道了", null).show()
    }

    private fun scheduleSessionSave() {
        if (sessionWritesPaused || sessionClosed || !preferences.restoreSession) return
        sessionSaveTask?.let(browserSearchHandler::removeCallbacks)
        sessionSaveTask = Runnable { sessionSaveTask = null; saveSessionNow() }.also {
            browserSearchHandler.postDelayed(it, 250)
        }
    }

    private fun saveSessionNow() {
        sessionSaveTask?.let(browserSearchHandler::removeCallbacks); sessionSaveTask = null
        if (sessionWritesPaused || sessionClosed || !preferences.restoreSession || active !in tabs.indices) return
        runCatching { sessionStore.save(tabs.map { BrowserSessionStore.Tab(it.url, it.title) }, active) }
            .onFailure { sessionFailure(it) }
    }

    private fun markSessionActive(value: Boolean) {
        if (sessionWritesPaused || sessionClosed || !preferences.restoreSession) return
        runCatching { sessionStore.markActive(value || tabs.any { it.rendererFailed }) }.onFailure { sessionFailure(it) }
    }

    private fun sessionFailure(error: Throwable) {
        if (!sessionFailureShown) {
            sessionFailureShown = true
            showMessage(error.message ?: "会话保存失败，原记录保留")
        }
    }

    private fun restoreSession(snapshot: BrowserSessionStore.Snapshot) {
        for (tab in tabs) {
            tab.domScanGate.invalidate()
            tab.browser?.let { web ->
                tab.browser = null
                clearDocumentStart(tab); web.stopLoading(); webContainer.removeView(web); web.destroy()
            }
        }
        tabs.clear()
        snapshot.tabs.forEach { tabs.add(Tab(it.url, it.title)) }
        active = -1
        activate(snapshot.activeIndex)
    }

    private fun showSessionRecovery(snapshot: BrowserSessionStore.Snapshot?, pending: IncomingRequest?) {
        recoveryIncomingRequest = pending
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (snapshot != null) "恢复上次标签？" else "上次会话暂不可读")
            .setMessage(if (snapshot != null) "上次会话或网页渲染未正常结束。恢复会重新加载当前标签，其他标签在切换时加载。"
                else "原会话记录已保留，暂不覆盖。可以继续浏览，或明确清除旧记录并重新保存会话。")
            .setPositiveButton(if (snapshot != null) "恢复标签" else "清除并重新保存") { _, _ ->
                val incoming = recoveryIncomingRequest
                recoveryIncomingRequest = null; sessionRecoveryDialog = null
                if (snapshot != null) {
                    sessionWritesPaused = false
                    restoreSession(snapshot)
                } else { sessionStore.clear(); sessionWritesPaused = false }
                handleIncomingRequest(incoming, replaceInitial = snapshot == null)
                saveSessionNow(); markSessionActive(!stopped)
            }
            .setNegativeButton(if (snapshot != null) "开始新会话" else "保留原记录") { _, _ ->
                val incoming = recoveryIncomingRequest
                recoveryIncomingRequest = null; sessionRecoveryDialog = null
                if (snapshot != null) {
                    sessionStore.clear(); sessionWritesPaused = false
                    openPage(preferences.homepageUrl)
                }
                handleIncomingRequest(incoming, replaceInitial = true)
                saveSessionNow(); markSessionActive(!stopped)
            }.setCancelable(false).create()
        sessionRecoveryDialog = dialog
        dialog.show()
    }

    private fun showBrowserGestures() {
        val value = browserGestures.settings
        val codes = BrowserGestureSettings.actions.toList()
        val names = mapOf("refresh" to "刷新", "prev" to "历史后退", "next" to "历史前进",
            "search" to "搜索与全部操作", "reader" to "阅读模式", "media" to "媒体嗅探", "tabs" to "标签页", "none" to "无操作")
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(8)) }
        form.addView(TextView(this).apply {
            setText(R.string.browser_message_gesture_scope)
            textSize = 13f
            setPadding(0, dp(8), 0, dp(12))
        })
        val selectors = listOf("下滑 · 网页顶部" to value.down, "右滑 · 左内缘" to value.right,
            "左滑 · 右内缘" to value.left).map { (label, selected) ->
            form.addView(TextView(this).apply { text = label; textSize = 13f })
            Spinner(this).apply {
                adapter = ArrayAdapter(this@BrowserActivity, android.R.layout.simple_spinner_dropdown_item, codes.map { names[it]!! })
                setSelection(codes.indexOf(selected)); form.addView(this)
            }
        }
        val distance = SeekBar(this).apply { max = 65; progress = value.distanceDp - 45 }
        val edge = SeekBar(this).apply { max = 50; progress = value.edgeDp - 60 }
        form.addView(TextView(this).apply { setText(R.string.browser_message_gesture_distance) }); form.addView(distance)
        form.addView(TextView(this).apply { setText(R.string.browser_message_gesture_edge) }); form.addView(edge)
        val scroll = ScrollView(this).apply { addView(form) }
        AlertDialog.Builder(this).setTitle("手势设置").setView(scroll)
            .setPositiveButton("保存") { _, _ -> browserGestures.save(BrowserGestureSettings(distance.progress + 45,
                edge.progress + 60, codes[selectors[0].selectedItemPosition], codes[selectors[1].selectedItemPosition],
                codes[selectors[2].selectedItemPosition], value.up)) }
            .setNeutralButton("恢复默认") { _, _ -> browserGestures.save(BrowserGestureSettings()) }
            .setNegativeButton("取消", null).show()
    }

    private fun currentTab(): Tab? = tabs.getOrNull(active)
    private fun currentBrowser(): WebView? = currentTab()?.browser

    private fun addTab(rawUrl: String?, showInvalid: Boolean = false) {
        val normalized = BrowserUrlPolicy.normalize(rawUrl ?: preferences.homepageUrl)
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
        mediaAutoVerifier.pause()
        cancelManualProbes()
        dismissMediaPanel()
        stopLateMediaObservation()
        dismissTrialSelection()
        currentTab()?.domScanGate?.invalidate()
        if (this::browserUi.isInitialized && browserUi.isSearching) browserUi.closeSearch()
        dismissReader()
        leaveFullscreen()
        siteAccess.cancelPending()
        cancelFileSelection()
        if (active in tabs.indices) tabs[active].browser?.onPause()
        active = index
        observedActiveTab = tabs[active]
        tabs.forEachIndexed { position, tab ->
            tab.browser?.visibility = if (position == active) View.VISIBLE else View.GONE
        }
        val tab = tabs[active]
        if (tab.browser == null && !tab.rendererFailed) createWebView(tab)
        tab.browser?.apply {
            visibility = View.VISIBLE
            onResume()
        }
        if (!browserUi.isSearching) address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
        status.visibility = View.GONE
        warnIfCleartext(tab.url)
        updateChrome()
        if (tab.rendererFailed && tab.browser == null) showMessage("此网页的渲染进程曾异常退出，已暂停自动恢复；点击刷新后重试")
        scheduleSessionSave()
        scheduleDomObservation()
        scanMediaAutomatically()
    }

    private fun reloadCurrentTab() {
        val tab = currentTab() ?: return
        if (tab.url == BrowserUrlPolicy.BLANK && tab.browser != null) { refreshHome(); return }
        tab.rendererFailed = false
        if (tab.browser == null) activate(active) else tab.browser?.reload()
    }

    // Arbitrary HTTPS/HTTP browsing requires page JavaScript. File/content access,
    // mixed content and automatic windows remain disabled; no native JS bridge exists.
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun enablePageJavaScript(settings: WebSettings) {
        settings.javaScriptEnabled = true
    }

    private fun createWebView(tab: Tab) {
        val browser = WebView(this)
        browser.setOnScrollChangeListener { _, _, scrollY, _, oldY ->
            if (tab.browser === browser && currentTab() === tab && fullScreenView == null && readerPanel == null) {
                browserUi.onScroll(scrollY - oldY, !browser.canScrollVertically(-1))
            }
        }
        tab.browser = browser
        browser.visibility = View.GONE
        CookieManager.getInstance().setAcceptThirdPartyCookies(browser, false)
        browser.settings.apply {
            enablePageJavaScript(this)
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
                if (tab.browser !== view) return null // A destroyed renderer cannot repopulate its replacement tab.
                val document = tab.document
                if (tab.browser !== view) return null // Pair the captured document with its still-current owner.
                val documentUrl = document.url
                val observedGeneration = document.epoch
                val documentContext = document.context
                val requestUrl = request.url.toString()
                val accept = request.requestHeaders.entries.firstOrNull {
                    it.key.equals("accept", ignoreCase = true)
                }?.value
                fun recordCandidate() {
                    if (!sniffingEnabled) return
                    val ref = request.requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                    val recognized = MediaSniffer.detectKind(requestUrl) != null ||
                        MediaSniffer.kindFromAccept(accept) != null
                    val potential = MediaProbePolicy.couldContainMedia(
                        requestUrl, request.method, request.isForMainFrame
                    )
                    val sourceDocument = tab.frameSources.resolve(ref, observedGeneration)
                    if (sourceDocument != null)
                        tab.sniffer.observeRequestMethod(requestUrl, request.method, observedGeneration)
                    if (!recognized && !potential) return
                    val contextIdentity = documentContext + ":" + MediaRequestContext.identity(request.requestHeaders)
                    val observedHeaders = if (request.requestHeaders.keys.any { it.equals("User-Agent", true) })
                        request.requestHeaders else request.requestHeaders + ("User-Agent" to mediaUserAgent)
                    val observation = BrowserMediaFrameSources.Observation(requestUrl, request.method,
                        accept, observedHeaders, contextIdentity,
                        observedGeneration, request.isForMainFrame)
                    if (request.isForMainFrame && MediaSniffer.detectKind(requestUrl) != null) {
                        val changed = tab.mainMediaNavigation.observeChange(observation, sourceDocument)
                        changed?.resolved?.let {
                            observeMainMediaRequest(tab, it)
                        }
                        if (!request.method.equals("GET", true) && changed?.matchesCurrent == true &&
                            tab.document.epoch == changed.generation) {
                            changed.revoked?.observation?.let { previous ->
                                tab.sniffer.discardObservation(previous.url, previous.contextIdentity, changed.generation)
                            }
                            tab.sniffer.snapshot().filter {
                                it.source in setOf(MediaSniffer.Source.DOM, MediaSniffer.Source.PERFORMANCE) &&
                                    BrowserMainMediaNavigation.sameUrl(it.url, requestUrl) &&
                                    BrowserMainMediaNavigation.sameUrl(it.sourceDocumentUrl, tab.document.url)
                            }.forEach { tab.sniffer.discardObservation(it.url, it.contextIdentity, changed.generation) }
                        }
                        return
                    }
                    if (sourceDocument == null) {
                        // Retain bounded noncredential evidence while a current-page frame snapshot
                        // catches up with its early requests. An arbitrary Referer never grants access.
                        if (tab.frameSources.defer(observation)) scheduleFrameObservation(tab)
                        return
                    }
                    observeMediaRequest(tab, observation, sourceDocument)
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
                if (tab.browser !== view) return true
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
                if (tab.browser !== view || isFinishing || isDestroyed) return
                tab.navigationGeneration++
                if (currentTab() === tab) { siteAccess.cancelPending(); cancelFileSelection() }
                tab.userScriptResults.clear()
                if (currentTab() === tab) dismissReader()
                tab.blockedCount.set(0)
                resetMediaDocumentState(tab, url ?: tab.url, navigation = true)
                tab.loadFailed = false
                tab.url = url ?: tab.url
                scheduleSessionSave()
                if (currentTab() === tab) {
                    progress.visibility = if (tab.url == BrowserUrlPolicy.BLANK) View.GONE else View.VISIBLE
                    progress.progress = 0
                    if (!browserUi.isSearching) address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
                    status.visibility = View.GONE
                    warnIfCleartext(tab.url)
                    updateChrome()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                val loadedUrl = url ?: return
                if (tab.browser !== view || view.url != loadedUrl || isFinishing || isDestroyed) return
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
                if (!tab.loadFailed) tab.rendererFailed = false
                tab.title = (view.title ?: loadedUrl).take(300)
                tab.sniffer.setPageTitle(tab.title)
                runUserScripts(tab, view, loadedUrl)
                if (preferences.recordHistory && !tab.loadFailed && BrowserUrlPolicy.isNetworkUrl(loadedUrl)) {
                    history.record(loadedUrl, tab.title)
                }
                scheduleSessionSave()
                if (currentTab() === tab) {
                    progress.visibility = View.GONE
                    if (!browserUi.isSearching) address.setText(if (loadedUrl == BrowserUrlPolicy.BLANK) "" else loadedUrl)
                    updateChrome()
                    if (resumed && sniffingEnabled) {
                        scanDom(tab)
                        startLateMediaObservation(tab, manual = true)
                    }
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

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                val current = url ?: return
                if (tab.browser !== view || view.url != current) return
                tab.url = current
                scheduleSessionSave()
                if (current.substringBefore('#') != tab.document.url.substringBefore('#') &&
                    !BrowserMainMediaNavigation.sameUrl(current, tab.document.url)) {
                    val earlyRequests = tab.frameSources.takePendingForNavigation(current, tab.document.epoch)
                    tab.navigationGeneration++
                    resetMediaDocument(tab, current)
                    // pushState retains ResourceTiming from the previous route. Only fresh
                    // native observations and current media elements may establish new resources.
                    tab.allowMediaResourceHistory = false
                    tab.url = current
                    earlyRequests.forEach { request ->
                        observeMediaRequest(tab, request.copy(generation = tab.document.epoch,
                            contextIdentity = tab.document.context + ":" + MediaRequestContext.identity(request.headers)),
                            current.substringBefore('#'))
                    }
                    if (currentTab() === tab) {
                        siteAccess.cancelPending(); cancelFileSelection(); updateChrome()
                        scanDom(tab)
                        startLateMediaObservation(tab, manual = true)
                    }
                }
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError
            ) {
                if (tab.browser === view && request.isForMainFrame) {
                    tab.loadFailed = true
                    if (currentTab() === tab) {
                        progress.visibility = View.GONE
                        showMessage(getString(R.string.browser_page_failed, error.description))
                    }
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (tab.browser !== view || !request.isForMainFrame) return
                tab.loadFailed = true
                if (currentTab() === tab) {
                    progress.visibility = View.GONE
                    showMessage(getString(R.string.browser_http_failed, response.statusCode))
                }
            }

            @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                // Only this callback's WebView is known to be dead. Never reuse it or reload it in a loop.
                if (tab.browser !== view) return true
                val foreground = currentTab() === tab
                tab.browser = null
                tab.loadFailed = true
                tab.rendererFailed = detail.didCrash()
                tab.navigationGeneration++
                resetMediaDocument(tab, tab.url)
                clearDocumentStart(tab)
                tab.userScriptResults.clear()
                if (foreground) {
                    stopDomObservation()
                    browserGestures.cancel()
                    runCatching { siteAccess.cancelPending() }
                    runCatching { cancelFileSelection() }
                    dismissReader()
                    runCatching { leaveFullscreen() }
                }
                webContainer.removeView(view)
                runCatching { view.destroy() }
                if (foreground && !isFinishing && !isDestroyed) {
                    progress.visibility = View.GONE
                    browserUi.revealChrome()
                    updateChrome()
                    showMessage(if (detail.didCrash()) "网页渲染进程异常退出，请点击刷新重新打开本页"
                        else "系统已释放此网页的渲染进程，请点击刷新重新打开本页")
                }
                return true
            }
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) {
                if (tab.browser !== view || currentTab() !== tab) return
                progress.progress = value
                progress.visibility = if (tab.url != BrowserUrlPolicy.BLANK && value in 0..99) View.VISIBLE else View.GONE
                if (value in 20..90 && sniffingEnabled) scheduleFrameObservation(tab)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (tab.browser !== view) return
                if (!title.isNullOrBlank()) tab.title = title.take(300)
                tab.sniffer.setPageTitle(tab.title)
                scheduleSessionSave()
                if (currentTab() === tab) { updateChrome(); refreshMediaPanel() }
            }

            override fun onShowFileChooser(webView: WebView, callback: android.webkit.ValueCallback<Array<Uri>>,
                params: FileChooserParams): Boolean {
                if (tab.browser !== webView) { callback.onReceiveValue(null); return true }
                return selectWebFiles(tab, callback, params)
            }

            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                if (tab.browser === browser && currentTab() === tab && resumed) siteAccess.request(request) else request.deny()
            }
            override fun onPermissionRequestCanceled(request: android.webkit.PermissionRequest) { siteAccess.cancel(request) }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
                if (tab.browser === browser && currentTab() === tab && resumed) siteAccess.geolocation(origin, callback) else callback.invoke(origin, false, false)
            }
            override fun onGeolocationPermissionsHidePrompt() {
                if (tab.browser === browser && currentTab() === tab) siteAccess.cancelPending()
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null || callback == null || fullScreenView != null || tab.browser !== browser || currentTab() !== tab ||
                    !resumed || isFinishing || isDestroyed) {
                    callback?.onCustomViewHidden()
                    return
                }
                fullScreenView = view
                fullScreenTab = tab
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

            override fun onHideCustomView() {
                if (tab.browser === browser && fullScreenTab === tab) leaveFullscreen()
            }
        }
        browser.setDownloadListener(DownloadListener { url, userAgent, disposition, mime, _ ->
            if (tab.browser !== browser || currentTab() !== tab || !resumed) return@DownloadListener
            if (tab.mainMediaNavigation.knownNonGet(url, tab.document.epoch)) {
                showMessage("此媒体来自非 GET 请求，请使用网页提供的播放或保存方式")
                return@DownloadListener
            }
            val mimeKind = MediaSniffer.kindForMimeType(mime)
            val detectedKind = MediaSniffer.detectKind(url)
            val kind = if (detectedKind in setOf("HLS", "DASH")) detectedKind else mimeKind ?: detectedKind
            val known = tab.sniffer.rankedSnapshot().any { it.url == MediaSniffer.safeHttpUrl(url) }
            if (kind != null || known || mime.orEmpty().startsWith("video/", true) || mime.orEmpty().startsWith("audio/", true)) {
                if (!sniffingEnabled) showMessage("此下载是媒体资源，请开启媒体检测后验证并交给 Media")
                else {
                    val mainRequest = tab.mainMediaNavigation.observed(url, tab.document.epoch)
                    if (mainRequest != null) {
                        observeMainMediaRequest(tab, mainRequest)
                        showMediaCandidates()
                        return@DownloadListener
                    }
                    val hint = when {
                        kind == "HLS" -> "hls"
                        kind == "DASH" -> "dash"
                        kind == "AUDIO" || mime.orEmpty().startsWith("audio/", true) -> "audio"
                        else -> "video"
                    }
                    tab.sniffer.observeDom(url, hint, MediaRequestContext.forCandidate(tab.url, url, emptyMap(), userAgent.orEmpty()),
                        "download:${tab.document.context}", tab.document.epoch)
                    tab.sniffer.observeSource(url, "download:${tab.document.context}", tab.document.epoch, tab.document.url)
                    showMediaCandidates()
                }
            } else requestDownload(url, userAgent, disposition, mime)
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
            tab.rendererFailed = false
            refreshHome()
            scheduleSessionSave()
            if (tab.browser == null) activate(active) else tab.browser?.loadUrl(normalized)
        }
    }

    private fun updateChrome() {
        val browser = currentBrowser()
        browserUi.update((browser?.url ?: currentTab()?.url)?.takeUnless { it == BrowserUrlPolicy.BLANK }.orEmpty(),
            browser?.canGoBack() == true, browser?.canGoForward() == true, tabs.size,
            currentTab()?.let(::mediaRows)?.let(BrowserMediaPresentation::badgeCount) ?: 0)
        browserUi.setDiscoveryEnabled(sniffingEnabled)
        refreshHome()
        val title = if (currentTab()?.url == BrowserUrlPolicy.BLANK) "首页" else currentTab()?.title?.take(42).orEmpty()
        val label = if (title.isBlank()) "OmniFlow 浏览器" else "OmniFlow · " + title
        if (taskLabel != label) {
            taskLabel = label
            setTaskDescription(ActivityManager.TaskDescription(label))
        }
    }

    private fun showTabs() {
        val labels = tabs.mapIndexed { index, tab ->
            (if (index == active) "● " else "   ") +
                (if (tab.url == BrowserUrlPolicy.BLANK) "首页" else tab.title.ifBlank { tab.url }).take(70)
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
        stopLateMediaObservation()
        dismissTrialSelection()
        mediaAutoVerifier.forget(tab.sniffer)
        cancelManualProbes()
        dismissMediaPanel()
        dismissReader()
        if (tabs.size == 1) {
            sessionClosed = true
            sessionSaveTask?.let(browserSearchHandler::removeCallbacks); sessionSaveTask = null
            if (!sessionWritesPaused) sessionStore.clear()
            finish()
            return
        }
        val index = active
        observedActiveTab = null
        tab.domScanGate.invalidate()
        tab.browser?.let { browser ->
            clearDocumentStart(tab)
            browser.stopLoading()
            webContainer.removeView(browser)
            browser.destroy()
        }
        tab.browser = null
        tabs.removeAt(index)
        active = -1
        activate(index.coerceAtMost(tabs.lastIndex))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == BrowserReaderExport.REQUEST) {
            readerExport.onResult(resultCode, data)
            return
        }
        if (requestCode == PICK_USER_SCRIPT) {
            if (resultCode == RESULT_OK) importUserScript(runCatching { data?.data }.getOrNull())
            return
        }
        if (requestCode == EXPORT_USER_SCRIPT) {
            val scriptId = pendingUserScriptExportId
            val checksum = pendingUserScriptExportHash
            pendingUserScriptExportId = null
            pendingUserScriptExportHash = null
            if (resultCode == RESULT_OK) finishUserScriptExport(runCatching { data?.data }.getOrNull(), scriptId, checksum)
            if (!isFinishing && !isDestroyed) showUserScriptManager()
            return
        }
        handleBrowserResult(requestCode, resultCode, data)
    }

    // Standalone media integration is defined below.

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
            setText(R.string.browser_message_script_notice)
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
                setText(R.string.browser_message_script_empty)
                textSize = 13f
                setPadding(dp(4), dp(14), dp(4), dp(14))
            })
            for (script in entries) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(5), dp(8), dp(5), dp(10))
                }
                val toggle = android.widget.CheckBox(this).apply {
                    text = getString(R.string.browser_message_script_label,
                        script.name, script.version, script.runAt)
                    textSize = 14f
                    isChecked = script.enabled
                    setOnCheckedChangeListener { _, checked ->
                        val failure = userScripts.setEnabled(script.id, checked)
                        if (failure != null) {
                            showMessage(failure)
                            Toast.makeText(this@BrowserActivity, failure, Toast.LENGTH_LONG).show()
                        } else userScriptsChanged()
                        refresh()
                    }
                }
                row.addView(toggle)
                row.addView(TextView(this).apply {
                    val matches = script.matches.joinToString("，").take(220)
                    text = if (script.excludes.isEmpty()) matches else getString(
                        R.string.browser_message_script_matches_with_excludes,
                        matches, script.excludes.joinToString("，").take(200))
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
        runDocumentIo({
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val stream = contentResolver.openOutputStream(uri, "wt")
                ?: error("文件无法写入")
            stream.use {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                it.write(exported.toByteArray(Charsets.UTF_8))
                it.flush()
            }
        }) { outcome ->
            outcome.onSuccess { showMessage("脚本已导出到所选文档") }
                .onFailure { showMessage("脚本导出失败；所选文档可能不完整，请检查文档提供器") }
        }
    }

    private fun <T> runDocumentIo(
        operation: () -> T,
        progress: String = "正在处理所选脚本文档…",
        completed: (Result<T>) -> Unit
    ) {
        if (scriptDocumentTask?.isDone == false) {
            showMessage("正在等待文档提供器，请稍后再试"); return
        }
        val generation = ++scriptDocumentGeneration
        showMessage(progress)
        try {
            scriptDocumentTask = scriptDocumentWorker.submit {
                val outcome = runCatching(operation)
                runOnUiThread {
                    if (isFinishing || isDestroyed || generation != scriptDocumentGeneration) return@runOnUiThread
                    scriptDocumentTask = null
                    completed(outcome)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            showMessage("文档提供器仍在处理上一请求，请稍后再试")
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
        form.addView(TextView(this).apply { setText(R.string.browser_message_script_run_at); textSize = 13f })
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
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) {
            showMessage("文件选择器未返回受支持的 content URI"); return
        }
        runDocumentIo({
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val fileName = (userScriptFileName(uri) ?: uri.lastPathSegment)
                ?.take(160) ?: throw IllegalArgumentException("无法确认文件名；只接受 .js / .user.js")
            if (!fileName.lowercase(java.util.Locale.ROOT).endsWith(".js"))
                throw IllegalArgumentException("只接受 .js / .user.js 文件")
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val stream = contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取文件")
            val bytes = ByteArrayOutputStream()
            stream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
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
            imported to fileName
        }) { outcome ->
            outcome.onSuccess { (imported, fileName) -> showUserScriptInstallPreview(imported, "本地文件 · " + fileName) }
                .onFailure { showMessage("导入失败：请选择可读取的 UTF-8 .js / .user.js 文件，最大 64 KiB") }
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
        menu.menu.add(0, 10, 9, "分享当前网页")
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
                            if (filterEnabled) "此网站已关闭广告拦截，可随时在网页工具重新开启"
                            else "此网站已开启广告拦截"
                        )
                    }
                    true
                }
                4 -> { dismissReader(); true }
                10 -> { sharePage(); true }
                5 -> {
                    startActivity(Intent(this, BrowserSubscriptionsActivity::class.java))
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
                presentReader(title, text, BrowserAdBlockPolicy.hostOf(startUrl))
            } catch (error: Exception) {
                showMessage("阅读模式不可用：" + (error.message ?: "网页返回格式无效"))
            }
        }
    }

    private fun saveReaderClip(uri: Uri, clip: BrowserReaderClip) {
        runDocumentIo({
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val stream = contentResolver.openOutputStream(uri, "wt") ?: error("No output stream")
            stream.use {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                it.write(clip.json.toByteArray(Charsets.UTF_8))
                it.flush()
            }
        }, getString(R.string.browser_clip_writing)) { result ->
            showMessage(getString(if (result.isSuccess) R.string.browser_clip_saved else R.string.browser_clip_failed))
        }
    }

    private fun presentReader(title: String, plainText: String, host: String?) {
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
        content.addView(menu)
        content.addView(TextView(this).apply {
            text = title
            textSize = 22f
            setTextColor(Color.rgb(23, 72, 71))
            setPadding(0, dp(16), 0, dp(16))
        })
        readerExport.bind(body, title, host)
        content.addView(TextView(this).apply {
            setText(R.string.browser_clip_hint)
            textSize = 14f
            setTextColor(Color.rgb(53, 92, 82))
            setPadding(0, 0, 0, dp(12))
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
        readerExport.clear()
        if (this::webContainer.isInitialized) webContainer.removeView(panel)
        readerPanel = null
    }

    private fun showHistory() {
        val entries = history.list()
        if (history.loadError != null) {
            AlertDialog.Builder(this).setTitle("历史记录不可读").setMessage(history.loadError)
                .setPositiveButton("保留原数据", null)
                .setNegativeButton("删除损坏的历史") { _, _ ->
                    AlertDialog.Builder(this).setTitle("删除本应用历史记录？")
                        .setMessage("此操作不可撤销；书签不受影响。")
                        .setPositiveButton("删除") { _, _ ->
                            history.clear(); refreshHome(); showMessage("损坏的历史记录已清理，可继续记录浏览历史")
                        }.setNegativeButton("取消", null).show()
                }.show()
            return
        }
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
                address.setText(entries[position].url)
                // A renderer exit leaves a tab without a WebView. Use the same
                // explicit navigation/recreation path as bookmarks and typed URLs.
                navigateTyped()
            }
            .setNeutralButton("清空历史") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("清空全部浏览历史？")
                    .setMessage("只删除 OmniFlow 的浏览历史列表，不清除浏览器 Cookie。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空") { _, _ ->
                        history.clear()
                        refreshHome()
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
            .setMessage(getString(R.string.browser_download_confirm, host, fileName,
                if (Build.VERSION.SDK_INT >= 29) "公共 Downloads 文件夹" else "Browser 应用外部 Downloads 文件夹"))
            .setNegativeButton("取消", null)
            .setPositiveButton("下载") { _, _ ->
                try {
                    val request = DownloadManager.Request(Uri.parse(normalized))
                        .setTitle(fileName)
                        .setDescription("OmniFlow 浏览器")
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                    if (!mime.isNullOrBlank()) request.setMimeType(mime)
                    if (!userAgent.isNullOrBlank()) request.addRequestHeader("User-Agent", userAgent)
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
                } catch (error: Exception) {
                    showMessage("创建下载任务失败，请检查系统下载管理器和存储权限")
                }
            }.show()
    }

    private fun leaveFullscreen() {
        val view = fullScreenView ?: return
        root.removeView(view)
        fullScreenView = null
        fullScreenTab = null
        browserUi.visibility = View.VISIBLE
        mainLayout.visibility = View.VISIBLE
        refreshBrowserAppearance()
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
    private fun sharePage() {
        val url = currentBrowser()?.url?.takeIf { BrowserUrlPolicy.isNetworkUrl(it) }
        if (url == null) { showMessage("请先打开 HTTP/HTTPS 网页，再分享链接"); return }
        AlertDialog.Builder(this).setTitle("分享当前网页？")
            .setMessage("将通过系统分享面板发送当前网页链接。请确认该链接可分享；不会附带 Cookie 或请求头。")
            .setPositiveButton("分享") { _, _ ->
                try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, url), "分享网页")) }
                catch (_: RuntimeException) { showMessage("没有可用的分享入口") }
            }.setNegativeButton("取消", null).show()
    }

    private fun showSniffingSettings() {
        val labels = arrayOf("被动检测：${if (sniffingEnabled) "开启" else "关闭"}",
            "动态页面辅助：${if (domAssistEnabled) "开启" else "关闭"}",
            "自动核验：${if (preferences.mediaAutoVerify) "开启" else "关闭"}", "清除等待中的交接标记")
        AlertDialog.Builder(this).setTitle("媒体检测")
            .setItems(labels) { _, index -> when (index) {
                0 -> {
                    sniffingEnabled = !sniffingEnabled
                    getPreferences(MODE_PRIVATE).edit().putBoolean("mediaDiscovery", sniffingEnabled).apply()
                    if (!sniffingEnabled) { stopDomObservation(); tabs.forEach { resetMediaDocument(it, it.url) } }
                    else { scheduleDomObservation(); scanMediaAutomatically() }
                    updateChrome(); showMessage("媒体检测已${if (sniffingEnabled) "开启" else "关闭"}")
                }
                1 -> AlertDialog.Builder(this).setTitle(if (domAssistEnabled) "关闭动态辅助？" else "启用动态辅助？")
                    .setMessage("启用后每 2 秒在前台标签页读取有限数量的媒体元素、资源加载记录与同源 iframe。不会替换网站网络请求，不提供原生权限桥。点击媒体面板时也可以手动检查。")
                    .setPositiveButton(if (domAssistEnabled) "关闭" else "启用") { _, _ ->
                        domAssistEnabled = !domAssistEnabled
                        getPreferences(MODE_PRIVATE).edit().putBoolean("mediaDomAssist", domAssistEnabled).apply()
                        stopLateMediaObservation()
                        scheduleDomObservation()
                    }.setNegativeButton("取消", null).show()
                2 -> {
                    preferences.save(preferences.read().copy(mediaAutoVerify = !preferences.mediaAutoVerify))
                    if (preferences.mediaAutoVerify) scanMediaAutomatically() else {
                        mediaAutoVerifier.pause(); stopLateMediaObservation()
                    }
                    refreshMediaPanel()
                    showMessage("自动核验已${if (preferences.mediaAutoVerify) "开启" else "关闭"}")
                }
                else -> if (pendingMediaRequestId != null || pendingTrialRequestId != null) AlertDialog.Builder(this)
                    .setTitle("清除等待标记？")
                    .setMessage("请先在 Media 检查任务。清除此标记不会取消 Media 已接受的任务；重新提交可能创建重复任务。")
                    .setPositiveButton("已检查，清除") { _, _ ->
                        pendingMediaRequestId = null
                        pendingTrialRequestId = null
                    }
                    .setNegativeButton("返回", null).show()
            } }.setNegativeButton("关闭", null).show()
    }

    private fun stopDomObservation() {
        domObservation?.let { browserSearchHandler.removeCallbacks(it) }
        domObservation = null
    }
    /** Called by WebView IO callbacks too; only the posted work reads UI state. */
    private fun scheduleFrameObservation(tab: Tab) {
        val generation = tab.document.epoch
        if (!tab.frameScanScheduled.compareAndSet(-1L, generation)) return
        val task = object : Runnable {
            override fun run() {
                if (tab.document.epoch != generation) {
                    tab.frameScanScheduled.compareAndSet(generation, -1L)
                    return
                }
                if (!resumed || !sniffingEnabled || currentTab() !== tab || isFinishing || isDestroyed) {
                    tab.frameScanScheduled.compareAndSet(generation, -1L)
                    return
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (now < tab.nextFrameScanAt) {
                    browserSearchHandler.postDelayed(this, tab.nextFrameScanAt - now)
                    return
                }
                tab.frameScanScheduled.compareAndSet(generation, -1L)
                tab.nextFrameScanAt = now + 1000L
                scanDom(tab)
            }
        }
        browserSearchHandler.postDelayed(task, 250L)
    }
    /** Both immediate and deferred network observations pass this exact current-document boundary. */
    private fun observeMediaRequest(tab: Tab, observation: BrowserMediaFrameSources.Observation,
        sourceDocument: String) {
        val generation = observation.generation
        if (!sniffingEnabled || tab.document.epoch != generation ||
            !tab.frameSources.contains(sourceDocument, generation)) return
        tab.sniffer.observeRequestMethod(observation.url, observation.method, generation)
        // A deferred non-GET is negative evidence only; never turn it into a candidate or probe.
        if (!observation.method.equals("GET", true)) return
        val ua = observation.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value.orEmpty()
        val headers = MediaRequestContext.forCandidate(sourceDocument, observation.url, observation.headers, ua)
        if (observation.method.equals("GET", true)) {
            tab.playbackContexts.record(observation.url, observation.contextIdentity, generation, observation.headers)
            if (MediaSniffer.detectKind(observation.url) != null || MediaSniffer.kindFromAccept(observation.accept) != null)
                tab.sniffer.observeRequest(observation.url, observation.isMainFrame, headers, observation.accept,
                    observation.contextIdentity, generation)
        }
        if (MediaProbePolicy.couldContainMedia(observation.url, observation.method, observation.isMainFrame))
            tab.sniffer.observePotentialRequest(observation.url, observation.isMainFrame, observation.method,
                headers, observation.contextIdentity, generation)
        // Missing Referer may be a no-referrer iframe. Preserve playback but do not guess its source group.
        if (observation.headers.entries.any { it.key.equals("Referer", true) && it.value.isNotBlank() })
            tab.sniffer.observeSource(observation.url, observation.contextIdentity, generation, sourceDocument)
        if (observedActiveTab === tab) scheduleMediaIndicatorUpdate()
    }
    /** Main-document evidence belongs to this exact request, including its known initiating source. */
    private fun observeMainMediaRequest(tab: Tab, resolved: BrowserMediaFrameSources.ResolvedObservation) {
        val request = resolved.observation
        val generation = request.generation
        if (!sniffingEnabled || tab.document.epoch != generation || request.method != "GET" ||
            tab.mainMediaNavigation.awaitingPreviewPlayer(request.url, generation) ||
            tab.mainMediaNavigation.source(request.url, request.contextIdentity, generation) != resolved.sourceDocumentUrl) return
        val ua = request.headers["User-Agent"].orEmpty()
        val headers = MediaRequestContext.forCandidate(resolved.sourceDocumentUrl, request.url, request.headers, ua)
        tab.playbackContexts.record(request.url, request.contextIdentity, generation, request.headers)
        tab.sniffer.observeRequest(request.url, true, headers, request.accept, request.contextIdentity, generation)
        tab.sniffer.observeSource(request.url, request.contextIdentity, generation, resolved.sourceDocumentUrl)
        if (observedActiveTab === tab) scheduleMediaIndicatorUpdate()
    }
    private fun stopLateMediaObservation() {
        lateMediaObservation?.let(browserSearchHandler::removeCallbacks)
        lateMediaObservation = null
        lateMediaTab = null
        lateMediaDeadline = 0L
    }
    /** Bounded foreground snapshots catch asynchronous players after navigation or explicit inspection. */
    private fun startLateMediaObservation(tab: Tab, manual: Boolean = false): Boolean {
        if (!resumed || !sniffingEnabled || currentTab() !== tab || tab.browser == null ||
            !BrowserUrlPolicy.isNetworkUrl(tab.url) || isFinishing || isDestroyed || domAssistEnabled) return false
        if (!manual && (!preferences.mediaAutoVerify || tab.blobFollowupStarted ||
                tab.sniffer.snapshot().none { it.status == MediaSniffer.Status.WEB_ONLY })) return false
        stopLateMediaObservation()
        tab.blobFollowupStarted = true
        lateMediaTab = tab
        val generation = tab.sniffer.generation()
        lateMediaDeadline = android.os.SystemClock.uptimeMillis() + 20_000L
        var remaining = 10
        lateMediaObservation = object : Runnable {
            override fun run() {
                if (lateMediaObservation !== this) return
                if (!resumed || !sniffingEnabled || currentTab() !== tab || isFinishing || isDestroyed ||
                    tab.sniffer.generation() != generation || (!manual && !preferences.mediaAutoVerify) ||
                    android.os.SystemClock.uptimeMillis() > lateMediaDeadline) {
                    stopLateMediaObservation(); return
                }
                scanDom(tab)
                remaining--
                if (remaining <= 0 || android.os.SystemClock.uptimeMillis() >= lateMediaDeadline) {
                    stopLateMediaObservation()
                } else if (lateMediaObservation === this) browserSearchHandler.postDelayed(this, 2000L)
            }
        }.also { browserSearchHandler.postDelayed(it, 2000L) }
        return true
    }
    private fun resetMediaDocument(tab: Tab, url: String) = resetMediaDocumentState(tab, url, navigation = false)

    private fun resetMediaDocumentState(tab: Tab, url: String, navigation: Boolean) {
        if (lateMediaTab === tab) stopLateMediaObservation()
        tab.blobFollowupStarted = false
        tab.allowMediaResourceHistory = true
        mediaAutoVerifier.forget(tab.sniffer)
        if (currentTab() === tab) cancelManualProbes()
        if (mediaPanelTab === tab) dismissMediaPanel()
        if (currentTab() === tab) dismissTrialSelection()
        tab.domScanGate.invalidate()
        val epoch = tab.sniffer.beginPage(url)
        tab.playbackContexts.reset(epoch)
        tab.frameSources.reset(url, epoch)
        tab.pageLinks.reset(url, epoch)
        tab.frameScanScheduled.set(-1L)
        tab.nextFrameScanAt = 0L
        tab.mainMediaNavigation.reset(url, epoch, navigation)
        tab.document = DocumentSnapshot(url, UUID.randomUUID().toString(), epoch)
        tab.mainMediaNavigation.observed(url, epoch)?.let { observeMainMediaRequest(tab, it) }
    }
    private fun scheduleDomObservation() {
        stopDomObservation()
        if (!resumed || !sniffingEnabled || !domAssistEnabled || isFinishing || isDestroyed) return
        domObservation = Runnable {
            if (!resumed || !sniffingEnabled || !domAssistEnabled) return@Runnable
            currentTab()?.let { scanDom(it) }
            domObservation?.let { browserSearchHandler.postDelayed(it, 2000) }
        }.also { browserSearchHandler.postDelayed(it, 2000) }
    }
    private fun scanDom(tab: Tab, showResults: Boolean = false) {
        val browser = tab.browser ?: run {
            if (showResults) showMessage("请先刷新或打开网页，再检查媒体")
            return
        }
        val page = browser.url ?: tab.url
        val generation = tab.sniffer.generation()
        if (!resumed || currentTab() !== tab || !sniffingEnabled || !BrowserUrlPolicy.isNetworkUrl(page)) return
        val token = tab.domScanGate.request(showResults) ?: run {
            if (showResults) showMessage("页面检测仍在处理中，完成后显示结果；无响应时可刷新网页后重试")
            return
        }
        val timeout = Runnable {
            if (tab.domScanGate.complete(token) == true && resumed && currentTab() === tab) {
                showMessage("页面检测超时，可再次检查或刷新网页")
            }
        }
        browserSearchHandler.postDelayed(timeout, 5000L)
        try {
            browser.evaluateJavascript(BrowserMediaDocumentSnapshot.SCRIPT) { raw ->
                browserSearchHandler.removeCallbacks(timeout)
                val openPanel = tab.domScanGate.complete(token) ?: return@evaluateJavascript
                if (!resumed || isFinishing || isDestroyed || currentTab() !== tab || tab.browser !== browser ||
                    tab.sniffer.generation() != generation || browser.url != page || !sniffingEnabled) return@evaluateJavascript
                try {
                    val snapshot = BrowserMediaDocumentSnapshot.parse(raw) ?: run {
                        if (openPanel) {
                            showMessage("页面检测未返回有效结果，以下显示已发现的资源；可刷新后重试")
                            showMediaList(tab)
                        }
                        return@evaluateJavascript
                    }
                    if (snapshot.hasFrameSnapshot) {
                        tab.frameSources.register(snapshot.frames, generation)
                        tab.frameSources.replay(generation).forEach {
                            observeMediaRequest(tab, it.observation, it.sourceDocumentUrl)
                        }
                    }
                    val rows = snapshot.media
                    tab.pageLinks.replace(snapshot.links, generation) { source ->
                        tab.frameSources.currentDocument(source, generation)
                    }
                    val userAgent = browser.settings.userAgentString.orEmpty()
                    for (i in 0 until minOf(rows.length(), MediaSniffer.MAX_CANDIDATES)) {
                        val row = rows.optJSONObject(i) ?: continue
                        if (row.optString("source") == "performance" && !tab.allowMediaResourceHistory) continue
                        val rawUrl = row.optString("url")
                        if (tab.mainMediaNavigation.knownNonGet(rawUrl, generation)) continue
                        if (row.optString("source") == "performance" &&
                            tab.mainMediaNavigation.awaitingPreviewPlayer(rawUrl, generation)) continue
                        val url = tab.mainMediaNavigation.observed(rawUrl, generation)?.observation?.url ?: rawUrl
                        val rawDocument = row.optString("documentUrl").ifBlank { page }.substringBefore('#')
                        val sourceDocument = tab.frameSources.currentDocument(rawDocument, generation) ?: continue
                        if (row.optString("source") == "dom" && row.optString("hint") in
                            setOf("audio", "video", "source", "hls", "dash") &&
                            BrowserMainMediaNavigation.sameUrl(sourceDocument, tab.document.url)) {
                            tab.mainMediaNavigation.confirmPreviewPlayer(url, generation)?.let {
                                observeMainMediaRequest(tab, it)
                            }
                        }
                        val headers = MediaRequestContext.forCandidate(sourceDocument, url, emptyMap(), userAgent)
                        val sourceContext = MediaRequestContext.sha256(sourceDocument)
                        val contextIdentity = (if (row.optString("source") == "performance") "performance:" else "dom:") +
                            tab.document.context + ":" + sourceContext
                        // These snapshots cannot read HttpOnly cookies or recover original request headers.
                        if (row.optString("source") == "performance") {
                            tab.sniffer.observePerformance(url, headers, contextIdentity, generation)
                        } else {
                            tab.sniffer.observeDom(url, row.optString("hint"), headers, contextIdentity, generation)
                            tab.sniffer.observeDomMetadata(url, row.optString("title"), row.optInt("width"),
                                row.optInt("height"), contextIdentity, generation)
                        }
                        tab.sniffer.observeSource(url, contextIdentity, generation, sourceDocument,
                            row.optString("playerKey"))
                    }
                } catch (_: Exception) { /* Keep passive observations if a DOM snapshot cannot be read. */ }
                updateChrome()
                scanMediaAutomatically()
                refreshMediaPanel()
                startLateMediaObservation(tab)
                if (openPanel && resumed) showMediaList(tab)
            }
        } catch (_: RuntimeException) {
            browserSearchHandler.removeCallbacks(timeout)
            val openPanel = tab.domScanGate.complete(token)
            if (openPanel == true && resumed) showMessage("页面暂时无法完成媒体检测，请刷新后重试")
        }
    }
    private fun showMediaCandidates() {
        val tab = currentTab() ?: return
        if (!sniffingEnabled) { showMessage("媒体检测已关闭，可从媒体检测设置开启"); return }
        if (!BrowserUrlPolicy.isNetworkUrl(tab.url)) { showMessage("请先打开网页，再检查媒体"); return }
        scanDom(tab, showResults = true)
        startLateMediaObservation(tab, manual = true)
    }
    private fun scheduleMediaIndicatorUpdate() {
        if (!mediaUiQueued.compareAndSet(false, true)) return
        browserSearchHandler.postDelayed({
            mediaUiQueued.set(false)
            if (!isFinishing && !isDestroyed) {
                updateChrome(); scanMediaAutomatically(); refreshMediaPanel()
            }
        }, 200)
    }
    private fun mediaTitle(title: String, detail: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(8))
        addView(TextView(this@BrowserActivity).apply { text = title; textSize = 20f })
        addView(TextView(this@BrowserActivity).apply { text = detail; textSize = 13f; maxLines = 13; setPadding(0, dp(8), 0, 0) })
    }
    private fun showMediaList(tab: Tab) {
        if (currentTab() !== tab || isFinishing || isDestroyed) return
        dismissMediaPanel()
        mediaPanelTab = tab
        mediaPanelGeneration = tab.sniffer.generation()
        mediaPanel = BrowserMediaPanel(this,
            onSelect = { playMedia(tab, it) },
            onSave = { saveMediaFile(tab, it) },
            onMore = { showCandidate(tab, it) },
            onRescan = { if (currentTab() === tab) scanDom(tab) }
        ).also { it.show(mediaRows(tab), mediaSummary(tab)) }
        scanMediaAutomatically()
    }

    private fun mediaRows(tab: Tab): List<MediaSniffer.Candidate> {
        val resources = tab.sniffer.groupedSnapshot()
        val usable = resources.filter { tab.sniffer.playbackCandidate(it.id, it.pageGeneration) != null &&
            playbackDocument(tab, it) != null }
        return resources + tab.pageLinks.snapshot(usable)
    }

    private fun mediaSummary(tab: Tab): String {
        val rows = mediaRows(tab)
        if (rows.isEmpty()) return "可先打开或播放网页中的音视频，异步加载的资源会继续检测。"
        val links = rows.count { it.kind == "PAGE" }
        val webPlayers = rows.count(BrowserMediaPresentation::isWebEntry)
        val folded = BrowserMediaPresentation.sections(rows).webEntries.isNotEmpty()
        return "${rows.size - webPlayers - links} 个媒体资源" +
            (if (links > 0) " · $links 个文件预览入口" else "") +
            (if (webPlayers > 0) " · $webPlayers 个网页播放入口${if (folded) "（可展开）" else ""}" else "") +
            "。配套新版 Media 播放时自动缓存，保存会在缓存完成后生成文件。"
    }

    private fun refreshMediaPanel() {
        val tab = mediaPanelTab ?: return
        if (currentTab() !== tab || tab.sniffer.generation() != mediaPanelGeneration || !sniffingEnabled) {
            dismissMediaPanel(); return
        }
        mediaPanel?.update(mediaRows(tab), mediaSummary(tab))
    }

    private fun mediaChildren(tab: Tab, id: String): List<MediaSniffer.Candidate> =
        tab.sniffer.rankedSnapshot().filter { it.id != id && tab.sniffer.handoffCandidate(it.id)?.id == id }

    private fun dismissMediaPanel() {
        mediaPanel?.dismiss(); mediaPanel = null; mediaPanelTab = null
    }

    private fun scanMediaAutomatically() {
        if (!resumed || mediaProbing || !sniffingEnabled || !this::preferences.isInitialized ||
            !preferences.mediaAutoVerify || isFinishing || isDestroyed) return
        val tab = currentTab() ?: return
        if (!BrowserUrlPolicy.isNetworkUrl(tab.url)) return
        mediaAutoVerifier.scan(tab.sniffer) {
            if (resumed && currentTab() === tab && sniffingEnabled && preferences.mediaAutoVerify) {
                updateChrome(); refreshMediaPanel()
            }
        }
    }
    private fun currentCandidate(tab: Tab, candidate: MediaSniffer.Candidate): MediaSniffer.Candidate? {
        if (isFinishing || isDestroyed || currentTab() !== tab ||
            tab.sniffer.generation() != candidate.pageGeneration || !sniffingEnabled) return null
        return if (candidate.kind == "PAGE") tab.pageLinks.candidate(candidate.id, candidate.pageGeneration)
            else tab.sniffer.displayCandidate(candidate.id, candidate.pageGeneration)
    }
    private fun currentPlaybackCandidate(tab: Tab, candidate: MediaSniffer.Candidate): MediaSniffer.Candidate? {
        if (!resumed || isFinishing || isDestroyed || currentTab() !== tab || !sniffingEnabled ||
            tab.sniffer.generation() != candidate.pageGeneration) return null
        return tab.sniffer.playbackCandidate(candidate.id, candidate.pageGeneration)
    }
    private fun dismissTrialSelection() {
        trialSelectionDialog?.dismiss()
        trialSelectionDialog = null
    }
    private fun playbackDocument(tab: Tab, candidate: MediaSniffer.Candidate): String? {
        if (tab.mainMediaNavigation.knownNonGet(candidate.url, candidate.pageGeneration) &&
            BrowserMainMediaNavigation.sameUrl(candidate.url, tab.document.url)) return null
        tab.mainMediaNavigation.source(candidate.url, candidate.contextIdentity, candidate.pageGeneration)?.let { return it }
        val document = candidate.sourceDocumentUrl.ifBlank { candidate.pageUrl }.substringBefore('#')
        return document.takeIf { tab.frameSources.contains(it, candidate.pageGeneration) }
    }
    private fun trialCandidates(tab: Tab, first: MediaSniffer.Candidate): List<MediaSniffer.Candidate> {
        val current = currentPlaybackCandidate(tab, first) ?: return emptyList()
        val origin = playbackDocument(tab, current)?.let(MediaRequestContext::origin) ?: return emptyList()
        return (listOf(current) + BrowserMediaPresentation.orderedCandidates(tab.sniffer.groupedSnapshot()))
            .filter { it.pageUrl == current.pageUrl && it.pageGeneration == current.pageGeneration }
            .mapNotNull { currentPlaybackCandidate(tab, it) }
            .filter { playbackDocument(tab, it)?.let(MediaRequestContext::origin) == origin }.distinctBy { it.url }
    }
    private fun showTrialSelection(tab: Tab, candidate: MediaSniffer.Candidate) {
        val options = trialCandidates(tab, candidate)
        if (options.isEmpty()) { showMessage("此资源暂时不能独立试播，请查看具体原因或返回网页"); return }
        dismissTrialSelection()
        val checked = BooleanArray(options.size).also { it[0] = true }
        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(mediaTitle("选择试播候选", "先播放当前资源。仅当尚未播放成功时，才依次尝试你勾选的备用地址，最多 5 个；同页条目可能属于不同视频，请核对。"))
            .setMultiChoiceItems(options.map { BrowserMediaPresentation.row(it) }.toTypedArray(), checked.copyOf()) { value, index, enabled ->
                if (index == 0 && !enabled) {
                    checked[0] = true
                    (value as AlertDialog).listView.setItemChecked(0, true)
                    showMessage("当前资源将首先试播")
                } else if (enabled && checked.count { it } >= 5 && !checked[index]) {
                    (value as AlertDialog).listView.setItemChecked(index, false)
                    showMessage("一次最多选择 5 个候选")
                } else checked[index] = enabled
            }
            .setPositiveButton("开始试播") { _, _ ->
                sendTrialPlayback(tab, options.filterIndexed { index, _ -> checked[index] })
            }.setNegativeButton("取消", null).create()
        trialSelectionDialog = dialog
        dialog.setOnDismissListener { if (trialSelectionDialog === dialog) trialSelectionDialog = null }
        dialog.show()
    }
    private fun sendTrialPlayback(tab: Tab, selected: List<MediaSniffer.Candidate>, operation: String = "play") {
        if (selected.isEmpty() || selected.size > 5 || pendingTrialRequestId != null) {
            showMessage("请选择 1 至 5 个候选，并等待上一试播请求返回"); return
        }
        // Playback is independent of download verification. Freeze probes before the final recheck.
        mediaAutoVerifier.pause()
        cancelManualProbes()
        val current = selected.map { currentPlaybackCandidate(tab, it) }
        if (current.any { it == null }) { showMessage("网页或资源状态已变化，请重新选择"); return }
        val candidates = current.filterNotNull().distinctBy { it.url }
        val documents = candidates.map { playbackDocument(tab, it) }
        val sourceOrigin = documents.firstOrNull()?.let(MediaRequestContext::origin)
        if (sourceOrigin == null || documents.any { it == null || MediaRequestContext.origin(it) != sourceOrigin } ||
            candidates.any { it.pageUrl != candidates.first().pageUrl } || (operation == "save" && candidates.size != 1)) {
            showMessage("媒体来源已变化或候选来自不同来源，请重新选择"); return
        }
        var omittedBackups = false
        var omittedPageResources = 0
        val request = try {
            val userAgent = tab.browser?.settings?.userAgentString.orEmpty()
            val requestId = UUID.randomUUID().toString()
            fun entry(c: MediaSniffer.Candidate, document: String): BrowserTrialPlaybackContract.Candidate {
                val headers = tab.playbackContexts.headers(c.url, c.contextIdentity, c.pageGeneration)
                val cookie = if (c.url.startsWith("https://", true)) runCatching {
                    android.webkit.CookieManager.getInstance().getCookie(c.url)
                }.getOrNull() else null
                val display = tab.sniffer.displayCandidate(c.id, c.pageGeneration) ?: c
                val mime = when (display.kind) {
                    "HLS" -> c.mimeType ?: "application/vnd.apple.mpegurl"
                    "DASH" -> c.mimeType ?: "application/dash+xml"
                    "AUDIO" -> c.mimeType?.takeIf { it.startsWith("audio/", true) } ?: "audio/*"
                    else -> c.mimeType
                }
                return BrowserTrialPlaybackContract.Candidate(c.url, BrowserMediaPresentation.title(display), mime,
                    BrowserPlaybackContext.capture(document, c.url, headers, userAgent, cookie))
            }
            val wire = mutableListOf<BrowserTrialPlaybackContract.Candidate>()
            var prepared: BrowserTrialPlaybackContract.Request? = null
            candidates.forEachIndexed { index, c ->
                try {
                    val entry = entry(c, documents[index]!!)
                    // Adding an automatic backup must never prevent a valid first source from playing.
                    val attempt = BrowserTrialPlaybackContract.prepare(documents.first()!!, wire + entry,
                        requestId = requestId, operation = operation)
                    BrowserTrialPlaybackContract.encode(attempt) // Enforce the combined 24 KiB wire budget too.
                    prepared = attempt
                    wire += entry
                } catch (error: IllegalArgumentException) {
                    if (index == 0) throw error
                    omittedBackups = true
                }
            }
            val selectedRequest = prepared ?: throw IllegalArgumentException("No playback candidate")
            val selectedId = candidates.first().id
            val resources = mutableListOf(BrowserTrialPlaybackContract.PageResource(
                selectedId, selectedRequest.pageUrl, selectedRequest.candidates))
            var pageRequest = BrowserTrialPlaybackContract.withPageResources(selectedRequest, resources, selectedId)
            val covered = candidates.mapTo(mutableSetOf()) { it.url }
            val roots = BrowserMediaPresentation.orderedCandidates(tab.sniffer.groupedSnapshot()).filter {
                it.pageUrl == candidates.first().pageUrl && it.pageGeneration == candidates.first().pageGeneration
            }
            for (root in roots) {
                if (root.url in covered) continue
                val first = currentPlaybackCandidate(tab, root) ?: continue
                val firstDocument = playbackDocument(tab, first)
                if (firstDocument == null) { omittedPageResources++; continue }
                if (resources.size >= BrowserTrialPlaybackContract.MAX_PAGE_RESOURCES) {
                    omittedPageResources++; continue
                }
                val group = tab.sniffer.automaticPlaybackCandidates(first.id, first.pageGeneration)
                    .mapNotNull { currentPlaybackCandidate(tab, it) }
                    .filter { playbackDocument(tab, it)?.let(MediaRequestContext::origin) == MediaRequestContext.origin(firstDocument) }
                    .distinctBy { it.url }
                if (group.isEmpty()) { omittedPageResources++; continue }
                if (group.any { it.url in covered }) {
                    // Save-only selects one candidate; the same player's remaining
                    // sources still belong to that row, not a second video.
                    covered += group.map { it.url }
                    continue
                }
                try {
                    val groupWire = mutableListOf<BrowserTrialPlaybackContract.Candidate>()
                    group.forEachIndexed { index, candidate ->
                        try {
                            val next = entry(candidate, playbackDocument(tab, candidate)!!)
                            val attempt = BrowserTrialPlaybackContract.prepare(firstDocument, groupWire + next,
                                requestId = requestId)
                            BrowserTrialPlaybackContract.encode(attempt)
                            groupWire += next
                        } catch (error: IllegalArgumentException) {
                            if (index == 0) throw error
                            omittedBackups = true
                        }
                    }
                    val resource = BrowserTrialPlaybackContract.PageResource(first.id,
                        BrowserTrialPlaybackContract.httpOrigin(firstDocument)!!, groupWire)
                    val attempt = BrowserTrialPlaybackContract.withPageResources(selectedRequest, resources + resource, selectedId)
                    resources += resource
                    covered += group.map { it.url }
                    pageRequest = attempt
                } catch (_: IllegalArgumentException) { omittedPageResources++ }
            }
            pageRequest
        } catch (_: IllegalArgumentException) {
            showMessage("媒体地址或播放上下文超出支持范围，请减少候选或返回网页播放"); return
        }
        val result = BrowserMediaHandoffSender.launchTrial(this, request, MEDIA_TRIAL_REQUEST)
        if (result.status == BrowserMediaHandoffSender.LaunchStatus.STARTED) {
            pendingTrialRequestId = request.requestId
            pendingTrialOperation = request.operation
        }
        showMessage(result.message + if (result.status == BrowserMediaHandoffSender.LaunchStatus.STARTED) buildString {
            if (omittedBackups) append("；部分备用地址超出交接范围，已保留可用候选")
            if (omittedPageResources > 0) append("；").append(getString(
                dev.omniflow.browser.R.string.browser_media_page_omitted, request.pageResources.size, omittedPageResources))
        } else "")
    }
    private fun showCandidate(tab: Tab, original: MediaSniffer.Candidate) {
        val c = currentCandidate(tab, original) ?: run { showMessage("网页或资源已变化，请重新选择"); return }
        if (c.status == MediaSniffer.Status.WEB_ONLY) { showWebPlayerCandidate(tab, c); return }
        if (c.status == MediaSniffer.Status.PROTECTED) {
            val dialog = AlertDialog.Builder(this).setTitle(BrowserMediaPresentation.title(c))
                .setMessage(c.evidence.take(500).ifBlank { "此资源有保护信息，当前播放器不支持对应授权方式。" } +
                    "\n\n此状态只针对该资源或明确关联的清单组，不代表本页其他视频不可播放。请使用网页提供的播放方式。")
                .setNegativeButton("返回网页", null)
            if (BrowserMediaHandoffContract.validHttpUri(c.url)) {
                dialog.setNeutralButton("复制播放链接") { _, _ -> copyMedia(tab, c) }
            }
            dialog.show()
            return
        }
        AlertDialog.Builder(this).setCustomTitle(mediaTitle(BrowserMediaPresentation.title(c), BrowserMediaPresentation.metadata(c)))
            .setItems(arrayOf("复制播放链接", "使用其他播放器", "选择备用播放地址", "资源详情")) { _, which ->
                val latest = currentCandidate(tab, c) ?: run { showMessage("网页已变化，请重新选择"); return@setItems }
                when (which) {
                    0 -> copyMedia(tab, latest)
                    1 -> externalPlayer(tab, latest)
                    2 -> showTrialSelection(tab, latest)
                    3 -> showMediaDetails(tab, latest)
                }
            }.setNegativeButton("关闭", null).show()
    }
    private fun playMedia(tab: Tab, original: MediaSniffer.Candidate) {
        if (original.kind == "PAGE") {
            val link = currentCandidate(tab, original)?.takeIf { resumed }
            if (link == null || !tab.frameSources.contains(link.sourceDocumentUrl, link.pageGeneration)) {
                showMessage("页面或入口已变化，请刷新媒体列表")
                return
            }
            dismissMediaPanel()
            tab.mainMediaNavigation.expectPreview(link.url)
            tab.browser?.loadUrl(link.url)
            return
        }
        performMediaAction(tab, original, "play")
    }
    private fun saveMediaFile(tab: Tab, original: MediaSniffer.Candidate) {
        performMediaAction(tab, original, "save")
    }
    private fun performMediaAction(tab: Tab, original: MediaSniffer.Candidate, operation: String) {
        val current = currentCandidate(tab, original)?.takeIf { resumed }
            ?: run { showMessage("网页或资源已变化，请重新选择"); return }
        if (currentPlaybackCandidate(tab, current) != null) {
            val candidates = if (operation == "play")
                tab.sniffer.automaticPlaybackCandidates(current.id, current.pageGeneration) else listOf(current)
            sendTrialPlayback(tab, candidates, operation)
        }
        else if (current.status == MediaSniffer.Status.WEB_ONLY &&
            BrowserMediaPresentation.hasPlaybackAlternative(current, tab.sniffer.groupedSnapshot()))
            showPagePlaybackCandidates(tab, current, operation, directIfSingle = true)
        else showCandidate(tab, current)
    }
    private fun showMediaDetails(tab: Tab, original: MediaSniffer.Candidate) {
        val c = currentCandidate(tab, original) ?: return
        val detail = buildString {
            append(BrowserMediaPresentation.metadata(c)).append('\n')
            BrowserMediaPresentation.groupStatus(mediaChildren(tab, c.id)).takeIf { it.isNotBlank() }
                ?.let { append(it).append('\n') }
            append("来源页：").append(MediaRequestContext.redactedUrl(c.pageUrl)).append('\n')
            if (c.sourceDocumentUrl.isNotBlank() && c.sourceDocumentUrl != c.pageUrl)
                append("播放器所在页：").append(MediaRequestContext.redactedUrl(c.sourceDocumentUrl)).append('\n')
            append("资源：").append(MediaRequestContext.redactedUrl(c.url)).append('\n')
            append("发现：").append(when (c.source) {
                MediaSniffer.Source.REQUEST -> "WebView 请求观察"
                MediaSniffer.Source.DOM -> "网页媒体元素"
                MediaSniffer.Source.PERFORMANCE -> "网页资源加载记录（有限 GET 核验）"
                MediaSniffer.Source.MANIFEST -> "播放清单"
                else -> "有限网络验证"
            }).append(" · ").append(BrowserMediaPresentation.statusLabel(c))
            c.resolution?.let { append("\n清晰度：").append(it) }
            c.durationSeconds?.let { append("\n清单时长：").append("%.1f".format(it)).append(" 秒") }
            c.sizeBytes?.let { append("\n服务器声明大小：").append(it).append(" 字节") }
            if (c.variants.isNotEmpty()) append("\n${c.variants.size} 种版本已归组；在 Media 中选择清晰度及音轨后保存")
            if (c.audioTracks.isNotEmpty()) append("\n音轨：").append(c.audioTracks.joinToString("、") {
                it.name + (it.language?.let { language -> " ($language)" } ?: "")
            })
            append("\n播放优先开始，配套新版 Media 在后台准备完整缓存；点击保存后，缓存完成会自动生成文件。来源信息只交给配套 Media。")
            if (c.evidence.isNotBlank()) append('\n').append(c.evidence.take(300))
        }
        AlertDialog.Builder(this).setCustomTitle(mediaTitle(BrowserMediaPresentation.title(c), detail))
            .setItems(arrayOf("核验下载能力", "查看清晰度与音轨核验结果")) { _, which ->
                val latest = currentCandidate(tab, c) ?: run { showMessage("网页已变化，请重新选择"); return@setItems }
                when (which) {
                    0 -> confirmProbe(tab, listOf(MediaSniffer.Potential(latest.url, latest.safeHeaders,
                        latest.contextIdentity, latest.pageGeneration)))
                    1 -> showMediaVariants(tab, latest)
                }
            }.setNegativeButton("关闭", null).show()
    }
    private fun showWebPlayerCandidate(tab: Tab, candidate: MediaSniffer.Candidate) {
        val detail = "这是网页创建的内部播放地址，不能作为独立文件交给 Media。" +
            "它不代表视频必然受保护；可能还需要找到播放清单或媒体文件。\n\n" +
            "先在网页点播放，再检查页面或继续检测 20 秒。发现的其他地址可直接试播；可能属于本页其他视频，请核对后选择。"
        AlertDialog.Builder(this).setCustomTitle(mediaTitle(BrowserMediaPresentation.title(candidate), detail))
            .setItems(arrayOf("检查页面", "继续检测 20 秒", "查看本页可试播资源")) { _, which ->
                val current = currentCandidate(tab, candidate)
                if (current?.status != MediaSniffer.Status.WEB_ONLY) {
                    showMessage("资源状态已变化，请重新查看媒体列表"); return@setItems
                }
                when (which) {
                    0 -> scanDom(tab, showResults = true)
                    1 -> {
                        val started = startLateMediaObservation(tab, manual = true)
                        scanDom(tab)
                        showMessage(if (started) "继续在当前网页检测 20 秒，请播放目标媒体后查看列表" else
                            if (domAssistEnabled) "动态页面辅助已开启，请播放目标媒体后查看列表" else "当前网页无法继续检测，请刷新后重试")
                    }
                    2 -> showPagePlaybackCandidates(tab, current)
                }
            }.setNegativeButton("返回网页", null).show()
    }
    private fun showPagePlaybackCandidates(tab: Tab, original: MediaSniffer.Candidate,
                                           operation: String = "play", directIfSingle: Boolean = false) {
        val current = currentCandidate(tab, original) ?: return
        if (current.status == MediaSniffer.Status.PROTECTED) return
        val playable = BrowserMediaPresentation.orderedCandidates(tab.sniffer.groupedSnapshot()).filter {
            it.pageUrl == current.pageUrl && it.pageGeneration == current.pageGeneration &&
                tab.sniffer.playbackCandidate(it.id, it.pageGeneration) != null
        }
        if (playable.isEmpty()) {
            showMessage("本页还没有可独立试播的地址，请先播放并继续检测；也可留在网页播放")
            return
        }
        if (directIfSingle && playable.size == 1) {
            val selected = currentPlaybackCandidate(tab, playable.single())
            if (selected != null) performMediaAction(tab, selected, operation)
            else showMessage("网页或资源状态已变化，请重新检查")
            return
        }
        AlertDialog.Builder(this).setCustomTitle(mediaTitle(if (operation == "save") "选择保存的资源" else "选择播放的资源",
            "本页有多个媒体地址，请选择目标视频。"))
            .setItems(playable.map { BrowserMediaPresentation.row(it) }.toTypedArray()) { _, index ->
                val selected = currentPlaybackCandidate(tab, playable[index])
                if (selected != null) performMediaAction(tab, selected, operation)
                else showMessage("网页或资源状态已变化，请重新检查")
            }.setNegativeButton("返回网页", null).show()
    }
    private fun showMediaVariants(tab: Tab, original: MediaSniffer.Candidate) {
        val c = currentCandidate(tab, original) ?: return
        val children = mediaChildren(tab, c.id)
        if (children.isEmpty()) { showMessage("当前没有独立的清晰度或音轨子清单"); return }
        val labels = children.map { child ->
            val label = if (child.isAudioTrack) c.audioTracks.firstOrNull { it.url == child.url }?.name ?: "独立音轨"
                else child.resolution?.let(BrowserMediaPresentation::quality) ?: "视频子清单"
            "$label · ${BrowserMediaPresentation.statusLabel(child)}\n${child.evidence.take(180)}"
        }
        AlertDialog.Builder(this).setTitle("清晰度与音轨 · 清单标注")
            .setItems(labels.toTypedArray()) { _, _ ->
                showMessage("清晰度与音轨在 Media 保存时选择；交接保留完整主清单")
            }.setNegativeButton("关闭", null).show()
    }
    private fun confirmProbe(tab: Tab, targets: List<MediaSniffer.Potential>) {
        if (targets.isEmpty()) { showMessage("尚无可验证的 HTTP(S) 媒体线索，请先播放网页媒体"); return }
        if (mediaProbing || mediaAutoVerifier.isBusy) { showMessage("媒体验证正在进行，请等待结果"); return }
        val generation = tab.sniffer.generation()
        val allowed = targets.filter { target -> target.pageGeneration == generation && canProbeNow(tab, target) }
            .take(MediaProbePolicy.MAX_PROBES_PER_SCAN)
        if (allowed.isEmpty()) { showMessage("受保护或仅网页内可播的资源不能验证导出"); return }
        val pageOrigin = MediaRequestContext.origin(tab.url)
        val loopback = pageOrigin?.let { runCatching { java.net.URI(it).host }.getOrNull() } in setOf("127.0.0.1", "localhost", "[::1]")
        val localTest = BuildConfig.DEBUG && loopback && allowed.all { MediaRequestContext.origin(it.url) == pageOrigin }
        AlertDialog.Builder(this).setTitle(if (localTest) "验证本机测试资源？（Debug）" else "有限验证媒体？")
            .setMessage("本次最多检查 ${allowed.size} 条资源；并发最多 2，每条最多 8 秒、读取 32 KiB、3 次跳转。不携带 Cookie 或 Authorization，不抓取视频分片或保护密钥。" +
                if (localTest) "\n\n仅本次允许本机测试来源 $pageOrigin。" else "\n私网地址不在此验证范围内。")
            .setPositiveButton("验证") { _, _ ->
                if (currentTab() !== tab || generation != tab.sniffer.generation() || !sniffingEnabled) return@setPositiveButton
                val verifier = if (localTest) MediaProbeVerifier.forLocalTests(pageOrigin!!) else MediaProbeVerifier()
                val fresh = allowed.filter { canProbeNow(tab, it) }
                if (fresh.isNotEmpty()) runProbe(tab, fresh, verifier) else showMessage("资源状态已变化，请重新检查")
            }.setNegativeButton("取消", null).show()
    }
    private fun canProbeNow(tab: Tab, target: MediaSniffer.Potential): Boolean =
        tab.sniffer.canProbe(target.url, target.contextIdentity, target.pageGeneration)

    private fun runProbe(tab: Tab, targets: List<MediaSniffer.Potential>, verifier: MediaProbeVerifier,
        forSave: Boolean = false,
        onComplete: (() -> Unit)? = null) {
        if (mediaProbing || mediaAutoVerifier.isBusy) { showMessage("媒体验证正在进行，请等待结果"); return }
        mediaAutoVerifier.pause()
        mediaProbing = true
        val cancellation = MediaProbeVerifier.Cancellation().also { manualProbeCancellation = it }
        val requestGeneration = ++manualProbeGeneration
        val generation = tab.sniffer.generation()
        val left = AtomicInteger(targets.size)
        val workers = mediaProbeWorkers ?: Executors.newFixedThreadPool(2) { task ->
            Thread(task, "browser-media-verify").apply { isDaemon = true }
        }.also { mediaProbeWorkers = it }
        if (onComplete == null) showMessage("正在有限验证 ${targets.size} 条媒体资源…")
        for (target in targets) workers.execute {
            try {
                val allowed = if (forSave) tab.sniffer.canProbeForSave(target.url, target.contextIdentity, target.pageGeneration)
                    else canProbeNow(tab, target)
                if (observedActiveTab === tab && resumed && tab.sniffer.generation() == generation && sniffingEnabled && !Thread.currentThread().isInterrupted && allowed) {
                    val result = verifier.verify(target.url, target.safeHeaders, cancellation)
                    if (!cancellation.isCancelled && observedActiveTab === tab && resumed)
                        tab.sniffer.observeProbeResult(target.url, result, target.contextIdentity, target.pageGeneration)
                }
            } finally {
                if (left.decrementAndGet() == 0) runOnUiThread {
                    if (manualProbeGeneration != requestGeneration) return@runOnUiThread
                    mediaProbing = false
                    manualProbeCancellation = null
                    if (resumed && !isFinishing && !isDestroyed && currentTab() === tab && tab.sniffer.generation() == generation) {
                        updateChrome(); refreshMediaPanel()
                        if (onComplete != null) onComplete() else {
                            showMessage("有限验证已结束；请查看每条资源状态")
                            scanMediaAutomatically()
                        }
                    }
                }
            }
        }
    }
    private fun cancelManualProbes() {
        clearPendingMediaSave()
        manualProbeGeneration++
        manualProbeCancellation?.cancel(); manualProbeCancellation = null
        mediaProbeWorkers?.shutdownNow(); mediaProbeWorkers = null
        mediaProbing = false
    }
    private fun clearPendingMediaSave() {
        pendingMediaSave = null
        mediaSaveProgress?.dismiss(); mediaSaveProgress = null
    }
    private fun mediaRequest(tab: Tab, c: MediaSniffer.Candidate, operation: String) =
        BrowserMediaHandoffContract.prepare(operation, c.url, BrowserMediaPresentation.title(c),
            c.mimeType, c.pageUrl, c.safeHeaders)

    private fun sendMedia(tab: Tab, candidate: MediaSniffer.Candidate, operation: String) {
        if (operation == "play") { sendTrialPlayback(tab, listOf(candidate)); return }
        if (!resumed || isFinishing || isDestroyed) return
        val c = currentCandidate(tab, candidate) ?: run {
            showMessage("网页或资源已变化，请重新选择")
            Toast.makeText(this, "网页或资源已变化，请重新选择", Toast.LENGTH_SHORT).show()
            return
        }
        if (pendingMediaRequestId != null) {
            showMediaSaveFeedback(tab, c, operation, "上一保存请求仍在等待回执，请先在 Media 检查任务。本次没有重复提交。", pendingTask = true)
            return
        }
        pendingMediaSave?.let { pending ->
            if (currentCandidate(pending.tab, pending.candidate) != null) {
                showMessage("正在准备保存，完成后会自动继续，请勿重复点击")
                mediaSaveProgress?.let { if (!it.isShowing) it.show() }
                return
            }
            cancelManualProbes()
        }
        if (!c.canDownload && !tab.sniffer.canProbeForSave(c.url, c.contextIdentity, c.pageGeneration)) {
            showMediaSaveUnavailable(tab, c, operation)
            return
        }
        // An explicit save owns this one bounded check; unrelated background work must not block it.
        mediaAutoVerifier.pause()
        cancelManualProbes()
        val latest = currentCandidate(tab, c) ?: return
        if (latest.canDownload) launchMediaSave(tab, latest, operation)
        else if (tab.sniffer.canProbeForSave(latest.url, latest.contextIdentity, latest.pageGeneration)) {
            prepareMediaSave(tab, latest, operation)
        } else showMediaSaveUnavailable(tab, latest, operation)
    }
    private fun prepareMediaSave(tab: Tab, candidate: MediaSniffer.Candidate, operation: String) {
        val pending = PendingMediaSave(tab, candidate, operation)
        pendingMediaSave = pending
        val title = if (operation == "play_and_save") "正在准备边下边播" else "正在准备保存媒体"
        showMessage("$title，完成后会自动继续…")
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setMessage("正在检查这个资源的保存条件（最多 8 秒）。符合条件后会自动继续，无需再次点击。")
            .setNegativeButton("取消") { _, _ -> if (pendingMediaSave === pending) cancelManualProbes() }
            .setOnCancelListener { if (pendingMediaSave === pending) cancelManualProbes() }
        if (currentPlaybackCandidate(tab, candidate) != null) {
            dialog.setPositiveButton("仅播放") { _, _ ->
                if (pendingMediaSave === pending) {
                    cancelManualProbes()
                    sendTrialPlayback(tab, listOf(candidate))
                }
            }
        }
        mediaSaveProgress = dialog.show()
        val target = MediaSniffer.Potential(candidate.url, candidate.safeHeaders,
            candidate.contextIdentity, candidate.pageGeneration)
        runProbe(tab, listOf(target), mediaSaveVerifier, forSave = true) {
            if (pendingMediaSave !== pending) return@runProbe
            clearPendingMediaSave()
            val latest = currentCandidate(tab, candidate)?.takeIf { resumed } ?: return@runProbe
            // No recursive sendMedia: a failed check cannot start another check or submit an old intent.
            if (latest.id != candidate.id) {
                showMediaSaveFeedback(tab, latest, operation, "资源已归入其他媒体清单，请重新选择要保存的资源。")
            } else if (latest.canDownload) launchMediaSave(tab, latest, operation)
            else showMediaSaveUnavailable(tab, latest, operation)
        }
    }
    private fun showMediaSaveUnavailable(tab: Tab, c: MediaSniffer.Candidate, operation: String) {
        val detail = when (c.status) {
            MediaSniffer.Status.NEEDS_CONTEXT -> "保存请求不携带网页登录凭据，当前下载检查未通过。仅播放可以临时使用网页上下文。"
            MediaSniffer.Status.ENCRYPTED -> c.evidence.take(320).ifBlank {
                "此清单使用标准 AES-128，但当前清单尚未满足保存条件；可以继续播放。"
            }
            MediaSniffer.Status.EXPIRED -> "媒体链接可能已过期，请刷新网页重新获取地址。"
            else -> c.evidence.take(320).ifBlank { "当前资源未满足保存条件，可以先播放或返回网页。" }
        }
        showMediaSaveFeedback(tab, c, operation, BrowserMediaPresentation.statusLabel(c) + "；当前未满足保存条件。\n\n" + detail)
    }
    private fun launchMediaSave(tab: Tab, candidate: MediaSniffer.Candidate, operation: String) {
        val c = currentCandidate(tab, candidate)?.takeIf { resumed && it.canDownload } ?: return
        if (pendingMediaRequestId != null) {
            showMediaSaveFeedback(tab, c, operation, "上一保存请求仍在等待回执，请先在 Media 检查任务。本次没有重复提交。", pendingTask = true)
            return
        }
        val request = try { mediaRequest(tab, c, operation) }
            catch (_: IllegalArgumentException) {
                showMediaSaveFeedback(tab, c, operation, "媒体请求格式不受支持，本次没有发送保存请求。")
                return
            }
        val result = BrowserMediaHandoffSender.launch(this, request, MEDIA_PLAYER_REQUEST, c.canHandoff,
            requiresIdentityAes128 = c.status == MediaSniffer.Status.ENCRYPTED)
        if (result.status == BrowserMediaHandoffSender.LaunchStatus.STARTED) pendingMediaRequestId = request.requestId
        showMessage(result.message)
        if (result.status == BrowserMediaHandoffSender.LaunchStatus.NOT_INSTALLED ||
            result.status == BrowserMediaHandoffSender.LaunchStatus.INCOMPATIBLE) {
            AlertDialog.Builder(this).setTitle("Media 不可用").setMessage(result.message)
                .setPositiveButton("选择外部播放器") { _, _ -> externalPlayer(tab, c) }
                .setNeutralButton("复制播放链接") { _, _ -> copyMedia(tab, c) }
                .setNegativeButton("返回网页", null).show()
        } else if (result.status != BrowserMediaHandoffSender.LaunchStatus.STARTED) {
            showMediaSaveFeedback(tab, c, operation, result.message)
        }
    }
    /** Save refusal must remain visible after the resource action dialog dismisses. */
    private fun showMediaSaveFeedback(tab: Tab, candidate: MediaSniffer.Candidate, operation: String,
        message: String, pendingTask: Boolean = false) {
        showMessage(message)
        if (!resumed || isFinishing || isDestroyed) return
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (operation == "play_and_save") "暂不能边下边播" else "暂不能保存媒体")
            .setMessage(message).setNegativeButton("返回", null)
        if (currentPlaybackCandidate(tab, candidate) != null) {
            dialog.setPositiveButton("仅试播") { _, _ -> sendTrialPlayback(tab, listOf(candidate)) }
        }
        if (pendingTask) {
            dialog.setNeutralButton("查看 Media 任务") { _, _ -> openMediaLibrary() }
        } else if (candidate.status == MediaSniffer.Status.UNVERIFIED && !mediaProbing && tab.sniffer.canProbe(
                candidate.url, candidate.contextIdentity, candidate.pageGeneration)) {
            dialog.setNeutralButton("重新尝试") { _, _ ->
                val latest = currentCandidate(tab, candidate) ?: return@setNeutralButton
                sendMedia(tab, latest, operation)
            }
        }
        dialog.show()
    }
    private fun openMediaLibrary() {
        if (pendingLibraryRequestId != null) { showMessage("媒体库入口仍在等待回执"); return }
        val request = BrowserMediaHandoffContract.prepare("open_library")
        val result = BrowserMediaHandoffSender.launch(this, request, MEDIA_LIBRARY_REQUEST, true)
        if (result.status == BrowserMediaHandoffSender.LaunchStatus.STARTED) pendingLibraryRequestId = request.requestId
        showMessage(result.message)
    }
    private fun externalPlayer(tab: Tab, candidate: MediaSniffer.Candidate) {
        val c = currentPlaybackCandidate(tab, candidate) ?: run { showMessage("当前资源无法独立试播，请返回网页或查看具体原因"); return }
        AlertDialog.Builder(this).setTitle("选择外部播放器？")
            .setMessage("仅交付你选择的媒体 URL 与类型，不发送请求头或网页登录凭据。MX Player 等播放器的 HLS、DASH、认证支持各不相同，可能无法播放。含临时签名的链接将随此操作交给所选播放器。")
            .setPositiveButton("选择播放器") { _, _ ->
                val latest = currentPlaybackCandidate(tab, c) ?: return@setPositiveButton
                val request = runCatching { mediaRequest(tab, latest, "play") }.getOrNull()
                    ?: run { showMessage("媒体请求格式不受支持"); return@setPositiveButton }
                val result = BrowserMediaHandoffSender.launchExternalPlayer(this, request, true, true)
                if (result != BrowserMediaHandoffSender.ExternalResult.STARTED_CHOOSER) showMessage("没有可用播放器或系统拒绝交接：$result")
            }.setNegativeButton("取消", null).show()
    }
    private fun copyMedia(tab: Tab, candidate: MediaSniffer.Candidate) {
        val c = currentCandidate(tab, candidate)?.takeIf { resumed }
            ?: run { showMessage("网页或资源已变化，请重新选择播放链接"); return }
        val copied = BrowserMediaHandoffSender.copyMediaLink(this, c.url)
        showMessage(if (copied) "播放链接已复制；临时链接可能过期，单独打开可能仍需登录" else
            "此地址不是可复制的 HTTP/HTTPS 播放链接，请继续在网页中使用")
        if (!copied || Build.VERSION.SDK_INT < 33) Toast.makeText(this,
            if (copied) "播放链接已复制" else "此地址不能复制为播放链接", Toast.LENGTH_SHORT).show()
    }
    private fun selectWebFiles(tab: Tab, callback: android.webkit.ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams): Boolean {
        cancelFileSelection()
        if (currentTab() !== tab || !resumed) { callback.onReceiveValue(null); return true }
        val types = params.acceptTypes.filter { it.length <= 100 && Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.*+-]+").matches(it) }.take(16)
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (types.size == 1) types.single() else "*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        if (types.size > 1) picker.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        pendingFileCallback = callback; pendingFileTab = tab; pendingFileGeneration = tab.navigationGeneration
        fileRequestSequence = if (fileRequestSequence >= 16000) 5500 else fileRequestSequence + 1
        pendingFileRequestCode = fileRequestSequence
        return try { startActivityForResult(picker, fileRequestSequence); true }
        catch (_: RuntimeException) { cancelFileSelection(); showMessage("系统文件选择器不可用"); true }
    }
    private fun cancelFileSelection() {
        val callback = pendingFileCallback
        pendingFileCallback = null; pendingFileTab = null; pendingFileRequestCode = null
        callback?.onReceiveValue(null)
    }
    private fun handleBrowserResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == pendingFileRequestCode) {
            val callback = pendingFileCallback ?: return
            val tab = pendingFileTab
            pendingFileCallback = null; pendingFileTab = null; pendingFileRequestCode = null
            if (resultCode != RESULT_OK || tab == null || currentTab() !== tab ||
                tab.navigationGeneration != pendingFileGeneration || isFinishing || isDestroyed) {
                callback.onReceiveValue(null); return
            }
            val safe = runCatching {
                val uris = mutableListOf<Uri>()
                data?.clipData?.let { clip ->
                    for (i in 0 until minOf(clip.itemCount, 16)) clip.getItemAt(i).uri?.let { uris += it }
                }
                data?.data?.let { if (it !in uris) uris += it }
                uris.filter { it.scheme == "content" }.take(16)
            }.getOrDefault(emptyList())
            callback.onReceiveValue(safe.takeIf { it.isNotEmpty() }?.toTypedArray())
            return
        }
        if (requestCode == MEDIA_PLAYER_REQUEST) {
            val expected = pendingMediaRequestId ?: return
            val result = BrowserMediaHandoffSender.receive(resultCode, data, expected)
            if (result.status != BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT) pendingMediaRequestId = null
            showMessage(result.message)
            if (result.needsTaskAttention && !isFinishing && !isDestroyed) {
                AlertDialog.Builder(this).setTitle("任务已接收，页面未打开")
                    .setMessage(result.message)
                    .setPositiveButton("查看 Media 任务") { _, _ -> openMediaLibrary() }
                    .setNegativeButton("知道了", null).show()
            }
        }
        if (requestCode == MEDIA_TRIAL_REQUEST) {
            val expected = pendingTrialRequestId ?: return
            pendingTrialRequestId = null // The receiver owns task persistence; this acknowledges handoff only.
            val result = BrowserMediaHandoffSender.receiveTrial(resultCode, data, expected, pendingTrialOperation)
            pendingTrialOperation = "play"
            showMessage(result.message)
        }
        if (requestCode == MEDIA_LIBRARY_REQUEST) {
            val expected = pendingLibraryRequestId ?: return
            pendingLibraryRequestId = null
            val result = BrowserMediaHandoffSender.receive(resultCode, data, expected)
            showMessage(when (result.status) {
                BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT -> "未确认媒体库是否打开，请直接在 Media 查看"
                BrowserMediaHandoffSender.ReceiptStatus.ACCEPTED,
                BrowserMediaHandoffSender.ReceiptStatus.REUSED -> "Media 已接受打开媒体库请求"
                else -> result.message
            })
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        siteAccess.onPermissionsResult(requestCode)
    }

}
