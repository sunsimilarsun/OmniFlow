package dev.omniflow.omniflow

import android.os.Looper
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPermissionStateMonitorTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun snapshot(granted: Boolean) = SearchPermissionStateMonitor.Snapshot(
        SearchAssistantAccess.State(granted, granted, if (granted) "available" else "host_permission_required", false), false, false)
    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(5)
        }
        fail(note)
    }

    @Test fun delayedAssistantGrantAfterSevenHundredMillisecondsUpdatesWithoutLeavingThePage() {
        val actual = AtomicReference(snapshot(false))
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, { actual.get() })
        try {
            monitor.start(); await("initial denied state") { seen.isNotEmpty() }
            shadowOf(Looper.getMainLooper()).idleFor(950, TimeUnit.MILLISECONDS)
            actual.set(snapshot(true))
            await("later retry observes asynchronous assistant activation") { seen.lastOrNull()?.assistant?.hostGranted == true }
        } finally { monitor.close() }
    }

    @Test fun assistantProcessNotificationOnlyTriggersARealReadAndUpdatesAfterRetryWindow() {
        val actual = AtomicReference(snapshot(false))
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, { actual.get() })
        try {
            monitor.start(); await("initial state") { seen.isNotEmpty() }
            shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
            SearchPermissionStateMonitor.announceAssistantChange(app)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(seen.last().assistant.hostGranted)
            actual.set(snapshot(true))
            SearchPermissionStateMonitor.announceAssistantChange(app)
            await("cross-process notification rereads actual grant") { seen.last().assistant.hostGranted }
            actual.set(snapshot(false))
            app.contentResolver.notifyChange(Settings.Secure.getUriFor("voice_interaction_service"), null)
            await("platform setting notification observes revocation") { !seen.last().assistant.hostGranted }
        } finally { monitor.close() }
    }

    @Test fun stopDiscardsLateResultsAndRestartReadsFreshState() {
        val begun = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, {
            if (reads.incrementAndGet() == 1) {
                begun.countDown()
                // Simulate a binder read that cannot immediately be interrupted.
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                snapshot(false)
            } else snapshot(true)
        })
        try {
            monitor.start(); await("read began") { begun.count == 0L }
            monitor.stop(); release.countDown()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(seen.isEmpty())
            monitor.start(); await("resume obtains current state") { seen.lastOrNull()?.assistant?.hostGranted == true }
            assertTrue(seen.all { it.assistant.hostGranted })
        } finally { release.countDown(); monitor.close() }
    }

    @Test fun inspectionFailureIsVisibleAndCanRecoverOnTheNextRead() {
        val reads = AtomicInteger()
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, {
            if (reads.incrementAndGet() == 1) throw IllegalStateException("fixture service unavailable")
            snapshot(true)
        })
        try {
            monitor.start(); await("failure is published instead of an endless loading state") { seen.any { it.error != null } }
            await("a later read can recover") { seen.lastOrNull()?.assistant?.hostGranted == true && seen.last().error == null }
        } finally { monitor.close() }
    }
}
