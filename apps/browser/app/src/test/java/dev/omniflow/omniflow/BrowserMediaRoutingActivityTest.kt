package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.Button
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Activity request observation -> selection -> actual V2 Intent; no remote network or Chromium claim. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserMediaRoutingActivityTest {
    private val top = "https://example.org/watch"
    private val frame = "https://embed.example/player?id=one"
    private val media = "https://cdn.example/video.mp4?signature=fixture%2Bexact"

    private fun invoke(receiver: Any, name: String, vararg args: Any?): Any? = receiver.javaClass.declaredMethods
        .single { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(receiver, *args)
    private fun field(receiver: Any, name: String): Any? = receiver.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(receiver)
    private fun tab(activity: BrowserActivity): Any = invoke(activity, "currentTab")!!
    private fun sniffer(tab: Any) = field(tab, "sniffer") as MediaSniffer
    private fun browser(tab: Any) = field(tab, "browser") as WebView
    private fun frames(tab: Any) = field(tab, "frameSources") as BrowserMediaFrameSources

    private data class Harness(val controller: ActivityController<BrowserActivity>) : AutoCloseable {
        val activity: BrowserActivity get() = controller.get()
        override fun close() { controller.pause().stop().destroy() }
    }

    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        // Request routing and explicit playback must not depend on automatic network verification.
        val preferences = BrowserPreferences(context)
        preferences.save(preferences.read().copy(mediaAutoVerify = false))
        CookieManager.getInstance().removeAllCookies(null)
    }

    @Suppress("DEPRECATION")
    private fun installReceiver(context: Context, pageQueue: Boolean = false) {
        val manager = context.packageManager
        val signature = Signature(byteArrayOf(1, 2, 3, 4))
        val own = manager.getPackageInfo(context.packageName, 0)
        own.signatures = arrayOf(signature)
        shadowOf(manager).installPackage(own)
        val target = BrowserMediaHandoffContract.TARGET_PACKAGE
        val application = ApplicationInfo().apply { packageName = target; enabled = true }
        val receiver = ActivityInfo().apply {
            packageName = target; name = "dev.omniflow.media.MediaHandoffActivity"
            enabled = true; exported = true; applicationInfo = application
            metaData = Bundle().apply {
                putInt(BrowserMediaHandoffSender.PLAY_CACHE_EXPORT_CAPABILITY, 1)
                if (pageQueue) putInt(BrowserMediaHandoffSender.PAGE_RESOURCE_QUEUE_CAPABILITY, 1)
            }
        }
        shadowOf(manager).installPackage(PackageInfo().apply {
            packageName = target; applicationInfo = application; signatures = arrayOf(signature)
            activities = arrayOf(receiver)
        })
        shadowOf(manager).addResolveInfoForIntent(Intent(BrowserMediaHandoffContract.ACTION)
            .setPackage(target).addCategory(Intent.CATEGORY_DEFAULT), ResolveInfo().apply { activityInfo = receiver })
    }

    private fun harness(pageQueue: Boolean = false): Harness {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse(top))).create().start().resume().visible()
        installReceiver(controller.get(), pageQueue)
        invoke(controller.get(), "resetMediaDocument", tab(controller.get()), top)
        return Harness(controller)
    }

    private fun register(tab: Any, vararg documents: String) {
        frames(tab).register(documents.map { BrowserMediaFrameSources.Frame(it, top) }, sniffer(tab).generation())
    }

    private fun observe(tab: Any, url: String, source: String = top,
                        extraHeaders: Map<String, String> = emptyMap(), method: String = "GET", mainFrame: Boolean = false) {
        val request = object : WebResourceRequest {
            override fun getUrl() = Uri.parse(url)
            override fun isForMainFrame() = mainFrame
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = method
            override fun getRequestHeaders() = mapOf("Referer" to source) + extraHeaders
        }
        val view = browser(tab)
        shadowOf(view).webViewClient.shouldInterceptRequest(view, request)
    }

    private fun startDocument(tab: Any, url: String) {
        val view = browser(tab)
        view.loadUrl(url)
        shadowOf(view).webViewClient.onPageStarted(view, url, null)
    }

    private fun candidate(tab: Any, url: String) = sniffer(tab).snapshot().single { it.url == url }
    private fun associate(tab: Any, player: String, vararg urls: String) {
        for (url in urls) {
            val entry = candidate(tab, url)
            sniffer(tab).observeSource(url, entry.contextIdentity, entry.pageGeneration, entry.sourceDocumentUrl, player)
        }
    }
    private fun sent(activity: BrowserActivity): BrowserTrialPlaybackContract.Request {
        val intent = shadowOf(activity).nextStartedActivity ?: error("Media was not started")
        assertEquals(BrowserMediaHandoffContract.TARGET_PACKAGE, intent.component!!.packageName)
        return BrowserTrialPlaybackContract.decodeRequest(intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
    }
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun firstRowButton(dialog: AlertDialog, label: String): Button = descendants(
        dialog.listView.adapter.getView(0, null, dialog.listView)).filterIsInstance<Button>().single { it.text == label }
    private fun snapshot(frameDocuments: List<String> = emptyList(), rows: List<JSONObject> = emptyList()): String =
        JSONObject.quote(JSONObject().put("frames", JSONArray(frameDocuments.map {
            JSONObject().put("documentUrl", it).put("parentDocumentUrl", top)
        })).put("media", JSONArray(rows)).toString())

    @Test fun spaNavigationFindsDelayedAudioWithoutAutoVerificationAndRejectsOldHistory() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val view = browser(tab)
            val route = "https://example.org/Top排行榜/歌曲.m4a"
            val encodedRoute = java.net.URI(route).toASCIIString()
            val audio = "https://audio.example/music/track.m4a?sign=fixture%2bexact"
            val old = "https://audio.example/previous.m4a"
            observe(tab, old)
            val oldGeneration = sniffer(tab).generation()
            view.loadUrl(route)
            shadowOf(view).webViewClient.doUpdateVisitedHistory(view, route, false)
            assertTrue(sniffer(tab).generation() > oldGeneration)
            val initial = shadowOf(view).lastEvaluatedJavascriptCallback
            initial.onReceiveValue(snapshot())
            assertNotNull(field(h.activity, "lateMediaObservation"))
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
            val delayed = shadowOf(view).lastEvaluatedJavascriptCallback
            assertNotSame(initial, delayed)
            delayed.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "performance").put("url", old).put("documentUrl", encodedRoute),
                JSONObject().put("source", "dom").put("url", audio).put("hint", "audio")
                    .put("documentUrl", encodedRoute).put("playerKey", "audio-player")
            )))
            val found = sniffer(tab).groupedSnapshot().single()
            assertEquals(audio, found.url)
            assertEquals(route, found.sourceDocumentUrl)
            assertEquals("AUDIO", found.kind)
            invoke(h.activity, "playMedia", tab, found)
            assertEquals(audio, sent(h.activity).candidates.single().uri)
            h.controller.pause()
            assertNull(field(h.activity, "lateMediaObservation"))
        }
    }

    @Test fun encodingOnlyHistoryUpdateKeepsTheCurrentGenerationAndObservedContext() {
        harness().use { h ->
            val tab = tab(h.activity)
            val route = "https://example.org/Top排行榜"
            startDocument(tab, route)
            val generation = sniffer(tab).generation()
            val encoded = java.net.URI(route).toASCIIString()
            val audio = "https://audio.example/track.m4a"
            observe(tab, audio, encoded)
            val view = browser(tab)
            view.loadUrl(encoded)
            shadowOf(view).webViewClient.doUpdateVisitedHistory(view, encoded, false)
            assertEquals(generation, sniffer(tab).generation())
            assertEquals(route, candidate(tab, audio).sourceDocumentUrl)
        }
    }

    @Test fun detachedAudioRequestBeforeSpaHistorySurvivesWithoutAnyDomPlayer() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val route = "https://example.org/Top排行榜/歌曲.m4a"
            val encoded = java.net.URI(route).toASCIIString()
            val audio = "https://audio.example/opaque/track.m4a?sign=exact%2bvalue"
            val notGet = "https://audio.example/submission.m4a"
            observe(tab, audio, encoded, mapOf("User-Agent" to "DetachedAudio/1", "Cookie" to "old=discard",
                "Authorization" to "discard-token"))
            observe(tab, notGet, encoded, method = "POST")
            assertTrue(sniffer(tab).snapshot().isEmpty())
            val view = browser(tab)
            view.loadUrl(route)
            shadowOf(view).webViewClient.doUpdateVisitedHistory(view, route, false)
            // APlayer's audio is not appended to the page: the DOM snapshot remains empty.
            shadowOf(view).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot())
            val selected = sniffer(tab).groupedSnapshot().single()
            assertEquals(audio, selected.url)
            assertEquals(route, selected.sourceDocumentUrl)
            assertEquals(MediaSniffer.Source.REQUEST, selected.source)
            assertFalse(sniffer(tab).observePerformance(notGet))
            CookieManager.getInstance().setCookie(audio, "fresh=target; Secure; Path=/")
            invoke(h.activity, "playMedia", tab, selected)
            val context = sent(h.activity).candidates.single().requestContext!!
            assertEquals("DetachedAudio/1", context.headers["User-Agent"])
            assertTrue(context.headers["Cookie"]!!.contains("fresh=target"))
            assertFalse(context.headers.values.any { it.contains("discard") })
        }
    }

    @Test fun directoryEntryOpensPreviewWithoutProbeOrMediaHandoffAndExpiresWithNavigation() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val view = browser(tab)
            val preview = "https://example.org/ranking/song.m4a?sign=exact%2bvalue"
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(view).lastEvaluatedJavascriptCallback.onReceiveValue(JSONObject.quote(JSONObject()
                .put("frames", JSONArray()).put("media", JSONArray()).put("links", JSONArray().put(JSONObject()
                    .put("url", preview).put("title", "Song.m4a").put("documentUrl", top))).toString()))
            val links = field(tab, "pageLinks") as BrowserMediaPageLinks
            val entry = links.snapshot().single()
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertTrue(sniffer(tab).probeTargets().isEmpty())
            assertFalse(entry.canTryPlayback)
            invoke(h.activity, "showMediaList", tab)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            firstRowButton(dialog, "打开预览").performClick()
            assertEquals(preview, view.url)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            observe(tab, preview, extraHeaders = mapOf("Accept" to "text/html"), mainFrame = true)
            startDocument(tab, preview)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(view).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "performance").put("url", preview).put("documentUrl", preview))))
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertTrue(sniffer(tab).probeTargets().isEmpty())
            val actualAudio = "https://audio.example/direct/song.m4a"
            observe(tab, actualAudio, preview)
            val audio = sniffer(tab).groupedSnapshot().single()
            assertEquals(actualAudio, audio.url)
            invoke(h.activity, "playMedia", tab, audio)
            assertEquals(actualAudio, sent(h.activity).candidates.single().uri)
            startDocument(tab, "https://example.org/new")
            assertTrue(links.snapshot().isEmpty())
            invoke(h.activity, "playMedia", tab, entry)
            assertEquals("https://example.org/new", view.url)
        }
    }

    @Test fun previewLinkToRealAudioPromotesOnlyTheActualTopMediaElementAndKeepsObservedContext() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val url = "https://audio.example/direct/song.m4a?sign=exact%2Bvalue"
            val links = field(tab, "pageLinks") as BrowserMediaPageLinks
            links.replace(JSONArray().put(JSONObject().put("url", url).put("documentUrl", top)),
                sniffer(tab).generation()) { top }
            invoke(h.activity, "playMedia", tab, links.snapshot().single())
            observe(tab, url, extraHeaders = mapOf("User-Agent" to "PreviewAudio/1"), mainFrame = true)
            startDocument(tab, url)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "dom").put("url", url).put("hint", "audio").put("documentUrl", url))))
            val audio = sniffer(tab).groupedSnapshot().single()
            assertEquals(MediaSniffer.Source.REQUEST, audio.source)
            invoke(h.activity, "playMedia", tab, audio)
            val sent = sent(h.activity).candidates.single()
            assertEquals(url, sent.uri)
            val context = sent.requestContext!!
            assertEquals(top, context.headers["Referer"])
            assertEquals("PreviewAudio/1", context.headers["User-Agent"])
        }
    }

    @Test fun pageFinishedAndManualInspectionStartABoundedPassiveWindowWithoutProbes() {
        harness().use { h ->
            val tab = tab(h.activity)
            val view = browser(tab)
            shadowOf(view).webViewClient.onPageFinished(view, top)
            assertNotNull(field(h.activity, "lateMediaObservation"))
            shadowOf(view).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot())
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(21))
            assertNull(field(h.activity, "lateMediaObservation"))
            assertTrue(sniffer(tab).probeTargets().isEmpty())
            invoke(h.activity, "showMediaCandidates")
            assertNotNull(field(h.activity, "lateMediaObservation"))
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/next")
            assertNull(field(h.activity, "lateMediaObservation"))
        }
    }

    @Test fun removedIframeResourceDoesNotHideCurrentPagePreviewLink() {
        harness().use { h ->
            val tab = tab(h.activity)
            register(tab, frame)
            observe(tab, media, frame)
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(JSONObject.quote(JSONObject()
                .put("frames", JSONArray()).put("media", JSONArray()).put("links", JSONArray().put(JSONObject()
                    .put("url", media).put("title", "Preview").put("documentUrl", top))).toString()))
            @Suppress("UNCHECKED_CAST")
            val rows = invoke(h.activity, "mediaRows", tab) as List<MediaSniffer.Candidate>
            val entry = rows.single { it.kind == "PAGE" }
            invoke(h.activity, "playMedia", tab, entry)
            assertEquals(media, browser(tab).url)
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }
    private fun addOversizedCookieHeader(url: String) {
        // Each cookie is ordinary-sized; their combined request header exceeds the V2 context limit.
        repeat(5) { index ->
            CookieManager.getInstance().setCookie(url, "fixture$index=${"x".repeat(1000)}; Secure; Path=/")
        }
        assertTrue(CookieManager.getInstance().getCookie(url)!!.length > 4096)
    }

    @Test fun directAudioRequestBeforeNavigationKeepsItsKnownSourceAndExactEncodedUrl() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val raw = "https://audio.example/Top排行榜/周报1.m4a?sig=a%2Bb"
            val encoded = java.net.URI(raw).toASCIIString()
            observe(tab, encoded, extraHeaders = mapOf("User-Agent" to "MainAudio/1", "Cookie" to "old_page=never-copy",
                "Authorization" to "never-copy", "Origin" to "https://example.org"), mainFrame = true)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            startDocument(tab, raw)
            val selected = candidate(tab, encoded)
            assertEquals("AUDIO", selected.kind)
            assertEquals(top, selected.sourceDocumentUrl)
            assertFalse(frames(tab).contains(top, selected.pageGeneration))
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "dom").put("url", encoded).put("hint", "audio").put("documentUrl", encoded))))
            assertEquals(1, sniffer(tab).groupedSnapshot().size)
            CookieManager.getInstance().setCookie(encoded, "target_session=fixture; Secure; Path=/")
            invoke(h.activity, "playMedia", tab, selected)
            val sent = sent(h.activity)
            BrowserTrialPlaybackContract.validate(sent)
            assertEquals("https://example.org/", sent.pageUrl)
            val wire = sent.candidates.single()
            assertEquals(encoded, wire.uri)
            assertEquals("audio/*", wire.mimeType)
            assertEquals("https://audio.example/", wire.requestContext!!.resourceOrigin)
            assertEquals(top, wire.requestContext.headers["Referer"])
            assertEquals("MainAudio/1", wire.requestContext.headers["User-Agent"])
            assertTrue(wire.requestContext.headers["Cookie"]!!.contains("target_session=fixture"))
            assertFalse(wire.requestContext.headers.values.any { it.contains("never-copy") })
        }
    }

    @Test fun directAudioAfterNavigationKeepsOnlyAnActuallyKnownPreviousSource() {
        for (ref in listOf(top, "https://unknown.example/not-the-previous-page")) {
            harness().use { h ->
                val tab = tab(h.activity)
                val audio = "https://example.org/music/song.m4a"
                startDocument(tab, audio)
                observe(tab, audio, source = ref, extraHeaders = mapOf("Origin" to "https://unknown.example"), mainFrame = true)
                val selected = candidate(tab, audio)
                assertEquals(if (ref == top) top else audio, selected.sourceDocumentUrl)
                invoke(h.activity, "playMedia", tab, selected)
                val wire = sent(h.activity)
                BrowserTrialPlaybackContract.validate(wire)
                assertEquals(if (ref == top) top else null, wire.candidates.single().requestContext!!.headers["Referer"])
                assertNull(wire.candidates.single().requestContext!!.headers["Origin"])
            }
        }
    }

    @Test fun nonGetMainNavigationCannotReuseAnEarlierGetOrLateVerification() {
        harness().use { h ->
            val tab = tab(h.activity)
            val audio = "https://audio.example/song.m4a"
            startDocument(tab, audio)
            observe(tab, audio, mainFrame = true)
            val old = candidate(tab, audio)
            assertTrue(sniffer(tab).canProbe(old.url, old.contextIdentity, old.pageGeneration))
            observe(tab, audio, method = "POST", mainFrame = true)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertFalse(sniffer(tab).canProbe(old.url, old.contextIdentity, old.pageGeneration))
            assertFalse(sniffer(tab).observeProbeResult(old.url, MediaProbePolicy.Result("AUDIO", "late synthetic result"),
                old.contextIdentity, old.pageGeneration))
            invoke(h.activity, "playMedia", tab, old)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "dom").put("url", audio).put("hint", "audio").put("documentUrl", audio))))
            assertTrue(sniffer(tab).snapshot().isEmpty())
            shadowOf(browser(tab)).downloadListener.onDownloadStart(audio, "Agent", "", "audio/mp4", -1L)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            observe(tab, audio, mainFrame = true)
            val restored = candidate(tab, audio)
            assertTrue(sniffer(tab).canProbe(restored.url, restored.contextIdentity, restored.pageGeneration))
            assertTrue(sniffer(tab).observeProbeResult(restored.url, MediaProbePolicy.Result("AUDIO", "new synthetic GET result"),
                restored.contextIdentity, restored.pageGeneration))
        }
    }

    @Test fun postOnlyAndLaterHtmlNavigationCannotInventOrRetainMainMediaGet() {
        harness().use { h ->
            val tab = tab(h.activity)
            val audio = "https://audio.example/song.m4a"
            observe(tab, audio, method = "POST", mainFrame = true)
            startDocument(tab, audio)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            startDocument(tab, "https://example.org/another.html")
            observe(tab, audio, mainFrame = true)
            startDocument(tab, "https://example.org/final.html")
            startDocument(tab, audio)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            observe(tab, audio, mainFrame = true)
            assertEquals(1, sniffer(tab).snapshot().size)
            startDocument(tab, "https://example.org/done.html")
            assertTrue(sniffer(tab).snapshot().isEmpty())
        }
    }

    @Test fun onePlayClickQueuesSamePlayerAlternativesWithoutAnotherMenu() {
        harness().use { h ->
            val tab = tab(h.activity)
            val alternative = "https://cdn.example/fallback.mp4"
            observe(tab, media)
            observe(tab, alternative)
            associate(tab, "main-player", media, alternative)
            invoke(h.activity, "showMediaList", tab)
            val panel = ShadowAlertDialog.getLatestAlertDialog()
            firstRowButton(panel, "播放").performClick()
            val request = sent(h.activity)
            assertEquals("play", request.operation)
            assertEquals(listOf(media, alternative), request.candidates.map { it.uri })
            assertSame(panel, ShadowAlertDialog.getLatestAlertDialog())
            assertFalse(panel.isShowing)
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun automaticAlternativesStayInsideTheSelectedFrameDocument() {
        harness().use { h ->
            val tab = tab(h.activity)
            val sibling = "https://embed.example/player?id=two"
            val otherOrigin = "https://other-frame.example/player"
            register(tab, frame, sibling, otherOrigin)
            val alternative = "https://backup.example/fallback.mp4"
            observe(tab, alternative, frame)
            observe(tab, "https://cdn.example/sibling.mp4", sibling)
            observe(tab, "https://cdn.example/other-frame.mp4", otherOrigin)
            observe(tab, "https://cdn.example/top-video.mp4")
            observe(tab, media, frame)
            associate(tab, "frame-player", media, alternative)
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals(listOf(media, alternative), request.candidates.map { it.uri })
            assertEquals("https://embed.example/", request.pageUrl)
        }
    }

    @Test fun iframeHandoffKeepsItsExactRefererAndCurrentCookieWithoutChangingTheBrowserPage() {
        harness().use { h ->
            val tab = tab(h.activity)
            register(tab, frame)
            observe(tab, media, frame, mapOf("Origin" to "https://embed.example", "Cookie" to "fixture=old",
                "Authorization" to "not-exported", "User-Agent" to "ObservedPlayer/1.0"))
            val current = candidate(tab, media)
            assertEquals(top, current.pageUrl)
            assertFalse(current.safeHeaders.containsKey("Cookie"))
            CookieManager.getInstance().setCookie(media, "fixture=current; Secure; Path=/")
            invoke(h.activity, "playMedia", tab, current)
            val request = sent(h.activity)
            assertEquals(2, request.version)
            assertEquals("https://embed.example/", request.pageUrl)
            assertEquals(media, request.candidates.single().uri)
            val context = request.candidates.single().requestContext!!
            assertEquals("https://cdn.example/", context.resourceOrigin)
            assertEquals(frame, context.headers["Referer"])
            assertEquals("https://embed.example", context.headers["Origin"])
            assertEquals("ObservedPlayer/1.0", context.headers["User-Agent"])
            assertTrue(context.headers["Cookie"]!!.contains("fixture=current"))
            assertFalse(context.headers.containsKey("Authorization"))
            assertEquals(top, field(tab, "url"))
            assertEquals(top, browser(tab).url)
        }
    }

    @Test fun saveRemainsOneSelectedResourceEvenWhenPlaybackHasAlternatives() {
        harness().use { h ->
            val tab = tab(h.activity)
            register(tab, frame)
            observe(tab, media, frame)
            observe(tab, "https://cdn.example/fallback.mp4", frame)
            invoke(h.activity, "saveMediaFile", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals("save", request.operation)
            assertEquals(listOf(media), request.candidates.map { it.uri })
            assertEquals("save", field(h.activity, "pendingTrialOperation"))
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun arbitraryForeignRefererCannotCreateAPlayableSource() {
        harness().use { h ->
            val tab = tab(h.activity)
            observe(tab, media, "https://unregistered.example/player")
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertNull(frames(tab).resolve("https://unregistered.example/player", sniffer(tab).generation()))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun navigationRejectsBothRetainedCandidateAndTheOldFrameRequest() {
        harness().use { h ->
            val tab = tab(h.activity)
            register(tab, frame)
            observe(tab, media, frame)
            val stale = candidate(tab, media)
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/next")
            invoke(h.activity, "playMedia", tab, stale)
            observe(tab, "https://cdn.example/late.mp4", frame)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertNull(frames(tab).resolve(frame, sniffer(tab).generation()))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun aFrameSnapshotReplaysTheRequestThatArrivedBeforeItsFrameWasKnown() {
        harness().use { h ->
            val tab = tab(h.activity)
            observe(tab, media, frame)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            invoke(h.activity, "scanDom", tab, false)
            val callback = shadowOf(browser(tab)).lastEvaluatedJavascriptCallback
            assertNotNull(callback)
            callback.onReceiveValue(snapshot(listOf(frame)))
            val current = candidate(tab, media)
            invoke(h.activity, "playMedia", tab, current)
            val request = sent(h.activity)
            assertEquals("https://embed.example/", request.pageUrl)
            assertEquals(frame, request.candidates.single().requestContext!!.headers["Referer"])
        }
    }

    @Test fun aMediaRowCannotCreateTrustForItsOwnUnregisteredFrame() {
        harness().use { h ->
            val tab = tab(h.activity)
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "dom").put("url", media).put("hint", "video")
                    .put("documentUrl", frame).put("playerKey", "untrusted-player")
            )))
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertNull(frames(tab).resolve(frame, sniffer(tab).generation()))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun aLateSnapshotCannotReregisterThePreviousPagesFramesOrMedia() {
        harness().use { h ->
            val tab = tab(h.activity)
            observe(tab, media, frame)
            invoke(h.activity, "scanDom", tab, false)
            val callback = shadowOf(browser(tab)).lastEvaluatedJavascriptCallback
            assertNotNull(callback)
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/next")
            callback.onReceiveValue(snapshot(listOf(frame), listOf(
                JSONObject().put("source", "dom").put("url", media).put("hint", "video")
                    .put("documentUrl", frame).put("playerKey", "old-player")
            )))
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertNull(frames(tab).resolve(frame, sniffer(tab).generation()))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun anEarlyIframePostCannotBecomeAReplayableGetThroughResourceTiming() {
        harness().use { h ->
            val tab = tab(h.activity)
            observe(tab, media, frame, method = "POST")
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(listOf(frame), listOf(
                JSONObject().put("source", "performance").put("url", media).put("documentUrl", frame)
            )))
            assertTrue(sniffer(tab).snapshot().none {
                sniffer(tab).playbackCandidate(it.id, it.pageGeneration) != null ||
                    sniffer(tab).canProbe(it.url, it.contextIdentity, it.pageGeneration)
            })
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun oversizedBackupContextDoesNotBlockTheSelectedSourceOrLaterUsableBackup() {
        harness().use { h ->
            val tab = tab(h.activity)
            val oversized = "https://large-context.example/fallback.mp4"
            val usable = "https://backup.example/fallback.mp4"
            observe(tab, media)
            observe(tab, oversized)
            observe(tab, usable)
            associate(tab, "main-player", media, oversized, usable)
            addOversizedCookieHeader(oversized)
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals("play", request.operation)
            assertEquals(listOf(media, usable), request.candidates.map { it.uri })
            assertTrue((field(h.activity, "status") as TextView).text.contains("部分备用地址"))
        }
    }

    @Test fun oversizedSelectedContextCannotSilentlySwitchToAnotherVideo() {
        harness().use { h ->
            val tab = tab(h.activity)
            observe(tab, media)
            observe(tab, "https://backup.example/fallback.mp4")
            addOversizedCookieHeader(media)
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertNull(field(h.activity, "pendingTrialRequestId"))
            assertTrue((field(h.activity, "status") as TextView).text.contains("超出"))
        }
    }

    @Test fun pageDirectoryIncludesSeparateVideoAndAudioWithTheirOwnFrameContexts() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            register(tab, frame)
            val second = "https://second.example/video.mp4"
            val audio = "https://audio.example/song.mp3"
            observe(tab, media, extraHeaders = mapOf("User-Agent" to "ObservedVideo/1"))
            observe(tab, second)
            observe(tab, audio, frame, mapOf("User-Agent" to "ObservedAudio/2"))
            CookieManager.getInstance().setCookie(audio, "audio_session=fixture; Secure; Path=/")
            sniffer(tab).observeDom("blob:https://example.org/internal", "video", contextIdentity = "blob")
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals(BrowserTrialPlaybackContract.PAGE_VERSION, request.version)
            assertEquals(listOf(media), request.candidates.map { it.uri })
            assertEquals(setOf(media, second, audio), request.pageResources.map { it.candidates.first().uri }.toSet())
            assertEquals(request.candidates, request.pageResources.single { it.id == request.selectedResourceId }.candidates)
            val audioResource = request.pageResources.single { it.candidates.first().uri == audio }
            assertEquals("https://embed.example/", audioResource.pageUrl)
            val entry = audioResource.candidates.single()
            assertEquals("audio/*", entry.mimeType)
            assertEquals(frame, entry.requestContext!!.headers["Referer"])
            assertEquals("ObservedAudio/2", entry.requestContext.headers["User-Agent"])
            assertTrue(entry.requestContext.headers["Cookie"]!!.contains("audio_session=fixture"))
            assertEquals("ObservedVideo/1", request.candidates.single().requestContext!!.headers["User-Agent"])
        }
    }

    @Test fun samePlayerBackupsShareOnePageDirectoryRow() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val backup = "https://backup.example/video.webm"
            val other = "https://other.example/video.mp4"
            observe(tab, media)
            observe(tab, backup)
            observe(tab, other)
            associate(tab, "first-player", media, backup)
            associate(tab, "second-player", other)
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals(listOf(media, backup), request.candidates.map { it.uri })
            assertEquals(2, request.pageResources.size)
            assertEquals(listOf(other), request.pageResources.single { it.id != request.selectedResourceId }.candidates.map { it.uri })
        }
    }

    @Test fun nativeGenericContainerRetainsItsContextAndAnUnambiguousAudioElementHint() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val audio = "https://audio.example/recording.webm"
            observe(tab, audio, extraHeaders = mapOf("User-Agent" to "ObservedAudio/3"))
            val native = candidate(tab, audio)
            assertEquals("VIDEO", native.kind)
            invoke(h.activity, "scanDom", tab, false)
            shadowOf(browser(tab)).lastEvaluatedJavascriptCallback.onReceiveValue(snapshot(rows = listOf(
                JSONObject().put("source", "dom").put("url", audio).put("hint", "audio")
                    .put("documentUrl", top).put("playerKey", "audio-player")
            )))
            val shown = sniffer(tab).groupedSnapshot().single()
            assertEquals(native.id, shown.id)
            assertEquals("AUDIO", shown.kind)
            invoke(h.activity, "playMedia", tab, shown)
            val request = sent(h.activity)
            assertEquals("audio/*", request.candidates.single().mimeType)
            assertEquals("ObservedAudio/3", request.candidates.single().requestContext!!.headers["User-Agent"])
            assertEquals("VIDEO", sniffer(tab).snapshot().single { it.id == native.id }.kind)
        }
    }

    @Test fun saveOnlyRequestKeepsThePageDirectoryButSelectsOnlyOneResource() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            observe(tab, media)
            observe(tab, "https://audio.example/song.m4a")
            invoke(h.activity, "saveMediaFile", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals("save", request.operation)
            assertEquals(2, request.pageResources.size)
            assertEquals(listOf(media), request.candidates.map { it.uri })
            assertEquals(request.candidates, request.pageResources.single { it.id == request.selectedResourceId }.candidates)
        }
    }

    @Test fun saveOnlyDoesNotListTheSelectedPlayersBackupsAsAnotherVideo() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val backup = "https://backup.example/same-video.webm"
            observe(tab, media)
            observe(tab, backup)
            associate(tab, "same-player", media, backup)
            invoke(h.activity, "saveMediaFile", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals("save", request.operation)
            assertEquals(1, request.pageResources.size)
            assertEquals(listOf(media), request.candidates.map { it.uri })
        }
    }

    @Test fun moreThanFiveSourcesForTheSamePlayerDoNotCreateDuplicateRows() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            observe(tab, media)
            val backups = (1..8).map { "https://backup.example/source-$it.mp4" }
            backups.forEach { observe(tab, it) }
            associate(tab, "same-player", media, *backups.toTypedArray())
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals(5, request.candidates.size)
            assertEquals(1, request.pageResources.size)
        }
    }

    @Test fun invalidOtherPageResourceDoesNotPreventPlaybackOrHideItsOmission() {
        harness(pageQueue = true).use { h ->
            val tab = tab(h.activity)
            val oversized = "https://large-context.example/video.mp4"
            val valid = "https://audio.example/song.mp3"
            observe(tab, media)
            observe(tab, oversized)
            observe(tab, valid)
            addOversizedCookieHeader(oversized)
            invoke(h.activity, "playMedia", tab, candidate(tab, media))
            val request = sent(h.activity)
            assertEquals(setOf(media, valid), request.pageResources.map { it.candidates.first().uri }.toSet())
            assertTrue((field(h.activity, "status") as TextView).text.contains("已加入 2 组；1 条页面资源"))
        }
    }
}
