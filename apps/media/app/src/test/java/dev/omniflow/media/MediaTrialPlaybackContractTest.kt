package dev.omniflow.media

import org.junit.Assert.*
import org.junit.Test

class MediaTrialPlaybackContractTest {
    private val page = "https://page.example/"
    private val uri = "https://cdn.example/master.m3u8?sign=a%2Bb&track=1&track=2"
    private fun candidate(url: String = uri) = MediaTrialPlaybackContract.Candidate(url, "示例 🎬",
        "application/vnd.apple.mpegurl", MediaTrialPlaybackContract.RequestContext(
            MediaTrialPlaybackContract.httpOrigin(url)!!, linkedMapOf("User-Agent" to "Browser/1.0",
                "Referer" to "https://page.example/watch?id=1", "Origin" to "https://page.example", "Cookie" to "sid=synthetic")))
    private fun request() = MediaTrialPlaybackContract.prepare("https://page.example/watch#section",
        listOf(candidate(), candidate("https://other.example/movie.mp4")), "trial-123")
    private fun rejects(reason: String? = null, action: () -> Unit) {
        try { action(); fail("Expected rejection") }
        catch (error: MediaTrialPlaybackContract.InvalidRequest) { reason?.let { assertEquals(it, error.reasonCode) } }
    }

    @Test fun roundTripPreservesCandidateOrderSignedQueriesAndPerCandidateScope() {
        val expected = request()
        val actual = MediaTrialPlaybackContract.decodeRequest(MediaTrialPlaybackContract.encode(expected))
        assertEquals(expected, actual)
        assertEquals(uri, actual.candidates.first().uri)
        assertEquals(page, actual.pageUrl)
        assertEquals("https://other.example/", actual.candidates[1].requestContext!!.resourceOrigin)
        assertEquals("https://page.example/watch?id=1", actual.candidates.first().requestContext!!.headers["Referer"])
    }

    @Test fun legacyOperationsAndOldVersionCannotUseThisProtocol() {
        rejects("unsupported_operation") { MediaTrialPlaybackContract.encode(request().copy(operation = "download")) }
        rejects("unsupported_operation") { MediaTrialPlaybackContract.encode(request().copy(operation = "play_and_save")) }
        rejects("unsupported_version") { MediaTrialPlaybackContract.encode(request().copy(version = 1)) }
        assertNull(MediaHandoffContract.parse(MediaTrialPlaybackContract.encode(request())).request)
    }

    @Test fun saveRequestsPreserveScopedContextAndNeverExpandToMultipleResources() {
        val save = MediaTrialPlaybackContract.prepare(page, listOf(candidate()), "save-123", operation = "save")
        assertEquals(save, MediaTrialPlaybackContract.decodeRequest(MediaTrialPlaybackContract.encode(save)))
        assertEquals("save", save.operation)
        assertEquals("sid=synthetic", save.candidates.single().requestContext!!.headers["Cookie"])
        rejects { MediaTrialPlaybackContract.encode(request().copy(operation = "save")) }
        rejects { MediaTrialPlaybackContract.prepare(page, emptyList(), operation = "save") }
    }

    @Test fun candidatesHaveOneToFiveUniqueUrisAndNoImplicitQueueExpansion() {
        rejects { MediaTrialPlaybackContract.prepare(page, emptyList()) }
        rejects { MediaTrialPlaybackContract.prepare(page, listOf(candidate(), candidate())) }
        rejects { MediaTrialPlaybackContract.prepare(page, (1..6).map { candidate("https://cdn.example/$it.mp4") }) }
        assertEquals(5, MediaTrialPlaybackContract.prepare(page, (1..5).map { candidate("https://cdn.example/$it.mp4") }).candidates.size)
    }

