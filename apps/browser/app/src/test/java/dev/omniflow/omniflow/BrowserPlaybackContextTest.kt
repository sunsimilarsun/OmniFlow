package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserPlaybackContextTest {
    private val page = "https://page.example/watch?secret=page#position"
    private val media = "https://cdn.example/master.m3u8?signature=synthetic"

    @Test fun explicitCaptureKeepsObservedPageRefererAndOriginWithFreshTargetCookie() {
        val context = BrowserPlaybackContext.capture(page, media,
            mapOf("User-Agent" to "Observed/1", "Referer" to "https://page.example/watch?source=observed",
                "Origin" to "https://page.example", "Cookie" to "old=ignored", "Authorization" to "Bearer ignored"),
            "WebView/2", "fresh=only-target")!!
        assertEquals("https://cdn.example/", context.resourceOrigin)
        assertEquals(mapOf("User-Agent" to "Observed/1", "Referer" to "https://page.example/watch?source=observed",
            "Origin" to "https://page.example", "Cookie" to "fresh=only-target"), context.headers)
    }

    @Test fun DomFallbackUsesOnlyPageOriginAndNeverPromotesRawObservedCredentials() {
        val context = BrowserPlaybackContext.capture(page, media,
            mapOf("Cookie" to "old=secret", "Authorization" to "Bearer secret"), "WebView/2")!!
        assertEquals(mapOf("User-Agent" to "WebView/2", "Referer" to "https://page.example/"), context.headers)
        assertFalse(context.headers.values.any { it.contains("secret") })
    }

    @Test fun mismatchedOrAmbiguousObservedSourceHeadersAreNotRewrittenAsAuthorizedContext() {
        val context = BrowserPlaybackContext.capture(page, media,
            mapOf("Referer" to "https://other.example/secret", "Origin" to "https://other.example",
                "Cookie" to "never=copy"), "WebView/2")!!
        assertEquals(mapOf("User-Agent" to "WebView/2"), context.headers)
        val duplicate = BrowserPlaybackContext.capture(page, media,
            mapOf("Referer" to "https://page.example/a", "referer" to "https://page.example/b"), "UA")!!
        assertFalse(duplicate.headers.containsKey("Referer"))
    }

    @Test fun sourceDetailsAreNotSynthesizedForHttpAndUnsafeCookieFailsExplicitly() {
        assertEquals(mapOf("User-Agent" to "UA"), BrowserPlaybackContext.capture(page,
            "http://cdn.example/video.mp4", emptyMap(), "UA")!!.headers)
        for ((url, cookie) in listOf("http://cdn.example/video.mp4" to "sid=x", media to "x".repeat(4097),
            media to "sid=x\r\nInjected: yes")) {
            try { BrowserPlaybackContext.capture(page, url, emptyMap(), "UA", cookie); fail("Expected context rejection") }
            catch (error: BrowserTrialPlaybackContract.InvalidRequest) { assertEquals("context_unsupported", error.reasonCode) }
        }
    }

    @Test fun contextStoreIsolatesAuthenticationContextsAndPageGenerations() {
        val store = BrowserPlaybackContext.Store()
        store.reset(10)
        assertTrue(store.record(media, "context-a", 10, mapOf("Referer" to "https://page.example/a", "Cookie" to "never=save")))
        assertTrue(store.record(media, "context-b", 10, mapOf("Referer" to "https://page.example/b")))
        assertEquals(mapOf("Referer" to "https://page.example/a"), store.headers(media, "context-a", 10))
        assertEquals(mapOf("Referer" to "https://page.example/b"), store.headers(media, "context-b", 10))
        assertTrue(store.headers(media, "context-c", 10).isEmpty())
        assertTrue(store.headers(media, "context-a", 9).isEmpty())
        store.reset(11)
        assertTrue(store.headers(media, "context-a", 11).isEmpty())
        assertFalse(store.record(media, "context-a", 10, mapOf("User-Agent" to "stale")))
    }

    @Test fun contextStoreHasFiniteCapacityAndNeverStoresCredentialOrArbitraryHeaders() {
        val store = BrowserPlaybackContext.Store()
        for (i in 0 until BrowserPlaybackContext.Store.MAX_ENTRIES)
            assertTrue(store.record("https://cdn.example/$i.mp4", "context", 0,
                mapOf("User-Agent" to "UA", "Cookie" to "sid=secret", "Authorization" to "Bearer secret", "X-Header" to "ignored")))
        assertFalse(store.record("https://cdn.example/extra.mp4", "context", 0, mapOf("User-Agent" to "UA")))
        assertEquals(mapOf("User-Agent" to "UA"), store.headers("https://cdn.example/0.mp4", "context", 0))
        assertFalse(store.toString().contains("cdn.example"))
        assertFalse(store.toString().contains("secret"))
    }

    @Test fun contextStoreCopiesMutableInputsAndRejectsControlCharacters() {
        val store = BrowserPlaybackContext.Store()
        val headers = mutableMapOf("User-Agent" to "Original")
        assertTrue(store.record(media, "a", 0, headers))
        headers["User-Agent"] = "Changed"
        assertEquals("Original", store.headers(media, "a", 0)["User-Agent"])
        assertFalse(store.record(media, "bad", 0, mapOf("User-Agent" to "bad\nheader")))
        assertFalse(store.record(media, "cookie-only", 0, mapOf("Cookie" to "sid=secret")))
    }
}
