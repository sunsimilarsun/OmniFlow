package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserFullManifestSaveStateTest {
    private val url = "https://cdn.example/index.m3u8"
    private val text = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:6,\nsegment.bin\n#EXT-X-ENDLIST"
    private fun result(complete: Boolean) = BrowserMediaManifest.parseHls(url, text, complete).let {
        MediaProbePolicy.Result("HLS", it.note, manifest = it)
    }

    @Test fun fullReadMarkerIsExactAndDoesNotStartAnotherAutomaticProbe() {
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage("https://page.example/watch")
        sniffer.observeProbeResult(url, result(false), "first", generation)
        val candidate = sniffer.snapshot().single()
        assertTrue(candidate.needsFullReadForSave)
        assertFalse(candidate.canDownload)
        assertTrue(sniffer.canProbeForSave(url, "first", generation))
        assertFalse(sniffer.canProbe(url, "first", generation))
        assertTrue(sniffer.probeTargets().isEmpty())
        sniffer.observeRequest(url, false, contextIdentity = "second", expectedGeneration = generation)
        assertFalse(sniffer.snapshot().single { it.contextIdentity == "second" }.needsFullReadForSave)
        assertFalse(sniffer.canProbeForSave(url, "first", generation + 1))
        sniffer.observeProbeResult(url, result(true), "first", generation)
        assertTrue(sniffer.handoffCandidate(candidate.id)!!.canDownload)
        assertFalse(sniffer.handoffCandidate(candidate.id)!!.needsFullReadForSave)
    }

    @Test fun arbitraryUnsupportedAndProtectedResultsCannotBorrowTheIncompleteReadMarker() {
        val sniffer = MediaSniffer()
        sniffer.observeProbeResult(url, result(false))
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", "unsupported",
            state = MediaSniffer.Status.UNSUPPORTED))
        assertFalse(sniffer.snapshot().single().needsFullReadForSave)
        assertFalse(sniffer.canProbeForSave(url, "", sniffer.generation()))
        sniffer.observeProbeResult(url, result(false))
        sniffer.observeDom(url, "protected")
        assertFalse(sniffer.snapshot().single().needsFullReadForSave)
        assertFalse(sniffer.canProbeForSave(url, "", sniffer.generation()))
        assertFalse(sniffer.observeProbeResult(url, result(true)))
    }

    @Test fun knownUnsupportedLayoutsInTheSampleCannotRequestAFullSaveRead() {
        for (tag in listOf("#EXT-X-MAP:URI=\"init.bin\"", "#EXT-X-BYTERANGE:16@0", "#EXT-X-DISCONTINUITY",
            "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key\"",
            "#EXTINF:invalid,", "#EXT-X-KEY:METHOD=AES-128,URI=\"key\",METHOD=NONE")) {
            val partial = BrowserMediaManifest.parseHls(url, text.replace("#EXTINF", "$tag\n#EXTINF"), false)
            assertFalse(tag, partial.needsFullReadForSave)
            val sniffer = MediaSniffer()
            sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", partial.note, manifest = partial))
            assertFalse(tag, sniffer.canProbeForSave(url, "", sniffer.generation()))
        }
    }

    @Test fun failedResponseChangedContextAndNewDocumentInvalidateIncompleteEvidence() {
        val sniffer = MediaSniffer()
        val generation = sniffer.beginPage("https://page.example/watch")
        sniffer.observeProbeResult(url, result(false), "context", generation)
        sniffer.observeRequest(url, false, mapOf("User-Agent" to "updated"), contextIdentity = "context", expectedGeneration = generation)
        assertFalse(sniffer.snapshot().single().needsFullReadForSave)
        sniffer.observeProbeResult(url, result(false), "context", generation)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result(null, "failed", state = MediaSniffer.Status.NEEDS_CONTEXT),
            "context", generation)
        assertFalse(sniffer.snapshot().single().needsFullReadForSave)
        assertFalse(sniffer.canProbeForSave(url, "context", generation))
        sniffer.beginPage("https://page.example/next")
        assertFalse(sniffer.observeProbeResult(url, result(false), "context", generation))
        assertFalse(sniffer.canProbeForSave(url, "context", generation))
    }
}