    @Test fun contextScopeAndPageOriginAreStrictAndFullRefererStaysOnThePageOrigin() {
        val c = candidate()
        val headers = c.requestContext!!.headers
        for (changed in listOf(headers + ("Referer" to "https://different.example/watch"),
            headers + ("Referer" to "https://page.example/watch#secret"), headers + ("Origin" to page),
            headers + ("Origin" to "https://different.example"), headers + ("Authorization" to "Bearer synthetic"))) {
            rejects { MediaTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext.copy(headers = changed)))) }
        }
        rejects { MediaTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext.copy(resourceOrigin = page)))) }
        rejects { MediaTrialPlaybackContract.encode(request().copy(pageUrl = "https://page.example/path")) }
    }

    @Test fun credentialsAndSourcePageDetailsAreNeverSentOverCleartext() {
        val http = MediaTrialPlaybackContract.Candidate("http://cdn.example/video.mp4", requestContext =
            MediaTrialPlaybackContract.RequestContext("http://cdn.example/", mapOf("Cookie" to "sid=x")))
        rejects { MediaTrialPlaybackContract.prepare(page, listOf(http)) }
        rejects { MediaTrialPlaybackContract.prepare(page, listOf(http.copy(requestContext = http.requestContext!!.copy(
            headers = mapOf("Referer" to page))))) }
        assertEquals("http://cdn.example/video.mp4", MediaTrialPlaybackContract.prepare(page,
            listOf(http.copy(requestContext = null))).candidates.single().uri)
    }

    @Test fun controlsOversizedHeadersInvalidTextAndNonHttpUrisAreRejected() {
        val c = candidate()
        for (cookie in listOf("sid=x\r\nX-Injected: yes", "x".repeat(4097), "\u0000")) {
            rejects { MediaTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext!!.copy(
                headers = mapOf("Cookie" to cookie))))) }
        }
        for (url in listOf("blob:https://page.example/id", "file:///secret", "https://a:b@cdn.example/a.mp4",
            "https://cdn.example:70000/a.mp4", "https://cdn.example/a.mp4#fragment")) {
            rejects { MediaTrialPlaybackContract.prepare(page, listOf(c.copy(uri = url, requestContext = null))) }
        }
        rejects { MediaTrialPlaybackContract.prepare(page, listOf(c.copy(title = "bad\uD800"))) }
    }

    @Test fun malformedDuplicateUnknownAndCoercedJsonCannotReachPlayback() {
        val encoded = MediaTrialPlaybackContract.encode(request())
        for (invalid in listOf(encoded.replace("\"version\":2", "\"version\":\"2\""),
            encoded.replace("\"version\":2", "\"version\":2,\"version\":2"),
            encoded.replace("\"version\":2", "\"version\":2,\"unknown\":1"),
            encoded.replace("\"version\":2", "\"version\":2.0"), encoded + "{}",
            encoded.replace("\"Cookie\":\"sid=synthetic\"", "\"Cookie\":\"a\",\"Cookie\":\"b\""),
            encoded.replace("\"candidates\":[", "\"candidates\":{\"first\":"))) {
            rejects { MediaTrialPlaybackContract.decodeRequest(invalid) }
        }
    }

    @Test fun totalUtf8BudgetRejectsLargeMultiCandidateContexts() {
        val list = (1..5).map { candidate("https://cdn.example/$it.mp4").copy(title = "片".repeat(256),
            requestContext = MediaTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "a".repeat(4096)))) }
        rejects("request_too_large") { MediaTrialPlaybackContract.encode(MediaTrialPlaybackContract.prepare(page, list)) }
        rejects { MediaTrialPlaybackContract.decodeRequest(" ".repeat(24577)) }
    }

    @Test fun printableObjectsDoNotExposeUrlsCookiesOrRefererPaths() {
        val r = request()
        val printable = r.toString() + r.candidates + r.candidates.first().requestContext
        for (secret in listOf("sign=", "synthetic", "watch?id=1", "cdn.example", "示例")) assertFalse(printable.contains(secret))
    }

    @Test fun headerScopeIncludesSchemeHostAndPortAndRejectsRawUnknownHeaders() {
        val context = candidate().requestContext!!
        assertEquals(context.headers, MediaTrialPlaybackContract.headersForTarget(context, "https://cdn.example/segment.ts"))
        for (target in listOf("https://other.example/segment.ts", "http://cdn.example/segment.ts", "https://cdn.example:444/segment.ts"))
            assertTrue(MediaTrialPlaybackContract.headersForTarget(context, target).isEmpty())
        assertTrue(MediaTrialPlaybackContract.headersForTarget(context.copy(headers = mapOf("Authorization" to "secret")), uri).isEmpty())
    }

    @Test fun pageDirectoryKeepsFrameOriginsAndFallbackGroupsIndependent() {
        val selected = request()
        val audio = MediaTrialPlaybackContract.Candidate("https://audio.example/song.mp3", "Audio", "audio/mpeg",
            MediaTrialPlaybackContract.RequestContext("https://audio.example/", mapOf("Cookie" to "audio-secret",
                "Referer" to "https://frame.example/player", "Origin" to "https://frame.example")))
        val resources = listOf(MediaTrialPlaybackContract.PageResource("video", selected.pageUrl, selected.candidates),
            MediaTrialPlaybackContract.PageResource("audio", "https://frame.example/", listOf(audio)))
        val directory = MediaTrialPlaybackContract.withPageResources(selected, resources, "video")
        val restored = MediaTrialPlaybackContract.decodeRequest(MediaTrialPlaybackContract.encode(directory))
        assertEquals(directory, restored)
        assertEquals(2, restored.pageResources.size)
        assertEquals(selected.candidates, restored.candidates)
        assertEquals("https://frame.example/", restored.pageResources[1].pageUrl)
        assertEquals(selected, MediaTrialPlaybackContract.withoutPageResources(restored))
        rejects { MediaTrialPlaybackContract.withPageResources(selected, resources + resources.first(), "video") }
        rejects { MediaTrialPlaybackContract.withPageResources(selected, resources, "missing") }
        rejects { MediaTrialPlaybackContract.withPageResources(selected, resources.map { if (it.id == "audio") it.copy(pageUrl = page) else it }, "video") }
        rejects { MediaTrialPlaybackContract.encode(directory.copy(version = 2)) }
        rejects { MediaTrialPlaybackContract.encode(directory.copy(candidates = directory.candidates.reversed())) }
    }

    @Test fun pageDirectorySaveStillSelectsOnlyOneResourceAndCopiesCallerCollections() {
        val headers = linkedMapOf("Cookie" to "original")
        val c = candidate().copy(requestContext = MediaTrialPlaybackContract.RequestContext("https://cdn.example/", headers))
        val entries = mutableListOf(c)
        val selected = MediaTrialPlaybackContract.Request("save-page", page, entries, operation = "save")
        val resources = mutableListOf(MediaTrialPlaybackContract.PageResource("first", page, entries),
            MediaTrialPlaybackContract.PageResource("second", page, listOf(candidate("https://cdn.example/other.mp4"))))
        val directory = MediaTrialPlaybackContract.withPageResources(selected, resources, "first")
        headers["Cookie"] = "changed"; entries.clear(); resources.clear()
        val restored = MediaTrialPlaybackContract.decodeRequest(MediaTrialPlaybackContract.encode(directory))
        assertEquals("save", restored.operation)
        assertEquals(1, restored.candidates.size)
        assertEquals(2, restored.pageResources.size)
        assertEquals("original", restored.candidates.single().requestContext!!.headers["Cookie"])
        assertEquals("original", restored.pageResources.first().candidates.single().requestContext!!.headers["Cookie"])
    }

    @Test fun pageDirectoryHasIndependentCountAndUtf8BudgetWithoutWeakeningV2() {
        fun resources(cookieSize: Int, title: String = "Audio") = (1..40).map { index ->
            MediaTrialPlaybackContract.PageResource("resource-$index", page, listOf(MediaTrialPlaybackContract.Candidate(
                "https://cdn.example/$index.mp3", title, "audio/mpeg", MediaTrialPlaybackContract.RequestContext(
                    "https://cdn.example/", mapOf("Cookie" to "x".repeat(cookieSize), "User-Agent" to "a".repeat(384))))))
        }
        val normal = resources(1000)
        val selected = MediaTrialPlaybackContract.prepare(page, normal.first().candidates)
        val directory = MediaTrialPlaybackContract.withPageResources(selected, normal, normal.first().id)
        val encoded = MediaTrialPlaybackContract.encode(directory)
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size > MediaTrialPlaybackContract.MAX_JSON_BYTES)
        assertEquals(40, MediaTrialPlaybackContract.decodeRequest(encoded).pageResources.size)
        rejects { MediaTrialPlaybackContract.withPageResources(selected, normal + normal.first().copy(id = "extra"), normal.first().id) }
        val huge = resources(4096, "片".repeat(256))
        val heavySelected = MediaTrialPlaybackContract.prepare(page, huge.first().candidates)
        rejects("request_too_large") { MediaTrialPlaybackContract.withPageResources(heavySelected, huge, huge.first().id) }
        rejects { MediaTrialPlaybackContract.withPageResources(selected, normal.map { if (it.id == "resource-2")
            it.copy(candidates = (1..6).map { n -> candidate("https://cdn.example/backup$n.mp4") }) else it }, normal.first().id) }
    }
}
