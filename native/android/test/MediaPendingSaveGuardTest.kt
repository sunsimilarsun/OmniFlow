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

    @Test fun fullGuardNeverEvictsLiveTokensToAdmitMoreWork() {
        val guard = MediaPendingSaveGuard(maxPending = 2)
        assertFalse(guard.claim("", 1))
        assertTrue(guard.claim("id-1", 1))
        assertTrue(guard.claim("id-2", 2))
        assertFalse(guard.claim("id-3", 3)) // fail closed under burst load
        assertFalse(guard.claim("id-1", 4)) // original token is still protected
        guard.release("id-1")
        assertTrue(guard.claim("id-3", 5))
        assertFalse(guard.claim("id-2", 6))
    }

    @Test fun distinguishDuplicateAdmissionFromResourceThrottle() {
        val guard = MediaPendingSaveGuard(ttlMs = 100L, maxPending = 1)
        assertEquals(MediaPendingSaveGuard.Admission.ACCEPTED,
            guard.admit("existing", 100))
        assertEquals(MediaPendingSaveGuard.Admission.DUPLICATE,
            guard.admit("existing", 101))
        assertEquals(MediaPendingSaveGuard.Admission.SATURATED,
            guard.admit("new", 102))
        guard.release("existing")
        assertEquals(MediaPendingSaveGuard.Admission.ACCEPTED,
            guard.admit("new", 103))
        assertEquals(MediaPendingSaveGuard.Admission.DUPLICATE,
            guard.admit("new", 104))
    }

    @Test fun expiredTokensReleaseCapacityAndConstructorRequiresBounds() {
        val guard = MediaPendingSaveGuard(ttlMs = 10L, maxPending = 1)
        assertTrue(guard.claim("first", 10))
        assertFalse(guard.claim("second", 19))
        assertTrue(guard.claim("second", 20))
        assertTrue(guard.claim("first", 30))
        assertThrows(IllegalArgumentException::class.java) {
            MediaPendingSaveGuard(ttlMs = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MediaPendingSaveGuard(maxPending = 0)
        }
    }
}
