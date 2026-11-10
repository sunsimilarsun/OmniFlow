package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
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

/** Exercises the real resource menu and Android clipboard, without a live WebView or HTTP request. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserMediaLinkCopyTest {
    private class ManualExecutor : AbstractExecutorService() {
        private val queue = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); queue.add(command) }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> = queue.toMutableList().also { stopped = true; queue.clear() }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }
    private data class Harness(val controller: ActivityController<BrowserActivity>, val auto: BrowserMediaAutoVerifier,
        val probes: MutableList<String>) : AutoCloseable {
        val activity: BrowserActivity get() = controller.get()
        override fun close() { controller.pause().stop().destroy() }
    }
    private fun invoke(receiver: Any, name: String, vararg args: Any?): Any? = receiver.javaClass.declaredMethods
        .single { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(receiver, *args)
    private fun field(receiver: Any, name: String): Any? = receiver.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(receiver)
    private fun tab(activity: BrowserActivity): Any = invoke(activity, "currentTab")!!
    private fun sniffer(tab: Any) = field(tab, "sniffer") as MediaSniffer
    private fun clipboard(context: Context) = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private fun copyText(context: Context) = clipboard(context).primaryClip!!.getItemAt(0).text.toString()
    private fun seed(tab: Any, uri: String = "https://cdn.example/video.mp4?sig=a%2Bb&track=1&track=2&empty=&x=+"):
        MediaSniffer.Candidate {
        sniffer(tab).observeRequest(uri, false, safeHeaders = mapOf("User-Agent" to "synthetic-agent",
            "Referer" to "https://example.org/watch"), contextIdentity = "fixture-context")
        return sniffer(tab).snapshot().single { it.url == uri }
    }
    private fun details(activity: BrowserActivity, tab: Any, candidate: MediaSniffer.Candidate): AlertDialog {
        val latest = sniffer(tab).handoffCandidate(candidate.id) ?: candidate
        if (latest.status == MediaSniffer.Status.PROTECTED) invoke(activity, "showCandidate", tab, latest)
        else invoke(activity, "showMediaList", tab)
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowAlertDialog.getLatestAlertDialog()
    }
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun copyButton(dialog: AlertDialog): Button {
        val list = dialog.listView
        return descendants(list.adapter.getView(0, null, list)).filterIsInstance<Button>().single { it.text == "复制" }
    }
    private fun clickCopy(dialog: AlertDialog) {
        copyButton(dialog).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun harness(): Harness {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/watch"))).create().start().resume().visible()
        val activity = controller.get()
        val delegate = activity.javaClass.getDeclaredField("mediaAutoVerifier\$delegate").apply { isAccessible = true }
        ((delegate.get(activity) as Lazy<*>).value as BrowserMediaAutoVerifier).close()
        val probes = mutableListOf<String>()
        val main = Handler(Looper.getMainLooper())
        val auto = BrowserMediaAutoVerifier(Executor { main.post(it) }, ManualExecutor(), { candidate, _ ->
            probes += candidate.url
            MediaProbePolicy.Result("VIDEO", "synthetic video", mimeType = "video/mp4")
        })
        delegate.set(activity, lazyOf(auto))
        invoke(activity, "resetMediaDocument", tab(activity), "https://example.org/watch")
        return Harness(controller, auto, probes)
    }
    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        clipboard(context).setPrimaryClip(ClipData.newPlainText("existing", "keep-existing"))
    }

    @Test fun unverifiedSignedUrlCopiesFromMenuExactlyWithoutAnExtraConfirmation() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            assertFalse(candidate.canDownload)
            val dialog = details(h.activity, tab, candidate)
            clickCopy(dialog)
            assertEquals(candidate.url, copyText(h.activity))
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
            val clip = clipboard(h.activity).primaryClip!!
            assertEquals(1, clip.itemCount)
            assertEquals("播放链接", clip.description.label)
            assertTrue(clip.description.hasMimeType("text/plain"))
            assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
            assertNull(clip.getItemAt(0).intent)
            assertNull(clip.getItemAt(0).uri)
            assertTrue((field(h.activity, "status") as TextView).text.contains("已复制"))
            assertTrue(h.probes.isEmpty())
        }
    }

    @Test fun copyingDoesNotWaitForOrCancelAutomaticOrManualVerification() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            invoke(h.activity, "scanMediaAutomatically")
            assertTrue(h.auto.isBusy)
            h.activity.javaClass.getDeclaredField("mediaProbing").apply { isAccessible = true }.setBoolean(h.activity, true)
            clickCopy(details(h.activity, tab, candidate))
            assertEquals(candidate.url, copyText(h.activity))
            assertTrue(h.auto.isBusy)
            assertTrue(field(h.activity, "mediaProbing") as Boolean)
            assertTrue(h.probes.isEmpty())
        }
    }

    @Test fun contextRequiredUrlCopiesWithoutSerializingRequestHeaders() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeProbeResult(candidate.url, MediaProbePolicy.Result(null, "HTTP 403", 403,
                state = MediaSniffer.Status.NEEDS_CONTEXT), candidate.contextIdentity, candidate.pageGeneration)
            val latest = sniffer(tab).snapshot().single()
            assertEquals(MediaSniffer.Status.NEEDS_CONTEXT, latest.status)
            clickCopy(details(h.activity, tab, latest))
            assertEquals(candidate.url, copyText(h.activity))
            assertFalse(copyText(h.activity).contains("synthetic-agent"))
            assertFalse(copyText(h.activity).contains("example.org/watch"))
        }
    }

    @Test fun protectedHttpResourceStillOffersCopyWithoutChangingItsPlaybackEligibility() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            sniffer(tab).observeDom(candidate.url, "protected")
            val dialog = details(h.activity, tab, candidate)
            assertEquals("复制播放链接", dialog.getButton(AlertDialog.BUTTON_NEUTRAL).text)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(candidate.url, copyText(h.activity))
            assertNull(sniffer(tab).playbackCandidate(candidate.id))
        }
    }

    @Test fun protectedBlobDoesNotOfferAnUnusableExternalLink() {
        harness().use { h ->
            val tab = tab(h.activity)
            sniffer(tab).observeDom("blob:https://example.org/internal", "protected")
            val dialog = details(h.activity, tab, sniffer(tab).snapshot().single())
            assertEquals(android.view.View.GONE, dialog.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
            assertEquals("keep-existing", copyText(h.activity))
        }
    }

    @Test fun oldDocumentMenuCannotOverwriteClipboardAfterNavigation() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            val dialog = details(h.activity, tab, candidate)
            val staleCopy = copyButton(dialog)
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/new")
            staleCopy.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("keep-existing", copyText(h.activity))
        }
    }

    @Test fun oldTabCannotCopyAfterAnotherTabBecomesActive() {
        harness().use { h ->
            val tab = tab(h.activity)
            val candidate = seed(tab)
            invoke(h.activity, "addTab", "https://example.org/another", false)
            invoke(h.activity, "copyMedia", tab, candidate)
            assertEquals("keep-existing", copyText(h.activity))
        }
    }

    @Test fun invalidAndInternalUrisNeverReplaceExistingClipboardContents() {
        val context = RuntimeEnvironment.getApplication()
        for (uri in listOf("blob:https://example.org/player", "file:///secret.mp4", "javascript:alert(1)",
            "https://user:pass@example.org/a.mp4", "https://example.org/a.mp4\r\nCookie:secret", "https:///a.mp4")) {
            assertFalse(uri, BrowserMediaHandoffSender.copyMediaLink(context, uri))
            assertEquals("keep-existing", copyText(context))
        }
    }
}
