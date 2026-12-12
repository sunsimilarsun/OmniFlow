package dev.omniflow.media

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaHandoffContractTest {
    private fun wire(op: String = "play", uri: String = "https://cdn.example.org/movie.mp4?sig=one"): JSONObject =
        JSONObject().put("version", 1).put("requestId", "request-001").put("operation", op).put("uri", uri)
    private fun parse(obj: JSONObject) = MediaHandoffContract.parse(obj.toString())

    @Test fun independentNamespaceAndVersionAreFrozen() {
        assertEquals("dev.omniflow.media.action.HANDOFF", MediaHandoffContract.ACTION)
        assertEquals("dev.omniflow.media.extra.REQUEST", MediaHandoffContract.EXTRA_REQUEST)
        assertEquals("dev.omniflow.media", MediaHandoffContract.TARGET_PACKAGE)
    }
    @Test fun acceptsEveryDefinedOperation() {
        for (op in listOf("play", "download", "play_and_save")) assertNotNull(parse(wire(op)).request)
        assertNotNull(parse(wire("open_library").apply { remove("uri") }).request)
    }
    @Test fun incompleteOrExtraFieldsFailClosed() {
        for (field in listOf("version", "requestId", "operation", "uri"))
            assertNull(parse(wire().apply { remove(field) }).request)
        assertEquals("INVALID_REQUEST", parse(wire().put("callerPackage", "dev.omniflow.browser")).reason)
    }
    @Test fun versionsAndNumericTypesAreStrict() {
        assertEquals("UNSUPPORTED_VERSION", parse(wire().put("version", 2)).reason)
        assertEquals("INVALID_REQUEST", parse(wire().put("version", "1")).reason)
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse(wire().toString().replace("\"version\":1", "\"version\":1.0")).reason)
    }
    @Test fun duplicatesEscapedDuplicatesTrailingDataAndDeepJsonAreRejectedBeforeParsing() {
        val original = wire().toString()
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse(original.dropLast(1) + ",\"requestId\":\"different\"}").reason)
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse(original.dropLast(1) + ",\"request\\u0049d\":\"different\"}").reason)
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse(original + "{}").reason)
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse("[".repeat(60) + "1" + "]".repeat(60)).reason)
        assertEquals("INVALID_REQUEST", MediaHandoffContract.parse("{version:1,requestId:'r',operation:'open_library'}").reason)
    }
    @Test fun bytesAndTextLimitsAreBounded() {
        assertEquals("REQUEST_TOO_LARGE", MediaHandoffContract.parse("中".repeat(9000)).reason)
        assertEquals("INVALID_REQUEST", parse(wire().put("title", "x".repeat(257))).reason)
        assertEquals("INVALID_REQUEST", parse(wire().put("requestId", "x".repeat(129))).reason)
        assertEquals("INVALID_REQUEST", parse(wire().put("title", "a\nb")).reason)
    }
    @Test fun privatePathsCodeAndOpaqueMediaUrisAreNotInputs() {
        for (uri in listOf("file:///data/user/0/other/private.mp4", "javascript:run()", "blob:https://site/x",
            "intent://x/#Intent;end", "data:video/mp4;base64,AAAA", "https://user:pass@host/video", "https://host:0/a",
            "https://host/a#fragment")) {
            assertEquals(uri, "UNSUPPORTED_URI", parse(wire(uri = uri)).reason)
        }
        assertEquals("INVALID_REQUEST", parse(wire(uri = "https://host/a\r\nX-Evil:yes")).reason)
    }
    @Test fun contentUriNeedsRuntimePermissionAndCannotBecomeANetworkDownload() {
        assertNotNull(parse(wire(uri = "content://documents.example/document/movie-1")).request)
        assertEquals("UNSUPPORTED_OPERATION", parse(wire("download", "content://documents.example/document/movie-1")).reason)
        assertEquals("UNSUPPORTED_OPERATION", parse(wire("play_and_save", "content://documents.example/document/movie-1")).reason)
        assertEquals("UNSUPPORTED_URI", parse(wire(uri = "content://other@documents.example/private")).reason)
    }
    @Test fun safeContextIsExplicitAndOriginOnly() {
        val result = parse(wire().put("pageUrl", "https://watch.example.org/watch?id=secret")
            .put("requestContext", JSONObject().put("headers", JSONObject()
                .put("User-Agent", "UA/1.0").put("Referer", "https://watch.example.org"))))
        assertEquals(mapOf("User-Agent" to "UA/1.0", "Referer" to "https://watch.example.org/"), result.request!!.headers)
        assertFalse(result.request.headers.values.joinToString().contains("secret"))
    }
    @Test fun credentialsOrUnsupportedScopeAreRejectedNotSilentlyDropped() {
        for (header in listOf("Cookie", "Authorization", "Proxy-Authorization", "X-Api-Key", "Range", "Host", "Origin")) {
            assertEquals("CONTEXT_UNSUPPORTED", parse(wire().put("requestContext",
                JSONObject().put("headers", JSONObject().put(header, "secret")))).reason)
        }
        assertEquals("CONTEXT_UNSUPPORTED", parse(wire().put("requestContext", JSONObject().put("credentialScope", "scope"))).reason)
    }
    @Test fun resourceOriginIsAnExactScopeNotACallerIdentity() {
        val context = JSONObject().put("resourceOrigin", "https://cdn.example.org/")
            .put("headers", JSONObject().put("User-Agent", "UA"))
        assertNotNull(parse(wire().put("requestContext", context)).request)
        assertEquals("CONTEXT_UNSUPPORTED", parse(wire().put("requestContext", context.put("resourceOrigin", "https://other.example/"))).reason)
        assertEquals("CONTEXT_UNSUPPORTED", parse(wire().put("requestContext", context.put("resourceOrigin", "https://cdn.example.org"))).reason)
        assertEquals("INVALID_REQUEST", parse(wire().put("requestContext", context.put("resourceOrigin", 1))).reason)
    }
    @Test fun rejectsUnpairedUtf16InsteadOfHashingReplacementCharacters() {
        assertEquals("INVALID_REQUEST", parse(wire().put("title", "bad\uD800")).reason)
        assertNotNull(parse(wire().put("title", "视频\uD83D\uDE00")).request)
    }
    @Test fun rejectsHeaderInjectionRefererPathsAndCrossOriginMismatch() {
        assertEquals("INVALID_REQUEST", parse(wire().put("requestContext",
            JSONObject().put("headers", JSONObject().put("User-Agent", "UA\r\nHost: other")))).reason)
        for (ref in listOf("https://different.example/", "https://watch.example/watch?secret=1", "http://watch.example/")) {
            assertEquals("CONTEXT_UNSUPPORTED", parse(wire().put("pageUrl", "https://watch.example/watch")
                .put("requestContext", JSONObject().put("headers", JSONObject().put("Referer", ref)))).reason)
        }
    }
    @Test fun completeQueryAndHeaderContextChangeRequestFingerprint() {
        val a = parse(wire()).request!!
        val token = parse(wire(uri = "https://cdn.example.org/movie.mp4?sig=two")).request!!
        val header = parse(wire().put("requestContext", JSONObject().put("headers", JSONObject().put("User-Agent", "another")))).request!!
        assertNotEquals(a.fingerprint(), token.fingerprint())
        assertNotEquals(a.fingerprint(), header.fingerprint())
        assertEquals(a.fingerprint(), a.copy(requestId = "second-request").fingerprint())
        assertNotEquals(a.fingerprint(), a.copy(operation = MediaHandoffContract.Operation.DOWNLOAD).fingerprint())
    }
    @Test fun noUriOrExtraContextAllowedForLibraryAction() {
        assertEquals("INVALID_REQUEST", parse(wire("open_library")).reason)
        assertEquals("INVALID_REQUEST", parse(wire("open_library").apply { remove("uri") }
            .put("requestContext", JSONObject())).reason)
    }
    @Test fun transportHintsAndContainerHintsAreNotCodecPromises() {
        assertEquals("HLS", parse(wire(uri = "https://host/playlist.m3u8")).request!!.kind())
        assertEquals("DASH", parse(wire(uri = "https://host/manifest.mpd")).request!!.kind())
        assertEquals("AUDIO", parse(wire(uri = "https://host/song.flac")).request!!.kind())
        assertEquals("HLS", parse(wire().put("mimeType", "application/vnd.apple.mpegurl")).request!!.kind())
        assertEquals("VIDEO", parse(wire()).request!!.kind())
    }
    @Test fun noSignedQueryInDisplayOrReceipt() {
        val request = parse(wire()).request!!
        assertEquals("cdn.example.org", request.sourceLabel())
        val receipt = MediaHandoffContract.Receipt(request.requestId, "accepted", "a".repeat(64)).toJson()
        assertFalse(receipt.contains("sig=")); assertFalse(receipt.contains("cdn.example.org"))
        assertEquals("accepted", JSONObject(receipt).getString("status"))
        assertTrue(JSONObject(receipt).isNull("reason"))
        assertFalse(JSONObject(receipt).has("version"))
    }
}
