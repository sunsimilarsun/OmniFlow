package dev.omniflow.media

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class MediaRequestLedgerTest {
    private class Memory : MediaRequestLedger.Storage {
        var text: String? = null; var fail = false; var failAfterWrite = false; var writes = 0
        var afterWriteFailure: Throwable = IllegalStateException("read-back failed after durable rename")
        override fun read() = text
        override fun write(snapshot: String) {
            if (fail) error("disk full")
            text = snapshot; writes++
            if (failAfterWrite) throw afterWriteFailure
        }
    }
    private fun request(id: String = "request-1", uri: String = "https://host/video.mp4?token=secret") =
        MediaHandoffContract.Request(id, MediaHandoffContract.Operation.DOWNLOAD, uri)
    private val receipt = MediaHandoffContract.Receipt("request-1", "accepted", "a".repeat(64))

    @Test fun reservationIsDurableBeforeDispatchAndConcurrentRequestIsBusy() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        assertTrue(journal.begin("browser", request()) is MediaRequestLedger.Claim.New)
        assertEquals(1, storage.writes)
        assertEquals(MediaRequestLedger.Claim.Busy, journal.begin("browser", request()))
        assertFalse(storage.text!!.contains("secret")); assertFalse(storage.text!!.contains("https://"))
        assertFalse(storage.text!!.contains("request-1"))
    }
    @Test fun completedReceiptReplaysAcrossProcessRecreation() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        journal.complete("browser", request(), claim, receipt)
        val replay = MediaRequestLedger(storage).begin("browser", request()) as MediaRequestLedger.Claim.Replay
        assertEquals("reused", replay.receipt.status); assertEquals(receipt.taskId, replay.receipt.taskId)
        assertEquals(2, storage.writes)
    }
    @Test fun sameRequestIdWithDifferentPayloadIsAConflictBeforeAndAfterCompletion() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        assertEquals(MediaRequestLedger.Claim.Conflict, journal.begin("browser", request(uri = "https://host/other.mp4")))
        journal.complete("browser", request(), claim, receipt)
        assertEquals(MediaRequestLedger.Claim.Conflict, MediaRequestLedger(storage).begin("browser", request(uri = "https://host/other.mp4")))
    }
    @Test fun requestIdentityAndResourceIdentityAreSeparate() {
        val journal = MediaRequestLedger(Memory())
        assertTrue(journal.begin("browser", request()) is MediaRequestLedger.Claim.New)
        assertTrue(journal.begin("browser", request("request-2")) is MediaRequestLedger.Claim.New)
        assertTrue(journal.begin("different-android-caller", request()) is MediaRequestLedger.Claim.New)
    }
    @Test fun processDeathBeforeAckAllowsResourceReconciliationNotFalseReuse() {
        val storage = Memory(); MediaRequestLedger(storage).begin("browser", request())
        assertTrue(MediaRequestLedger(storage).begin("browser", request()) is MediaRequestLedger.Claim.New)
    }
    @Test fun failedReservationCannotBeDispatched() {
        val storage = Memory().apply { fail = true }; val journal = MediaRequestLedger(storage)
        assertTrue(runCatching { journal.begin("browser", request()) }.isFailure)
        storage.fail = false
        assertTrue(journal.begin("browser", request()) is MediaRequestLedger.Claim.New)
    }
    @Test fun failedAckWriteDoesNotBecomeAcceptedOrReused() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        storage.fail = true
        assertTrue(runCatching { journal.complete("browser", request(), claim, receipt) }.isFailure)
        storage.fail = false; journal.abandon("browser", "request-1", claim)
        assertTrue(MediaRequestLedger(storage).begin("browser", request()) is MediaRequestLedger.Claim.New)
    }
    @Test fun corruptJournalFailsClosedInsteadOfLosingIdempotency() {
        val storage = Memory().apply { text = "not valid" }
        assertTrue(runCatching { MediaRequestLedger(storage).begin("browser", request()) }.isFailure)
        assertEquals(0, storage.writes)
    }
    @Test fun expiryIsBoundedAndDoesNotRemoveRecentReceipts() {
        var clock = 1000L
        val journal = MediaRequestLedger(Memory()) { clock }
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        journal.complete("browser", request(), claim, receipt)
        clock += MediaRequestLedger.RETENTION_MS + 1
        journal.begin("browser", request("new-request"))
        assertTrue(journal.begin("browser", request()) is MediaRequestLedger.Claim.New)
    }
    @Test fun aNonOwnerCannotReleaseOrAcknowledgeAnActiveRequest() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        val active = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        assertEquals(MediaRequestLedger.Claim.Busy, journal.begin("browser", request()))
        val nonOwner = MediaRequestLedger.Claim.New(active.attempt + 1)
        journal.abandon("browser", "request-1", nonOwner)
        assertEquals(MediaRequestLedger.Claim.Busy, journal.begin("browser", request()))
        assertTrue(runCatching { journal.complete("browser", request(), nonOwner, receipt) }.isFailure)
        journal.complete("browser", request(), active, receipt)
        assertTrue(MediaRequestLedger(storage).begin("browser", request()) is MediaRequestLedger.Claim.Replay)
    }
    @Test fun staleCallbacksCannotReleaseANewerRetryOfTheSameRequest() {
        val journal = MediaRequestLedger(Memory())
        val first = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        journal.abandon("browser", "request-1", first)
        val second = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        assertNotEquals(first.attempt, second.attempt)
        journal.abandon("browser", "request-1", first)
        assertEquals(MediaRequestLedger.Claim.Busy, journal.begin("browser", request()))
        assertTrue(runCatching { journal.complete("browser", request(), first, receipt) }.isFailure)
        journal.complete("browser", request(), second, receipt)
    }

    @Test fun anAmbiguousWriteCannotOverwriteAnAlreadyDurableReceiptWithOldPendingState() {
        for (failure in listOf(IllegalStateException("read-back failure"), OutOfMemoryError("simulated read-back allocation failure"))) {
            val storage = Memory().apply { afterWriteFailure = failure }; val journal = MediaRequestLedger(storage)
            val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
            storage.failAfterWrite = true
            assertSame(failure, runCatching { journal.complete("browser", request(), claim, receipt) }.exceptionOrNull())
            journal.abandon("browser", "request-1", claim)
            storage.failAfterWrite = false
            assertTrue(journal.begin("browser", request("another-request")) is MediaRequestLedger.Claim.New)
            val replay = journal.begin("browser", request()) as MediaRequestLedger.Claim.Replay
            assertEquals(receipt.taskId, replay.receipt.taskId)
            val restored = MediaRequestLedger(storage).begin("browser", request()) as MediaRequestLedger.Claim.Replay
            assertEquals(receipt.taskId, restored.receipt.taskId)
        }
    }

    @Test fun corruptedStorageAfterAnAmbiguousWriteCannotBeReplacedFromAStaleMemorySnapshot() {
        val storage = Memory(); val journal = MediaRequestLedger(storage)
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        storage.failAfterWrite = true
        assertTrue(runCatching { journal.complete("browser", request(), claim, receipt) }.isFailure)
        journal.abandon("browser", "request-1", claim)
        storage.failAfterWrite = false; storage.text = "corrupt journal"
        val writesBeforeRetry = storage.writes
        assertTrue(runCatching { journal.begin("browser", request("another-request")) }.isFailure)
        assertEquals(writesBeforeRetry, storage.writes)
        assertEquals("corrupt journal", storage.text)
    }

    @Test fun clockChangesCannotExpireAReservationWithAnOutstandingEngineCallback() {
        var clock = 1000L
        val storage = Memory(); val journal = MediaRequestLedger(storage) { clock }
        val first = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        clock += MediaRequestLedger.RETENTION_MS + 1
        journal.begin("browser", request("another-request"))
        assertEquals(MediaRequestLedger.Claim.Busy, journal.begin("browser", request()))
        journal.complete("browser", request(), first, receipt)
        assertTrue(MediaRequestLedger(storage).begin("browser", request()) is MediaRequestLedger.Claim.Replay)
    }

    @Test fun fullRecentJournalAllowsReplaysButRejectsNewRequestsUntilInactiveRecordsExpire() {
        var clock = 1000L
        val storage = Memory(); val initial = MediaRequestLedger(storage) { clock }
        val claim = initial.begin("browser", request()) as MediaRequestLedger.Claim.New
        initial.complete("browser", request(), claim, receipt)
        val root = JSONObject(storage.text!!)
        val template = root.getJSONArray("entries").getJSONObject(0)
        val rows = JSONArray().put(template)
        for (index in 1 until MediaRequestLedger.MAX_ENTRIES) {
            rows.put(JSONObject(template.toString()).put("key", MediaHandoffContract.digest("filler-$index")))
        }
        storage.text = root.put("entries", rows).toString()
        val journal = MediaRequestLedger(storage) { clock }
        val writesBeforeRetry = storage.writes
        assertTrue(journal.begin("browser", request()) is MediaRequestLedger.Claim.Replay)
        assertTrue(runCatching { journal.begin("browser", request("another-request")) }.isFailure)
        assertEquals(writesBeforeRetry, storage.writes)
        clock += MediaRequestLedger.RETENTION_MS + 1
        assertTrue(journal.begin("browser", request("another-request")) is MediaRequestLedger.Claim.New)
        assertEquals(1, JSONObject(storage.text!!).getJSONArray("entries").length())
    }

    @Test fun journalSchemaDoesNotCoerceCorruptedFieldTypesOrSilentlyDiscardUnknownFields() {
        val storage = Memory(); MediaRequestLedger(storage) { 1000L }.begin("browser", request())
        val snapshot = storage.text!!
        val invalid = listOf(
            JSONObject(snapshot).put("version", "1").toString(),
            JSONObject(snapshot).put("unexpected", true).toString(),
            JSONObject(snapshot).apply { getJSONArray("entries").getJSONObject(0).put("createdAt", 1.5) }.toString(),
            JSONObject(snapshot).apply { getJSONArray("entries").getJSONObject(0).put("createdAt", -1) }.toString(),
            JSONObject(snapshot).apply { getJSONArray("entries").getJSONObject(0).put("status", JSONObject.NULL) }.toString(),
            JSONObject(snapshot).apply { getJSONArray("entries").getJSONObject(0).put("taskId", "a".repeat(64)) }.toString()
        )
        invalid.forEach { raw ->
            val corrupt = Memory().apply { text = raw }
            assertTrue(runCatching { MediaRequestLedger(corrupt).begin("browser", request()) }.isFailure)
            assertEquals(0, corrupt.writes)
            assertEquals(raw, corrupt.text)
        }
    }

    @Test fun aClockBeforeTheEpochDoesNotWriteAnUnreadableReceiptTimestamp() {
        val storage = Memory(); val journal = MediaRequestLedger(storage) { Long.MIN_VALUE }
        val claim = journal.begin("browser", request()) as MediaRequestLedger.Claim.New
        journal.complete("browser", request(), claim, receipt)
        assertTrue(MediaRequestLedger(storage).begin("browser", request()) is MediaRequestLedger.Claim.Replay)
    }
}
