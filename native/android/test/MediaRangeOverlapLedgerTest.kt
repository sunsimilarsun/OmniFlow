package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaRangeOverlapLedgerTest {
    private val resource = "a".repeat(64)
    private val different = "b".repeat(64)

    @Test fun overlappingPlayerAndDownloaderNetworkRangesAreEstimated() {
        val role = MediaRangeOverlapLedger.Role
        // Unique hashes per test; no raw URLs are ever stored in the ledger.
        assertEquals(0L, MediaRangeOverlapLedger.record(role.PLAYER, resource, 0, 100))
        assertEquals(50L, MediaRangeOverlapLedger.record(role.DOWNLOAD, resource, 50, 100))
        assertEquals(0L, MediaRangeOverlapLedger.record(role.DOWNLOAD, resource, 150, 25))
        assertEquals(50L, MediaRangeOverlapLedger.record(role.PLAYER, resource, 125, 50))
        assertEquals(0L, MediaRangeOverlapLedger.record(role.PLAYER, different, 0, 300))
    }

    @Test fun sameRoleAndAdjacentRequestsNotDoubleCounted() {
        val id = "c".repeat(64)
        val role = MediaRangeOverlapLedger.Role
        assertEquals(0L, MediaRangeOverlapLedger.record(role.DOWNLOAD, id, 0, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(role.DOWNLOAD, id, 10, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(role.PLAYER, id, 30, 10))
        assertEquals(20L, MediaRangeOverlapLedger.record(role.PLAYER, id, 10, 20))
        assertEquals(0L, MediaRangeOverlapLedger.record(role.PLAYER, id, 100, 10))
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
