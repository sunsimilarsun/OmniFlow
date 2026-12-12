package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaRepresentationPolicyTest {
    @Test fun checksAllAvailableRepresentationValidators() {
        val saved = MediaRepresentationPolicy.Version("\"v1\"", "Mon, 09 Nov 2026 00:00:00 GMT", 100)
        assertFalse(MediaRepresentationPolicy.changed(saved, saved))
        assertTrue(MediaRepresentationPolicy.changed(saved, saved.copy(etag = "\"v2\"")))
        assertTrue(MediaRepresentationPolicy.changed(saved, saved.copy(modified = "Tue, 10 Nov 2026 00:00:00 GMT")))
        assertTrue(MediaRepresentationPolicy.changed(saved, saved.copy(length = 101)))
    }

    @Test fun weakEtagNeverUsedForIfRange() {
        assertNull(MediaRepresentationPolicy.Version("W/\"v1\"").validator)
        assertEquals("Mon, 09 Nov 2026 00:00:00 GMT", MediaRepresentationPolicy.Version(
            "W/\"v1\"", "Mon, 09 Nov 2026 00:00:00 GMT", responseDate = "Mon, 09 Nov 2026 00:01:00 GMT").validator)
        assertEquals("\"v1\"", MediaRepresentationPolicy.Version("\"v1\"", "date").validator)
    }

    @Test fun rangeContentLengthIsNotWholeObjectLength() {
        assertEquals(8192L, MediaRepresentationPolicy.totalLength(206, "bytes 2048-4095/8192", "2048"))
        assertEquals(-1L, MediaRepresentationPolicy.totalLength(206, "bytes 2048-4095/*", "2048"))
        assertEquals(-1L, MediaRepresentationPolicy.totalLength(200, null, null))
        assertEquals(8192L, MediaRepresentationPolicy.totalLength(200, null, "8192"))
    }

    @Test fun newValidatorCannotRetroactivelyAuthorizeOldBytes() {
        assertEquals("UNVERIFIABLE_RESUME", MediaRepresentationPolicy.reuseFailure(
            MediaRepresentationPolicy.Version(length = 1024), MediaRepresentationPolicy.Version(etag = "v2", length = 1024)))
        assertEquals("UNVERIFIABLE_RESUME", MediaRepresentationPolicy.reuseFailure(
            MediaRepresentationPolicy.Version(etag = "v1", length = 1024), MediaRepresentationPolicy.Version(length = 1024)))
        assertNull(MediaRepresentationPolicy.reuseFailure(
            MediaRepresentationPolicy.Version(etag = "v1", length = 1024), MediaRepresentationPolicy.Version(etag = "v1", length = 1024)))
    }

    @Test fun newEtagCannotReplaceTheLastModifiedValidatorOfCachedBytes() {
        val saved = MediaRepresentationPolicy.Version(modified = "Mon, 09 Nov 2026 00:00:00 GMT", length = 1024,
            responseDate = "Mon, 09 Nov 2026 00:01:00 GMT")
        assertEquals("UNVERIFIABLE_RESUME", MediaRepresentationPolicy.reuseFailure(
            saved, MediaRepresentationPolicy.Version(etag = "\"v2\"", length = 1024)))
        assertEquals("UNVERIFIABLE_RESUME", MediaRepresentationPolicy.reuseFailure(
            saved.copy(etag = "W/\"v1\""), MediaRepresentationPolicy.Version(etag = "W/\"v1\"", length = 1024)))
        // An added ETag is acceptable only while the original date still proves continuity.
        assertNull(MediaRepresentationPolicy.reuseFailure(saved, saved.copy(etag = "\"v2\"")))
        assertEquals("CONTENT_CHANGED", MediaRepresentationPolicy.reuseFailure(saved,
            saved.copy(etag = "\"v2\"", modified = "Tue, 10 Nov 2026 00:00:00 GMT")))
    }

    @Test fun strongEtagTakesPrecedenceOverChangedOrOmittedDateButNotLengthContradictions() {
        val saved = MediaRepresentationPolicy.Version("\"same\"", "Mon, 09 Nov 2026 00:00:00 GMT", 1024)
        assertNull(MediaRepresentationPolicy.reuseIssue(saved, saved.copy(modified = "Tue, 10 Nov 2026 00:00:00 GMT")))
        assertNull(MediaRepresentationPolicy.reuseIssue(saved, saved.copy(modified = "")))
        assertEquals("CONTENT_LENGTH_CHANGED", MediaRepresentationPolicy.reuseIssue(saved, saved.copy(length = 2048)))
        assertEquals("CONTENT_ETAG_CHANGED", MediaRepresentationPolicy.reuseIssue(saved, saved.copy(etag = "\"new\"")))
        assertEquals("VALIDATOR_MISSING", MediaRepresentationPolicy.reuseIssue(saved, saved.copy(etag = "W/\"same\"")))
    }

    @Test fun lastModifiedRequiresStoredDateToEstablishStrongComparison() {
        val saved = MediaRepresentationPolicy.Version(modified = "Mon, 09 Nov 2026 00:00:00 GMT", length = 1024)
        assertNull(saved.validator)
        assertNull(saved.copy(responseDate = "Mon, 09 Nov 2026 00:00:59 GMT").validator)
        assertEquals(saved.modified, saved.copy(responseDate = "Mon, 09 Nov 2026 00:01:00 GMT").validator)
        assertEquals("VALIDATOR_WEAK_DATE", MediaRepresentationPolicy.reuseIssue(saved, saved))
        assertEquals("VALIDATOR_ABSENT", MediaRepresentationPolicy.reuseIssue(MediaRepresentationPolicy.Version(), saved))
    }

    @Test fun rejectsTruncatedOrOverbroadPartialResponsesWithoutPretendingEof() {
        assertTrue(MediaRepresentationPolicy.validRange("bytes 100-199/1000", 100, 100))
        assertTrue(MediaRepresentationPolicy.validRange("bytes 900-999/1000", 900, 256))
        assertFalse(MediaRepresentationPolicy.validRange("bytes 100-149/1000", 100, 100))
        assertFalse(MediaRepresentationPolicy.validRange("bytes 100-299/1000", 100, 100))
        assertFalse(MediaRepresentationPolicy.validRange("bytes 0-99/1000", 100, 100))
        assertFalse(MediaRepresentationPolicy.validRange("bytes 100-199/150", 100, 100))
        assertFalse(MediaRepresentationPolicy.validRange("bytes 0-9223372036854775807/*", 0, -1))
    }

    @Test fun completedProgressiveRequiresIndexAndCacheLengthsToAgree() {
        assertEquals(MediaCompletedCachePolicy.Evidence.MISSING,
            MediaCompletedCachePolicy.classify("VIDEO", 100, true, 1000))
        assertEquals(MediaCompletedCachePolicy.Evidence.VERIFIED,
            MediaCompletedCachePolicy.classify("VIDEO", 1000, true, 1000))
        assertEquals(MediaCompletedCachePolicy.Evidence.UNKNOWN,
            MediaCompletedCachePolicy.classify("HLS", 100, true, 1000))
    }

    @Test fun transferFailureCarriesOnlyFixedPublicCode() {
        val error = MediaTransferException("CONTENT_CHANGED")
        assertEquals("CONTENT_CHANGED", error.message)
        assertNull(error.cause)
    }
}
