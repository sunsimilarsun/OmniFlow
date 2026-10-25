package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaStoragePolicyTest {
    @Test fun rejectsUnboundedLibraryLimits() {
        assertTrue(MediaStoragePolicy.validLimit(4 * MediaStoragePolicy.GIB))
        assertFalse(MediaStoragePolicy.validLimit(0))
        assertFalse(MediaStoragePolicy.validLimit(256 * MediaStoragePolicy.GIB))
    }

    @Test fun storageCheckFailureHasExplicitUserVisibleLabel() {
        assertTrue(MediaStoragePolicy.label(MediaStoragePolicy.STORAGE_CHECK_FAILED)
            .contains("无法核验"))
    }

    @Test fun lowFreeSpaceTakesPrecedenceAndPauses() {
        val floor = MediaStoragePolicy.MIN_FREE_BYTES
        val limit = MediaStoragePolicy.DEFAULT_MAX_BYTES
        assertEquals(MediaStoragePolicy.LOW_SPACE,
            MediaStoragePolicy.stopReason(floor - 1, 0, limit))
        assertEquals(0, MediaStoragePolicy.stopReason(floor, 0, limit))
        assertEquals(MediaStoragePolicy.LIBRARY_LIMIT,
            MediaStoragePolicy.stopReason(floor, limit, limit))
        assertEquals(MediaStoragePolicy.LOW_SPACE,
            MediaStoragePolicy.stopReason(floor - 1, limit, limit))
    }
}
