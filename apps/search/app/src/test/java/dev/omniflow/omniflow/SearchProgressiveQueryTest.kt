package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SearchProgressiveQueryTest {
    private fun await(latch: CountDownLatch) = assertTrue("background step did not finish", latch.await(4, TimeUnit.SECONDS))
    private fun ignoringInterrupts(latch: CountDownLatch) {
        while (latch.count != 0L) try { latch.await() } catch (_: InterruptedException) { /* OEM-like blocking call */ }
    }

    @Test fun blockedProviderDoesNotDelayAnotherSource() {
        val release = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val snapshots = CopyOnWriteArrayList<SearchProviderCoordinator.Snapshot<String>>()
        SearchProviderCoordinator<String>(setOf("contacts", "calendar")).use { query ->
            try {
                query.submit(listOf(
                    SearchProviderCoordinator.Work("contacts", 3000, {}, { ignoringInterrupts(release); "contact" }),
                    SearchProviderCoordinator.Work("calendar", 3000, {}, { "event" })
                )) { update -> snapshots += update; if (update.values["calendar"] == "event") delivered.countDown() }
                await(delivered)
                val first = snapshots.first { it.values["calendar"] == "event" }
                assertEquals(SearchProviderCoordinator.State.PENDING, first.states["contacts"])
                assertFalse(first.values.containsKey("contacts"))
            } finally { release.countDown() }
        }
    }

    @Test fun deadlineKeepsSuccessfulResultsAndRejectsLateValue() {
        val release = CountDownLatch(1)
        val expired = CountDownLatch(1)
        val replacement = CountDownLatch(1)
        val snapshots = CopyOnWriteArrayList<SearchProviderCoordinator.Snapshot<String>>()
        SearchProviderCoordinator<String>(setOf("contacts", "calendar")).use { query ->
            try {
                query.submit(listOf(
                    SearchProviderCoordinator.Work("contacts", 120, {}, { ignoringInterrupts(release); "late" }),
                    SearchProviderCoordinator.Work("calendar", 3000, {}, { "event" })
                )) { update ->
                    snapshots += update
                    if (update.states["contacts"] == SearchProviderCoordinator.State.TIMEOUT && update.values["calendar"] == "event")
                        expired.countDown()
                }
                await(expired)
                query.submit(listOf(SearchProviderCoordinator.Work("contacts", 3000, {}, { "current" }))) {
                    snapshots += it; if (it.values["contacts"] == "current") replacement.countDown()
                }
                release.countDown()
                await(replacement) // Also proves the old, interruption-resistant job has returned.
                assertTrue(snapshots.none { "late" in it.values.values })
                assertTrue(snapshots.any { it.states["contacts"] == SearchProviderCoordinator.State.TIMEOUT })
            } finally { release.countDown() }
        }
    }

    @Test fun newQueryCancelsGenerationWithoutWaitingForUncooperativeProvider() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fastNew = CountDownLatch(1)
        val current = CountDownLatch(1)
        val oldUpdates = CopyOnWriteArrayList<String>()
        SearchProviderCoordinator<String>(setOf("contacts", "calendar")).use { query ->
            try {
                query.submit(listOf(SearchProviderCoordinator.Work("contacts", 3000, {}, {
                    started.countDown(); ignoringInterrupts(release); "old-query"
                }))) { oldUpdates += it.values.values }
                await(started)
                query.submit(listOf(
                    SearchProviderCoordinator.Work("contacts", 3000, {}, { "new-query" }),
                    SearchProviderCoordinator.Work("calendar", 3000, {}, { "new-event" })
                )) { update ->
                    if (update.values["calendar"] == "new-event") fastNew.countDown()
                    if (update.values["contacts"] == "new-query") current.countDown()
                }
                await(fastNew)
                release.countDown()
                await(current)
                assertTrue(oldUpdates.isEmpty())
            } finally { release.countDown() }
        }
    }

    @Test fun blockingRemoteCancellationCannotBlockUiOrOtherDeadline() {
        val releaseRead = CountDownLatch(1)
        val releaseCancel = CountDownLatch(1)
        val cancelStarted = CountDownLatch(1)
        val secondTimeout = CountDownLatch(1)
        val cancelReturned = CountDownLatch(1)
        SearchProviderCoordinator<String>(setOf("contacts", "calendar")).use { query ->
            try {
                query.submit(listOf(
                    SearchProviderCoordinator.Work("contacts", 60,
                        { cancelStarted.countDown(); ignoringInterrupts(releaseCancel) },
                        { ignoringInterrupts(releaseRead); "contact" }),
                    SearchProviderCoordinator.Work("calendar", 180, {}, { ignoringInterrupts(releaseRead); "event" })
                )) { if (it.states["calendar"] == SearchProviderCoordinator.State.TIMEOUT) secondTimeout.countDown() }
                await(cancelStarted)
                await(secondTimeout)
                Thread { query.cancel(); cancelReturned.countDown() }.start()
                await(cancelReturned)
            } finally { releaseCancel.countDown(); releaseRead.countDown() }
        }
    }

    @Test fun closingLifecycleRejectsInFlightCompletion() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finishedRead = CountDownLatch(1)
        val published = AtomicBoolean(false)
        val query = SearchProviderCoordinator<String>(setOf("contacts"))
        try {
            query.submit(listOf(SearchProviderCoordinator.Work("contacts", 3000, {}, {
                started.countDown(); ignoringInterrupts(release); finishedRead.countDown(); "private"
            }))) { published.set(true) }
            await(started)
            query.close()
            release.countDown(); await(finishedRead)
            assertFalse(published.get())
        } finally { release.countDown(); query.close() }
    }

    @Test fun outOfOrderSnapshotCannotCancelTheNewestMerge() {
        val revision = SearchResultRevision()
        val queued = mutableListOf<Long>()
        for (number in listOf(2L, 1L, 2L)) if (revision.accept(number)) queued += number
        assertEquals(listOf(2L), queued)
        assertFalse(revision.deliver(1))
        assertTrue(revision.deliver(2))
        assertFalse(revision.deliver(2))
        revision.reset()
        assertTrue(revision.accept(1))
        assertTrue(revision.deliver(1))
    }

    @Test fun retainedOrQueuedResultCannotExecuteAfterInputOrLifecycleChanges() {
        assertTrue(SearchResultAccess.canExecute(true, 7, 7, "微信", "微信"))
        assertFalse(SearchResultAccess.canExecute(true, 8, 7, "微信", "微信")) // A -> B -> A is still a new query.
        assertFalse(SearchResultAccess.canExecute(true, 7, 7, "地图", "微信"))
        assertFalse(SearchResultAccess.canExecute(false, 7, 7, "微信", "微信"))
    }

    private data class Hit(val id: Int, val kind: String)
    @Test fun revokedPermissionRemovesLateRowsAndTheirCountsWithoutRemovingOtherSources() {
        val rows = listOf(Hit(1, "app"), Hit(2, "contact"), Hit(3, "contact"), Hit(4, "calendar"))
        // Simulate a batch built before revocation, including a truncated category.
        val queued = SearchResultWindow.build(rows, { it.kind }, limit = 1)
        val delivered = SearchResultWindow.withPersonalAccess(queued, contacts = false, calendar = true) { it.kind }
        assertEquals(listOf(Hit(1, "app")), delivered.all.items)
        assertEquals(2, delivered.all.matched)
        assertEquals(0, delivered.page(SearchResultScope.CONTACT).matched)
        assertTrue(delivered.page(SearchResultScope.CONTACT).items.isEmpty())
        assertEquals(listOf(Hit(4, "calendar")), delivered.page(SearchResultScope.CALENDAR).items)
        assertEquals(0, SearchResultWindow.withPersonalAccess(delivered, false, false) { it.kind }
            .page(SearchResultScope.CALENDAR).matched)
    }

    @Test fun publicSnapshotReadingsAreReusedAcrossQueriesIncludingUnavailableReadings() {
        val conversions = mutableListOf<String>()
        repeat(2) {
            val memo = SearchTranscriptionMemo { label -> conversions += label; "new-reading" }
            memo.seed("微信", "wei xin"); memo.seed("无转写", null)
            repeat(3) {
                assertEquals("wei xin", memo.read("微信"))
                assertNull(memo.read("无转写"))
                assertEquals("new-reading", memo.read("查询"))
            }
        }
        assertEquals(listOf("查询", "查询"), conversions)
    }
}
