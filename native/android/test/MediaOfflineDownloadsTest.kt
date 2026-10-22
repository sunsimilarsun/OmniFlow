package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaOfflineDownloadsTest {
    @Test fun stableIdIsOpaqueAndDeterministic() {
        val url = "https://cdn.example.org/movie.mp4?token=top-secret"
        val id = MediaOfflineDownloads.stableId(url)
        assertEquals(64, id.length)
        assertTrue(id.matches(Regex("[a-f0-9]{64}")))
        assertFalse(id.contains("token"))
        assertFalse(id.contains("secret"))
        assertEquals(id, MediaOfflineDownloads.stableId(url))
        assertNotEquals(id, MediaOfflineDownloads.stableId(url + "&x=1"))
    }
}
