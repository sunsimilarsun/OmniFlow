package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Deterministic cache identities must not reveal time-limited media URL tokens. */
class MediaPlaybackCacheTest {
    @Test fun stableHashAndNoPlainUrl() {
        val signedUrl = "https://cdn.example.org/movie.m3u8?token=private-secret"
        val key = MediaPlaybackCache.anonymousKey(signedUrl)
        assertEquals(64, key.length)
        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
        assertEquals(key, MediaPlaybackCache.anonymousKey(signedUrl))
        assertFalse(key.contains("private-secret"))
        assertNotEquals(key, MediaPlaybackCache.anonymousKey(signedUrl + "&nonce=1"))
    }

    @Test fun cacheBudgetIsBounded() {
        assertEquals(128L * 1024 * 1024, MediaPlaybackCache.MAX_CACHE_BYTES)
    }
}
