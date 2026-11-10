package dev.omniflow.omniflow

import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Faults cross durable publication boundaries; rebuilding the queue represents a fresh process owner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaAutoSaveQueueTest {
    private lateinit var app: Context
    private lateinit var store: MediaAutoSaveStore
    private lateinit var backend: Backend

    @Before fun prepare() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences(MediaAutoSaveStore.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        store = MediaAutoSaveStore(app)
        backend = Backend(app.cacheDir)
    }
    @After fun clean() { backend.scratch.forEach(File::delete) }

    @Test fun saveBeforeCompletionIsDurableAndDuplicateClicksPublishOneFile() {
        val first = store.request("video-1", "A / video")
        assertEquals(first, store.request("video-1", "different title"))
        queue().drain(AtomicBoolean())
        assertEquals(0, backend.prepares)
        assertEquals(MediaAutoSaveStore.State.WAITING, store.get("video-1")!!.state)

        backend.complete = true
        store = MediaAutoSaveStore(app)
        queue().drain(AtomicBoolean())
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("video-1")!!.state)
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.creates)
        assertEquals(1, backend.publishes)
        assertEquals(1, backend.outputs.size)
        assertEquals(1, backend.releases)
        assertEquals(4, store.get("video-1")!!.bytes)
        assertTrue(store.get("video-1")!!.filename.endsWith(".mp4"))
    }

    @Test fun saveAfterCompletionRunsWithoutWaitingForAnotherDownloadEvent() {
        backend.complete = true
        store.request("finished", "finished")
        assertTrue(queue().hasRunnableWork())
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("finished")!!.state)
    }

    @Test fun clickingSavedRechecksExistingFileWithoutPublishingADuplicate() {
        backend.complete = true
        store.request("checked", "video")
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.CHECKING, store.request("checked", "video").state)
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("checked")!!.state)
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.creates)
    }

    @Test fun externalDeletionMakesTheSavedRecordRetryableWithoutTouchingCache() {
        backend.complete = true
        val original = store.request("deleted", "video")
        queue().drain(AtomicBoolean())
        backend.outputs.remove("deleted")
        queue().reconcileSaved()
        assertEquals(MediaAutoSaveStore.State.FAILED, store.get("deleted")!!.state)
        assertEquals("SAVED_FILE_MISSING", store.get("deleted")!!.error)
        assertNotEquals(original.token, store.request("deleted", "video").token)
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("deleted")!!.state)
        assertEquals(0, backend.discards)
    }

    @Test fun externallyModifiedFileIsPreservedAndRetryGetsANewFilenameIdentity() {
        backend.complete = true
        val original = store.request("changed", "video")
        queue().drain(AtomicBoolean())
        val altered = backend.outputs.getValue("changed").copy(bytes = 3)
        backend.outputs["changed"] = altered
        queue().reconcileSaved()
        assertEquals("SAVED_FILE_CHANGED", store.get("changed")!!.error)
        assertEquals(altered, backend.outputs["changed"])
        assertNotEquals(original.token, store.request("changed", "video").token)
        assertEquals(0, backend.discards)
    }

    @Test fun crashAfterReserveBeforeUriCommitRecoversAndRemovesOnlyPartialOutput() {
        backend.complete = true
        store.request("reserve", "video")
        backend.crash = "after-create"
        expectCrash { queue().drain(AtomicBoolean()) }
        assertNull(store.get("reserve")!!.destination)
        assertEquals(1, backend.outputs.size)
        assertFalse(backend.outputs.values.single().published)
        backend.crash = null
        store = MediaAutoSaveStore(app)
        queue().drain(AtomicBoolean())
        assertEquals(1, backend.discards)
        assertEquals(1, backend.outputs.size)
        assertTrue(backend.outputs.values.single().published)
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("reserve")!!.state)
    }

    @Test fun crashDuringCopyDoesNotExposePartialVideoAndCanResumeFromCache() {
        backend.complete = true
        store.request("copy", "video")
        backend.crash = "during-copy"
        expectCrash { queue().drain(AtomicBoolean()) }
        assertEquals(MediaAutoSaveStore.State.EXPORTING, store.get("copy")!!.state)
        assertEquals(2, backend.outputs.values.single().bytes)
        assertFalse(backend.outputs.values.single().published)
        backend.crash = null
        queue().drain(AtomicBoolean())
        assertEquals(1, backend.discards)
        assertEquals(1, backend.outputs.size)
        assertEquals(4, backend.outputs.values.single().bytes)
        assertTrue(backend.outputs.values.single().published)
    }

    @Test fun durablePublicationProofFinishesAfterRestartWithoutRemuxingAgain() {
        backend.complete = true
        store.request("before-publish", "video")
        backend.crash = "before-publish"
        expectCrash { queue().drain(AtomicBoolean()) }
        assertEquals(MediaAutoSaveStore.State.PUBLISHING, store.get("before-publish")!!.state)
        assertEquals(4, store.get("before-publish")!!.bytes)
        backend.crash = null
        store = MediaAutoSaveStore(app)
        queue().drain(AtomicBoolean())
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.copies)
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("before-publish")!!.state)
    }

    @Test fun crashAfterPublishBeforeSuccessCommitDoesNotCreateDuplicateFile() {
        backend.complete = true
        store.request("after-publish", "video")
        backend.crash = "after-publish"
        expectCrash { queue().drain(AtomicBoolean()) }
        assertEquals(MediaAutoSaveStore.State.PUBLISHING, store.get("after-publish")!!.state)
        val originalUri = backend.outputs.values.single().uri
        assertTrue(backend.outputs.values.single().published)
        backend.crash = null
        store = MediaAutoSaveStore(app)
        queue().drain(AtomicBoolean())
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.publishes)
        assertEquals(1, backend.outputs.size)
        assertEquals(originalUri, store.get("after-publish")!!.destination)
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("after-publish")!!.state)
    }

    @Test fun scratchCleanupFailureCannotTurnPublishedSuccessIntoFailure() {
        backend.complete = true
        store.request("cleanup", "video")
        backend.crash = "after-publish"
        expectCrash { queue().drain(AtomicBoolean()) }
        backend.crash = null
        backend.failScratchAfterPublication = true
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("cleanup")!!.state)
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.publishes)
    }

    @Test fun publicationProviderFailureRetainsProofForLaterRecovery() {
        backend.complete = true
        store.request("provider", "video")
        backend.publishFailure = true
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.FAILED, store.get("provider")!!.state)
        assertEquals("SAVE_PUBLICATION_PENDING", store.get("provider")!!.error)
        assertFalse("Download events cannot automatically retry a failed publication", queue().hasRunnableWork())
        backend.publishFailure = false
        store.request("provider", "video")
        queue().drain(AtomicBoolean())
        assertEquals(1, backend.prepares)
        assertEquals(1, backend.copies)
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("provider")!!.state)
    }

    @Test fun missingCacheCannotPublishAndRetryUsesSamePublicationIdentity() {
        backend.complete = true
        backend.prepareFailure = true
        val first = store.request("missing-cache", "video")
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.FAILED, store.get("missing-cache")!!.state)
        assertEquals("OFFLINE_INCOMPLETE", store.get("missing-cache")!!.error)
        assertTrue(backend.outputs.isEmpty())
        backend.prepareFailure = false
        assertEquals(first.token, store.request("missing-cache", "video").token)
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.SAVED, store.get("missing-cache")!!.state)
    }

    @Test fun terminalCacheFailureBecomesVisibleFailureInsteadOfWaitingForever() {
        store.request("cache-failed", "video")
        backend.cacheFailure = "CACHE_FAILED"
        assertTrue(queue().hasRunnableWork())
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.FAILED, store.get("cache-failed")!!.state)
        assertEquals("CACHE_FAILED", store.get("cache-failed")!!.error)
        assertFalse(queue().hasRunnableWork())
        assertFalse(MediaAutoSave.hasPending(app))
        assertEquals(0, backend.prepares)
        assertTrue(MediaAutoSave.protects(app, "cache-failed"))
    }

    @Test fun cancellationDuringPreparationDoesNotBecomeACompletedSave() {
        backend.complete = true
        store.request("cancelled", "video")
        backend.afterPrepare = { MediaAutoSave.cancel(app, "cancelled") }
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.CANCELLED, store.get("cancelled")!!.state)
        assertTrue(backend.outputs.isEmpty())
        assertEquals(1, backend.releases)
        assertFalse(MediaAutoSave.protects(app, "cancelled"))
    }

    @Test fun serviceInterruptionRetainsWaitingIntentAndReleasesSourceLease() {
        backend.complete = true
        store.request("interrupted", "video")
        val cancelled = AtomicBoolean()
        backend.afterPrepare = { cancelled.set(true) }
        queue().drain(cancelled)
        assertEquals(MediaAutoSaveStore.State.WAITING, store.get("interrupted")!!.state)
        assertEquals("EXPORT_INTERRUPTED", store.get("interrupted")!!.error)
        assertEquals(1, backend.releases)
        assertTrue(MediaAutoSave.protects(app, "interrupted"))
    }

    @Test fun unknownPublishedFileIsNeverOverwrittenOrDeleted() {
        backend.complete = true
        val record = store.request("collision", "video")
        store.update(record.id) { it.copy(filename = "existing.mp4", state = MediaAutoSaveStore.State.EXPORTING) }
        backend.outputs[record.id] = MediaAutoSaveQueue.Target("content://owned/existing", true, 3)
        queue().drain(AtomicBoolean())
        assertEquals(MediaAutoSaveStore.State.FAILED, store.get(record.id)!!.state)
        assertEquals("SAVE_PUBLICATION_UNCERTAIN", store.get(record.id)!!.error)
        assertEquals(0, backend.discards)
        assertEquals(0, backend.prepares)
        assertEquals(3, backend.outputs.values.single().bytes)
    }

    @Test fun damagedJournalFailsClosedInsteadOfForgettingPreviousSaves() {
        app.getSharedPreferences(MediaAutoSaveStore.PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString("requests", "damaged").commit()
        val failure = runCatching { store.request("new", "video") }.exceptionOrNull()
        assertTrue(failure is MediaTransferException)
        assertEquals("SAVE_JOURNAL_INVALID", (failure as MediaTransferException).detail)
        assertEquals("damaged", app.getSharedPreferences(MediaAutoSaveStore.PREFERENCES, Context.MODE_PRIVATE)
            .getString("requests", null))
        val snapshot = MediaAutoSave.snapshot(app, "new")
        assertTrue(snapshot!!.failed)
        assertTrue(snapshot.message.contains("保存记录无法读取"))
        assertTrue(MediaAutoSave.protects(app, "any-cache"))
        assertTrue(runCatching { MediaAutoSave.cancel(app, "new") }.isSuccess)
        assertEquals("damaged", app.getSharedPreferences(MediaAutoSaveStore.PREFERENCES, Context.MODE_PRIVATE)
            .getString("requests", null))
    }

    private fun queue() = MediaAutoSaveQueue(store, backend)
    private class Crash : Error()
    private fun expectCrash(block: () -> Unit) {
        try { block(); fail("Expected simulated process death") } catch (_: Crash) { }
    }

    private class Backend(private val directory: File) : MediaAutoSaveQueue.Backend {
        var complete = false
        var crash: String? = null
        var prepareFailure = false
        var publishFailure = false
        var cacheFailure: String? = null
        var failScratchAfterPublication = false
        var afterPrepare: (() -> Unit)? = null
        var prepares = 0
        var creates = 0
        var copies = 0
        var publishes = 0
        var discards = 0
        var releases = 0
        val scratch = mutableListOf<File>()
        val outputs = linkedMapOf<String, MediaAutoSaveQueue.Target>()
        override fun ready(record: MediaAutoSaveStore.Record) = complete
        override fun failure(record: MediaAutoSaveStore.Record) = cacheFailure
        override fun prepare(record: MediaAutoSaveStore.Record, cancelled: AtomicBoolean,
                             progress: (String, Int?) -> Unit): MediaAutoSaveQueue.Prepared {
            prepares++
            if (prepareFailure) throw MediaTransferException("OFFLINE_INCOMPLETE")
            val file = File.createTempFile("save-test", ".mp4", directory).also { it.writeBytes(byteArrayOf(1, 2, 3, 4)); scratch += it }
            afterPrepare?.invoke()
            return MediaAutoSaveQueue.Prepared(file, "video/mp4", "mp4") { releases++ }
        }
        override fun find(record: MediaAutoSaveStore.Record) = outputs[record.id]
        override fun create(record: MediaAutoSaveStore.Record): MediaAutoSaveQueue.Target {
            creates++
            val target = MediaAutoSaveQueue.Target("content://owned/$creates", false, 0)
            outputs[record.id] = target
            if (crash == "after-create") throw Crash()
            return target
        }
        override fun copy(prepared: MediaAutoSaveQueue.Prepared, target: MediaAutoSaveQueue.Target,
                          cancelled: AtomicBoolean, progress: (Int) -> Unit): Long {
            copies++
            val id = outputs.entries.first { it.value.uri == target.uri }.key
            outputs[id] = target.copy(bytes = if (crash == "during-copy") 2 else prepared.file.length())
            if (crash == "during-copy") throw Crash()
            return prepared.file.length()
        }
        override fun publish(record: MediaAutoSaveStore.Record, target: MediaAutoSaveQueue.Target): MediaAutoSaveQueue.Target {
            if (crash == "before-publish") throw Crash()
            if (publishFailure) throw MediaTransferException("EXPORT_PERMISSION_DENIED")
            publishes++
            val published = outputs.getValue(record.id).copy(published = true)
            outputs[record.id] = published
            if (crash == "after-publish") throw Crash()
            return published
        }
        override fun discard(record: MediaAutoSaveStore.Record, target: MediaAutoSaveQueue.Target) {
            check(!target.published)
            outputs.remove(record.id)
            discards++
        }
        override fun clearScratch(record: MediaAutoSaveStore.Record) {
            if (failScratchAfterPublication && outputs[record.id]?.published == true) throw MediaTransferException("STORAGE_ERROR")
        }
    }
}
