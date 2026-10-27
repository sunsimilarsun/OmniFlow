package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class MediaTaskProjectionTest {
    private val id = "a".repeat(64)
    private fun task(
        state: Int,
        bytes: Long = 12L,
        total: Long = -1L,
        percent: Float = -1f,
        reason: Int = 0,
        failure: Int = 0
    ) = MediaTaskProjection.fromState(
        id, state, bytes, total, percent, reason, failure
    )

    @Test fun queuedDownloadingAndUnknownHlsLengthDoNotInventCompletion() {
        val queued = task(Download.STATE_QUEUED)
        assertEquals(MediaTaskProjection.State.QUEUED, queued.state)
        assertEquals(listOf("pause"), queued.allowedActions)
        assertNull(queued.totalBytes)
        assertNull(queued.progressPercent)
        val live = task(Download.STATE_DOWNLOADING, 65536, -1, Float.NaN)
        assertEquals(MediaTaskProjection.State.ACTIVE, live.state)
        assertEquals(65536L, live.downloadedBytes)
        assertNull(live.progressPercent)
        assertNotEquals(MediaTaskProjection.State.COMPLETE, live.state)
    }

    @Test fun pauseAndResumeAreDownloadActionsNotPlayerCommands() {
        val paused = task(Download.STATE_STOPPED, 1024, 8096, 12.5f,
            MediaStoragePolicy.LOW_SPACE)
        assertEquals(MediaTaskProjection.State.PAUSED, paused.state)
        assertEquals(MediaStoragePolicy.LOW_SPACE, paused.stopReasonCode)
        assertEquals(listOf("resume"), paused.allowedActions)
        assertFalse(paused.allowedActions.contains("play"))
        assertFalse(paused.allowedActions.contains("stop_playback"))
    }

    @Test fun failedRetryAndCompletedNeverBecomeStartedEqualsComplete() {
        val failed = task(Download.STATE_FAILED, 200, 400, 50f, failure = 1)
        assertEquals(MediaTaskProjection.State.FAILED, failed.state)
        assertEquals(listOf("retry"), failed.allowedActions)
        assertEquals("media3_failure_1", failed.failureCode)
        val complete = task(Download.STATE_COMPLETED, 100, 100, 100f)
        assertEquals(MediaTaskProjection.State.COMPLETE, complete.state)
        assertTrue(complete.allowedActions.isEmpty())
        assertNull(complete.failureCode)
        val removing = task(Download.STATE_REMOVING)
        assertEquals(MediaTaskProjection.State.TRANSITIONING, removing.state)
        assertTrue(removing.allowedActions.isEmpty())
    }

    @Test fun wireContainsOnlyOpaqueIdentityAndNumericalProgress() {
        val out = task(Download.STATE_DOWNLOADING, 100, 1000, 10f).toWire()
        assertEquals(MediaTaskProjection.SCHEMA, out["schema"])
        assertEquals("media_download", out["type"])
        assertEquals("media3:$id", out["stableId"])
        assertEquals(mapOf("module" to "media", "nativeId" to id), out["source"])
        assertEquals(mapOf("bytesDownloaded" to 100L, "totalBytes" to 1000L,
            "percent" to 10.0), out["progress"])
        val display = out.toString()
        listOf("uri", "Cookie", "Authorization", "Referer", "DownloadIndex", "headers")
            .forEach { assertFalse(display.contains(it, ignoreCase = true)) }
    }

    @Test fun refusesForeignDownloadIdentityAndCorruptMetrics() {
        try {
            MediaTaskProjection.fromState(
                "https://cdn.example.org/watch?token=secret",
                Download.STATE_COMPLETED, 0, 0, 100f
            )
            fail("Raw URLs are forbidden as task IDs")
        } catch (_: IllegalArgumentException) { }
        try {
            MediaTaskProjection.fromState(id, Download.STATE_DOWNLOADING, -1L, 1L, 20f)
            fail("Corrupt byte count must be refused")
        } catch (_: IllegalArgumentException) { }
    }
}
