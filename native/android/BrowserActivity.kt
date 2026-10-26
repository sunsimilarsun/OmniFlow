package dev.omniflow.omniflow

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.DownloadManager
import android.Manifest
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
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
import android.widget.Toast
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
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
class BrowserActivity : Activity() {
    companion object {
        const val EXTRA_URL = "omniflow.browserUrl"
        const val EXTRA_OPEN_READER = "omniflow.browser.openReader"
        private const val STATE_URLS = "omniflow.browser.tabs"
        private const val STATE_TITLES = "omniflow.browser.titles"
        private const val STATE_ACTIVE = "omniflow.browser.active"
        private const val MAX_TABS = 8
        private const val MEDIA_PLAYER_REQUEST = 5201
        private const val MEDIA_DOWNLOAD_NOTIFICATION_REQUEST = 5212
    }

    private data class Tab(
        @Volatile var url: String,
        var title: String = "",
        var browser: WebView? = null,
        var loadFailed: Boolean = false,
        val blockedCount: AtomicInteger = AtomicInteger(),
        val sniffer: MediaSniffer = MediaSniffer()
    )

    private val tabs = ArrayList<Tab>()
    private var active = 0
    private lateinit var root: FrameLayout
    private lateinit var mainLayout: LinearLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var back: TextView
    private lateinit var forward: TextView
    private lateinit var tabCount: TextView
    private lateinit var cleanupButton: TextView
    private lateinit var history: BrowserHistoryStore
    private lateinit var sitePreferences: BrowserSitePreferences
    private lateinit var subscriptions: BrowserSubscriptionManager
    private var filterGeneration: Long = 0L
    private var mediaScanGeneration = 0
    private var mediaProbing = false
    private var lastMediaFailure = ""
    private var pendingMediaSave: Pair<MediaSniffer.Candidate, String>? = null
    // Created only after explicit deep sniff, never by Router or browser startup.
    private var mediaProbeWorkers: ExecutorService? = null
    // User-initiated media index lookup only, not Router startup.
    private var savedMediaWorker: ExecutorService? = null
    private var readerPanel: View? = null
    private var readerRequestId = 0
    private var pendingExplicitReader = false
    private var readerFontSp = 18f
    private var fullScreenView: View? = null
    private var fullScreenCallback: WebChromeClient.CustomViewCallback? = null

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(244, 249, 248)
        window.navigationBarColor = Color.rgb(244, 249, 248)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        history = BrowserHistoryStore(this)
        sitePreferences = BrowserSitePreferences(this)
        subscriptions = BrowserSubscriptionManager.get(this)
        filterGeneration = subscriptions.snapshotGeneration()
        buildChrome()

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
        setIntent(incoming)
        pendingExplicitReader = incoming.getBooleanExtra(EXTRA_OPEN_READER, false)
        addTab(incoming.getStringExtra(EXTRA_URL), showInvalid = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList(STATE_URLS,
            ArrayList(tabs.map { it.browser?.url ?: it.url }))
        outState.putStringArrayList(STATE_TITLES, ArrayList(tabs.map { it.title }))
        outState.putInt(STATE_ACTIVE, active)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        currentBrowser()?.onResume()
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
        mediaScanGeneration++
        mediaProbeWorkers?.shutdownNow()
        mediaProbeWorkers = null
        savedMediaWorker?.shutdownNow()
        savedMediaWorker = null
        savedMediaWorker?.shutdownNow()
        savedMediaWorker = null
        dismissReader()
        leaveFullscreen()
        for (tab in tabs) {
            tab.browser?.let { browser ->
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
        root = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val addressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(244, 249, 248))
        }
        address = EditText(this).apply {
            hint = "输入网址"
            textSize = 15f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                     event.action == KeyEvent.ACTION_DOWN)) {
                    navigateTyped()
                    true
                } else false
            }
        }
        addressRow.addView(address, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            leftMargin = dp(8)
        })
        addressRow.addView(chromeButton("前往") { navigateTyped() })
        mainLayout.addView(addressRow)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        mainLayout.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
        ))

        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(244, 249, 248))
        }
        back = chromeButton("←") { currentBrowser()?.let { if (it.canGoBack()) it.goBack() } }
        forward = chromeButton("→") { currentBrowser()?.let { if (it.canGoForward()) it.goForward() } }
        actions.addView(back, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(forward, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(chromeButton("刷新") {
            currentBrowser()?.let { if (it.url != BrowserUrlPolicy.BLANK) it.reload() }
        }, LinearLayout.LayoutParams(0, dp(48), 1.3f))
        cleanupButton = chromeButton("净化") { showCleanupMenu() }
        actions.addView(cleanupButton, LinearLayout.LayoutParams(0, dp(48), 1.3f))
        actions.addView(chromeButton("媒体") { showMediaCandidates() },
            LinearLayout.LayoutParams(0, dp(48), 1.2f))
        actions.addView(chromeButton("历史") { showHistory() },
            LinearLayout.LayoutParams(0, dp(48), 1.3f))
        tabCount = chromeButton("标签 1") { showTabs() }
        actions.addView(tabCount, LinearLayout.LayoutParams(0, dp(48), 1.4f))
        actions.addView(chromeButton("+") { addTab(null) },
            LinearLayout.LayoutParams(0, dp(48), .8f))
        mainLayout.addView(actions)

        status = TextView(this).apply {
            setPadding(dp(13), dp(8), dp(13), dp(8))
            setBackgroundColor(Color.rgb(255, 245, 229))
            setTextColor(Color.rgb(104, 55, 10))
            visibility = View.GONE
            setOnClickListener { visibility = View.GONE }
        }
        mainLayout.addView(status)

        webContainer = FrameLayout(this)
        mainLayout.addView(webContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(mainLayout, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    private fun currentTab(): Tab? = tabs.getOrNull(active)
    private fun currentBrowser(): WebView? = currentTab()?.browser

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
        address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
        status.visibility = View.GONE
        warnIfCleartext(tab.url)
        updateChrome()
    }

    private fun createWebView(tab: Tab) {
        val browser = WebView(this)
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
                if (BrowserUrlPolicy.isNetworkUrl(link)) return false
                if (tabs.getOrNull(active) === tab) {
                    showMessage("此链接不属于 HTTP/HTTPS 网页，未自动调用外部应用。")
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                if (currentTab() === tab) dismissReader()
                tab.blockedCount.set(0)
                tab.sniffer.clear()
                mediaScanGeneration++
                tab.loadFailed = false
                tab.url = url ?: tab.url
                if (currentTab() === tab) {
                    progress.visibility = View.VISIBLE
                    progress.progress = 0
                    address.setText(if (tab.url == BrowserUrlPolicy.BLANK) "" else tab.url)
                    status.visibility = View.GONE
                    warnIfCleartext(tab.url)
                    updateChrome()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                val loadedUrl = url ?: return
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
                if (!tab.loadFailed && BrowserUrlPolicy.isNetworkUrl(loadedUrl)) {
                    history.record(loadedUrl, tab.title)
                }
                if (currentTab() === tab) {
                    progress.visibility = View.GONE
                    address.setText(if (loadedUrl == BrowserUrlPolicy.BLANK) "" else loadedUrl)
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
        currentTab()?.let { tab ->
            tab.url = normalized
            (tab.browser ?: run { createWebView(tab); tab.browser })?.loadUrl(normalized)
        }
    }

    private fun updateChrome() {
        val browser = currentBrowser()
        back.alpha = if (browser?.canGoBack() == true) 1f else .4f
        forward.alpha = if (browser?.canGoForward() == true) 1f else .4f
        tabCount.text = "标签 " + tabs.size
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
        tab.browser?.let { browser ->
            browser.stopLoading()
            webContainer.removeView(browser)
            browser.destroy()
        }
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

    private fun showMediaList(tab: Tab) {
        if (currentTab() !== tab) return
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
            addView(TextView(this@BrowserActivity).apply {
                text = "媒体资源（${found.size}）"
                textSize = 20f
                setTextColor(Color.rgb(28, 38, 39))
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@BrowserActivity).apply {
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
                    .setItems(arrayOf("独立播放", "保存并播放",
                        "复制资源链接", "查找旧签名的已存版本", "查看已保存媒体")) { _, which ->
                        when (which) {
                            0 -> openMediaPlayer(chosen, tab.title)
                            1 -> confirmMediaSave(chosen, tab.title)
                            2 -> {
                                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow 媒体", chosen.url))
                                Toast.makeText(this, "媒体链接已复制", Toast.LENGTH_SHORT).show()
                            }
                            3 -> showLikelySavedMatches(chosen)
                            4 -> startActivity(Intent(this, MediaDownloadsActivity::class.java))
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNeutralButton("深度识别") { _, _ -> confirmDeepProbe(tab) }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** User consent required before every bounded set of external HEAD/Range GET calls. */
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
                    if (remaining.decrementAndGet() == 0) {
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
        if (requestCode == MEDIA_PLAYER_REQUEST &&
            resultCode == MediaPlayerActivity.RESULT_TRY_OTHER) {
            lastMediaFailure = data?.getStringExtra(MediaPlayerActivity.EXTRA_MEDIA_ERROR)
                ?.take(90).orEmpty()
            currentTab()?.let { showMediaList(it) }
        }
    }

    /**
     * Same HTTPS origin/path with changed query may indicate a renewed signed
     * URL, but may also represent a completely different media resource.
     * Explicit selection is mandatory; the OLD completed record is played
     * cache-only without any new download or network fallback.
     */
    private fun querySavedMedia(
        candidate: MediaSniffer.Candidate,
        onResult: (List<Download>) -> Unit
    ) {
        // Access DownloadManager only on the main Looper. The cursor scan is
        // worker-only and cannot freeze WebView or the media candidate sheet.
        val index = try { MediaOfflineDownloads.getManager(this).downloadIndex }
            catch (error: Exception) {
                showMessage("无法打开已保存媒体索引：" + (error.message ?: "未知错误"))
                return
            }
        val generation = mediaScanGeneration
        val executor = savedMediaWorker ?: Executors.newSingleThreadExecutor { job ->
            Thread(job, "omniflow-saved-index").apply { isDaemon = true }
        }.also { savedMediaWorker = it }
        executor.execute {
            val outcome = runCatching {
                MediaOfflineDownloads.suggestCompletedByLocation(
                    index, candidate.url, candidate.kind)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != mediaScanGeneration)
                    return@runOnUiThread
                outcome.onSuccess(onResult)
                    .onFailure { error ->
                        showMessage("无法查询已保存媒体：" + (error.message ?: "未知错误"))
                    }
            }
        }
    }

    private fun showLikelySavedMatches(
        candidate: MediaSniffer.Candidate,
        preloaded: List<Download>? = null
    ) {
        if (preloaded == null) {
            querySavedMedia(candidate) { showLikelySavedMatches(candidate, it) }
            return
        }
        val matches = preloaded
        if (matches.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("没有找到同位置的已保存版本")
                .setMessage("媒体地址可能更换了域名或文件路径。可在完整下载列表中手动选择之前保存的资源。")
                .setPositiveButton("下载管理") { _, _ ->
                    startActivity(Intent(this, MediaDownloadsActivity::class.java))
                }
                .setNegativeButton("关闭", null).show()
            return
        }
        val header = TextView(this).apply {
            text = "仅同域名、同路径而签名参数不同，并不能证明是同一个视频。请选择要离线打开的旧版本。"
            textSize = 13f
            setPadding(dp(18), dp(12), dp(18), dp(10))
            setTextColor(Color.rgb(40, 60, 61))
        }
        val choices = matches.map { item ->
            "已保存 · " + MediaDownloadPresentation.humanBytes(item.bytesDownloaded) +
                " · " + java.text.DateFormat.getDateTimeInstance().format(
                    java.util.Date(item.updateTimeMs))
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("可能匹配的离线版本")
            .setCustomTitle(header)
            .setItems(choices) { _, index ->
                val saved = matches[index]
                AlertDialog.Builder(this)
                    .setTitle("打开这个已保存版本？")
                    .setMessage("两条链接的位置相同，但签名不同，媒体内容可能不同。只播放已存储的旧版本，不会下载当前页面的新链接。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("离线播放旧版本") { _, _ ->
                        startActivityForResult(Intent(this, MediaPlayerActivity::class.java).apply {
                            putExtra(MediaPlayerActivity.EXTRA_URL, saved.request.uri.toString())
                            putExtra(MediaPlayerActivity.EXTRA_KIND,
                                saved.request.data.toString(Charsets.UTF_8).ifBlank {
                                    MediaSniffer.detectKind(saved.request.uri.toString()).orEmpty()
                                })
                            putExtra(MediaPlayerActivity.EXTRA_TITLE, "已保存的旧版媒体")
                            putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, true)
                            putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, true)
                        }, MEDIA_PLAYER_REQUEST)
                    }.show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun confirmMediaSave(candidate: MediaSniffer.Candidate, pageTitle: String) {
        // An already completed identical URL is a playback action, not a new
        // download. It must not require download-notification permission.
        val existing = runCatching {
            MediaOfflineDownloads.reuseMode(this, candidate.url)
        }.getOrNull()
        when (existing) {
            MediaOfflineDownloads.ReuseMode.COMPLETED -> {
                openMediaPlayer(candidate, pageTitle, true, true)
                Toast.makeText(this, "从已保存媒体离线播放", Toast.LENGTH_SHORT).show()
                return
            }
            MediaOfflineDownloads.ReuseMode.IN_PROGRESS,
            MediaOfflineDownloads.ReuseMode.PAUSED,
            MediaOfflineDownloads.ReuseMode.FAILED -> {
                // Existing task is already persisted; reopening it is not a
                // new save request and must not need another confirmation.
                openMediaPlayer(candidate, pageTitle, true, false)
                Toast.makeText(this, "已找到之前的下载任务，未再次下载",
                    Toast.LENGTH_SHORT).show()
                return
            }
            MediaOfflineDownloads.ReuseMode.BUSY -> {
                showMessage("已有媒体任务正在更新，请从下载管理查看状态")
                return
            }
            else -> Unit
        }
        // Signed media URL query parameters rotate frequently. The same
        // origin/path is only a hint, never proof of the same video. Surface
        // the saved version before another potentially large download.
        if (existing == MediaOfflineDownloads.ReuseMode.NONE) {
            Toast.makeText(this, "正在检查已保存版本…", Toast.LENGTH_SHORT).show()
            querySavedMedia(candidate) { matches ->
                if (matches.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("可能已保存过此视频")
                        .setMessage("检测到同网站、同路径的已完成下载，但链接签名不同。" +
                            "它可能是同一个视频，也可能不是。可先播放旧版本，无需重新下载；" +
                            "或者明确选择下载当前新链接。")
                        .setNegativeButton("取消", null)
                        .setNeutralButton("查看已存版本") { _, _ ->
                            showLikelySavedMatches(candidate, matches)
                        }
                        .setPositiveButton("仍要保存新链接") { _, _ ->
                            confirmNewMediaSave(candidate, pageTitle)
                        }.show()
                } else {
                    confirmNewMediaSave(candidate, pageTitle)
                }
            }
            return
        }
        confirmNewMediaSave(candidate, pageTitle)
    }

    private fun confirmNewMediaSave(
        candidate: MediaSniffer.Candidate, pageTitle: String
    ) {
        AlertDialog.Builder(this)
            .setTitle("保存并播放媒体？")
            .setMessage("这是用户主动发起的永久保存任务，不同于临时播放缓存。" +
                "文件保存在应用私有目录，删除 App 时也会删除。" +
                "本阶段先支持有权保存的 MP4/HLS 点播；需要登录和 DRM 的资源可能失败。" +
                "下载期间会占用存储空间。")
            .setNegativeButton("取消", null)
            .setPositiveButton("保存并播放") { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                    pendingMediaSave = candidate to pageTitle
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                        MEDIA_DOWNLOAD_NOTIFICATION_REQUEST)
                } else enqueueAndPlayMedia(candidate, pageTitle)
            }.show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != MEDIA_DOWNLOAD_NOTIFICATION_REQUEST) return
        val pending = pendingMediaSave
        pendingMediaSave = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED && pending != null) {
            enqueueAndPlayMedia(pending.first, pending.second)
        } else showMessage("未获得下载通知权限，尚未开始保存")
    }

    private fun enqueueAndPlayMedia(candidate: MediaSniffer.Candidate, title: String) {
        try {
            val result = MediaOfflineDownloads.enqueue(
                this, candidate.url, candidate.kind, candidate.safeHeaders
            )
            when (result) {
                MediaOfflineDownloads.AddResult.STARTED ->
                    Toast.makeText(this, "已提交媒体保存任务", Toast.LENGTH_SHORT).show()
                MediaOfflineDownloads.AddResult.ALREADY_COMPLETE ->
                    Toast.makeText(this, "检测到已完成的下载，直接离线播放", Toast.LENGTH_SHORT).show()
                MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING ->
                    Toast.makeText(this, "继续复用已有下载任务", Toast.LENGTH_SHORT).show()
                MediaOfflineDownloads.AddResult.PAUSED ->
                    Toast.makeText(this, "已有暂停任务，可在播放器中继续下载", Toast.LENGTH_SHORT).show()
                MediaOfflineDownloads.AddResult.FAILED ->
                    Toast.makeText(this, "已有失败任务，可在播放器中重试", Toast.LENGTH_SHORT).show()
                MediaOfflineDownloads.AddResult.BUSY -> {
                    showMessage("媒体下载任务正在更新，请稍后重试")
                    return
                }
                MediaOfflineDownloads.AddResult.THROTTLED -> {
                    showMessage("短时间保存请求过多，请稍后再保存")
                    return
                }
            }
            openMediaPlayer(candidate, title, true,
                result == MediaOfflineDownloads.AddResult.ALREADY_COMPLETE)
        } catch (error: Exception) {
            showMessage("无法保存媒体：" + (error.message ?: "未知错误"))
        }
    }

    private fun openMediaPlayer(
        candidate: MediaSniffer.Candidate, pageTitle: String,
        useOffline: Boolean = false, cacheOnly: Boolean = false
    ) {
        if (MediaSniffer.safeHttpUrl(candidate.url) == null) {
            showMessage("拒绝非 HTTP/HTTPS 媒体链接")
            return
        }
        // Ordinary "独立播放" must also reuse a saved copy of the exact
        // same media URL. This lookup is only on explicit playback selection,
        // never on Router cold start or passive browser navigation.
        val reusable = if (useOffline) null else runCatching {
            MediaOfflineDownloads.reuseMode(this, candidate.url)
        }.getOrNull()
        val matchedDownload = reusable != null &&
            reusable != MediaOfflineDownloads.ReuseMode.NONE &&
            reusable != MediaOfflineDownloads.ReuseMode.BUSY
        val useSavedCache = useOffline || matchedDownload
        val playCacheOnly = cacheOnly ||
            reusable == MediaOfflineDownloads.ReuseMode.COMPLETED
        if (matchedDownload && !useOffline) {
            Toast.makeText(this,
                if (playCacheOnly) "已命中下载库，离线播放"
                else "已命中下载任务，复用已保存片段",
                Toast.LENGTH_SHORT).show()
        }
        lastMediaFailure = ""
        startActivityForResult(Intent(this, MediaPlayerActivity::class.java).apply {
            putExtra(MediaPlayerActivity.EXTRA_URL, candidate.url)
            putExtra(MediaPlayerActivity.EXTRA_KIND, candidate.kind)
            putExtra(MediaPlayerActivity.EXTRA_TITLE, pageTitle.take(120))
            putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, useSavedCache)
            putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, playCacheOnly)
            candidate.safeHeaders["Referer"]?.let {
                putExtra(MediaPlayerActivity.EXTRA_REFERER, it)
            }
            candidate.safeHeaders["User-Agent"]?.let {
                putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, it)
            }
        }, MEDIA_PLAYER_REQUEST)
    }

    /** The single B2 toolbar entry: opt-out, counters and reader extraction. */
    private fun showCleanupMenu() {
        val tab = currentTab() ?: return
        val documentUrl = tab.browser?.url ?: tab.url
        val filterEnabled = sitePreferences.filteringEnabled(documentUrl)
        val menu = PopupMenu(this, cleanupButton)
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
                5 -> {
                    startActivity(Intent(this, BrowserSubscriptionsActivity::class.java))
                    true
                }
                6 -> {
                    startActivity(Intent(this, MediaDownloadsActivity::class.java))
                    true
                }
                else -> false
            }
        }
        menu.show()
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
                    showMessage("创建下载任务失败：" + (error.message ?: "未知错误"))
                }
            }.show()
    }

    private fun leaveFullscreen() {
        val view = fullScreenView ?: return
        root.removeView(view)
        fullScreenView = null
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
        status.text = message
        status.visibility = View.VISIBLE
    }
}
