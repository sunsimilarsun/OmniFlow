package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaRoutingTest {
    private val document = "https://watch.example/movie"
    private val video = "https://cdn.example/movie.mp4"

    private fun collector() = MediaSniffer().apply { beginPage(document) }

    private fun request(sniffer: MediaSniffer, url: String = video, context: String = url,
        source: String = document, player: String = "", headers: Map<String, String> = emptyMap()): MediaSniffer.Candidate {
        sniffer.observeRequest(url, false, headers, contextIdentity = context)
        sniffer.observeSource(url, context, sniffer.generation(), source, player)
        return sniffer.snapshot().single { it.url == url && it.contextIdentity == context }
    }

    private fun dom(sniffer: MediaSniffer, url: String = video, context: String = "dom",
        source: String = document, player: String = "player-1"): MediaSniffer.Candidate {
        sniffer.observeDom(url, "video", contextIdentity = context)
        sniffer.observeSource(url, context, sniffer.generation(), source, player)
        return sniffer.snapshot().single { it.url == url && it.contextIdentity == context }
    }

    @Test fun duplicateUrlCombinesOnlyDisplayAndUsesObservedRequestContext() {
        val sniffer = collector()
        val native = request(sniffer, context = "native", headers = mapOf("Referer" to document, "User-Agent" to "native"))
        val element = dom(sniffer)
        sniffer.observeDomMetadata(video, "电影名称", 1920, 1080, element.contextIdentity)
        val shown = sniffer.groupedSnapshot().single()
        assertEquals(native.id, shown.id)
        assertEquals(native.safeHeaders, shown.safeHeaders)
        assertEquals("电影名称", shown.title)
        assertEquals("1920x1080", shown.resolution)
        assertEquals(2, shown.observationCount)
        assertTrue(BrowserMediaPresentation.metadata(shown).contains("2 处来源"))
        assertEquals(2, sniffer.snapshot().size)
        assertEquals(setOf(native.id, element.id), sniffer.snapshot().map { it.id }.toSet())
        assertTrue(sniffer.snapshot().all { it.observationCount == 1 })
        assertNull(sniffer.snapshot().single { it.id == native.id }.resolution)
        assertFalse(shown.canDownload)
    }

    @Test fun groupingDoesNotBorrowVerificationSavingEligibilityOrCredentials() {
        val sniffer = collector()
        val native = request(sniffer, context = "native", headers = mapOf("User-Agent" to "request-ua"))
        val element = dom(sniffer)
        sniffer.observeProbeResult(video, MediaProbePolicy.Result("VIDEO", "DOM verified"), element.contextIdentity)
        val shown = sniffer.groupedSnapshot().single()
        assertEquals(native.id, shown.id)
        assertEquals(MediaSniffer.Status.UNVERIFIED, shown.status)
        assertFalse(shown.canDownload)
        assertFalse(shown.aes128SaveEligible)
        assertEquals(mapOf("User-Agent" to "request-ua"), shown.safeHeaders)
        assertTrue(sniffer.snapshot().single { it.id == element.id }.canDownload)
    }

    @Test fun oldDomSelectionUpgradesOnlyToUniqueRequestAndKeepsDisplayMetadata() {
        val sniffer = collector()
        val element = dom(sniffer)
        sniffer.observeDomMetadata(video, "片名", 1280, 720, element.contextIdentity)
        val native = request(sniffer, context = "request")
        assertEquals(native.id, sniffer.displayCandidate(element.id)!!.id)
        val queue = sniffer.automaticPlaybackCandidates(element.id)
        assertEquals(native.id, queue.single().id)
        assertEquals("片名", queue.single().title)
        assertEquals("1280x720", queue.single().resolution)
        assertEquals(native.contextIdentity, queue.single().contextIdentity)
    }

    @Test fun requestSelectionNeverSwitchesAccountAndAmbiguousDomIsNotUpgraded() {
        val sniffer = collector()
        val element = dom(sniffer)
        val first = request(sniffer, context = "account-A")
        val second = request(sniffer, context = "account-B")
        sniffer.observeProbeResult(video, MediaProbePolicy.Result("VIDEO", "verified account B"), second.contextIdentity)
        assertEquals(first.id, sniffer.displayCandidate(first.id)!!.id)
        assertEquals(first.id, sniffer.automaticPlaybackCandidates(first.id).single().id)
        assertEquals(element.id, sniffer.displayCandidate(element.id)!!.id)
        assertEquals(element.id, sniffer.automaticPlaybackCandidates(element.id).single().id)
        assertEquals(1, sniffer.groupedSnapshot().size)
        assertEquals(3, sniffer.candidateCount())
    }

    @Test fun expiredRequestDoesNotDisplaceHealthyDomRepresentative() {
        val sniffer = collector()
        val native = request(sniffer)
        sniffer.observeProbeResult(video, MediaProbePolicy.Result("VIDEO", "expired", state = MediaSniffer.Status.EXPIRED), native.contextIdentity)
        val element = dom(sniffer)
        assertEquals(element.id, sniffer.groupedSnapshot().single().id)
        assertEquals(element.id, sniffer.displayCandidate(element.id)!!.id)
        assertEquals(element.id, sniffer.automaticPlaybackCandidates(element.id).single().id)
    }

    @Test fun sameTitleSimilarUrlsAndBlobDoNotImplySameVideo() {
        val sniffer = collector()
        sniffer.setPageTitle("同一标题")
        request(sniffer, "$video?token=one")
        request(sniffer, "$video?token=two")
        dom(sniffer, "blob:https://watch.example/one", context = "blob-1")
        dom(sniffer, "blob:https://watch.example/one", context = "blob-2")
        assertEquals(4, sniffer.groupedSnapshot().size)
        assertTrue(sniffer.groupedSnapshot().all { it.observationCount == 1 })
    }

    @Test fun conflictingDomDescriptionsAreNotArbitrarilyCopied() {
        val sniffer = collector()
        sniffer.setPageTitle("页面标题")
        val native = request(sniffer, context = "native")
        dom(sniffer, context = "dom-a", player = "a")
        dom(sniffer, context = "dom-b", player = "b")
        sniffer.observeDomMetadata(video, "第一部", 1280, 720, "dom-a")
        sniffer.observeDomMetadata(video, "第二部", 1920, 1080, "dom-b")
        val shown = sniffer.displayCandidate(native.id)!!
        assertEquals("页面标题", shown.title)
        assertNull(shown.resolution)
        assertFalse(shown.titleFromMedia)
    }

    @Test fun separateUrlsOnTheSameDocumentRemainIndependentResources() {
        val sniffer = collector()
        val first = request(sniffer, "https://cdn.example/first.mp4")
        val selected = request(sniffer, "https://cdn.example/second.mp4")
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
        assertEquals(listOf(first.id), sniffer.automaticPlaybackCandidates(first.id).map { it.id })
        assertEquals(2, sniffer.groupedSnapshot().size)
    }

    @Test fun samePlayerAlternativeDoesNotIncludeAnUnassociatedPageResource() {
        val sniffer = collector()
        val selected = request(sniffer, player = "p")
        val network = request(sniffer, "https://cdn.example/network.mp4")
        val samePlayer = dom(sniffer, "https://cdn.example/playlist.m3u8", context = "other-dom", player = "p")
        assertEquals(listOf(selected.id, samePlayer.id),
            sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
        assertEquals(listOf(network.id), sniffer.automaticPlaybackCandidates(network.id).map { it.id })
    }

    @Test fun nativeRequestCanUseUnambiguousExactUrlDomPlayerAssociation() {
        val sniffer = collector()
        val selected = request(sniffer)
        dom(sniffer, player = "p")
        val backup = dom(sniffer, "https://cdn.example/backup.webm", context = "backup", player = "p")
        assertEquals(listOf(selected.id, backup.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
        assertEquals("", sniffer.snapshot().single { it.id == selected.id }.playerKey)
    }

    @Test fun differentPlayersIframesAndUnknownPlayersInMultiPlayerDocumentAreIsolated() {
        val sniffer = collector()
        val selected = request(sniffer, player = "main")
        request(sniffer, "https://cdn.example/ad.mp4", player = "advertisement")
        request(sniffer, "https://cdn.example/iframe.mp4", source = "https://watch.example/iframe", player = "main")
        request(sniffer, "https://cdn.example/unknown.mp4")
        dom(sniffer, "https://cdn.example/dom.mp4", context = "unassociated-dom", player = "")
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
    }

    @Test fun queueExcludesExpiredProtectedNonMediaHistoryAndOtherMediaCategory() {
        val sniffer = collector()
        val selected = request(sniffer)
        val expired = request(sniffer, "https://cdn.example/expired.mp4")
        sniffer.observeProbeResult(expired.url, MediaProbePolicy.Result("VIDEO", "expired", state = MediaSniffer.Status.EXPIRED), expired.contextIdentity)
        val nonMedia = request(sniffer, "https://cdn.example/html.mp4")
        sniffer.observeProbeResult(nonMedia.url, MediaProbePolicy.Result(null, "html", state = MediaSniffer.Status.UNSUPPORTED), nonMedia.contextIdentity)
        val protected = request(sniffer, "https://cdn.example/protected.mp4")
        sniffer.observeDom(protected.url, "protected", contextIdentity = protected.contextIdentity)
        request(sniffer, "https://cdn.example/audio.mp3")
        request(sniffer, "https://cdn.example/other.m3u8")
        sniffer.observePerformance("https://cdn.example/history.mp4", contextIdentity = "history")
        sniffer.observeSource("https://cdn.example/history.mp4", "history", sniffer.generation(), document)
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
        // An explicitly selected expired address may still be retried before healthy alternatives.
        assertEquals(expired.id, sniffer.automaticPlaybackCandidates(expired.id).first().id)
        assertTrue(sniffer.automaticPlaybackCandidates(protected.id).isEmpty())
    }

    @Test fun queueLimitCountsUniqueUrlsAndDoesNotReplaceSelectedContext() {
        val sniffer = collector()
        val selected = request(sniffer, player = "main")
        request(sniffer, context = "same-url-other-account", player = "main")
        repeat(9) { request(sniffer, "https://cdn.example/backup-$it.mp4", player = "main") }
        val queue = sniffer.automaticPlaybackCandidates(selected.id)
        assertEquals(5, queue.size)
        assertEquals(5, queue.map { it.url }.distinct().size)
        assertEquals(selected.id, queue.first().id)
    }

    @Test fun manifestsKeepExternalAudioAndNeverFallbackToBareChildren() {
        val sniffer = collector()
        val master = request(sniffer, "https://cdn.example/master.m3u8")
        val manifest = BrowserMediaManifest.parseHls(master.url,
            "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"English\",URI=\"audio.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,AUDIO=\"audio\"\nvideo.m3u8", true)
        sniffer.observeProbeResult(master.url, MediaProbePolicy.Result("HLS", "master", manifest = manifest), master.contextIdentity)
        val children = sniffer.snapshot().filter { it.parentId == master.id }
        assertEquals(2, children.size)
        assertTrue(children.any { it.isAudioTrack })
        assertEquals(listOf(master.id), sniffer.automaticPlaybackCandidates(master.id).map { it.id })
        for (child in children) assertEquals(listOf(master.id), sniffer.automaticPlaybackCandidates(child.id).map { it.id })
        assertEquals(1, sniffer.groupedSnapshot().size)
        assertEquals(1, sniffer.automaticPlaybackCandidates(master.id).single().audioTracks.size)
        // Native requests can carry different cookie identities from manifest probes.
        for (child in children) request(sniffer, child.url, context = "another-context-${child.id}")
        assertEquals(3, sniffer.groupedSnapshot().size)
        assertEquals(listOf(master.id), sniffer.automaticPlaybackCandidates(master.id).map { it.id })
    }

    @Test fun fragmentsIdentifiedByManifestAreNeverQueuedInAnotherContext() {
        val sniffer = collector()
        val selected = request(sniffer)
        val fragment = request(sniffer, "https://cdn.example/init.mp4")
        val master = "https://cdn.example/master.m3u8"
        sniffer.observeProbeResult(master, MediaProbePolicy.Result("HLS", "fixture", manifest =
            BrowserMediaManifest.parseHls(master,
                "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\na.ts\n#EXT-X-ENDLIST", true)), "manifest-context")
        assertNull(sniffer.playbackCandidate(fragment.id))
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
    }

    @Test fun sourceEvidenceSurvivesPotentialProbeAndRejectsConflictingOrStaleBindings() {
        val sniffer = collector()
        val generation = sniffer.generation()
        val endpoint = "https://cdn.example/stream?id=1"
        assertTrue(sniffer.observePotentialRequest(endpoint, false, "GET", contextIdentity = "request"))
        assertTrue(sniffer.observeSource(endpoint, "request", generation, "$document#fragment", "p"))
        assertFalse(sniffer.observeSource(endpoint, "request", generation, "https://other.example/player", "p"))
        assertFalse(sniffer.observeSource(endpoint, "request", generation, document, "other-player"))
        sniffer.observeProbeResult(endpoint, MediaProbePolicy.Result("VIDEO", "probe"), "request")
        val candidate = sniffer.snapshot().single()
        assertEquals(document, candidate.sourceDocumentUrl)
        assertEquals("p", candidate.playerKey)
        sniffer.beginPage(document)
        // Extensionless endpoints are admitted through the potential/probe path on each navigation.
        assertTrue(sniffer.observePotentialRequest(endpoint, false, "GET", contextIdentity = "request"))
        assertTrue(sniffer.observeProbeResult(endpoint, MediaProbePolicy.Result("VIDEO", "new navigation"), "request"))
        assertNull(sniffer.displayCandidate(candidate.id, generation))
        assertTrue(sniffer.automaticPlaybackCandidates(candidate.id, generation).isEmpty())
        assertFalse(sniffer.observeSource(endpoint, "request", generation, document))
        assertEquals("", sniffer.snapshot().single().playerKey)
        assertEquals("", sniffer.snapshot().single().sourceDocumentUrl)
        assertNotNull(sniffer.playbackCandidate(candidate.id, sniffer.generation()))
    }

    @Test fun missingSourceDoesNotCreateAutomaticPageWideFallback() {
        val sniffer = collector()
        sniffer.observeRequest(video, false, contextIdentity = "unknown")
        val selected = sniffer.snapshot().single()
        request(sniffer, "https://cdn.example/backup.mp4")
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
    }

    @Test fun resourceWithoutEstablishedSourceNeverBecomesBackupForKnownDocument() {
        val sniffer = collector()
        val selected = request(sniffer)
        val unknownUrl = "https://cdn.example/no-referrer.mp4"
        sniffer.observeRequest(unknownUrl, false, contextIdentity = "no-referrer")
        val unknown = sniffer.snapshot().single { it.url == unknownUrl }
        assertNotNull(sniffer.playbackCandidate(unknown.id))
        assertEquals("", unknown.sourceDocumentUrl)
        assertEquals(listOf(selected.id), sniffer.automaticPlaybackCandidates(selected.id).map { it.id })
        assertEquals(listOf(unknown.id), sniffer.automaticPlaybackCandidates(unknown.id).map { it.id })
    }

    @Test fun nativeRequestKeepsItsContextAheadOfKnownIframeDomWithoutAcquiringItsSource() {
        val sniffer = collector()
        sniffer.observeRequest(video, false, mapOf("User-Agent" to "Native/1"), contextIdentity = "no-referrer")
        val unknown = sniffer.snapshot().single()
        val frame = "https://player.example/embed"
        val element = dom(sniffer, source = frame, player = "p")
        val alternative = dom(sniffer, "https://cdn.example/alternative.webm", context = "alternative",
            source = frame, player = "p")
        val shown = sniffer.groupedSnapshot().single { it.url == video }
        assertEquals(unknown.id, shown.id)
        assertEquals(unknown.contextIdentity, shown.contextIdentity)
        assertEquals(mapOf("User-Agent" to "Native/1"), shown.safeHeaders)
        assertEquals("", shown.sourceDocumentUrl)
        assertEquals("", shown.playerKey)
        assertEquals(listOf(unknown.id), sniffer.automaticPlaybackCandidates(shown.id).map { it.id })
        // An existing DOM selection still requires an explicitly matching source before upgrading.
        assertEquals(element.id, sniffer.displayCandidate(element.id)!!.id)
        assertEquals(listOf(element.id, alternative.id), sniffer.automaticPlaybackCandidates(element.id).map { it.id })
        assertEquals(unknown.id, sniffer.displayCandidate(unknown.id)!!.id)
        assertEquals("", sniffer.snapshot().single { it.id == unknown.id }.sourceDocumentUrl)
    }

    @Test fun defaultRepresentativeRetainsNativeUserAgentAndOriginFromItsOwnContextStore() {
        val sniffer = collector()
        val store = BrowserPlaybackContext.Store().apply { reset(sniffer.generation()) }
        val nativeHeaders = mapOf("User-Agent" to "ObservedNative/7", "Origin" to "https://watch.example")
        sniffer.observeRequest(video, false, nativeHeaders, contextIdentity = "native-without-referrer")
        val native = sniffer.snapshot().single()
        assertTrue(store.record(video, native.contextIdentity, native.pageGeneration, nativeHeaders))
        val frame = "https://player.example/embed"
        val element = dom(sniffer, source = frame, player = "frame-player")
        sniffer.observeDomMetadata(video, "Iframe title", 1920, 1080, element.contextIdentity)
        val domHeaders = mapOf("User-Agent" to "DomFallback/1", "Referer" to frame,
            "Origin" to "https://player.example")
        assertTrue(store.record(video, element.contextIdentity, element.pageGeneration, domHeaders))

        val shown = sniffer.groupedSnapshot().single()
        val selected = sniffer.automaticPlaybackCandidates(shown.id).single()
        assertEquals(native.id, shown.id)
        assertEquals(native.id, selected.id)
        assertEquals(nativeHeaders, store.headers(selected.url, selected.contextIdentity, selected.pageGeneration))
        assertFalse(store.headers(selected.url, selected.contextIdentity, selected.pageGeneration).containsKey("Referer"))
        assertEquals(mapOf("User-Agent" to "ObservedNative/7"), selected.safeHeaders)
        assertEquals("", selected.sourceDocumentUrl)
        assertEquals("", selected.playerKey)
        assertFalse(selected.titleFromMedia)
        assertNull(selected.resolution)
        assertEquals(domHeaders, store.headers(video, element.contextIdentity, element.pageGeneration))
        assertEquals(2, sniffer.snapshot().size)
    }

    @Test fun domObservationCannotEraseNativeRequestHeadersOrSource() {
        val sniffer = collector()
        val native = request(sniffer, context = "same", headers = mapOf("User-Agent" to "native"))
        sniffer.observeDom(video, "video", mapOf("User-Agent" to "dom"), "same")
        assertEquals(MediaSniffer.Source.REQUEST, sniffer.snapshot().single().source)
        assertEquals(native.safeHeaders, sniffer.snapshot().single().safeHeaders)
    }
}
