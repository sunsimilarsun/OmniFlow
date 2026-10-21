package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaSnifferTest {
    @Test fun requestWhitelistAndNonMediaRejection() {
        val s = MediaSniffer()
        assertTrue(s.observeRequest("https://cdn.example.org/movie.mp4?token=abc", false))
        assertTrue(s.observeRequest("https://cdn.example.org/master.m3u8?token=abc", false))
        assertTrue(s.observeRequest("https://cdn.example.org/audio.mp3", false))
        assertFalse(s.observeRequest("https://cdn.example.org/segment.ts", false))
        assertFalse(s.observeRequest("https://cdn.example.org/api/data", false))
        assertFalse(s.observeRequest("https://cdn.example.org/movie.mp4", true))
        assertEquals(listOf("VIDEO", "HLS", "AUDIO"), s.snapshot().map { it.kind })
    }

    @Test fun securitySchemeCredentialsAndLength() {
        val s = MediaSniffer()
        assertFalse(s.observeDom("blob:https://site.org/xyz", "video"))
        assertFalse(s.observeDom("javascript:alert(1)", "audio"))
        assertFalse(s.observeDom("file:///sdcard/test.mp4", "video"))
        assertFalse(s.observeDom("https://user:pass@site.org/p.mp4", "video"))
        assertFalse(s.observeDom("https://site.org/\nsecret.mp4", "video"))
        assertFalse(s.observeDom("https://site.org/" + "a".repeat(2100), "video"))
        assertFalse(s.observeDom("https://site.org/ok.mp4", "unknown"))
        assertTrue(s.snapshot().isEmpty())
    }

    @Test fun domResolutionAndSourcePreference() {
        val s = MediaSniffer()
        assertTrue(s.observeRequest("https://example.org/p.mp4#frag", false))
        assertFalse(s.observeDom("https://example.org/p.mp4", "video"))
        assertEquals(MediaSniffer.Source.DOM, s.snapshot()[0].source)
        assertTrue(s.observeDom("https://video.example.com/play?id=1", "video"))
        assertEquals("VIDEO", s.snapshot()[1].kind)
        assertTrue(s.observeDom("https://cdn.example.com/manifest?x=1", "hls"))
        assertEquals("HLS", s.snapshot()[2].kind)
    }

    @Test fun perTabLimitAndClear() {
        val s = MediaSniffer()
        for (i in 0..60) s.observeRequest("https://cdn.example.org/v${i}.mp4", false)
        assertEquals(MediaSniffer.MAX_CANDIDATES, s.snapshot().size)
        s.clear()
        assertTrue(s.snapshot().isEmpty())
    }

    @Test fun signedQueryNotUsedToInferVideoType() {
        assertNull(MediaSniffer.detectKind("https://api.example.org/play?format=.m3u8"))
        assertEquals("HLS", MediaSniffer.detectKind("https://api.example.org/v/master.M3U8?key=x"))
        assertNull(MediaSniffer.safeHttpUrl("https://foo.example.org:99999/video.mp4"))
    }
}
