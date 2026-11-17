package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class BrowserTrialPlaybackContractTest {
    private val page = "https://page.example/"
    private val uri = "https://cdn.example/master.m3u8?sign=a%2Bb&track=1&track=2"
    private fun candidate(url: String = uri) = BrowserTrialPlaybackContract.Candidate(url, "示例 🎬",
        "application/vnd.apple.mpegurl", BrowserTrialPlaybackContract.RequestContext(
            BrowserTrialPlaybackContract.httpOrigin(url)!!, linkedMapOf("User-Agent" to "Browser/1.0",
                "Referer" to "https://page.example/watch?id=1", "Origin" to "https://page.example", "Cookie" to "sid=synthetic")))
    private fun request() = BrowserTrialPlaybackContract.prepare("https://page.example/watch#section",
        listOf(candidate(), candidate("https://other.example/movie.mp4")), "trial-123")
    private fun rejects(reason: String? = null, action: () -> Unit) {
        try { action(); fail("Expected rejection") }
        catch (error: BrowserTrialPlaybackContract.InvalidRequest) { reason?.let { assertEquals(it, error.reasonCode) } }
    }

    @Test fun roundTripPreservesCandidateOrderSignedQueriesAndPerCandidateScope() {
        val expected = request()
        val actual = BrowserTrialPlaybackContract.decodeRequest(BrowserTrialPlaybackContract.encode(expected))
        assertEquals(expected, actual)
        assertEquals(uri, actual.candidates.first().uri)
        assertEquals(page, actual.pageUrl)
        assertEquals("https://other.example/", actual.candidates[1].requestContext!!.resourceOrigin)
        assertEquals("https://page.example/watch?id=1", actual.candidates.first().requestContext!!.headers["Referer"])
    }

    @Test fun legacyOperationsAndOldVersionCannotUseThisProtocol() {
        rejects("unsupported_operation") { BrowserTrialPlaybackContract.encode(request().copy(operation = "download")) }
        rejects("unsupported_operation") { BrowserTrialPlaybackContract.encode(request().copy(operation = "play_and_save")) }
        rejects("unsupported_version") { BrowserTrialPlaybackContract.encode(request().copy(version = 1)) }
        val v1 = BrowserMediaHandoffContract.prepare("download", uri, pageUrl = page,
            safeHeaders = candidate().requestContext!!.headers)
        assertFalse(BrowserMediaHandoffContract.encode(v1).contains("synthetic"))
    }

    @Test fun saveRequestsPreserveScopedContextAndNeverExpandToMultipleResources() {
        val save = BrowserTrialPlaybackContract.prepare(page, listOf(candidate()), "save-123", operation = "save")
        assertEquals(save, BrowserTrialPlaybackContract.decodeRequest(BrowserTrialPlaybackContract.encode(save)))
        assertEquals("save", save.operation)
        assertEquals("sid=synthetic", save.candidates.single().requestContext!!.headers["Cookie"])
        rejects { BrowserTrialPlaybackContract.encode(request().copy(operation = "save")) }
        rejects { BrowserTrialPlaybackContract.prepare(page, emptyList(), operation = "save") }
    }

    @Test fun candidatesHaveOneToFiveUniqueUrisAndNoImplicitQueueExpansion() {
        rejects { BrowserTrialPlaybackContract.prepare(page, emptyList()) }
        rejects { BrowserTrialPlaybackContract.prepare(page, listOf(candidate(), candidate())) }
        rejects { BrowserTrialPlaybackContract.prepare(page, (1..6).map { candidate("https://cdn.example/$it.mp4") }) }
        assertEquals(5, BrowserTrialPlaybackContract.prepare(page, (1..5).map { candidate("https://cdn.example/$it.mp4") }).candidates.size)
    }

    @Test fun contextScopeAndPageOriginAreStrictAndFullRefererStaysOnThePageOrigin() {
        val c = candidate()
        val headers = c.requestContext!!.headers
        for (changed in listOf(headers + ("Referer" to "https://different.example/watch"),
            headers + ("Referer" to "https://page.example/watch#secret"), headers + ("Origin" to page),
            headers + ("Origin" to "https://different.example"), headers + ("Authorization" to "Bearer synthetic"))) {
            rejects { BrowserTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext.copy(headers = changed)))) }
        }
        rejects { BrowserTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext.copy(resourceOrigin = page)))) }
        rejects { BrowserTrialPlaybackContract.encode(request().copy(pageUrl = "https://page.example/path")) }
    }

    @Test fun credentialsAndSourcePageDetailsAreNeverSentOverCleartext() {
        val http = BrowserTrialPlaybackContract.Candidate("http://cdn.example/video.mp4", requestContext =
            BrowserTrialPlaybackContract.RequestContext("http://cdn.example/", mapOf("Cookie" to "sid=x")))
        rejects { BrowserTrialPlaybackContract.prepare(page, listOf(http)) }
        rejects { BrowserTrialPlaybackContract.prepare(page, listOf(http.copy(requestContext = http.requestContext!!.copy(
            headers = mapOf("Referer" to page))))) }
        assertEquals("http://cdn.example/video.mp4", BrowserTrialPlaybackContract.prepare(page,
            listOf(http.copy(requestContext = null))).candidates.single().uri)
    }

    @Test fun controlsOversizedHeadersInvalidTextAndNonHttpUrisAreRejected() {
        val c = candidate()
        for (cookie in listOf("sid=x\r\nX-Injected: yes", "x".repeat(4097), "\u0000")) {
            rejects { BrowserTrialPlaybackContract.prepare(page, listOf(c.copy(requestContext = c.requestContext!!.copy(
                headers = mapOf("Cookie" to cookie))))) }
        }
        for (url in listOf("blob:https://page.example/id", "file:///secret", "https://a:b@cdn.example/a.mp4",
            "https://cdn.example:70000/a.mp4", "https://cdn.example/a.mp4#fragment")) {
            rejects { BrowserTrialPlaybackContract.prepare(page, listOf(c.copy(uri = url, requestContext = null))) }
        }
        rejects { BrowserTrialPlaybackContract.prepare(page, listOf(c.copy(title = "bad\uD800"))) }
    }

    @Test fun malformedDuplicateUnknownAndCoercedJsonCannotReachPlayback() {
        val encoded = BrowserTrialPlaybackContract.encode(request())
        for (invalid in listOf(encoded.replace("\"version\":2", "\"version\":\"2\""),
            encoded.replace("\"version\":2", "\"version\":2,\"version\":2"),
            encoded.replace("\"version\":2", "\"version\":2,\"unknown\":1"),
            encoded.replace("\"version\":2", "\"version\":2.0"), encoded + "{}",
            encoded.replace("\"Cookie\":\"sid=synthetic\"", "\"Cookie\":\"a\",\"Cookie\":\"b\""),
            encoded.replace("\"candidates\":[", "\"candidates\":{\"first\":"))) {
            rejects { BrowserTrialPlaybackContract.decodeRequest(invalid) }
        }
    }

    @Test fun totalUtf8BudgetRejectsLargeMultiCandidateContexts() {
        val list = (1..5).map { candidate("https://cdn.example/$it.mp4").copy(title = "片".repeat(256),
            requestContext = BrowserTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf("Cookie" to "a".repeat(4096)))) }
        rejects("request_too_large") { BrowserTrialPlaybackContract.encode(BrowserTrialPlaybackContract.prepare(page, list)) }
        rejects { BrowserTrialPlaybackContract.decodeRequest(" ".repeat(24577)) }
    }

    @Test fun printableObjectsDoNotExposeUrlsCookiesOrRefererPaths() {
        val r = request()
        val printable = r.toString() + r.candidates + r.candidates.first().requestContext
        for (secret in listOf("sign=", "synthetic", "watch?id=1", "cdn.example", "示例")) assertFalse(printable.contains(secret))
    }

    @Test fun headerScopeIncludesSchemeHostAndPortAndRejectsRawUnknownHeaders() {
        val context = candidate().requestContext!!
        assertEquals(context.headers, BrowserTrialPlaybackContract.headersForTarget(context, "https://cdn.example/segment.ts"))
        for (target in listOf("https://other.example/segment.ts", "http://cdn.example/segment.ts", "https://cdn.example:444/segment.ts"))
            assertTrue(BrowserTrialPlaybackContract.headersForTarget(context, target).isEmpty())
        assertTrue(BrowserTrialPlaybackContract.headersForTarget(context.copy(headers = mapOf("Authorization" to "secret")), uri).isEmpty())
    }

    @Test fun pageDirectoryKeepsFrameOriginsAndFallbackGroupsIndependent() {
        val selected = request()
        val audio = BrowserTrialPlaybackContract.Candidate("https://audio.example/song.mp3", "Audio", "audio/mpeg",
            BrowserTrialPlaybackContract.RequestContext("https://audio.example/", mapOf("Cookie" to "audio-secret",
                "Referer" to "https://frame.example/player", "Origin" to "https://frame.example")))
        val resources = listOf(BrowserTrialPlaybackContract.PageResource("video", selected.pageUrl, selected.candidates),
            BrowserTrialPlaybackContract.PageResource("audio", "https://frame.example/", listOf(audio)))
        val directory = BrowserTrialPlaybackContract.withPageResources(selected, resources, "video")
        val restored = BrowserTrialPlaybackContract.decodeRequest(BrowserTrialPlaybackContract.encode(directory))
        assertEquals(directory, restored)
        assertEquals(2, restored.pageResources.size)
        assertEquals(selected.candidates, restored.candidates)
        assertEquals("https://frame.example/", restored.pageResources[1].pageUrl)
        assertEquals(selected, BrowserTrialPlaybackContract.withoutPageResources(restored))
        rejects { BrowserTrialPlaybackContract.withPageResources(selected, resources + resources.first(), "video") }
        rejects { BrowserTrialPlaybackContract.withPageResources(selected, resources, "missing") }
        rejects { BrowserTrialPlaybackContract.withPageResources(selected, resources.map { if (it.id == "audio") it.copy(pageUrl = page) else it }, "video") }
        rejects { BrowserTrialPlaybackContract.encode(directory.copy(version = 2)) }
        rejects { BrowserTrialPlaybackContract.encode(directory.copy(candidates = directory.candidates.reversed())) }
    }

    @Test fun pageDirectorySaveStillSelectsOnlyOneResourceAndCopiesCallerCollections() {
        val headers = linkedMapOf("Cookie" to "original")
        val c = candidate().copy(requestContext = BrowserTrialPlaybackContract.RequestContext("https://cdn.example/", headers))
        val entries = mutableListOf(c)
        val selected = BrowserTrialPlaybackContract.Request("save-page", page, entries, operation = "save")
        val resources = mutableListOf(BrowserTrialPlaybackContract.PageResource("first", page, entries),
            BrowserTrialPlaybackContract.PageResource("second", page, listOf(candidate("https://cdn.example/other.mp4"))))
        val directory = BrowserTrialPlaybackContract.withPageResources(selected, resources, "first")
        headers["Cookie"] = "changed"; entries.clear(); resources.clear()
        val restored = BrowserTrialPlaybackContract.decodeRequest(BrowserTrialPlaybackContract.encode(directory))
        assertEquals("save", restored.operation)
        assertEquals(1, restored.candidates.size)
        assertEquals(2, restored.pageResources.size)
        assertEquals("original", restored.candidates.single().requestContext!!.headers["Cookie"])
        assertEquals("original", restored.pageResources.first().candidates.single().requestContext!!.headers["Cookie"])
    }

    @Test fun pageDirectoryHasIndependentCountAndUtf8BudgetWithoutWeakeningV2() {
        fun resources(cookieSize: Int, title: String = "Audio") = (1..40).map { index ->
            BrowserTrialPlaybackContract.PageResource("resource-$index", page, listOf(BrowserTrialPlaybackContract.Candidate(
                "https://cdn.example/$index.mp3", title, "audio/mpeg", BrowserTrialPlaybackContract.RequestContext(
                    "https://cdn.example/", mapOf("Cookie" to "x".repeat(cookieSize), "User-Agent" to "a".repeat(384))))))
        }
        val normal = resources(1000)
        val selected = BrowserTrialPlaybackContract.prepare(page, normal.first().candidates)
        val directory = BrowserTrialPlaybackContract.withPageResources(selected, normal, normal.first().id)
        val encoded = BrowserTrialPlaybackContract.encode(directory)
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size > BrowserTrialPlaybackContract.MAX_JSON_BYTES)
        assertEquals(40, BrowserTrialPlaybackContract.decodeRequest(encoded).pageResources.size)
        rejects { BrowserTrialPlaybackContract.withPageResources(selected, normal + normal.first().copy(id = "extra"), normal.first().id) }
        val huge = resources(4096, "片".repeat(256))
        val heavySelected = BrowserTrialPlaybackContract.prepare(page, huge.first().candidates)
        rejects("request_too_large") { BrowserTrialPlaybackContract.withPageResources(heavySelected, huge, huge.first().id) }
        rejects { BrowserTrialPlaybackContract.withPageResources(selected, normal.map { if (it.id == "resource-2")
            it.copy(candidates = (1..6).map { n -> candidate("https://cdn.example/backup$n.mp4") }) else it }, normal.first().id) }
    }
}
