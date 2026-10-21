package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaRequestContextTest {
    @Test fun onlyOriginAndUserAgentAreForwarded() {
        val headers = MediaRequestContext.forCandidate(
            "https://watch.example.org/detail/ep01?session=private",
            "https://cdn.example.org/master.m3u8?sig=abc",
            mapOf("Referer" to "https://watch.example.org/detail/ep01?session=private",
                "Origin" to "https://watch.example.org",
                "Cookie" to "sid=secret",
                "Authorization" to "Bearer secret"),
            "Android WebView UA/1.0"
        )
        assertEquals("https://watch.example.org/", headers["Referer"])
        assertEquals("Android WebView UA/1.0", headers["User-Agent"])
        assertEquals(setOf("Referer", "User-Agent"), headers.keys.toSet())
        assertFalse(headers.values.joinToString().contains("private"))
    }

    @Test fun rejectsCrossOriginAndCleartextReferers() {
        val mismatch = MediaRequestContext.forCandidate(
            "https://source.example.org/watch",
            "https://cdn.example.org/movie.mp4",
            mapOf("Referer" to "https://other.example.org/secret"), "UA"
        )
        assertFalse(mismatch.containsKey("Referer"))
        val downgraded = MediaRequestContext.forCandidate(
            "https://source.example.org/watch",
            "http://cdn.example.org/movie.mp4", emptyMap(), "UA"
        )
        assertFalse(downgraded.containsKey("Referer"))
        val unsafeUa = MediaRequestContext.forCandidate(
            "https://source.example.org/watch",
            "https://cdn.example.org/movie.mp4", emptyMap(), "bad\r\nInjected: 1"
        )
        assertFalse(unsafeUa.containsKey("User-Agent"))
    }

    @Test fun invalidMediaUrlRejectedWithoutHeaders() {
        assertTrue(MediaRequestContext.forCandidate("https://a.com",
            "blob:https://a.com/foo", emptyMap(), "UA").isEmpty())
    }

    @Test fun ranksManifestAndRejectsSegments() {
        val sniffer = MediaSniffer()
        assertFalse(sniffer.observeRequest("https://cdn.example.org/seg01.m4s", false,
            acceptHeader = "video/mp4"))
        assertFalse(sniffer.observeRequest("https://cdn.example.org/seg02.ts", false,
            acceptHeader = "application/vnd.apple.mpegurl"))
        assertTrue(sniffer.observeRequest("https://cdn.example.org/audio.mp3", false))
        assertTrue(sniffer.observeRequest("https://cdn.example.org/get_video?id=7",
            false, acceptHeader = "application/vnd.apple.mpegurl"))
        assertTrue(sniffer.observeDom("https://cdn.example.org/master.m3u8", "hls"))
        assertEquals(listOf("HLS", "HLS", "AUDIO"),
            sniffer.rankedSnapshot().map { it.kind })
    }
}
