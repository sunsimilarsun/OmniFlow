package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserDynamicMediaSourcesTest {
    @Test fun completeMediaSuffixesAreHintsAndKeepSignedQueries() {
        val url = "https://cdn.example/MOVIE.M3U8?signature=synthetic#position"
        val result = BrowserDynamicMediaSources.resource(url)!!
        assertEquals("HLS", result.kind)
        assertEquals(url.substringBefore('#'), result.url)
        assertEquals("DASH", BrowserDynamicMediaSources.resource("https://cdn.example/video.mpd")!!.kind)
        assertEquals("VIDEO", BrowserDynamicMediaSources.resource("https://cdn.example/video%2Emp4")!!.kind)
        assertEquals("AUDIO", BrowserDynamicMediaSources.resource("https://cdn.example/sound.m4a")!!.kind)
    }

    @Test fun resourceHistoryDoesNotGuessApisImagesScriptsKeysOrFragments() {
        listOf("api/video", "manifest", "playlist", "master", "play?type=mp4", "cover.jpg?video=1",
            "player.js", "segment.ts", "segment.m4s", "encryption.key", "poster.png", "data.json",
            "file.mp4/other").forEach {
            assertNull(it, BrowserDynamicMediaSources.resource("https://cdn.example/$it"))
        }
    }

    @Test fun historyRequiresBoundedHttpUrlsWithoutUserinfo() {
        listOf("blob:https://cdn.example/id", "file:///movie.mp4", "data:video/mp4,a",
            "https://account:secret@cdn.example/movie.mp4", "https://cdn.example:70000/a.mp4",
            "https://cdn.example/" + "a".repeat(2048) + ".mp4", "https://cdn.example/a.mp4\n")
            .forEach { assertNull(BrowserDynamicMediaSources.resource(it)) }
    }

    @Test fun repeatedHistorySnapshotsDoNotConsumeTheFortyCandidateBudget() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        assertTrue(sniffer.observePerformance(url, contextIdentity = "dom"))
        repeat(100) { assertFalse(sniffer.observePerformance(url, contextIdentity = "dom")) }
        assertEquals(1, sniffer.candidateCount())
        assertEquals(MediaSniffer.Source.PERFORMANCE, sniffer.snapshot().single().source)
        assertEquals(MediaSniffer.Status.UNVERIFIED, sniffer.snapshot().single().status)
        assertFalse(sniffer.snapshot().single().canHandoff)
        repeat(60) { sniffer.observePerformance("https://cdn.example/$it.mp4", contextIdentity = "dom") }
        assertEquals(MediaSniffer.MAX_CANDIDATES, sniffer.candidateCount())
        assertEquals(MediaProbePolicy.MAX_PROBES_PER_SCAN, sniffer.probeTargets().size)
    }

    @Test fun nativeEvidenceRetainsItsContextAndHeadersWithoutAnotherHistoryCopy() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        sniffer.observeRequest(url, false, mapOf("User-Agent" to "native"), contextIdentity = "account-A")
        assertFalse(sniffer.observePerformance(url, mapOf("User-Agent" to "dom"), contextIdentity = "dom"))
        val candidate = sniffer.snapshot().single()
        assertEquals("account-A", candidate.contextIdentity)
        assertEquals(mapOf("User-Agent" to "native"), candidate.safeHeaders)
        assertEquals(MediaSniffer.Source.REQUEST, candidate.source)
    }

    @Test fun existingPotentialIsNotDuplicatedOrPromotedWithoutVerification() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/master.m3u8"
        assertTrue(sniffer.observePotentialRequest(url, false, "GET", contextIdentity = "request"))
        assertFalse(sniffer.observePerformance(url, contextIdentity = "dom"))
        assertEquals(0, sniffer.candidateCount())
        assertEquals("request", sniffer.probeTargets().single().contextIdentity)
    }

    @Test fun nativeNonGetObservationPreventsHistoryCollection() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        sniffer.observeRequestMethod(url, "POST")
        assertFalse(sniffer.observePerformance(url))
        assertTrue(sniffer.probeTargets().isEmpty())
        // A separate native GET observation remains legitimate request evidence.
        assertTrue(sniffer.observeRequest(url, false, contextIdentity = "known-get"))
        assertEquals(1, sniffer.probeTargets().size)
    }

    @Test fun lateNonGetObservationInvalidatesPerformanceVerificationAndHandoff() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        val generation = sniffer.beginPage("https://watch.example/movie")
        sniffer.observePerformance(url, contextIdentity = "dom")
        assertTrue(sniffer.canProbe(url, "dom", generation))
        assertTrue(sniffer.observeRequestMethod(url, "POST"))
        assertFalse(sniffer.canProbe(url, "dom", generation))
        assertFalse(sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample"), "dom"))
        assertEquals(MediaSniffer.Status.UNSUPPORTED, sniffer.snapshot().single().status)
        assertFalse(sniffer.snapshot().single().canHandoff)
    }

    @Test fun methodHistorySaturationFailsClosedAndNavigationResetsIt() {
        val sniffer = MediaSniffer()
        repeat(BrowserDynamicMediaSources.MAX_NON_GET_URLS + 1) {
            sniffer.observeRequestMethod("https://cdn.example/$it.mp4", "POST")
        }
        val url = "https://cdn.example/new.mp4"
        assertFalse(sniffer.observePerformance(url))
        sniffer.beginPage("https://watch.example/new")
        assertTrue(sniffer.observePerformance(url))
    }

    @Test fun nonGetObservationNeverDowngradesProtectedHistoryCandidates() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        sniffer.observePerformance(url)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "protected", state = MediaSniffer.Status.PROTECTED))
        assertFalse(sniffer.observeRequestMethod(url, "POST"))
        assertEquals(MediaSniffer.Status.PROTECTED, sniffer.snapshot().single().status)
        assertTrue(sniffer.probeTargets().isEmpty())
    }

    @Test fun staleHistoryAndMethodsCannotPolluteAnotherPage() {
        val sniffer = MediaSniffer()
        val old = sniffer.beginPage("https://watch.example/old")
        val current = sniffer.beginPage("https://watch.example/new")
        val url = "https://cdn.example/movie.mp4"
        assertFalse(sniffer.observePerformance(url, expectedGeneration = old))
        assertFalse(sniffer.observeRequestMethod(url, "POST", old))
        assertTrue(sniffer.observePerformance(url, expectedGeneration = current))
        assertEquals(current, sniffer.snapshot().single().pageGeneration)
    }

    @Test fun blobAndVerifiedHistoryRemainIndependentResources() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        sniffer.observeDom("blob:https://watch.example/playing", "blob", contextIdentity = "dom")
        sniffer.observePerformance(url, contextIdentity = "dom")
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample"), "dom")
        assertEquals(2, sniffer.groupedSnapshot().size)
        val blob = sniffer.snapshot().first { it.kind == "WEB" }
        assertEquals("网页内部播放地址", blob.status.label)
        assertFalse(blob.evidence.contains("尚未找到"))
        assertFalse(blob.canHandoff)
        assertTrue(sniffer.snapshot().first { it.url == url }.canHandoff)
        assertTrue(sniffer.snapshot().all { it.parentId == null })
    }

    @Test fun protectedBlobDoesNotBlockUnrelatedPerformanceEvidenceOrProbeResults() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/movie.mp4"
        sniffer.observePerformance(url)
        sniffer.observeDom("blob:https://watch.example/playing", "protected")
        assertTrue(sniffer.observePerformance("https://cdn.example/other.mp4"))
        assertEquals(2, sniffer.probeTargets().size)
        assertTrue(sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample")))
        assertTrue(sniffer.snapshot().single { it.url == url }.canDownload)
        assertEquals(MediaSniffer.Status.PROTECTED, sniffer.snapshot().single { it.kind == "WEB" }.status)
        assertEquals(1, sniffer.snapshot().count { it.status == MediaSniffer.Status.PROTECTED })
    }

    @Test fun knownMp4InitializationFragmentsAreNotRestoredFromResourceHistory() {
        val sniffer = MediaSniffer()
        val master = "https://cdn.example/index.m3u8"
        val manifest = BrowserMediaManifest.parseHls(master,
            "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST", true)
        sniffer.observeProbeResult(master, MediaProbePolicy.Result("HLS", "sample", manifest = manifest), "request")
        assertFalse(sniffer.observePerformance("https://cdn.example/init.mp4", contextIdentity = "dom"))
        assertEquals(1, sniffer.candidateCount())
    }

    @Test fun lateManifestRemovesHistoryOnlyInitializationFilesAndRejectsTheirInFlightResults() {
        val sniffer = MediaSniffer()
        val init = "https://cdn.example/init.mp4"
        sniffer.observePerformance(init, contextIdentity = "dom")
        val master = "https://cdn.example/index.m3u8"
        val manifest = BrowserMediaManifest.parseHls(master,
            "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST", true)
        sniffer.observeProbeResult(master, MediaProbePolicy.Result("HLS", "sample", manifest = manifest), "request")
        assertFalse(sniffer.snapshot().any { it.url == init })
        assertFalse(sniffer.observeProbeResult(init, MediaProbePolicy.Result("VIDEO", "sample"), "dom"))
        assertFalse(sniffer.observePerformance(init, contextIdentity = "dom"))
    }

    @Test fun historyKeepsOnlyAllowlistedRequestHeaders() {
        val sniffer = MediaSniffer()
        sniffer.observePerformance("https://cdn.example/movie.mp4", mapOf("User-Agent" to "UA",
            "Cookie" to "synthetic-session", "Authorization" to "synthetic-token", "X-Secret" to "secret"))
        assertEquals(mapOf("User-Agent" to "UA"), sniffer.snapshot().single().safeHeaders)
    }
}
