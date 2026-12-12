package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaDiscoveryTest {
    @Test fun credentialsDifferingAfterSixteenKiBRemainSeparateContexts() {
        val prefix = "large-cookie=" + "x".repeat(17000)
        val first = MediaRequestContext.identity(mapOf("Cookie" to prefix + "; account=A"))
        val second = MediaRequestContext.identity(mapOf("Cookie" to prefix + "; account=B"))
        assertNotEquals(first, second)
        val sniffer = MediaSniffer()
        sniffer.observeRequest("https://cdn.example/video.mp4", false, contextIdentity = first)
        sniffer.observeRequest("https://cdn.example/video.mp4", false, contextIdentity = second)
        assertEquals(2, sniffer.candidateCount())
        assertFalse(sniffer.snapshot().toString().contains("large-cookie"))
    }

    @Test fun contextHashIsStableAcrossHeaderCaseOrderAndIrrelevantHeaders() {
        val first = MediaRequestContext.identity(linkedMapOf("Cookie" to "sid=synthetic", "User-Agent" to "UA"))
        val second = MediaRequestContext.identity(linkedMapOf("user-agent" to "UA", "COOKIE" to "sid=synthetic",
            "Accept-Language" to "en", "X-Irrelevant" to "changed"))
        assertEquals(first, second)
        assertTrue(Regex("[0-9a-f]{64}").matches(first))
    }

    @Test fun requestsKeepQueriesAndSeparateAccountContexts() {
        val sniffer = MediaSniffer()
        val epoch = sniffer.beginPage("https://watch.example/movie")
        val a = MediaRequestContext.identity(mapOf("Cookie" to "sid=A"))
        val b = MediaRequestContext.identity(mapOf("Cookie" to "sid=B"))
        val url = "https://cdn.example/movie.mp4?quality=720&sig=one"
        assertTrue(sniffer.observeRequest(url, false, contextIdentity = a, expectedGeneration = epoch))
        assertFalse(sniffer.observeRequest(url, false, contextIdentity = a, expectedGeneration = epoch))
        assertTrue(sniffer.observeRequest(url, false, contextIdentity = b, expectedGeneration = epoch))
        assertTrue(sniffer.observeRequest(url.replace("720", "1080"), false, contextIdentity = a))
        assertEquals(3, sniffer.snapshot().size)
        assertEquals(url, sniffer.snapshot().first().url)
        assertFalse(sniffer.snapshot().toString().contains("sid=A"))
    }

    @Test fun latePageResultsCannotRepopulateNewPage() {
        val sniffer = MediaSniffer()
        val old = sniffer.beginPage("https://watch.example/old")
        val url = "https://cdn.example/movie.mp4"
        sniffer.observeRequest(url, false, expectedGeneration = old)
        val fresh = sniffer.beginPage("https://watch.example/new")
        assertFalse(sniffer.observeRequest(url, false, expectedGeneration = old))
        assertFalse(sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample"), expectedGeneration = old))
        assertTrue(sniffer.snapshot().isEmpty())
        assertTrue(sniffer.observeDom(url, "video", expectedGeneration = fresh))
        assertEquals("https://watch.example/new", sniffer.snapshot().single().pageUrl)
    }

    @Test fun independentTabsNeverShareCandidates() {
        val first = MediaSniffer(); val second = MediaSniffer()
        first.beginPage("https://example/a"); second.beginPage("https://example/b")
        first.observeDom("https://cdn.example/a.mp4", "video")
        assertEquals(1, first.snapshot().size)
        assertTrue(second.snapshot().isEmpty())
    }

    @Test fun manifestsKeepVariantsAndResolveRelativeUrlsWithoutInventingQueryParameters() {
        val parsed = BrowserMediaManifest.parseHls("https://cdn.example/v/master.m3u8?master=secret", """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8?sig=low
            #EXT-X-STREAM-INF:BANDWIDTH=2200000,RESOLUTION=1280x720
            ../high.m3u8?sig=high
        """.trimIndent(), true)
        assertEquals("MASTER", parsed.type)
        assertTrue(parsed.supported)
        assertEquals(listOf("https://cdn.example/v/low/index.m3u8?sig=low",
            "https://cdn.example/high.m3u8?sig=high"), parsed.variants.map { it.url })
        assertEquals(listOf("640x360", "1280x720"), parsed.variants.map { it.resolution })
        assertFalse(parsed.variants.any { it.url.contains("master=secret") })
    }

    @Test fun verifiedHlsGroupsChildrenAndSuppressesKnownFragmentsOnlyInItsContext() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/hls/index.m3u8"
        val init = "https://cdn.example/hls/init.mp4?token=keep"
        sniffer.observeRequest(init, false, contextIdentity = "A")
        sniffer.observeRequest(init, false, contextIdentity = "B")
        val manifest = BrowserMediaManifest.parseHls(url, """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXT-X-MAP:URI="init.mp4?token=keep"
            #EXTINF:2.0,
            seg.ts
            #EXT-X-ENDLIST
        """.trimIndent(), true)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", "sample", manifest = manifest), "A")
        assertEquals(1, sniffer.snapshot().count { it.url == init })
        assertEquals("B", sniffer.snapshot().first { it.url == init }.contextIdentity)
        assertFalse(sniffer.observeRequest(init, false, contextIdentity = "A"))
        assertEquals(2.0, manifest.durationSeconds!!, 0.001)
    }

    @Test fun childVariantsRemainUnverifiedAndLinkedToParent() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/master.m3u8"
        val manifest = BrowserMediaManifest.parseHls(url,
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=320x180\nchild.m3u8", true)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", "sample", manifest = manifest))
        val parent = sniffer.snapshot().first { it.url == url }
        val child = sniffer.snapshot().first { it.url != url }
        assertEquals(parent.id, child.parentId)
        assertEquals(MediaSniffer.Status.UNVERIFIED, child.status)
        assertFalse(child.canHandoff)
        assertEquals("320x180", child.resolution)
    }

    @Test fun manifestChildrenNeverRestoreHeadersRemovedByRedirectChain() {
        val sniffer = MediaSniffer()
        val url = "https://first.example/master.m3u8"
        sniffer.observeRequest(url, false, mapOf("User-Agent" to "UA", "Referer" to "https://watch.example/"))
        val manifest = BrowserMediaManifest.parseHls("https://last.example/master.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000\nchild.m3u8", true)
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", "sample", finalUrl = "https://last.example/master.m3u8",
            manifest = manifest, effectiveHeaders = mapOf("User-Agent" to "UA")))
        assertEquals(mapOf("User-Agent" to "UA"), sniffer.snapshot().first { it.parentId != null }.safeHeaders)
    }

    @Test fun encryptedHlsAndContentProtectionAreNeverOfferedAsDownloads() {
        val hls = BrowserMediaManifest.parseHls("https://cdn.example/p.m3u8",
            "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"\n#EXTINF:2,\nseg.ts", true)
        assertTrue(hls.protectedContent)
        val dash = BrowserMediaManifest.parseDash("<MPD><ContentProtection schemeIdUri='urn:uuid:test'/></MPD>", true)
        assertTrue(dash.protectedContent)
        assertFalse(dash.supported)
        assertFalse(dash.note.contains("skd://key"))
    }

    @Test fun incompleteOrUnsupportedManifestsDoNotClaimPlayback() {
        assertFalse(BrowserMediaManifest.parseHls("https://cdn.example/a.m3u8",
            "#EXTM3U\n#EXTINF:2,\na.ts", false).supported)
        val dash = BrowserMediaManifest.parseDash("<MPD type='dynamic'><Period/><Period/><SegmentTemplate/></MPD>", true)
        assertFalse(dash.supported)
        assertTrue(dash.note.contains("动态直播"))
        assertTrue(dash.note.contains("多 Period"))
        assertTrue(dash.note.contains("SegmentTemplate"))
    }

    @Test fun blobAndMseStayWebOnlyAndFragmentsNeverBecomeVideoCandidates() {
        val sniffer = MediaSniffer()
        sniffer.observeDom("blob:https://example/identifier", "blob")
        assertEquals(MediaSniffer.Status.WEB_ONLY, sniffer.snapshot().single().status)
        assertFalse(sniffer.snapshot().single().canHandoff)
        assertFalse(sniffer.observeRequest("https://cdn.example/one.m4s", false, acceptHeader = "video/mp4"))
        assertFalse(sniffer.observeDom("https://cdn.example/one.ts", "video"))
    }

    @Test fun domProtectionClosesAllContextsAndCannotBeReopenedByProbe() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/a.mp4"
        sniffer.observeRequest(url, false, contextIdentity = "A")
        sniffer.observeRequest(url, false, contextIdentity = "B")
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample"), "A")
        sniffer.observeDom(url, "protected", contextIdentity = "DOM")
        sniffer.observeRequest(url, false, contextIdentity = "C")
        assertTrue(sniffer.snapshot().all { it.status == MediaSniffer.Status.PROTECTED && !it.canHandoff })
        assertFalse(sniffer.observeProbeResult(url, MediaProbePolicy.Result("VIDEO", "sample"), "A"))
        sniffer.beginPage("https://example/new")
        sniffer.observeRequest(url, false)
        assertEquals(MediaSniffer.Status.UNVERIFIED, sniffer.snapshot().single().status)
    }

    @Test fun protectedMseDoesNotInferProtectionForUnrelatedHttpResources() {
        val sniffer = MediaSniffer()
        sniffer.observeRequest("https://cdn.example/a.mp4", false)
        sniffer.observeDom("blob:https://example/mse", "protected")
        sniffer.observeRequest("https://cdn.example/b.mp4", false)
        val blob = sniffer.snapshot().single { it.kind == "WEB" }
        assertEquals(MediaSniffer.Status.PROTECTED, blob.status)
        assertNull(sniffer.playbackCandidate(blob.id))
        val http = sniffer.snapshot().filter { it.kind == "VIDEO" }
        assertEquals(2, http.size)
        assertTrue(http.all { it.status == MediaSniffer.Status.UNVERIFIED && !it.canDownload })
        assertTrue(http.all { sniffer.playbackCandidate(it.id) != null })
    }

    @Test fun candidateLimitDoesNotSuppressProtectionEvidence() {
        val sniffer = MediaSniffer()
        repeat(MediaSniffer.MAX_CANDIDATES) { sniffer.observeRequest("https://cdn.example/$it.mp4", false) }
        sniffer.observeDom("blob:https://example/protected", "protected")
        assertEquals(MediaSniffer.MAX_CANDIDATES, sniffer.candidateCount())
        assertEquals(1, sniffer.snapshot().count { it.status == MediaSniffer.Status.PROTECTED })
        assertEquals(MediaSniffer.MAX_CANDIDATES - 1, sniffer.snapshot().count { it.canTryPlayback })
        assertEquals("WEB", sniffer.snapshot().single { it.status == MediaSniffer.Status.PROTECTED }.kind)
    }

    @Test fun onlyAllowlistedHeadersSurviveAndCrossOriginRedirectDropsReferrer() {
        val headers = MediaRequestContext.forCandidate("https://watch.example/path?session=private",
            "https://cdn.example/a.mp4", mapOf("Cookie" to "sid=secret", "Authorization" to "Bearer secret"), "WebView UA")
        assertEquals(mapOf("User-Agent" to "WebView UA", "Referer" to "https://watch.example/"), headers)
        assertEquals(emptyMap<String, String>(),
            MediaRequestContext.forRedirect(headers, "https://cdn.example/a", "https://cdn2.example/b"))
        assertEquals(headers, MediaRequestContext.forRedirect(headers,
            "https://cdn.example/a", "https://cdn.example/b"))
        assertTrue(MediaRequestContext.forRedirect(headers, "invalid", "also-invalid").isEmpty())
        assertEquals("https://watch.example/…", MediaRequestContext.redactedUrl("https://watch.example/private?token=secret"))
        assertTrue(MediaRequestContext.safeHeaders(mapOf("User-Agent" to "bad\r\nX: secret")).isEmpty())
    }

    @Test fun noExtensionMediaUsesMimeOrSignatureWithoutClaimingArbitraryJson() {
        val mp4 = byteArrayOf(0, 0, 0, 12, 102, 116, 121, 112, 105, 115, 111, 109)
        assertEquals("VIDEO", MediaProbePolicy.classify("application/octet-stream", mp4)?.kind)
        assertEquals("VIDEO", MediaProbePolicy.classify("video/mp4", ByteArray(0))?.kind)
        assertNull(MediaProbePolicy.classify("application/json", "{\"media\":true}".toByteArray()))
        assertNull(MediaSniffer.safeHttpUrl("https://user:secret@example/a.mp4"))
        assertNull(MediaSniffer.safeHttpUrl("https://example:0/a.mp4"))
    }

    @Test fun collectorsAndProbeTargetsAreBounded() {
        val sniffer = MediaSniffer()
        repeat(200) {
            sniffer.observeRequest("https://cdn.example/v$it.mp4", false)
            sniffer.observePotentialRequest("https://cdn.example/stream?id=$it", false, "GET")
        }
        assertEquals(MediaSniffer.MAX_CANDIDATES, sniffer.snapshot().size)
        assertEquals(MediaSniffer.MAX_CANDIDATES, sniffer.candidateCount())
        assertEquals(MediaProbePolicy.MAX_PROBES_PER_SCAN, sniffer.probeTargets().size)
        sniffer.clear()
        assertEquals(0, sniffer.candidateCount())
    }

    @Test fun failedPotentialBatchDoesNotStarveLaterEvidenceAndRetriesStayExplicit() {
        val sniffer = MediaSniffer()
        val urls = (0 until 25).map { "https://cdn.example/stream?id=$it" }
        urls.forEach { sniffer.observePotentialRequest(it, false, "GET") }
        val seen = linkedSetOf<String>()
        repeat(3) { batchIndex ->
            val batch = sniffer.probeTargets()
            assertEquals(if (batchIndex == 2) 1 else 12, batch.size)
            for (entry in batch) {
                assertTrue("previous failure consumed the next batch", seen.add(entry.url))
                sniffer.observeProbeResult(entry.url, MediaProbePolicy.Result(null, "HTTP 503", 503),
                    entry.contextIdentity, entry.pageGeneration)
            }
        }
        assertEquals(urls.toSet(), seen)
        // After every distinct clue was tried, a subsequent user scan may retry oldest failures.
        assertEquals(urls.take(12), sniffer.probeTargets().map { it.url })
        sniffer.beginPage("https://watch.example/new")
        urls.forEach { sniffer.observePotentialRequest(it, false, "GET") }
        assertEquals(urls.take(12), sniffer.probeTargets().map { it.url })
    }

    @Test fun binaryMediaSignaturesTakePrecedenceOverEmbeddedXmlMetadata() {
        val metadata = "<MPD type='static'><Period/></MPD>".toByteArray()
        val mp4 = byteArrayOf(0, 0, 0, 12, 102, 116, 121, 112, 105, 115, 111, 109) + metadata
        assertEquals("VIDEO", MediaProbePolicy.classify("video/mp4", mp4)?.kind)
        assertEquals("AUDIO", MediaProbePolicy.classify("audio/mp4", mp4)?.kind)
        assertEquals("AUDIO", MediaProbePolicy.classify("audio/mpeg", "ID3".toByteArray() + metadata)?.kind)
    }

    @Test fun conclusivelyUnsupportedUnknownResourcesAreNotRepeatedlyProbed() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/stream?response=json"
        sniffer.observePotentialRequest(url, false, "GET")
        sniffer.observeProbeResult(url, MediaProbePolicy.Result(null, "响应不是支持的媒体", 200,
            state = MediaSniffer.Status.UNSUPPORTED))
        assertTrue(sniffer.probeTargets().isEmpty())
        assertFalse(sniffer.canProbe(url, "", sniffer.generation()))
        assertEquals(MediaSniffer.Status.UNSUPPORTED, sniffer.diagnostics().single().status)
        sniffer.beginPage("https://watch.example/reloaded")
        sniffer.observePotentialRequest(url, false, "GET")
        assertTrue(sniffer.canProbe(url, "", sniffer.generation()))
    }

    @Test fun explicitProbeOfLaterCandidateIsNotBlockedByBatchLimit() {
        val sniffer = MediaSniffer()
        repeat(25) { sniffer.observeRequest("https://cdn.example/v$it.mp4", false) }
        assertEquals(12, sniffer.probeTargets().size)
        assertTrue(sniffer.canProbe("https://cdn.example/v24.mp4", "", sniffer.generation()))
        assertFalse(sniffer.canProbe("https://cdn.example/unobserved.mp4", "", sniffer.generation()))
        sniffer.observeProbeResult("https://cdn.example/v0.mp4", MediaProbePolicy.Result("VIDEO", "sample"))
        assertFalse(sniffer.probeTargets().any { it.url.endsWith("/v0.mp4") })
        assertTrue(sniffer.canProbe("https://cdn.example/v0.mp4", "", sniffer.generation()))
    }

    @Test fun protectedMseKeepsUnrelatedPotentialProbesEligible() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/stream?id=1"
        sniffer.observePotentialRequest(url, false, "GET")
        assertTrue(sniffer.canProbe(url, "", sniffer.generation()))
        sniffer.observeDom("blob:https://example/protected", "protected")
        assertEquals(listOf(url), sniffer.probeTargets().map { it.url })
        assertTrue(sniffer.canProbe(url, "", sniffer.generation()))
    }

    @Test fun weakerDomHintDoesNotReplaceVerifiedManifestType() {
        val sniffer = MediaSniffer()
        val url = "https://cdn.example/stream?id=1"
        sniffer.observeProbeResult(url, MediaProbePolicy.Result("HLS", "sample"))
        sniffer.observeDom(url, "video")
        assertEquals("HLS", sniffer.snapshot().single().kind)
    }
}
