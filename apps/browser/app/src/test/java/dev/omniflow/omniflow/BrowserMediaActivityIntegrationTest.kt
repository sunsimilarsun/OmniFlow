package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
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

/** Actual Activity/dialog wiring with deterministic probe work; no external sockets or Chromium claim. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserMediaActivityIntegrationTest {
    private class ManualExecutor : AbstractExecutorService() {
        val queue = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); queue.add(command) }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> = queue.toMutableList().also {
            stopped = true; queue.clear()
        }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
    private data class Harness(
        val controller: ActivityController<BrowserActivity>,
        val workers: ManualExecutor,
        val probes: MutableList<String>,
        val auto: BrowserMediaAutoVerifier
    ) : AutoCloseable {
        val activity: BrowserActivity get() = controller.get()
        override fun close() { controller.pause().stop().destroy() }
    }

    private fun invoke(receiver: Any, name: String, vararg arguments: Any?): Any? =
        receiver.javaClass.declaredMethods.single { it.name == name && it.parameterCount == arguments.size }
            .apply { isAccessible = true }.invoke(receiver, *arguments)
    private fun field(receiver: Any, name: String): Any? = receiver.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(receiver)
    private fun currentTab(activity: BrowserActivity): Any = invoke(activity, "currentTab")!!
    private fun sniffer(tab: Any): MediaSniffer = field(tab, "sniffer") as MediaSniffer
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }
    private fun row(dialog: AlertDialog): String = dialog.listView.adapter.getItem(0).toString()

    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun harness(probe: (MediaSniffer.Potential) -> MediaProbePolicy.Result = {
        MediaProbePolicy.Result("VIDEO", "已核验响应", mimeType = "video/mp4")
    }): Harness {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/watch")))
            .create().start().resume().visible()
        val activity = controller.get()
        val delegate = activity.javaClass.getDeclaredField("mediaAutoVerifier\$delegate").apply { isAccessible = true }
        ((delegate.get(activity) as Lazy<*>).value as BrowserMediaAutoVerifier).close()
        val workers = ManualExecutor()
        val probes = mutableListOf<String>()
        val main = Handler(Looper.getMainLooper())
        val auto = BrowserMediaAutoVerifier(Executor { main.post(it) }, workers, { target, _ ->
            probes += target.url; probe(target)
        })
        delegate.set(activity, lazyOf(auto))
        return Harness(controller, workers, probes, auto)
    }

    @Test fun disablingAutomaticVerificationInSettingsPersistsAndCancelsQueuedWork() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            sniffer(tab).observeRequest("https://example.org/video.mp4", false)
            invoke(h.activity, "scanMediaAutomatically")
            assertTrue(h.auto.isBusy)
            invoke(h.activity, "showSettings")
            val settings = ShadowAlertDialog.getLatestAlertDialog()
            val checkbox = descendants(settings.window!!.decorView).filterIsInstance<CheckBox>()
                .single { it.text.toString() == "自动核验媒体资源" }
            assertTrue(checkbox.isChecked)
            checkbox.performClick()
            assertFalse(BrowserPreferences(RuntimeEnvironment.getApplication()).mediaAutoVerify)
            h.workers.runAll()
            idle()
            assertTrue(h.probes.isEmpty())
            assertFalse(h.auto.isBusy)
            invoke(h.activity, "scanMediaAutomatically")
            h.workers.runAll()
            assertTrue(h.probes.isEmpty())
            assertTrue(invoke(h.activity, "mediaSummary", tab).toString().contains("播放时自动缓存"))
            assertFalse(invoke(h.activity, "mediaSummary", tab).toString().contains("核验"))
            settings.dismiss()
        }
    }

    @Test fun visibleListUpdatesItsExistingRowsWithVerifiedTitleAndGroupedQualities() {
        val master = "https://example.org/master.m3u8"
        harness { target ->
            if (target.url == master) MediaProbePolicy.Result("HLS", "清单已核验",
                manifest = BrowserMediaManifest.parseHls(master,
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\n720.m3u8\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1920x1080\n1080.m3u8\n", true))
            else MediaProbePolicy.Result("HLS", "媒体清单已核验")
        }.use { h ->
            val tab = currentTab(h.activity)
            sniffer(tab).apply { setPageTitle("示例课程"); observeRequest(master, false) }
            invoke(h.activity, "showMediaList", tab)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(row(dialog).contains("点击播放"))
            assertFalse(row(dialog).contains("核验"))
            h.workers.runAll()
            idle()
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(dialog.isShowing)
            assertEquals(1, dialog.listView.adapter.count)
            val updated = row(dialog)
            assertTrue(updated.contains("示例课程"))
            assertTrue(updated.contains("720p"))
            assertTrue(updated.contains("1080p"))
            assertTrue(updated.contains("点击播放"))
            assertFalse(updated.contains("核验"))
        }
    }

    @Test fun completingVerificationAfterUserClosesListDoesNotReopenDialog() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            sniffer(tab).observeRequest("https://example.org/video.mp4", false)
            invoke(h.activity, "showMediaList", tab)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            idle()
            assertFalse(dialog.isShowing)
            h.workers.runAll()
            idle()
            assertEquals(1, h.probes.size)
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
            assertFalse(dialog.isShowing)
            assertFalse((field(h.activity, "mediaPanel") as BrowserMediaPanel).showing)
        }
    }

    @Test fun pausingActivityCancelsQueuedChecksWithoutRestoringDismissedPanel() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            sniffer(tab).observeRequest("https://example.org/video.mp4", false)
            invoke(h.activity, "showMediaList", tab)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.dismiss()
            h.controller.pause()
            h.workers.runAll()
            idle()
            assertTrue(h.probes.isEmpty())
            assertFalse(h.auto.isBusy)
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
            assertFalse(dialog.isShowing)
        }
    }

    @Test fun switchingPageCancelsOldQueueAndDismissesItsPanel() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            sniffer(tab).observeRequest("https://example.org/old.mp4", false)
            invoke(h.activity, "showMediaList", tab)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            invoke(h.activity, "onNewIntent", Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/new")))
            h.workers.runAll()
            idle()
            assertTrue(h.probes.isEmpty())
            assertFalse(dialog.isShowing)
            assertNull(field(h.activity, "mediaPanel"))
            assertNotSame(tab, currentTab(h.activity))
        }
    }

    @Test fun selectingVideoChildHandsOffTheMasterUrlAndTheDisplayedTitle() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            val master = "https://example.org/master.m3u8?signature=a%2Bb"
            val collector = sniffer(tab)
            collector.setPageTitle("声音与画面分离的课程")
            collector.observeRequest(master, false)
            collector.observeProbeResult(master, MediaProbePolicy.Result("HLS", "主清单已核验",
                mimeType = "application/vnd.apple.mpegurl", manifest = BrowserMediaManifest.parseHls(master,
                    "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"中文\",URI=\"audio.m3u8\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720,AUDIO=\"a\"\nvideo.m3u8\n", true)))
            val child = collector.snapshot().single { it.url.endsWith("video.m3u8") }
            val selected = invoke(h.activity, "currentCandidate", tab, child) as MediaSniffer.Candidate
            val request = invoke(h.activity, "mediaRequest", tab, selected, "download") as BrowserMediaHandoffContract.Request
            assertEquals(master, request.uri)
            assertEquals("声音与画面分离的课程", request.title)
            assertEquals(BrowserMediaPresentation.title(collector.groupedSnapshot().single()), request.title)
            assertEquals("application/vnd.apple.mpegurl", request.mimeType)
            assertEquals(1, selected.audioTracks.size)
        }
    }
}
