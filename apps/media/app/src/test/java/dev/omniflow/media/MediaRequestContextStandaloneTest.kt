package dev.omniflow.media

import dev.omniflow.omniflow.MediaRequestContext
import org.junit.Assert.*
import org.junit.Test

class MediaRequestContextStandaloneTest {
    @Test fun preservesOriginOnlyContextWithoutBrowserClasses() {
        val result = MediaRequestContext.forCandidate("https://watch.example/path?token=secret",
            "https://cdn.example/master.m3u8?signature=secret", mapOf("Cookie" to "secret"), "UA")
        assertEquals(mapOf("User-Agent" to "UA", "Referer" to "https://watch.example/"), result)
    }
    @Test fun invalidInputAndHeaderInjectionAreStillRejected() {
        assertTrue(MediaRequestContext.forCandidate("https://watch.example", "blob:https://watch.example/id", emptyMap(), "UA").isEmpty())
        assertFalse(MediaRequestContext.forCandidate("https://watch.example", "https://cdn.example/file", emptyMap(), "bad\r\nvalue").containsKey("User-Agent"))
    }
    @Test fun ipv6OriginIsCanonicalAndRepeatedSanitizingIsIdempotent() {
        val page = "https://[2001:DB8::1]:8443/watch?token=private"
        val media = "https://[2001:db8::2]/video.mp4"
        val first = MediaRequestContext.forCandidate(page, media, emptyMap(), "UA")
        assertEquals("https://[2001:db8::1]:8443/", first["Referer"])
        val second = MediaRequestContext.forCandidate(first.getValue("Referer"), media, first, first.getValue("User-Agent"))
        assertEquals(first, second)
    }
}
