package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import dev.omniflow.omniflow.MediaRangeOverlapLedger.Role

class MediaRangeOverlapLedgerTest {
    private val resource = "a".repeat(64)
    private val different = "b".repeat(64)

    @Test fun overlappingPlayerAndDownloaderNetworkRangesAreEstimated() {
        // Unique hashes per test; no raw URLs are ever stored in the ledger.
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.PLAYER, resource, 0, 100))
        assertEquals(50L, MediaRangeOverlapLedger.record(Role.DOWNLOAD, resource, 50, 100))
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.DOWNLOAD, resource, 150, 25))
        assertEquals(50L, MediaRangeOverlapLedger.record(Role.PLAYER, resource, 125, 50))
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.PLAYER, different, 0, 300))
    }

    @Test fun sameRoleAndAdjacentRequestsNotDoubleCounted() {
        val id = "c".repeat(64)
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.DOWNLOAD, id, 0, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.DOWNLOAD, id, 10, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.PLAYER, id, 30, 10))
        assertEquals(20L, MediaRangeOverlapLedger.record(Role.PLAYER, id, 10, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.PLAYER, id, 100, 10))
    }

    @Test fun resetClearsOnlyVolatileOverlapWindow() {
        val key = "e".repeat(64)
        MediaRangeOverlapLedger.record(Role.DOWNLOAD, key, 0, 300)
        assertEquals(120L, MediaRangeOverlapLedger.record(Role.PLAYER, key, 30, 120))
        MediaRangeOverlapLedger.reset()
        assertEquals(0, MediaRangeOverlapLedger.retainedResourceCount())
        assertEquals(0L, MediaRangeOverlapLedger.record(Role.PLAYER, key, 30, 120))
    }

    @Test fun rejectsInvalidKeysAndOverflowAndBoundsResourceMemory() {
        val role = MediaRangeOverlapLedger.Role.PLAYER
        assertEquals(0L, MediaRangeOverlapLedger.record(role, "https://secret", 0, 100))
        assertEquals(0L, MediaRangeOverlapLedger.record(role, "d".repeat(64), -1, 100))
        assertEquals(0L, MediaRangeOverlapLedger.record(
            role, "d".repeat(64), Long.MAX_VALUE - 1, 10))
        for (i in 1..150) {
            val hash = i.toString(16).padStart(64, '0')
            MediaRangeOverlapLedger.record(role, hash, 0, 1)
        }
        assertTrue(MediaRangeOverlapLedger.retainedResourceCount() <= 96)
    }
}
