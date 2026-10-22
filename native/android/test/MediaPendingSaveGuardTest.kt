package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaPendingSaveGuardTest {
    @Test fun rapidSecondSubmissionIsRejected() {
        val guard = MediaPendingSaveGuard()
        assertTrue(guard.claim("url-hash-1", 1000L))
        assertFalse(guard.claim("url-hash-1", 1001L))
        assertTrue(guard.claim("url-hash-2", 1002L))
        assertFalse(guard.claim("url-hash-2", 1003L))
    }

    @Test fun claimCanBeReusedAfterExpiryOrFailedSubmission() {
        val guard = MediaPendingSaveGuard(ttlMs = 100L)
        assertTrue(guard.claim("same", 0))
        assertFalse(guard.claim("same", 99))
        assertTrue(guard.claim("same", 100))
        guard.release("same")
        assertTrue(guard.claim("same", 110))
        assertTrue(guard.claim("same", 109)) // monotonic rollback expires token
        assertFalse(guard.claim("same", 111))
    }

    @Test fun guardHasBoundedMemoryAndDoesNotRetainUrls() {
        val guard = MediaPendingSaveGuard(maxPending = 2)
        assertFalse(guard.claim("", 1))
        assertTrue(guard.claim("id-1", 1))
        assertTrue(guard.claim("id-2", 2))
        assertTrue(guard.claim("id-3", 3))
        // The first token was evicted to bound memory.
        assertTrue(guard.claim("id-1", 4))
    }
}
