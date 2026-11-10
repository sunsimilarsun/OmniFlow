package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaPlaybackEligibilityTest {
    private val url = "https://cdn.example/movie.mp4"

    @Test fun playbackDoesNotRequireDownloadVerification() {
        val allowed = listOf(MediaSniffer.Status.UNVERIFIED, MediaSniffer.Status.VERIFIED,
            MediaSniffer.Status.NEEDS_CONTEXT, MediaSniffer.Status.ENCRYPTED,
            MediaSniffer.Status.EXPIRED, MediaSniffer.Status.UNSUPPORTED)
        for (state in allowed) {
            val sniffer = MediaSniffer()
            sniffer.observeRequest(url, false)
            if (state != MediaSniffer.Status.UNVERIFIED)
                sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "fixture", state = state))
            val candidate = sniffer.snapshot().single()
            assertNotNull("trial should remain available for $state", sniffer.playbackCandidate(candidate.id))
            assertEquals(state == MediaSniffer.Status.VERIFIED, candidate.canDownload)
            assertEquals(candidate.canDownload, candidate.canHandoff)
        }
    }

    @Test fun unsupportedDashStructureCanBeTriedWithoutEnablingDownload() {
        val sniffer = MediaSniffer()
        val dashUrl = "https://cdn.example/live.mpd"
        val manifest = BrowserMediaManifest.parseDash(
            "<MPD type='dynamic'><Period><SegmentTemplate/></Period></MPD>", true)
        sniffer.observeProbeResult(dashUrl, MediaProbePolicy.Result("DASH", manifest.note, manifest = manifest))
        val candidate = sniffer.snapshot().single()
        assertEquals(MediaSniffer.Status.UNSUPPORTED, candidate.status)
        assertNotNull(sniffer.playbackCandidate(candidate.id))
        assertFalse(candidate.canDownload)
    }

    @Test fun actualNonMediaAndKnownNonGetEvidenceBlockTrial() {
        val sniffer = MediaSniffer()
        sniffer.observeRequest(url, false)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result(null, "响应不是支持的媒体", 200,
            state = MediaSniffer.Status.UNSUPPORTED))
        val invalid = sniffer.snapshot().single()
        assertTrue(invalid.playbackBlocked)
        assertNull(sniffer.playbackCandidate(invalid.id))
        sniffer.beginPage("https://watch.example/new")
        sniffer.observePerformance(url)
        sniffer.observeRequestMethod(url, "POST")
        val nonGet = sniffer.snapshot().single()
        assertTrue(nonGet.playbackBlocked)
        assertNull(sniffer.playbackCandidate(nonGet.id))
    }

    @Test fun protectedBlobAndDirectAddressAreBlockedWithoutClosingUnrelatedResources() {
        val sniffer = MediaSniffer()
        sniffer.observeRequest(url, false)
        sniffer.observeDom("blob:https://watch.example/a", "protected")
        val http = sniffer.snapshot().single { it.url == url }
        assertNotNull(sniffer.playbackCandidate(http.id))
        assertNull(sniffer.playbackCandidate(sniffer.snapshot().single { it.kind == "WEB" }.id))
        sniffer.observeDom(url, "protected")
        assertNull(sniffer.playbackCandidate(http.id))
        assertTrue(sniffer.snapshot().single { it.url == url }.evidence.contains("MediaKeys"))
    }

    @Test fun explicitFragmentsAndStaleGenerationsCannotBeSelectedForTrial() {
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage("https://watch.example/page")
        sniffer.observeRequest(url, false)
        val old = sniffer.snapshot().single()
        val master = "https://cdn.example/index.m3u8"
        sniffer.observeProbeResult(master, MediaProbePolicy.Result("HLS", "sample", manifest =
            BrowserMediaManifest.parseHls(master,
                "#EXTM3U\n#EXT-X-MAP:URI=\"movie.mp4\"\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST", true)))
        assertNull(sniffer.playbackCandidate(old.id, generation))
        sniffer.beginPage("https://watch.example/new")
        sniffer.observeRequest(url, false)
        assertNull(sniffer.playbackCandidate(old.id, generation))
        assertNotNull(sniffer.playbackCandidate(old.id, sniffer.generation()))
    }

    @Test fun observedExtensionlessMediaGetRemainsSelectableWhenContextHidesItsFormat() {
        for (code in listOf(401, 403, 200)) {
            val sniffer = MediaSniffer()
            val generation = sniffer.beginPage("https://watch.example/page")
            val endpoint = "https://cdn.example/stream?id=1"
            assertTrue(sniffer.observePotentialRequest(endpoint, false, "GET",
                mapOf("User-Agent" to "observed-ua"), "native-get", generation))
            assertTrue(sniffer.observeProbeResult(endpoint,
                MediaProbePolicy.Result(null, "需要页面登录上下文", code, state = MediaSniffer.Status.NEEDS_CONTEXT,
                    mimeType = "text/html"), "native-get", generation))
            val candidate = sniffer.snapshot().single()
            assertEquals("MEDIA", candidate.kind)
            assertEquals(MediaSniffer.Source.REQUEST, candidate.source)
            assertEquals(MediaSniffer.Status.NEEDS_CONTEXT, candidate.status)
            assertNull(candidate.mimeType)
            assertEquals("observed-ua", candidate.safeHeaders["User-Agent"])
            assertTrue(candidate.evidence.contains("GET"))
            assertTrue(BrowserMediaPresentation.metadata(candidate).startsWith("待识别媒体"))
            assertNotNull(sniffer.playbackCandidate(candidate.id, generation))
            assertFalse(candidate.canDownload)
        }
    }

    @Test fun contextFailuresDoNotPromoteUnobservedWrongContextNonGetOrFragmentUrls() {
        val result = MediaProbePolicy.Result(null, "HTTP 403", 403, state = MediaSniffer.Status.NEEDS_CONTEXT)
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage("https://watch.example/page")
        val endpoint = "https://cdn.example/stream?id=1"
        assertFalse(sniffer.observeProbeResult(endpoint, result, "A", generation))
        assertFalse(sniffer.observePotentialRequest(endpoint, false, "POST", contextIdentity = "A"))
        assertFalse(sniffer.observePotentialRequest("https://cdn.example/a.ts", false, "GET", contextIdentity = "A"))
        assertFalse(sniffer.observePotentialRequest("https://cdn.example/account", false, "GET", contextIdentity = "A"))
        assertTrue(sniffer.snapshot().isEmpty())
        sniffer.observePotentialRequest(endpoint, false, "GET", contextIdentity = "A")
        assertFalse(sniffer.observeProbeResult(endpoint, result, "B", generation))
        assertTrue(sniffer.snapshot().isEmpty())
        sniffer.beginPage("https://watch.example/new")
        assertFalse(sniffer.observeProbeResult(endpoint, result, "A", generation))
        assertTrue(sniffer.snapshot().isEmpty())
    }
}
