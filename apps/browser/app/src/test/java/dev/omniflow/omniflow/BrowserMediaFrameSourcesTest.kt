package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaFrameSourcesTest {
    private val page = "https://page.example/watch"
    private val embed = "https://embed.example/player"
    private val media = "https://cdn.example/master.m3u8?signature=synthetic"

    private fun frame(url: String, parent: String = page) = BrowserMediaFrameSources.Frame(url, parent)
    private fun observation(url: String = media, ref: String = embed, generation: Long = 10,
        context: String = "fingerprint") = BrowserMediaFrameSources.Observation(url,
        headers = mapOf("Referer" to ref, "Origin" to "https://embed.example", "User-Agent" to "Observed/1"),
        contextIdentity = context, generation = generation)

    @Test fun onlyCurrentTopAndRegisteredFrameDocumentsAuthorizeFullReferer() {
        val sources = BrowserMediaFrameSources()
        sources.reset("$page#position", 10)
        assertEquals(page, sources.resolve(page, 10))
        assertEquals(page, sources.resolve("https://page.example/", 10))
        assertEquals(page, sources.resolve(null, 10))
        assertNull(sources.resolve(embed, 10))
        val same = "https://page.example/same-origin-player"
        assertEquals(2, sources.register(listOf(frame(same), frame(embed)), 10))
        assertEquals(same, sources.resolve(same, 10))
        assertEquals(embed, sources.resolve(embed, 10))
        assertEquals(embed, sources.resolve("$embed#position", 10))
        assertNull(sources.resolve("https://unregistered.example/player", 10))
        assertNull(sources.resolve("https://page.example/other", 10))
        assertTrue(sources.contains(embed, 10))
        assertFalse(sources.contains(embed, 9))
    }

    @Test fun originOnlyRefererRequiresOneKnownDocumentEvenWhenTopIsTheOriginRoot() {
        val sources = BrowserMediaFrameSources()
        val top = "https://page.example/"
        sources.reset(top, 10)
        assertEquals(top, sources.resolve(top, 10))
        sources.register(listOf(frame("https://page.example/player", top), frame(embed, top)), 10)
        assertNull(sources.resolve(top, 10))
        assertNull(sources.resolve("https://page.example", 10))
        assertEquals(embed, sources.resolve("https://embed.example/", 10))
        sources.register(listOf(frame(embed, top), frame("https://embed.example/second", top)), 10)
        assertNull(sources.resolve("https://embed.example/", 10))
        assertEquals(embed, sources.resolve(embed, 10))
    }

    @Test fun snapshotReplacementAndNavigationResetDiscardOldDocumentAuthority() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        sources.register(listOf(frame(embed)), 10)
        assertEquals(embed, sources.resolve(embed, 10))
        assertEquals(0, sources.register(emptyList(), 10))
        assertNull(sources.resolve(embed, 10))
        assertTrue(sources.defer(observation()))
        sources.reset("https://page.example/new", 11)
        assertEquals(0, sources.register(listOf(frame(embed)), 10))
        assertNull(sources.resolve(page, 11))
        assertNull(sources.resolve(embed, 10))
        assertFalse(sources.defer(observation()))
        assertTrue(sources.replay(11).isEmpty())
    }

    @Test fun parentChainsMustReachTheCurrentTopAndCannotExceedThreeLevels() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        val child = "https://child.example/player"
        val third = "https://third.example/player"
        val fourth = "https://fourth.example/player"
        val orphan = "https://orphan.example/player"
        val cycle = "https://cycle.example/player"
        // Reverse order is valid; foreign parents and cycles are not ownership evidence.
        assertEquals(3, sources.register(listOf(frame(fourth, third), frame(third, child), frame(child, embed),
            frame(embed), frame(orphan, cycle), frame(cycle, orphan)), 10))
        assertEquals(third, sources.resolve(third, 10))
        assertNull(sources.resolve(fourth, 10))
        assertNull(sources.resolve(orphan, 10))
        assertNull(sources.resolve(cycle, 10))
    }

    @Test fun frameCountAndInvalidUrlInputsAreBounded() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        val rows = (0..BrowserMediaFrameSources.MAX_FRAMES).map { frame("https://embed.example/$it") }
        assertEquals(BrowserMediaFrameSources.MAX_FRAMES, sources.register(rows, 10))
        assertNull(sources.resolve(rows.last().documentUrl, 10))
        assertEquals(0, sources.register(listOf(frame("about:blank"), frame("about:srcdoc"),
            frame("https://user:password@embed.example/player"), frame("javascript:alert(1)"),
            frame(embed, "https://old.example/page")), 10))
        assertNull(sources.resolve(embed, 10))
        sources.reset("about:blank", 11)
        assertNull(sources.resolve(null, 11))
        assertEquals(0, sources.register(listOf(frame(embed, "about:blank")), 11))
    }

    @Test fun earlyFrameGetIsReplayedOnceAfterRegistrationWithExactNoncredentialHeaders() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        val mutableHeaders = mutableMapOf("referer" to "$embed?observed=1", "origin" to "https://embed.example",
            "user-agent" to "Observed/1", "Cookie" to "never=retain", "Authorization" to "Bearer secret",
            "X-Private" to "ignored")
        val early = observation(ref = "$embed?observed=1").copy(headers = mutableHeaders, accept = "video/mp4")
        assertTrue(sources.defer(early))
        mutableHeaders["referer"] = "https://changed.example/"
        mutableHeaders["user-agent"] = "Mutated/2"
        assertTrue(sources.replay(10).isEmpty())
        sources.register(listOf(frame("$embed?observed=1")), 10)
        val replayed = sources.replay(10).single()
        assertEquals("$embed?observed=1", replayed.sourceDocumentUrl)
        assertEquals(mapOf("Referer" to "$embed?observed=1", "Origin" to "https://embed.example",
            "User-Agent" to "Observed/1"), replayed.observation.headers)
        assertEquals("video/mp4", replayed.observation.accept)
        assertEquals(early.contextIdentity, replayed.observation.contextIdentity)
        assertFalse(replayed.toString().contains("embed.example"))
        assertFalse(replayed.observation.toString().contains("signature"))
        assertFalse(sources.toString().contains("secret"))
        assertTrue(sources.replay(10).isEmpty())
    }

    @Test fun pendingRequestsRemainIsolatedByAuthenticationContextAndExpireMonotonically() {
        var now = 1000L
        val sources = BrowserMediaFrameSources { now }
        sources.reset(page, 10)
        assertTrue(sources.defer(observation(context = "a")))
        assertFalse(sources.defer(observation(context = "a")))
        assertTrue(sources.defer(observation(context = "b")))
        now += BrowserMediaFrameSources.PENDING_TTL_MS
        sources.register(listOf(frame(embed)), 10)
        assertTrue(sources.replay(10).isEmpty())
        sources.register(emptyList(), 10)
        assertTrue(sources.defer(observation(context = "a")))
        assertTrue(sources.defer(observation(context = "b")))
        sources.register(listOf(frame(embed)), 10)
        val replayed = sources.replay(10)
        assertEquals(setOf("a", "b"), replayed.map { it.observation.contextIdentity }.toSet())
        sources.register(emptyList(), 10)
        assertTrue(sources.defer(observation(context = "clock-reset")))
        now--
        sources.register(listOf(frame(embed)), 10)
        assertTrue(sources.replay(10).isEmpty())
    }

    @Test fun pendingCapacityDoesNotEvictOrReplayUnrelatedForeignReferers() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        for (i in 0 until BrowserMediaFrameSources.MAX_PENDING)
            assertTrue(sources.defer(observation(url = "https://cdn.example/$i.mp4")))
        assertFalse(sources.defer(observation(url = "https://cdn.example/overflow.mp4")))
        sources.register(listOf(frame("https://unrelated.example/player")), 10)
        assertTrue(sources.replay(10).isEmpty())
        sources.register(listOf(frame(embed)), 10)
        assertEquals(BrowserMediaFrameSources.MAX_PENDING, sources.replay(10).size)
        assertTrue(sources.replay(10).isEmpty())
    }

    @Test fun ambiguousOriginPendingIsNotReplayedUntilAttributionIsUnique() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        assertTrue(sources.defer(observation(ref = "https://embed.example/")))
        sources.register(listOf(frame(embed), frame("https://embed.example/second")), 10)
        assertTrue(sources.replay(10).isEmpty())
        sources.register(listOf(frame(embed)), 10)
        assertEquals(embed, sources.replay(10).single().sourceDocumentUrl)
    }

    @Test fun mainFrameMalformedMethodsAndUnboundedEvidenceAreNeverDeferred() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        val early = observation()
        val invalid = listOf(early.copy(method = ""), early.copy(method = "POST\r\nGET"),
            early.copy(method = "x".repeat(17)), early.copy(method = "GET "), early.copy(isMainFrame = true),
            early.copy(generation = 9), early.copy(url = "https://user:secret@cdn.example/file.mp4"),
            early.copy(contextIdentity = "x".repeat(257)), early.copy(accept = "a".repeat(385)),
            early.copy(accept = "video/mp4\r\nX-Extra: value"), early.copy(headers = emptyMap()),
            early.copy(headers = mapOf("Referer" to embed, "referer" to embed)),
            early.copy(headers = mapOf("Referer" to "$embed\nunsafe")))
        for (input in invalid) assertFalse(input.toString(), sources.defer(input))
        assertFalse(sources.defer(observation(ref = page)))
        sources.register(listOf(frame(embed)), 10)
        assertFalse(sources.defer(early))
        assertTrue(sources.replay(10).isEmpty())
    }

    @Test fun earlyNonGetMethodsReplayAsNegativeEvidenceWithoutBecomingGetRequests() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        val early = observation()
        assertTrue(sources.defer(early.copy(method = "post", headers = early.headers + mapOf(
            "Cookie" to "never=retain", "Authorization" to "Bearer never"))))
        assertTrue(sources.defer(early))
        assertTrue(sources.defer(early.copy(method = "HEAD")))
        assertFalse(sources.defer(early.copy(method = "POST")))
        assertTrue(sources.replay(10).isEmpty())
        sources.register(listOf(frame(embed)), 10)
        val replayed = sources.replay(10)
        assertEquals(listOf("POST", "GET", "HEAD"), replayed.map { it.observation.method })
        assertTrue(replayed.all { it.sourceDocumentUrl == embed &&
            it.observation.headers.keys.none { header -> header in setOf("Cookie", "Authorization") } })
        assertTrue(sources.replay(10).isEmpty())
    }

    @Test fun verifiedFrameSourceKeepsItsOriginalContextUnderExistingV2Contract() {
        val sources = BrowserMediaFrameSources()
        sources.reset(page, 10)
        sources.register(listOf(frame(embed)), 10)
        val source = sources.resolve(embed, 10)!!
        val headers = mapOf("Referer" to embed, "Origin" to "https://embed.example", "User-Agent" to "Observed/1",
            "Cookie" to "never=retain", "Authorization" to "Bearer ignored")
        val store = BrowserPlaybackContext.Store()
        store.reset(10)
        assertTrue(store.record(media, "frame-context", 10, headers))
        assertTrue(store.record(media, "top-context", 10, mapOf("Referer" to page)))
        val captured = BrowserPlaybackContext.capture(source, media,
            store.headers(media, "frame-context", 10), "Fallback/2", "fresh=exact-target")!!
        assertEquals(mapOf("Referer" to embed, "Origin" to "https://embed.example", "User-Agent" to "Observed/1",
            "Cookie" to "fresh=exact-target"), captured.headers)
        val request = BrowserTrialPlaybackContract.Request("frame-play", "https://embed.example/",
            listOf(BrowserTrialPlaybackContract.Candidate(media, requestContext = captured)))
        BrowserTrialPlaybackContract.validate(request)
        assertEquals(page, store.headers(media, "top-context", 10)["Referer"])
        assertTrue(store.headers(media, "frame-context", 9).isEmpty())
    }
}
