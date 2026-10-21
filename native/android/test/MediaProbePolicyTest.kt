package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class MediaProbePolicyTest {
    @Test fun hlsMasterMediaAndFormatSniffing() {
        val master = MediaProbePolicy.classify("application/octet-stream",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n360p.m3u8".toByteArray())
        assertEquals("HLS", master?.kind)
        assertEquals("MASTER", master?.playlistType)
        val media = MediaProbePolicy.classify("application/vnd.apple.mpegurl",
            "#EXTM3U\n#EXT-X-TARGETDURATION:8\n#EXTINF:8.0,\nseg.ts".toByteArray())
        assertEquals("MEDIA", media?.playlistType)
        val mpd = MediaProbePolicy.classify("application/octet-stream",
            "<?xml version=\"1.0\"?><MPD type=\"static\">".toByteArray())
        assertEquals("DASH", mpd?.kind)
        val mp4 = byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112, 105, 115, 111, 109)
        assertEquals("VIDEO", MediaProbePolicy.classify("application/octet-stream", mp4)?.kind)
        assertEquals("AUDIO", MediaProbePolicy.classify("audio/mpeg", byteArrayOf(73, 68, 51))?.kind)
    }

    @Test fun contentTypeIsEvidenceNotPlaybackGuarantee() {
        assertNull(MediaProbePolicy.classify("text/html", "#EXTM3U".toByteArray()))
        assertNull(MediaProbePolicy.classify("application/json", "{\"url\":\"x.m3u8\"}".toByteArray()))
        assertNull(MediaProbePolicy.classify("application/octet-stream", "<html>x</html>".toByteArray()))
        assertEquals("HLS", MediaProbePolicy.classify("application/x-mpegurl", ByteArray(0))?.kind)
    }

    @Test fun publicHttpsOnlyAndNoFragmentsOrUnexpectedRequests() {
        assertTrue(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/api/get_video?id=1", "GET", false))
        assertTrue(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/hls/manifest?id=1", "GET", false))
        assertFalse(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/video/seg01.m4s", "GET", false))
        assertFalse(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/movie.mp4", "POST", false))
        assertFalse(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/movie.mp4", "GET", true))
        assertFalse(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/static/app.js?next=video", "GET", false))
        assertFalse(MediaProbePolicy.couldContainMedia(
            "https://cdn.example.org/media.png", "GET", false))
        assertFalse(MediaProbePolicy.canProbe("http://cdn.example.org/video.mp4"))
        assertFalse(MediaProbePolicy.canProbe("https://cdn.example.org:1234/video.mp4"))
        assertFalse(MediaProbePolicy.canProbe("file:///etc/passwd"))
    }

    @Test fun onlyPublicSocketAddressesAreAllowed() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "172.16.0.3",
            "192.168.1.2", "169.254.3.2", "100.64.1.1", "198.18.0.1",
            "203.0.113.5", "224.0.0.1", "::1", "fc00::2", "fe80::1",
            "2001:db8::1")) {
            assertFalse(ip, MediaProbePolicy.isPublicAddress(InetAddress.getByName(ip)))
        }
        assertTrue(MediaProbePolicy.isPublicAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(MediaProbePolicy.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun boundedPotentialRequestsAndDeepProbeResults() {
        val sniffer = MediaSniffer()
        for (i in 0..120) {
            sniffer.observePotentialRequest(
                "https://cdn.example.org/api/stream?id=$i", false, "GET")
        }
        assertEquals(MediaProbePolicy.MAX_PROBES_PER_SCAN, sniffer.probeTargets().size)
        val url = "https://cdn.example.org/api/stream?id=0"
        assertTrue(sniffer.observeProbeResult(url,
            MediaProbePolicy.Result("HLS", "HLS 清单签名", 206, "MASTER")))
        assertEquals("HLS", sniffer.rankedSnapshot().first().kind)
        assertTrue(sniffer.rankedSnapshot().first().evidence.contains("MASTER"))
        sniffer.observeProbeResult("https://cdn.example.org/api/stream?id=1",
            MediaProbePolicy.Result(null, "HTTP 403：可能需要网站授权", 403))
        assertEquals(1, sniffer.diagnostics().size)
        sniffer.clear()
        assertEquals(0, sniffer.probeTargets().size)
        assertEquals(0, sniffer.diagnostics().size)
    }
}
