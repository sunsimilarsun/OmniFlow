package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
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
import android.widget.TextView

/** Real Browser Activity wiring; synthetic requests/cookies and a fake same-signed receiver only. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserTrialActivityIntegrationTest {
    private class ManualExecutor : AbstractExecutorService() {
        val queue = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); queue.add(command) }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> = queue.toMutableList().also { stopped = true; queue.clear() }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
    private data class Harness(val controller: ActivityController<BrowserActivity>, val workers: ManualExecutor,
        val auto: BrowserMediaAutoVerifier, val probes: MutableList<MediaSniffer.Potential>) : AutoCloseable {
        val activity: BrowserActivity get() = controller.get()
        override fun close() { controller.pause().stop().destroy() }
    }
    private fun invoke(receiver: Any, name: String, vararg args: Any?): Any? = receiver.javaClass.declaredMethods
        .single { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(receiver, *args)
    private fun field(receiver: Any, name: String): Any? = receiver.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(receiver)
    private fun tab(activity: BrowserActivity): Any = invoke(activity, "currentTab")!!
    private fun sniffer(tab: Any) = field(tab, "sniffer") as MediaSniffer
    private fun seed(tab: Any, suffix: String = "video.mp4"): MediaSniffer.Candidate {
        val collector = sniffer(tab)
        val uri = "https://example.org/$suffix"
        collector.observeRequest(uri, false, contextIdentity = "test-context")
        return collector.snapshot().single { it.url == uri }
    }
    private fun click(dialog: AlertDialog, index: Int) {
        dialog.listView.performItemClick(dialog.listView.adapter.getView(index, null, dialog.listView), index, index.toLong())
    }
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun resourceButton(dialog: AlertDialog, label: String): Button = descendants(
        dialog.listView.adapter.getView(0, null, dialog.listView)).filterIsInstance<Button>().single { it.text == label }
    private fun sent(activity: BrowserActivity): BrowserTrialPlaybackContract.Request {
        val next = shadowOf(activity).nextStartedActivity ?: error("No Media trial was started")
        assertEquals(BrowserMediaHandoffContract.TARGET_PACKAGE, next.component!!.packageName)
        return BrowserTrialPlaybackContract.decodeRequest(next.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
    }

    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        CookieManager.getInstance().removeAllCookies(null)
    }
    @Suppress("DEPRECATION")
    private fun installReceiver(context: Context) {
        val manager = context.packageManager
        val signature = Signature(byteArrayOf(1, 2, 3, 4))
        val browser = manager.getPackageInfo(context.packageName, 0)
        browser.signatures = arrayOf(signature)
        shadowOf(manager).installPackage(browser)
        val target = BrowserMediaHandoffContract.TARGET_PACKAGE
        val app = ApplicationInfo().apply { packageName = target; enabled = true }
        val receiver = ActivityInfo().apply {
            packageName = target; name = "dev.omniflow.media.MediaHandoffActivity"
            exported = true; enabled = true; applicationInfo = app
            metaData = Bundle().apply { putInt(BrowserMediaHandoffSender.PLAY_CACHE_EXPORT_CAPABILITY, 1) }
        }
        shadowOf(manager).installPackage(PackageInfo().apply {
            packageName = target; applicationInfo = app; signatures = arrayOf(signature); activities = arrayOf(receiver)
        })
        shadowOf(manager).addResolveInfoForIntent(Intent(BrowserMediaHandoffContract.ACTION)
            .setPackage(target).addCategory(Intent.CATEGORY_DEFAULT), ResolveInfo().apply { activityInfo = receiver })
    }
    private fun harness(): Harness {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/watch"))).create().start().resume().visible()
        val activity = controller.get()
        installReceiver(activity)
        val delegate = activity.javaClass.getDeclaredField("mediaAutoVerifier\$delegate").apply { isAccessible = true }
        ((delegate.get(activity) as Lazy<*>).value as BrowserMediaAutoVerifier).close()
        val workers = ManualExecutor()
        val probes = mutableListOf<MediaSniffer.Potential>()
        val main = Handler(Looper.getMainLooper())
        val auto = BrowserMediaAutoVerifier(Executor { main.post(it) }, workers, { candidate, _ ->
            probes += candidate
            MediaProbePolicy.Result("VIDEO", "synthetic video", mimeType = "video/mp4")
        })
        delegate.set(activity, lazyOf(auto))
        invoke(activity, "resetMediaDocument", tab(activity), "https://example.org/watch")
        return Harness(controller, workers, auto, probes)
    }

    @Test fun directTrialStartsWithoutWaitingForAutomaticVerificationAndDoesNotBecomeADownload() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            invoke(h.activity, "scanMediaAutomatically")
            assertTrue(h.auto.isBusy)
            invoke(h.activity, "showMediaList", tab)
            val details = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(details.listView.adapter.getItem(0).toString().contains("点击播放"))
            click(details, 0)
            val request = sent(h.activity)
            assertEquals(2, request.version)
            assertEquals("play", request.operation)
            assertEquals(listOf(candidate.url), request.candidates.map { it.uri })
            assertFalse(h.auto.isBusy)
            h.workers.runAll()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(h.probes.isEmpty())
            assertEquals(MediaSniffer.Status.UNVERIFIED, sniffer(tab).snapshot().single().status)
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun resourcePlayButtonStartsOnlyTheSelectedCandidateWithoutAnIntermediateMenu() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            seed(tab, "another-video.mp4")
            invoke(h.activity, "showMediaList", tab)
            val list = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(h.auto.isBusy)
            resourceButton(list, "播放").performClick()
            assertEquals(listOf(candidate.url), sent(h.activity).candidates.map { it.uri })
            assertSame(list, ShadowAlertDialog.getLatestAlertDialog())
            assertFalse(list.isShowing)
        }
    }

    @Test fun copyRemainsAvailableInMoreWhileVerificationRuns() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            invoke(h.activity, "showMediaList", tab)
            val list = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(h.auto.isBusy)
            resourceButton(list, "更多").performClick()
            val more = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(listOf("复制播放链接", "使用其他播放器", "选择备用播放地址", "资源详情"),
                (0 until more.listView.adapter.count).map { more.listView.adapter.getItem(it).toString() })
            assertNull(shadowOf(h.activity).nextStartedActivity)
            click(more, 0)
            val clipboard = h.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(candidate.url, clipboard.primaryClip!!.getItemAt(0).text.toString())
            invoke(h.activity, "showCandidate", tab, candidate)
            click(ShadowAlertDialog.getLatestAlertDialog(), 3)
            val details = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals("核验下载能力", details.listView.adapter.getItem(0))
        }
    }

    @Test fun resourceSaveButtonQueuesOneResourceWithoutForegroundVerification() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            seed(tab, "another-video.mp4")
            invoke(h.activity, "showMediaList", tab)
            val list = ShadowAlertDialog.getLatestAlertDialog()
            resourceButton(list, "保存").performClick()
            val request = sent(h.activity)
            assertEquals("save", request.operation)
            assertEquals(listOf(candidate.url), request.candidates.map { it.uri })
            assertEquals("save", field(h.activity, "pendingTrialOperation"))
            assertTrue(h.probes.isEmpty())
            assertFalse(list.isShowing)
        }
    }

    @Test fun webPlayerUsesTheSinglePlayableAddressWithoutOpeningAnotherMenu() {
        harness().use { h ->
            val tab = tab(h.activity)
            val actual = seed(tab)
            sniffer(tab).observeDom("blob:https://example.org/player", "video")
            val web = sniffer(tab).snapshot().single { it.kind == "WEB" }
            invoke(h.activity, "playMedia", tab, web)
            val request = sent(h.activity)
            assertEquals("play", request.operation)
            assertEquals(listOf(actual.url), request.candidates.map { it.uri })
        }
    }

    @Test fun webPlayerWithMultipleAddressesNeedsOnlyOneSelectionAndDoesNotSaveAll() {
        harness().use { h ->
            val tab = tab(h.activity)
            seed(tab)
            val chosen = seed(tab, "second.mp4")
            sniffer(tab).observeDom("blob:https://example.org/player", "video")
            val web = sniffer(tab).snapshot().single { it.kind == "WEB" }
            invoke(h.activity, "saveMediaFile", tab, web)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            val selection = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(2, selection.listView.adapter.count)
            click(selection, 1)
            val request = sent(h.activity)
            assertEquals("save", request.operation)
            assertEquals(listOf(chosen.url), request.candidates.map { it.uri })
        }
    }

    @Test fun blockedResourceRowsOpenTheExplanationInsteadOfStartingPlayback() {
        for (blob in listOf(false, true)) harness().use { h ->
            val tab = tab(h.activity)
            if (blob) sniffer(tab).observeDom("blob:https://example.org/player", "video")
            else {
                val candidate = seed(tab)
                sniffer(tab).observeDom(candidate.url, "protected")
            }
            invoke(h.activity, "showMediaList", tab)
            val list = ShadowAlertDialog.getLatestAlertDialog()
            resourceButton(list, if (blob) "查看网页入口" else "查看").performClick()
            val explanation = ShadowAlertDialog.getLatestAlertDialog()
            assertNotSame(list, explanation)
            assertTrue(explanation.isShowing)
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun retainedPlayButtonCannotLaunchAfterTheDocumentChanges() {
        harness().use { h ->
            val tab = tab(h.activity)
            seed(tab)
            invoke(h.activity, "showMediaList", tab)
            val stale = resourceButton(ShadowAlertDialog.getLatestAlertDialog(), "播放")
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/new")
            stale.performClick()
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun downloadWithKnownContextRequirementDoesNotLaunchTheTrialInstead() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result(null, "HTTP 403",
                state = MediaSniffer.Status.NEEDS_CONTEXT), candidate.contextIdentity, candidate.pageGeneration)
            invoke(h.activity, "sendMedia", tab, candidate, "download")
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertTrue((field(h.activity, "status") as TextView).text.contains("下载检查未通过"))
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing)
            assertNull(field(h.activity, "pendingMediaSave"))
        }
    }

    @Test fun playAndSaveShowsVisibleReasonAndOffersExplicitTrialWithoutCreatingDownload() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result("HLS", "该清单包含未支持的分片特性",
                state = MediaSniffer.Status.UNSUPPORTED), candidate.contextIdentity, candidate.pageGeneration)
            invoke(h.activity, "sendMedia", tab, candidate, "play_and_save")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertTrue(dialog.findViewById<TextView>(android.R.id.message).text.contains("未支持的分片特性"))
            assertEquals(View.GONE, dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("play", sent(h.activity).operation)
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun verifiedPlayAndSaveDoesNotWaitForAnotherResourcesBackgroundCheck() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result("VIDEO", "verified",
                mimeType = "video/mp4"), candidate.contextIdentity, candidate.pageGeneration)
            seed(tab, "another.mp4")
            invoke(h.activity, "scanMediaAutomatically")
            assertTrue(h.auto.isBusy)
            invoke(h.activity, "sendMedia", tab, candidate, "play_and_save")
            val started = shadowOf(h.activity).nextStartedActivity!!
            val request = BrowserMediaHandoffContract.decodeRequest(started.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals("play_and_save", request.operation)
            assertEquals(candidate.url, request.uri)
            assertFalse(h.auto.isBusy)
            h.workers.runAll()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun verifiedPlayAndSaveStillUsesV1AndPendingRequestHasVisibleTaskAction() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result("VIDEO", "synthetic verified",
                mimeType = "video/mp4"), candidate.contextIdentity, candidate.pageGeneration)
            invoke(h.activity, "sendMedia", tab, candidate, "play_and_save")
            val intent = shadowOf(h.activity).nextStartedActivity!!
            val request = BrowserMediaHandoffContract.decodeRequest(intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals("play_and_save", request.operation)
            assertEquals(request.requestId, field(h.activity, "pendingMediaRequestId"))
            invoke(h.activity, "sendMedia", tab, candidate, "play_and_save")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertTrue(dialog.findViewById<TextView>(android.R.id.message).text.contains("没有重复提交"))
            assertEquals("查看 Media 任务", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertEquals(request.requestId, field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun acceptedSaveWithLaunchFailureShowsTaskFeedbackAndDoesNotResubmit() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result("VIDEO", "verified",
                mimeType = "video/mp4"), candidate.contextIdentity, candidate.pageGeneration)
            invoke(h.activity, "sendMedia", tab, candidate, "play_and_save")
            val started = shadowOf(h.activity).nextStartedActivityForResult
            // Robolectric keeps result launches and ordinary launch history in separate queues.
            assertEquals(started.intent, shadowOf(h.activity).nextStartedActivity)
            val request = BrowserMediaHandoffContract.decodeRequest(
                started.intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
            val result = Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST,
                "{\"requestId\":\"${request.requestId}\",\"status\":\"accepted\",\"taskId\":\"saved-task\",\"reason\":\"PLAYBACK_UNAVAILABLE\"}")
            invoke(h.activity, "onActivityResult", started.requestCode, android.app.Activity.RESULT_OK, result)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertTrue(dialog.findViewById<TextView>(android.R.id.message).text.contains("已接受保存任务"))
            assertEquals("查看 Media 任务", dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun requestObservationRetainsSourceHeadersButCookieIsReadOnlyAtTrialTime() {
        harness().use { h ->
            val tab = tab(h.activity)
            val browser = field(tab, "browser") as WebView
            val url = "https://example.org/video.mp4"
            val headers = mapOf("Referer" to "https://example.org/watch", "Origin" to "https://example.org",
                "Cookie" to "fixture=old", "Authorization" to "synthetic-not-exported")
            val request = object : WebResourceRequest {
                override fun getUrl() = Uri.parse(url)
                override fun isForMainFrame() = false
                override fun isRedirect() = false
                override fun hasGesture() = true
                override fun getMethod() = "GET"
                override fun getRequestHeaders() = headers
            }
            shadowOf(browser).webViewClient.shouldInterceptRequest(browser, request)
            val candidate = sniffer(tab).snapshot().single()
            assertFalse(candidate.safeHeaders.containsKey("Cookie"))
            val stored = (field(tab, "playbackContexts") as BrowserPlaybackContext.Store)
                .headers(url, candidate.contextIdentity, candidate.pageGeneration)
            assertEquals("https://example.org/watch", stored["Referer"])
            assertFalse(stored.containsKey("Cookie"))
            CookieManager.getInstance().setCookie(url, "fixture=current; Secure; Path=/")
            invoke(h.activity, "sendTrialPlayback", tab, listOf(candidate), "play")
            val context = sent(h.activity).candidates.single().requestContext!!
            assertEquals("https://example.org/", context.resourceOrigin)
            assertEquals("https://example.org/watch", context.headers["Referer"])
            assertEquals("https://example.org", context.headers["Origin"])
            assertTrue(context.headers["Cookie"]!!.contains("fixture=current"))
            assertFalse(context.headers.containsKey("Authorization"))
        }
    }

    @Test fun onlyExplicitlySelectedAlternativesAreSentAndSelectedResourceStaysFirst() {
        harness().use { h ->
            val tab = tab(h.activity)
            val first = seed(tab, "first.mp4")
            seed(tab, "unselected.mp4")
            val fallback = seed(tab, "fallback.mp4")
            invoke(h.activity, "showTrialSelection", tab, first)
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.listView.isItemChecked(0))
            assertFalse(dialog.listView.isItemChecked(1))
            assertFalse(dialog.listView.isItemChecked(2))
            click(dialog, 2)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(first.url, fallback.url), sent(h.activity).candidates.map { it.uri })
        }
    }

    @Test fun selectionEnforcesFiveCandidatesAndDoesNotRemoveTheFirst() {
        harness().use { h ->
            val tab = tab(h.activity)
            val first = seed(tab, "first.mp4")
            (1..6).forEach { seed(tab, "alternative-$it.mp4") }
            invoke(h.activity, "showTrialSelection", tab, first)
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            click(dialog, 0)
            assertTrue(dialog.listView.isItemChecked(0))
            (1..5).forEach { click(dialog, it) }
            assertFalse(dialog.listView.isItemChecked(5))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(5, sent(h.activity).candidates.size)
        }
    }

    @Test fun navigationDiscardsOldSelectionAndItsObservedContext() {
        harness().use { h ->
            val tab = tab(h.activity)
            val old = seed(tab)
            val store = field(tab, "playbackContexts") as BrowserPlaybackContext.Store
            store.record(old.url, old.contextIdentity, old.pageGeneration, mapOf("Referer" to "https://example.org/watch"))
            invoke(h.activity, "showTrialSelection", tab, old)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/new")
            assertFalse(dialog.isShowing)
            assertTrue(store.headers(old.url, old.contextIdentity, old.pageGeneration).isEmpty())
            invoke(h.activity, "sendTrialPlayback", tab, listOf(old), "play")
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun protectedBlobDoesNotPreventAnotherUnverifiedVideoFromStarting() {
        harness().use { h ->
            val tab = tab(h.activity)
            val plain = seed(tab)
            sniffer(tab).observeDom("blob:https://example.org/protected-player", "protected")
            invoke(h.activity, "sendTrialPlayback", tab, listOf(plain), "play")
            assertEquals(plain.url, sent(h.activity).candidates.single().uri)
        }
    }

    @Test fun directTrialDoesNotCarryCredentialsIntoSavedActivityState() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            CookieManager.getInstance().setCookie(candidate.url, "fixture=synthetic-private-value; Secure; Path=/")
            invoke(h.activity, "sendTrialPlayback", tab, listOf(candidate), "play")
            val state = android.os.Bundle()
            h.controller.saveInstanceState(state)
            assertFalse(state.toString().contains("synthetic-private-value"))
            assertFalse(state.keySet().any { it.contains("cookie", true) || it.contains("candidate", true) })
        }
    }
}
