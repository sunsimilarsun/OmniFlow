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
import android.os.Looper
import android.os.Bundle
import android.webkit.CookieManager
import android.widget.TextView
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Activity clicks and real bounded HTTP work; the receiver is synthetic, not a downloaded file/player. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserMediaSavePreparationTest {
    private class QueuedExecutor : AbstractExecutorService() {
        private val tasks = mutableListOf<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); tasks += command }
        override fun shutdown() { stopped = true }
        override fun shutdownNow() = tasks.toMutableList().also { stopped = true; tasks.clear() }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }
    private val mp4 = byteArrayOf(0, 0, 0, 12, 102, 116, 121, 112, 105, 115, 111, 109)
    private fun invoke(receiver: Any, name: String, vararg args: Any?): Any? = receiver.javaClass.declaredMethods
        .single { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(receiver, *args)
    private fun field(receiver: Any, name: String): Any? = receiver.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(receiver)
    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }
    private fun await(message: String, pumpMain: Boolean = true, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            if (pumpMain) idle()
            Thread.sleep(10)
        }
        assertTrue(message, condition())
    }

    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.getSharedPreferences(BrowserPreferences.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("mediaAutoVerify", false).commit()
        CookieManager.getInstance().removeAllCookies(null)
    }

    @Suppress("DEPRECATION")
    private fun installReceiver(context: Context, capability: Any? = null, sameSignature: Boolean = true,
                                extendedCapability: Any? = capability) {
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
            metaData = Bundle().apply {
                when (capability) {
                    is Int -> putInt(BrowserMediaHandoffSender.IDENTITY_AES128_CAPABILITY, capability)
                    is String -> putString(BrowserMediaHandoffSender.IDENTITY_AES128_CAPABILITY, capability)
                }
                when (extendedCapability) {
                    is Int -> putInt(BrowserMediaHandoffSender.EXTENDED_AES128_CAPABILITY, extendedCapability)
                    is String -> putString(BrowserMediaHandoffSender.EXTENDED_AES128_CAPABILITY, extendedCapability)
                }
            }
        }
        shadowOf(manager).installPackage(PackageInfo().apply {
            packageName = target; applicationInfo = app
            signatures = arrayOf(if (sameSignature) signature else Signature(byteArrayOf(9, 8, 7)))
            activities = arrayOf(receiver)
        })
        shadowOf(manager).addResolveInfoForIntent(Intent(BrowserMediaHandoffContract.ACTION)
            .setPackage(target).addCategory(Intent.CATEGORY_DEFAULT), ResolveInfo().apply { activityInfo = receiver })
    }

    private inner class Harness(val code: Int = 200, val type: String = "video/mp4",
        val body: ByteArray = mp4, holdGet: Boolean = false, capability: Any? = null,
        sameSignature: Boolean = true, extendedCapability: Any? = capability, respectRange: Boolean = false) : AutoCloseable {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(if (holdGet) 1 else 0)
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    if (request.method == "GET") {
                        arrived.countDown()
                        check(release.await(5, TimeUnit.SECONDS)) { "fixture was not released" }
                    }
                    return MockResponse().setResponseCode(code).setHeader("Content-Type", type).apply {
                        if (request.method == "GET") {
                            if (respectRange && request.getHeader("Range") == "bytes=0-32767" && body.size > 32768) {
                                setResponseCode(206).setHeader("Content-Range", "bytes 0-32767/${body.size}")
                                setBody(Buffer().write(body, 0, 32768))
                            } else setBody(Buffer().write(body))
                        }
                    }
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val origin = "http://127.0.0.1:${server.port}"
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("$origin/watch"))).create().start().resume().visible()
        val activity = controller.get()
        val tab = invoke(activity, "currentTab")!!
        val sniffer = field(tab, "sniffer") as MediaSniffer
        init {
            installReceiver(activity, capability, sameSignature, extendedCapability)
            activity.javaClass.getDeclaredField("mediaSaveVerifier\$delegate").apply { isAccessible = true }
                .set(activity, lazyOf(MediaProbeVerifier.forLocalTests(origin, forSaving = true)))
            invoke(activity, "resetMediaDocument", tab, "$origin/watch")
        }
        fun seed(path: String = "/video.mp4"): MediaSniffer.Candidate {
            sniffer.observeRequest("$origin$path", false, mapOf("Cookie" to "must-not-export=1",
                "Authorization" to "must-not-export", "Referer" to "$origin/watch"), contextIdentity = "context")
            return sniffer.snapshot().single { it.url == "$origin$path" }
        }
        fun save(candidate: MediaSniffer.Candidate, operation: String = "play_and_save") {
            invoke(activity, "sendMedia", tab, candidate, operation)
        }
        fun waitForRequest() { assertTrue("real HTTP GET never arrived", arrived.await(4, TimeUnit.SECONDS)) }
        fun waitForCompletion() { await("save preparation never completed") { field(activity, "pendingMediaSave") == null } }
        fun sent(): BrowserMediaHandoffContract.Request {
            val intent = shadowOf(activity).nextStartedActivity ?: error("No save handoff")
            return BrowserMediaHandoffContract.decodeRequest(intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
        }
        override fun close() {
            release.countDown()
            if (field(activity, "resumed") == true) controller.pause()
            controller.stop().destroy()
            server.shutdown()
        }
    }

    @Test fun playAndSaveClickChecksCurrentResourceAndAutomaticallySubmitsExactlyOnce() {
        Harness(holdGet = true).use { h ->
            val candidate = h.seed("/video.mp4?token=a%2Fb&part=1&part=2")
            CookieManager.getInstance().setCookie(candidate.url, "session=must-not-export; Path=/")
            invoke(h.activity, "showCandidate", h.tab, candidate)
            val more = ShadowAlertDialog.getLatestAlertDialog()
            more.listView.performItemClick(more.listView.adapter.getView(2, null, more.listView), 2, 2)
            val progress = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(progress.isShowing)
            assertTrue(progress.findViewById<TextView>(android.R.id.message).text.contains("会自动继续"))
            assertEquals("取消", progress.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
            assertNull(shadowOf(h.activity).nextStartedActivity)
            h.waitForRequest()
            h.save(candidate)
            h.save(h.seed("/other.mp4"), "download")
            assertSame(progress, ShadowAlertDialog.getLatestAlertDialog())
            h.release.countDown()
            h.waitForCompletion()
            val request = h.sent()
            assertEquals(1, request.version)
            assertEquals("play_and_save", request.operation)
            assertEquals(candidate.url, request.uri)
            assertEquals(request.requestId, field(h.activity, "pendingMediaRequestId"))
            assertEquals(1, h.requests.size)
            assertTrue(h.requests.all { it.path!!.startsWith("/video.mp4?") })
            assertTrue(h.requests.all { it.getHeader("Cookie") == null && it.getHeader("Authorization") == null })
            assertFalse(progress.isShowing)
            idle()
            assertNull(shadowOf(h.activity).nextStartedActivity)
            // A pending receipt takes priority over a new unverified candidate and creates no probe.
            h.save(h.seed("/new.mp4"), "download")
            assertEquals("查看 Media 任务", ShadowAlertDialog.getLatestAlertDialog()
                .getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
            assertNull(field(h.activity, "pendingMediaSave"))
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun ordinaryDownloadAlsoAutomaticallyContinuesAfterItsSingleCheck() {
        Harness().use { h ->
            val candidate = h.seed()
            h.save(candidate, "download")
            h.waitForCompletion()
            assertEquals("download", h.sent().operation)
            assertEquals(MediaSniffer.Status.VERIFIED, h.sniffer.handoffCandidate(candidate.id)!!.status)
            assertEquals(1, h.requests.size)
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    private fun aesPlaylist() = ("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:41\n" +
        "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin?token=private\"\n#EXTINF:2,\nsegment?id=1\n" +
        "#EXT-X-KEY:METHOD=AES-128,URI=\"rotated-key\",IV=0x2a\n#EXTINF:2,\nimage.jpg\n" +
        "#EXT-X-KEY:METHOD=NONE\n#EXTINF:2,\nclear\n#EXT-X-ENDLIST\n").toByteArray()

    private fun longAesPlaylist() = buildString {
        append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"content.key\"\n")
        repeat(291) { append("#EXTINF:6,\nsegment-$it-${"x".repeat(150)}.bin\n") }
        append("#EXT-X-ENDLIST\n")
    }.toByteArray()

    @Test fun truncatedAutomaticSampleContinuesWithOneCompleteSaveGetAndOneHandoff() {
        Harness(type = "application/vnd.apple.mpegurl", body = longAesPlaylist(), capability = 1,
            respectRange = true).use { h ->
            val candidate = h.seed("/index.m3u8")
            val automatic = MediaProbeVerifier.forLocalTests(h.origin).verify(candidate.url, emptyMap())
            h.sniffer.observeProbeResult(candidate.url, automatic, candidate.contextIdentity, candidate.pageGeneration)
            val partial = h.sniffer.handoffCandidate(candidate.id)!!
            assertEquals(MediaSniffer.Status.UNSUPPORTED, partial.status)
            assertTrue(partial.needsFullReadForSave)
            assertFalse(partial.canDownload)
            assertFalse(h.sniffer.canProbe(candidate.url, candidate.contextIdentity, candidate.pageGeneration))
            assertTrue(h.sniffer.canProbeForSave(candidate.url, candidate.contextIdentity, candidate.pageGeneration))
            assertTrue(BrowserMediaPresentation.statusLabel(partial).contains("保存时读取完整内容"))
            assertFalse(partial.evidence.contains("仅支持播放"))
            assertEquals(2, h.requests.size)
            h.save(partial)
            h.waitForCompletion()
            assertEquals("play_and_save", h.sent().operation)
            assertEquals(291, h.sniffer.handoffCandidate(candidate.id)!!.segmentCount)
            assertTrue(h.sniffer.handoffCandidate(candidate.id)!!.aes128SaveEligible)
            assertEquals(3, h.requests.size)
            assertEquals("GET", h.requests.last().method)
            assertNull(h.requests.last().getHeader("Range"))
            assertTrue(h.requests.all { it.path == "/index.m3u8" })
            idle()
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun oldOrIncorrectExtendedCapabilityCannotReceiveAnyAesSave() {
        for (extended in listOf(null, "1", 0, 2)) Harness(type = "application/vnd.apple.mpegurl",
            body = aesPlaylist(), capability = 1, extendedCapability = extended).use { h ->
            val candidate = h.seed("/index.m3u8")
            h.save(candidate)
            h.waitForCompletion()
            assertTrue(h.sniffer.handoffCandidate(candidate.id)!!.aes128SaveEligible)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().findViewById<TextView>(android.R.id.message)
                .text.contains("Media 0.4.4"))
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun delayedLongManifestCannotSubmitAfterCancellationNavigationOrNewProtection() {
        val bytes = longAesPlaylist()
        for (change in listOf("cancel", "navigate", "protect")) Harness(type = "application/vnd.apple.mpegurl",
            body = bytes, holdGet = true, capability = 1).use { h ->
            val candidate = h.seed("/index.m3u8")
            val partial = BrowserMediaManifest.parseHls(candidate.url, bytes.copyOf(32768).toString(Charsets.UTF_8), false)
            h.sniffer.observeProbeResult(candidate.url, MediaProbePolicy.Result("HLS", partial.note, manifest = partial),
                candidate.contextIdentity, candidate.pageGeneration)
            h.save(h.sniffer.handoffCandidate(candidate.id)!!)
            h.waitForRequest()
            val workers = field(h.activity, "mediaProbeWorkers") as ExecutorService
            when (change) {
                "cancel" -> ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                "navigate" -> invoke(h.activity, "resetMediaDocument", h.tab, "${h.origin}/next")
                else -> h.sniffer.observeDom(candidate.url, "protected", contextIdentity = candidate.contextIdentity,
                    expectedGeneration = candidate.pageGeneration)
            }
            h.release.countDown()
            workers.shutdown()
            assertTrue(workers.awaitTermination(4, TimeUnit.SECONDS))
            idle()
            assertNull(field(h.activity, "pendingMediaSave"))
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun eligibleAesSavingUsesV1OnlyWithTheReceiverCapabilityAndNeverFetchesKeysInBrowser() {
        for (operation in listOf("download", "play_and_save")) Harness(type = "application/vnd.apple.mpegurl",
            body = aesPlaylist(), capability = 1).use { h ->
            val candidate = h.seed("/index.m3u8?token=signed")
            h.save(candidate, operation)
            h.waitForCompletion()
            val current = h.sniffer.handoffCandidate(candidate.id)!!
            assertEquals(MediaSniffer.Status.ENCRYPTED, current.status)
            assertTrue(current.aes128SaveEligible)
            assertTrue(current.canDownload)
            val request = h.sent()
            assertEquals(1, request.version)
            assertEquals(operation, request.operation)
            assertEquals(candidate.url, request.uri)
            assertEquals("application/vnd.apple.mpegurl", request.mimeType)
            assertEquals(1, h.requests.size)
            assertTrue(h.requests.all { it.path!!.startsWith("/index.m3u8?") })
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun inheritedEncryptedClassificationReceivesItsOwnSingleExplicitCheckBeforeSaving() {
        Harness(type = "application/vnd.apple.mpegurl", body = aesPlaylist(), capability = 1).use { h ->
            val candidate = h.seed("/index.m3u8")
            h.sniffer.observeProbeResult(candidate.url, MediaProbePolicy.Result("HLS", "同组观察到 AES-128",
                state = MediaSniffer.Status.ENCRYPTED), candidate.contextIdentity, candidate.pageGeneration)
            assertFalse(h.sniffer.handoffCandidate(candidate.id)!!.canDownload)
            h.save(candidate)
            h.waitForCompletion()
            assertEquals("play_and_save", h.sent().operation)
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun aesNeverReachesAnOldReceiverWrongCapabilityTypeOrDifferentSignature() {
        val cases = listOf(null to true, "1" to true, 0 to true, 2 to true, 1 to false)
        for ((capability, sameSignature) in cases) Harness(type = "application/vnd.apple.mpegurl",
            body = aesPlaylist(), capability = capability, sameSignature = sameSignature).use { h ->
            val candidate = h.seed("/index.m3u8")
            h.save(candidate)
            h.waitForCompletion()
            assertTrue(h.sniffer.handoffCandidate(candidate.id)!!.aes128SaveEligible)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().findViewById<TextView>(android.R.id.message)
                .text.contains("当前版本未声明此能力"))
            assertEquals(1, h.requests.size)
        }
    }

    @Test fun savingAnUnverifiedResourceTakesOverBusyBackgroundVerification() {
        Harness(holdGet = true).use { h ->
            val candidate = h.seed()
            val delegate = h.activity.javaClass.getDeclaredField("mediaAutoVerifier\$delegate").apply { isAccessible = true }
            ((delegate.get(h.activity) as Lazy<*>).value as BrowserMediaAutoVerifier).close()
            val automatic = BrowserMediaAutoVerifier(Executor { it.run() }, QueuedExecutor(), { _, _ ->
                error("Cancelled background verification must never run")
            })
            delegate.set(h.activity, lazyOf(automatic))
            automatic.scan(h.sniffer) {}
            assertTrue(automatic.isBusy)
            h.save(candidate)
            assertFalse(automatic.isBusy)
            h.waitForRequest()
            assertNotNull(field(h.activity, "pendingMediaSave"))
            h.release.countDown()
            h.waitForCompletion()
            assertEquals(candidate.url, h.sent().uri)
            assertEquals(1, h.requests.size)
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun failedChecksShowTheirOutcomeWithoutRetryingOrCreatingATask() {
        val aes = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST\n".toByteArray()
        data class Case(val code: Int, val type: String, val body: ByteArray, val status: MediaSniffer.Status)
        for (case in listOf(Case(403, "text/html", "denied".toByteArray(), MediaSniffer.Status.NEEDS_CONTEXT),
            Case(200, "application/vnd.apple.mpegurl", aes, MediaSniffer.Status.ENCRYPTED),
            Case(200, "application/octet-stream", "not-media".toByteArray(), MediaSniffer.Status.UNSUPPORTED),
            Case(500, "text/plain", "unavailable".toByteArray(), MediaSniffer.Status.UNVERIFIED))) {
            Harness(case.code, case.type, case.body).use { h ->
                val candidate = h.seed()
                h.save(candidate)
                val progress = ShadowAlertDialog.getLatestAlertDialog()
                h.waitForCompletion()
                val current = h.sniffer.handoffCandidate(candidate.id)!!
                assertEquals(case.status, current.status)
                assertFalse(current.canDownload)
                assertNull(shadowOf(h.activity).nextStartedActivity)
                assertNull(field(h.activity, "pendingMediaRequestId"))
                assertFalse(progress.isShowing)
                val feedback = ShadowAlertDialog.getLatestAlertDialog()
                assertTrue(feedback.isShowing)
                assertTrue(feedback.findViewById<TextView>(android.R.id.message).text.contains("当前未满足保存条件"))
                idle()
                assertEquals("No recursive check, segment or key request", 1, h.requests.size)
                if (case.status !in setOf(MediaSniffer.Status.UNVERIFIED, MediaSniffer.Status.ENCRYPTED)) {
                    h.save(candidate)
                    assertNull(field(h.activity, "pendingMediaSave"))
                    assertEquals(1, h.requests.size)
                }
            }
        }
    }

    @Test fun cancelButtonAndBackCancelAbortTheRealRequestAndCannotSubmitLater() {
        for (back in listOf(false, true)) Harness(holdGet = true).use { h ->
            h.save(h.seed())
            h.waitForRequest()
            val workers = field(h.activity, "mediaProbeWorkers") as ExecutorService
            val token = field(h.activity, "manualProbeCancellation") as MediaProbeVerifier.Cancellation
            val progress = ShadowAlertDialog.getLatestAlertDialog()
            if (back) progress.cancel() else progress.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            idle()
            assertNull(field(h.activity, "pendingMediaSave"))
            assertTrue(token.isCancelled)
            assertFalse(progress.isShowing)
            h.release.countDown()
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS))
            idle()
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }

    @Test fun onlyPlayCancelsPreparationAndStartsExactlyOneV2Trial() {
        Harness(holdGet = true).use { h ->
            val candidate = h.seed()
            h.save(candidate)
            h.waitForRequest()
            val workers = field(h.activity, "mediaProbeWorkers") as ExecutorService
            val progress = ShadowAlertDialog.getLatestAlertDialog()
            progress.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            idle()
            val intent = shadowOf(h.activity).nextStartedActivity!!
            val trial = BrowserTrialPlaybackContract.decodeRequest(intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST)!!)
            assertEquals(2, trial.version)
            assertEquals(listOf(candidate.url), trial.candidates.map { it.uri })
            assertNull(field(h.activity, "pendingMediaSave"))
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertFalse(progress.isShowing)
            h.release.countDown()
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS))
            idle()
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun completedButQueuedCallbackCannotSubmitAfterNavigationTabSwitchOrPause() {
        for (change in listOf("navigate", "tab", "pause")) Harness().use { h ->
            val candidate = h.seed()
            h.save(candidate)
            val workers = field(h.activity, "mediaProbeWorkers") as ExecutorService
            // Drain the network worker while leaving its UI continuation queued.
            workers.shutdown()
            assertTrue(workers.awaitTermination(4, TimeUnit.SECONDS))
            assertEquals(MediaSniffer.Status.VERIFIED, h.sniffer.handoffCandidate(candidate.id)!!.status)
            assertNotNull(field(h.activity, "pendingMediaSave"))
            val progress = ShadowAlertDialog.getLatestAlertDialog()
            when (change) {
                "navigate" -> invoke(h.activity, "resetMediaDocument", h.tab, "${h.origin}/next")
                "tab" -> invoke(h.activity, "addTab", "${h.origin}/other", false)
                else -> h.controller.pause()
            }
            idle()
            assertNull(field(h.activity, "pendingMediaSave"))
            assertFalse(progress.isShowing)
            assertNull(field(h.activity, "pendingMediaRequestId"))
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun protectionObservedDuringTheCheckCannotBeOverwrittenBySuccessfulHttp() {
        Harness(holdGet = true).use { h ->
            val candidate = h.seed()
            h.save(candidate)
            h.waitForRequest()
            h.sniffer.observeDom(candidate.url, "protected", contextIdentity = candidate.contextIdentity,
                expectedGeneration = candidate.pageGeneration)
            h.release.countDown()
            h.waitForCompletion()
            assertEquals(MediaSniffer.Status.PROTECTED, h.sniffer.handoffCandidate(candidate.id)!!.status)
            assertNull(shadowOf(h.activity).nextStartedActivity)
            assertNull(field(h.activity, "pendingMediaRequestId"))
        }
    }
}
