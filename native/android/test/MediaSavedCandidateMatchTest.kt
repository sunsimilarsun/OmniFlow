package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaSavedCandidateMatchTest {
    @Test fun changedSignedQueryCanOnlySuggestSameLocation() {
        val old = "https://CDN.example.org:443/video/ep1/master.m3u8?sig=old&expires=1"
        assertTrue(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/master.m3u8?sig=new&expires=2", old))
        assertTrue(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/master.m3u8", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(old, old))
    }

    @Test fun disallowCrossOriginChangedMediaAndUnsafePaths() {
        val old = "https://cdn.example.org/video/ep1/main.mp4?sign=old"
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://other.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep2/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "http://cdn.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org:8443/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/%2e%2e/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://person:secret@cdn.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/?sign=new", "https://cdn.example.org/?sign=old"))
    }

    @Test fun noImplicitIdentityAssumptionWhenPathDiffers() {
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/assets/renewed.mp4?token=b",
            "https://cdn.example.org/assets/old.mp4?token=a"))
    }

    @Test fun mediaUrlValidationIsIndependentOfDiscoveryAndDoesNotTrustFragments() {
        val valid = "https://media.example.org/film/movie.mp4?sig=abc"
        assertEquals(valid, MediaSourcePolicy.safeHttpUrl(valid))
        assertEquals("VIDEO", MediaSourcePolicy.detectKind(valid))
        assertEquals("HLS", MediaSourcePolicy.detectKind("https://m.example.org/master.m3u8"))
        assertEquals("AUDIO", MediaSourcePolicy.detectKind("https://m.example.org/music.mp3"))
        assertNull(MediaSourcePolicy.detectKind("https://m.example.org/segment.ts"))
        assertNull(MediaSourcePolicy.safeHttpUrl("file:///private/movie.mp4"))
        assertNull(MediaSourcePolicy.safeHttpUrl("https://user:secret@m.example.org/movie.mp4"))
        assertNull(MediaSourcePolicy.safeHttpUrl("https://m.example.org/movie.mp4#secret"))
        assertNull(MediaSourcePolicy.safeHttpUrl("https://m.example.org/movie.mp4\nInjected: header"))
    }

    @Test fun onlyValidatedRequestHeadersCrossTheMediaBoundary() {
        val offered = mapOf(
            "Referer" to "https://site.example.org/watch?id=private#fragment",
            "User-Agent" to "OmniFlow Test UA",
            "Cookie" to "session=private",
            "Authorization" to "Bearer private",
        )
        assertEquals(mapOf(
            "User-Agent" to "OmniFlow Test UA",
            "Referer" to "https://site.example.org/",
        ), MediaSourcePolicy.safeHeaders("https://cdn.example.org/movie.mp4", offered))
        assertEquals(mapOf("User-Agent" to "OmniFlow Test UA"),
            MediaSourcePolicy.safeHeaders("http://cdn.example.org/movie.mp4", offered))
        assertEquals(emptyMap<String, String>(), MediaSourcePolicy.safeHeaders(
            "https://login:password@cdn.example.org/movie.mp4", offered))
        assertFalse(MediaSourcePolicy.safeHeaders("https://cdn.example.org/movie.mp4",
            mapOf("User-Agent" to "Test\nLeaked")).containsKey("User-Agent"))
    }

    @Test fun mediaUrlLimitMatchesThePublicCapabilityContract() {
        val prefix = "https://cdn.example.org/movie.mp4?signature="
        val longest = prefix + "a".repeat(8192 - prefix.length)
        assertEquals(longest, MediaSourcePolicy.safeHttpUrl(longest))
        assertNull(MediaSourcePolicy.safeHttpUrl(longest + "a"))
    }

    @Test fun completedIndexNeedsVerifiedDirectCacheEvidence() {
        val verified = MediaCompletedCachePolicy.Evidence.VERIFIED
        val missing = MediaCompletedCachePolicy.Evidence.MISSING
        val unknown = MediaCompletedCachePolicy.Evidence.UNKNOWN
        assertEquals(verified, MediaCompletedCachePolicy.classify("VIDEO", 100L, true))
        assertEquals(missing, MediaCompletedCachePolicy.classify("VIDEO", 100L, false))
        assertEquals(missing, MediaCompletedCachePolicy.classify("MP4", 0L, false))
        assertEquals(unknown, MediaCompletedCachePolicy.classify("MP4", -1L, false))
        assertEquals(unknown, MediaCompletedCachePolicy.classify("HLS", 100L, true))
        assertEquals(unknown, MediaCompletedCachePolicy.classify("DASH", 100L, true))
    }
}
