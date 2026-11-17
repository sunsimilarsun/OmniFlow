package dev.omniflow.omniflow

import android.os.Looper
import android.provider.Settings
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPermissionMonitorDedupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val denied = SearchPermissionStateMonitor.Snapshot(
        SearchAssistantAccess.State(true, false, "host_permission_required", false), false, false)

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Monitor did not complete the expected state transition")
    }

    private class ControlledReader {
        val pending = LinkedBlockingQueue<CompletableFuture<SearchPermissionStateMonitor.Snapshot>>()
        fun read(): SearchPermissionStateMonitor.Snapshot =
            CompletableFuture<SearchPermissionStateMonitor.Snapshot>().also { pending.put(it) }.get()
    }

    private fun completeProbe(reader: ControlledReader, monitor: SearchPermissionStateMonitor, advanceMs: Long,
                              result: Result<SearchPermissionStateMonitor.Snapshot>) {
        val main = shadowOf(Looper.getMainLooper())
        // Only one timer becomes due at a time. Keep its read blocked until idleFor returns,
        // then consume its posted result before allowing the next latest-wins submission.
        main.idleFor(advanceMs, TimeUnit.MILLISECONDS)
        val response = reader.pending.poll(8, TimeUnit.SECONDS)
        assertNotNull("The due permission probe must start", response)
        val coordinator = ReflectionHelpers.getField<SearchLoadCoordinator>(monitor, "reader")
        val inFlight = ReflectionHelpers.getField<Future<*>>(coordinator, "active")
        assertNotNull("The started permission probe must own a task", inFlight)
        result.fold({ response!!.complete(it) }, { response!!.completeExceptionally(it) })
        // This task completes only after posting its own result. Any unrelated Looper
        // work is insufficient evidence that this probe has reached the delivery queue.
        inFlight.get(8, TimeUnit.SECONDS)
        main.idle()
    }

    @Test fun repeatedPollingAndUnchangedObserverEventsDoNotRedeliverOrInvalidate() {
        val reader = ControlledReader()
        val invalidations = AtomicInteger()
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it },
            reader::read, { invalidations.incrementAndGet(); Unit })
        try {
            monitor.start()
            for (advance in longArrayOf(0, 250, 550, 1000, 1700)) {
                completeProbe(reader, monitor, advance, Result.success(denied))
                assertEquals(1, seen.size)
                assertEquals(1, invalidations.get())
            }
            app.contentResolver.notifyChange(Settings.Secure.getUriFor("voice_interaction_service"), null)
            completeProbe(reader, monitor, 0, Result.success(denied))
            assertEquals(1, seen.size)
            assertEquals(1, invalidations.get())
            monitor.refresh(forceDelivery = false)
            completeProbe(reader, monitor, 0, Result.success(denied.copy(contacts = true)))
            assertTrue(seen.last().contacts)
            assertEquals(2, seen.size)
            assertEquals("contact grants do not change shortcut visibility", 1, invalidations.get())
        } finally { monitor.close() }
    }

    @Test fun resumeAndManualRefreshConfirmOnceWhileRealPermissionChangesInvalidate() {
        val actual = AtomicReference(denied)
        val invalidations = AtomicInteger()
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, { actual.get() },
            { invalidations.incrementAndGet(); Unit })
        try {
            monitor.start(); await { seen.size == 1 }
            monitor.stop(); monitor.start()
            // A new observer event must not erase the resume's pending confirmation.
            app.contentResolver.notifyChange(Settings.Secure.getUriFor("assistant"), null)
            await { seen.size == 2 }
            assertEquals(1, invalidations.get())
            monitor.refresh(); await { seen.size == 3 }
            assertEquals(1, invalidations.get())
            monitor.stop()
            actual.set(denied.copy(assistant = denied.assistant.copy(voiceActive = true, hostStatus = "available")))
            monitor.start(); await { seen.lastOrNull()?.assistant?.hostGranted == true }
            assertEquals(4, seen.size)
            assertEquals(2, invalidations.get())
        } finally { monitor.close() }
    }

    @Test fun repeatedFailuresAreDeduplicatedAndRecoveryIsAlwaysDelivered() {
        val reader = ControlledReader()
        val seen = mutableListOf<SearchPermissionStateMonitor.Snapshot>()
        val monitor = SearchPermissionStateMonitor(app, { seen += it }, reader::read)
        try {
            monitor.start()
            for (advance in longArrayOf(0, 250, 550, 1000, 1700)) {
                completeProbe(reader, monitor, advance, Result.failure(IllegalStateException("fixture failure")))
                assertEquals(1, seen.size)
            }
            assertTrue(seen.single().assistant.voiceQueryFailed)
            assertNotNull(seen.single().error)
            monitor.refresh(forceDelivery = false)
            completeProbe(reader, monitor, 0, Result.success(denied))
            assertNull(seen.last().error)
            assertEquals(listOf(false, true), seen.map { it == denied })
        } finally { monitor.close() }
    }
}
