package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.time.Duration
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

/** Activity wiring and observation lifetime only; no real network or Chromium JS execution. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserBlobActivityIntegrationTest {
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
    }

    private data class Harness(
        val controller: ActivityController<BrowserActivity>,
        val workers: ManualExecutor,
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
    private fun start(activity: BrowserActivity, tab: Any, manual: Boolean = false): Boolean =
        invoke(activity, "startLateMediaObservation", tab, manual) as Boolean
    private fun labels(dialog: AlertDialog): List<String> =
        (0 until dialog.listView.adapter.count).map { dialog.listView.adapter.getItem(it).toString() }
    private fun click(dialog: AlertDialog, index: Int) {
        dialog.listView.performItemClick(dialog.listView.adapter.getView(index, null, dialog.listView), index, index.toLong())
    }
    private fun assertStopped(activity: BrowserActivity) {
        assertNull(field(activity, "lateMediaObservation"))
        assertNull(field(activity, "lateMediaTab"))
        assertEquals(0L, field(activity, "lateMediaDeadline"))
    }
    private fun seedBlob(tab: Any): MediaSniffer.Candidate {
        val collector = sniffer(tab)
        collector.observeDom("blob:https://example.org/internal-player-id", "video")
        return collector.snapshot().single { it.kind == "WEB" }
    }
    private fun automaticVerification(enabled: Boolean) {
        val preferences = BrowserPreferences(RuntimeEnvironment.getApplication())
        preferences.save(preferences.read().copy(mediaAutoVerify = enabled))
    }

    @Before fun reset() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf(BrowserPreferences.PREFS, BrowserSessionStore.PREFERENCES,
            "BrowserActivity", "omniflow_browser_history_b1", "omniflow_browser_bookmarks_v1")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun harness(): Harness {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/watch")))
            .create().start().resume().visible()
        val activity = controller.get()
        val delegate = activity.javaClass.getDeclaredField("mediaAutoVerifier\$delegate").apply { isAccessible = true }
        ((delegate.get(activity) as Lazy<*>).value as BrowserMediaAutoVerifier).close()
        val workers = ManualExecutor()
        val main = Handler(Looper.getMainLooper())
        val auto = BrowserMediaAutoVerifier(Executor { main.post(it) }, workers, { _, _ ->
            error("Blob interaction tests must not execute network verification")
        })
        delegate.set(activity, lazyOf(auto))
        invoke(activity, "resetMediaDocument", currentTab(activity), "https://example.org/watch")
        return Harness(controller, workers)
    }

    @Test fun blobDetailsOfferPageActionsAndManualObservationInsteadOfInvalidHandoffActions() {
        harness().use { h ->
            automaticVerification(false)
            val tab = currentTab(h.activity)
            invoke(h.activity, "showCandidate", tab, seedBlob(tab))
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val actions = labels(dialog)
            assertEquals(3, actions.size)
            assertEquals("检查页面", actions[0])
            assertTrue(actions[1].contains("继续检测") && actions[1].contains("20"))
            assertEquals("查看本页可试播资源", actions[2])
            assertEquals("返回网页", dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
            assertFalse(actions.any { it.contains("交给") || it.contains("保存") || it.contains("复制") || it.contains("外部播放器") })
            click(dialog, 1)
            assertNotNull(field(h.activity, "lateMediaObservation"))
            assertSame(tab, field(h.activity, "lateMediaTab"))
            assertTrue(h.workers.queue.isEmpty())
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }

    @Test fun automaticFollowupRespectsPreferenceButManualObservationCanStillStart() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            seedBlob(tab)
            automaticVerification(false)
            assertFalse(start(h.activity, tab))
            assertStopped(h.activity)
            assertEquals(false, field(tab, "blobFollowupStarted"))
            assertTrue(start(h.activity, tab, manual = true))
            assertNotNull(field(h.activity, "lateMediaObservation"))
            assertFalse(BrowserPreferences(RuntimeEnvironment.getApplication()).mediaAutoVerify)
            assertTrue(h.workers.queue.isEmpty())
        }
    }

    @Test fun automaticFollowupRunsOncePerDocumentWhileManualRestartRemainsAvailable() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            seedBlob(tab)
            assertTrue(start(h.activity, tab))
            val task = field(h.activity, "lateMediaObservation")
            assertFalse(start(h.activity, tab))
            assertSame(task, field(h.activity, "lateMediaObservation"))
            invoke(h.activity, "stopLateMediaObservation")
            assertFalse(start(h.activity, tab))
            assertTrue(start(h.activity, tab, manual = true))
            assertNotSame(task, field(h.activity, "lateMediaObservation"))
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/watch")
            assertEquals(false, field(tab, "blobFollowupStarted"))
            seedBlob(tab)
            assertTrue(start(h.activity, tab))
        }
    }

    @Test fun observationStopsAfterItsTwentySecondWindowWithoutRestartingAutomatically() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            seedBlob(tab)
            assertTrue(start(h.activity, tab))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(21))
            assertStopped(h.activity)
            assertFalse(start(h.activity, tab))
            assertTrue(h.workers.queue.isEmpty())
        }
    }

    @Test fun pausingCancelsObservationAndCannotStartAnotherOneWhileHidden() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            seedBlob(tab)
            assertTrue(start(h.activity, tab))
            h.controller.pause()
            assertStopped(h.activity)
            assertFalse(start(h.activity, tab, manual = true))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(21))
            assertStopped(h.activity)
        }
    }

    @Test fun changingTabsCancelsOldObservationAndRejectsInactiveTabRestart() {
        harness().use { h ->
            val oldTab = currentTab(h.activity)
            seedBlob(oldTab)
            assertTrue(start(h.activity, oldTab))
            invoke(h.activity, "addTab", "https://example.org/another", false)
            assertNotSame(oldTab, currentTab(h.activity))
            assertStopped(h.activity)
            assertFalse(start(h.activity, oldTab, manual = true))
        }
    }

    @Test fun navigationResetCancelsOldObservationAndRemovesItsResourceEvidence() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            val blob = seedBlob(tab)
            assertTrue(start(h.activity, tab))
            invoke(h.activity, "resetMediaDocument", tab, "https://example.org/new-document")
            assertStopped(h.activity)
            assertTrue(sniffer(tab).generation() > blob.pageGeneration)
            assertTrue(sniffer(tab).snapshot().isEmpty())
            assertFalse(start(h.activity, tab))
        }
    }

    @Test fun closingTheLastTabCancelsObservationBeforeFinishing() {
        harness().use { h ->
            val tab = currentTab(h.activity)
            seedBlob(tab)
            assertTrue(start(h.activity, tab))
            invoke(h.activity, "closeCurrentTab")
            assertStopped(h.activity)
            assertTrue(h.activity.isFinishing)
        }
    }

    @Test fun playbackResourceActionIncludesUnverifiedButFiltersOtherPageOldGenerationAndChildEntries() {
        harness().use { h ->
            automaticVerification(false)
            val tab = currentTab(h.activity)
            val blob = seedBlob(tab)
            val valid = MediaSniffer.Candidate("https://cdn.example/valid.mp4", "VIDEO", MediaSniffer.Source.PROBE,
                status = MediaSniffer.Status.VERIFIED, title = "当前页已核验视频", pageUrl = blob.pageUrl,
                pageGeneration = blob.pageGeneration)
            // Inject stale/cross-page data to verify the Activity's defensive display boundary.
            @Suppress("UNCHECKED_CAST")
            val entries = field(sniffer(tab), "candidates") as MutableMap<String, MediaSniffer.Candidate>
            listOf(valid,
                valid.copy(url = "https://cdn.example/pending.mp4", status = MediaSniffer.Status.UNVERIFIED, title = "尚未核验的可试播视频"),
                valid.copy(url = "https://cdn.example/other.mp4", pageUrl = "https://example.org/other"),
                valid.copy(url = "https://cdn.example/old.mp4", pageGeneration = blob.pageGeneration - 1),
                valid.copy(url = "https://cdn.example/child.mp4", parentId = valid.id)
            ).forEach { entries[it.id] = it }
            invoke(h.activity, "showCandidate", tab, blob)
            click(ShadowAlertDialog.getLatestAlertDialog(), 2)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(2, dialog.listView.adapter.count)
            assertTrue(labels(dialog).any { it.startsWith("当前页已核验视频") })
            assertTrue(labels(dialog).any { it.startsWith("尚未核验的可试播视频") })
            assertFalse(labels(dialog).any { it.contains("internal-player-id") })
            assertNull(shadowOf(h.activity).nextStartedActivity)
        }
    }
}
