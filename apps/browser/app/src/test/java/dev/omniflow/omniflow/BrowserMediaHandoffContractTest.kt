package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Executable JVM tests of production codec and scoped context; no Android framework substitutes. */
class BrowserMediaHandoffContractTest {
    private val id = "request-123"
    private val url = "https://cdn.example.org/master.m3u8?quality=1080&sig=secret%2Bvalue&quality=720"
    private fun request(operation: String = "play_and_save") = BrowserMediaHandoffContract.prepare(
        operation, url, "示例 \"视频\" 🎬", "application/vnd.apple.mpegurl",
        "https://watch.example.org/private/path?session=secret", mapOf(
            "User-Agent" to "Browser/1.0", "Referer" to "https://watch.example.org/private/path?session=secret",
            "Cookie" to "sid=private-cookie", "Authorization" to "Bearer private-auth", "X-Token" to "private-token"), id)

    private fun rejected(reason: String? = null, run: () -> Unit) {
        try { run(); fail("expected rejection") }
        catch (failure: BrowserMediaHandoffContract.InvalidRequest) {
            if (reason != null) assertEquals(reason, failure.reasonCode)
        }
    }

    @Test fun roundTripPreservesSignedUriExactlyAndOnlyExportsMinimalContext() {
        val prepared = request()
        val json = BrowserMediaHandoffContract.encode(prepared)
        val decoded = BrowserMediaHandoffContract.decodeRequest(json)
        assertEquals(prepared, decoded)
        assertEquals(url, decoded.uri)
        assertEquals("https://watch.example.org/", decoded.pageUrl)
        assertEquals("https://cdn.example.org/", decoded.requestContext?.resourceOrigin)
        assertEquals(mapOf("User-Agent" to "Browser/1.0", "Referer" to "https://watch.example.org/"),
            decoded.requestContext?.headers)
        for (secret in listOf("private-cookie", "private-auth", "private-token", "private/path", "session=secret"))
            assertFalse(secret, json.contains(secret))
    }

    @Test fun allDefaultOperationsAndLibraryHaveCorrectRequiredFields() {
        for (operation in listOf("play", "download", "play_and_save")) {
            assertEquals(operation, BrowserMediaHandoffContract.decodeRequest(
                BrowserMediaHandoffContract.encode(request(operation))).operation)
            rejected { BrowserMediaHandoffContract.prepare(operation, requestId = id) }
        }
        val library = BrowserMediaHandoffContract.prepare("open_library", requestId = id)
        assertNull(BrowserMediaHandoffContract.decodeRequest(BrowserMediaHandoffContract.encode(library)).uri)
        rejected { BrowserMediaHandoffContract.prepare("open_library", url, requestId = id) }
        rejected("unsupported_operation") { BrowserMediaHandoffContract.prepare("launch", url, requestId = id) }
    }

    @Test fun protocolConstantsAreUserProvidedDefaultV1() {
        assertEquals("dev.omniflow.media.action.HANDOFF", BrowserMediaHandoffContract.ACTION)
        assertEquals("dev.omniflow.media", BrowserMediaHandoffContract.TARGET_PACKAGE)
        assertEquals("dev.omniflow.media.extra.REQUEST", BrowserMediaHandoffContract.EXTRA_REQUEST)
        assertEquals(1, BrowserMediaHandoffContract.VERSION)
    }

    @Test fun rejectsInvalidSchemesCredentialsPortsAndControlCharacters() {
        for (bad in listOf("blob:https://cdn.example/a", "file:///private/video.mp4", "content://private/1",
                "javascript:alert(1)", "https://user:pass@cdn.example/a", "https://cdn.example/a#secret",
                "https://cdn.example:0/a", "https://cdn.example:65536/a", "https:///a", "https://cdn.example/a\r\nHeader:secret",
                " https://cdn.example/a", "https://cdn.example/a " , "https://cdn.example/" + "a".repeat(8192))) {
            assertFalse(bad.take(60), BrowserMediaHandoffContract.validHttpUri(bad))
            rejected { BrowserMediaHandoffContract.prepare("play", bad, requestId = id) }
        }
    }

    @Test fun parseRejectsDuplicateKeysCoercionNestedBombAndTrailingTokens() {
        val valid = BrowserMediaHandoffContract.encode(request())
        for (bad in listOf("", "null", "[]", "{}", valid + "{}", valid.dropLast(1) + ",}",
                valid.replace("\"version\":1", "\"version\":1,\"version\":1"),
                valid.replace("\"version\":1", "\"version\":1,\"vers\\u0069on\":1"),
                valid.replace("\"version\":1", "\"version\":\"1\""),
                valid.replace("\"version\":1", "\"version\":1.0"),
                valid.replace("\"version\":1", "\"version\":01"),
                valid.replace("\"version\":1", "\"version\":true"),
                valid.replace("\"version\":1", "\"version\":9999999999999999999999999"),
                "{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":{}}}}}}", " ".repeat(24577)))
            rejected { BrowserMediaHandoffContract.decodeRequest(bad) }
    }

    @Test fun incompatibleVersionsAreIdentifiableNotSilentlyAccepted() {
        val valid = BrowserMediaHandoffContract.encode(request())
        for (version in listOf(0, 2, -1)) rejected("unsupported_version") {
            BrowserMediaHandoffContract.decodeRequest(valid.replace("\"version\":1", "\"version\":$version"))
        }
        rejected("unsupported_version") { BrowserMediaHandoffContract.encode(request().copy(version = 2)) }
    }

    @Test fun rawContextCannotBypassHeaderAllowlistOrScope() {
        val prepared = request()
        for (headers in listOf(mapOf("Cookie" to "secret"), mapOf("Authorization" to "Bearer secret"),
                mapOf("User-Agent" to "UA\r\nCookie: secret"), mapOf("Referer" to "https://watch.example.org/private?token=x"),
                mapOf("Referer" to "https://other.example.org/"), mapOf("user-agent" to "UA"))) rejected {
            BrowserMediaHandoffContract.encode(prepared.copy(requestContext =
                BrowserMediaHandoffContract.RequestContext("https://cdn.example.org/", headers)))
        }
        rejected { BrowserMediaHandoffContract.encode(prepared.copy(requestContext =
            prepared.requestContext!!.copy(resourceOrigin = "https://elsewhere.example/"))) }
        rejected { BrowserMediaHandoffContract.decodeRequest(BrowserMediaHandoffContract.encode(prepared)
            .replace("\"User-Agent\"", "\"Authorization\"")) }
    }

    @Test fun originScopeDropsAllHeadersOnCrossOriginRedirectOrSchemeChange() {
        val context = request().requestContext!!
        assertEquals(context.headers, BrowserMediaHandoffContract.headersForTarget(context,
            "https://cdn.example.org/different/path?sig=other"))
        for (target in listOf("https://other.example.org/video.mp4", "http://cdn.example.org/video.mp4",
                "https://cdn.example.org:444/video.mp4", "https://cdn.example.org.evil.test/video.mp4", "blob:123"))
            assertTrue(target, BrowserMediaHandoffContract.headersForTarget(context, target).isEmpty())
        assertEquals("https://[2001:db8::1]/", BrowserMediaHandoffContract.httpOrigin("https://[2001:db8::1]:443/media"))
        assertEquals("http://example.org/", BrowserMediaHandoffContract.httpOrigin("HTTP://EXAMPLE.ORG:80/media"))
        assertTrue(BrowserMediaHandoffContract.headersForTarget(
            context.copy(headers = mapOf("Cookie" to "private")), url).isEmpty())
    }

    @Test fun refererNotCopiedFromAnotherOriginOrOverCleartext() {
        val prepared = request()
        val other = BrowserMediaHandoffContract.prepare("play", url, pageUrl = "https://watch.example.org/",
            safeHeaders = mapOf("Referer" to "https://attacker.example/", "User-Agent" to "UA"), requestId = id)
        assertEquals(mapOf("User-Agent" to "UA"), other.requestContext?.headers)
        val clear = BrowserMediaHandoffContract.prepare("play", "http://cdn.example.org/movie.mp4",
            pageUrl = "https://watch.example.org/", safeHeaders = prepared.requestContext!!.headers, requestId = id)
        assertFalse(clear.requestContext!!.headers.containsKey("Referer"))
        val fragmentPage = BrowserMediaHandoffContract.prepare("play", url,
            pageUrl = "https://watch.example.org/#/watch?private=secret",
            safeHeaders = prepared.requestContext.headers, requestId = id)
        assertEquals("https://watch.example.org/", fragmentPage.requestContext?.headers?.get("Referer"))
    }

    @Test fun receiptsRequireExactRequestAndKnownStatus() {
        for (status in listOf("accepted", "reused", "rejected")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"$status\",\"taskId\":\"task-7\",\"reason\":null}", id)
            assertEquals(status, receipt.status)
            assertEquals("task-7", receipt.taskId)
        }
        for (bad in listOf("{\"requestId\":\"other\",\"status\":\"accepted\"}",
                "{\"requestId\":\"$id\",\"status\":\"complete\"}",
                "{\"requestId\":\"$id\",\"status\":true}",
                "{\"requestId\":\"$id\",\"status\":\"accepted\",\"taskId\":\"https://secret/?token=x\"}",
                "{\"requestId\":\"$id\",\"status\":\"accepted\",\"Cookie\":\"secret\"}")) rejected {
            BrowserMediaHandoffContract.decodeReceipt(bad, id)
        }
    }

    @Test fun rejectionReasonDoesNotExposeUntrustedReceiverText() {
        val known = BrowserMediaHandoffContract.decodeReceipt(
            "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"unsupported_version\"}", id)
        assertEquals("unsupported_version", known.reason)
        val malicious = BrowserMediaHandoffContract.decodeReceipt(
            "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"Cookie=very-secret; https://host/?token=secret\"}", id)
        assertEquals("unavailable", malicious.reason)
        assertFalse(malicious.toString().contains("secret"))
        assertFalse(request().toString().contains("sig="))
        assertFalse(request().requestContext.toString().contains("Browser/1.0"))
    }

    @Test fun frozenMediaUncertainReasonsPreservePendingEvenWhenWireStatusIsRejected() {
        for (reason in listOf("RESULT_UNKNOWN", "REQUEST_IN_PROGRESS", "IDEMPOTENCY_CONFLICT")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"rejected\",\"taskId\":null,\"reason\":\"$reason\"}", id)
            assertEquals(reason.lowercase(java.util.Locale.ROOT), receipt.reason)
            for (resultOk in listOf(false, true)) {
                val state = BrowserMediaHandoffContract.receiptState(receipt, resultOk)
                assertEquals(BrowserMediaHandoffContract.ReceiptState.UNKNOWN_RESULT, state)
                assertTrue(BrowserMediaHandoffContract.receiptMessage(receipt, state).contains("保留原"))
            }
        }
    }

    @Test fun frozenMediaReasonsDoNotCollapsePauseWifiAuthAndProtectionToUnavailable() {
        for (reason in listOf("WAITING_WIFI", "AUTH_REFRESH_REQUIRED", "DRM_UNSUPPORTED", "LOW_SPACE",
            "CONTEXT_UNSUPPORTED", "INVALID_CONTENT_RANGE", "EMPTY_RESOURCE", "NETWORK_TIMEOUT")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"$reason\"}", id)
            assertEquals(reason.lowercase(java.util.Locale.ROOT), receipt.reason)
            val state = BrowserMediaHandoffContract.receiptState(receipt, false)
            assertEquals(BrowserMediaHandoffContract.ReceiptState.REJECTED, state)
            assertNotEquals(BrowserMediaHandoffContract.rejectionMessage(null),
                BrowserMediaHandoffContract.receiptMessage(receipt, state))
        }
        assertTrue(BrowserMediaHandoffContract.rejectionMessage("waiting_wifi").contains("尚未接受或加入后台队列"))
        for (reason in listOf("TASK_PAUSED", "TASK_FAILED")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"reused\",\"taskId\":\"saved-task\",\"reason\":\"$reason\"}", id)
            val state = BrowserMediaHandoffContract.receiptState(receipt, true)
            assertEquals(BrowserMediaHandoffContract.ReceiptState.REUSED, state)
            assertTrue(BrowserMediaHandoffContract.receiptMessage(receipt, state).contains("没有"))
        }
    }

    @Test fun refreshRequiredRetainsOriginalTaskAndExplainsRecoveryInsteadOfSuccessfulPlayback() {
        for (reason in listOf("REFRESH_REQUIRED", "refresh_required")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"reused\",\"taskId\":\"saved-task\",\"reason\":\"$reason\"}", id)
            val state = BrowserMediaHandoffContract.receiptState(receipt, true)
            assertEquals(BrowserMediaHandoffContract.ReceiptState.REUSED, state)
            assertEquals("saved-task", receipt.taskId)
            assertEquals("refresh_required", receipt.reason)
            val message = BrowserMediaHandoffContract.receiptMessage(receipt, state)
            assertTrue(message.contains("保留原任务"))
            assertTrue(message.contains("重新保存"))
            assertTrue(message.contains("没有自动删除旧数据或开始播放"))
            assertEquals(BrowserMediaHandoffContract.ReceiptState.UNKNOWN_RESULT,
                BrowserMediaHandoffContract.receiptState(receipt, false))
        }
        val rejected = BrowserMediaHandoffContract.decodeReceipt(
            "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"REFRESH_REQUIRED\"}", id)
        val state = BrowserMediaHandoffContract.receiptState(rejected, false)
        assertEquals(BrowserMediaHandoffContract.ReceiptState.REJECTED, state)
        assertTrue(BrowserMediaHandoffContract.receiptMessage(rejected, state).contains("旧数据仍保留"))
    }

    @Test fun durableTaskWithFailedPlayerLaunchRemainsAcceptedAndExplainsTheSeparateFailure() {
        for (status in listOf("accepted", "reused")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"$status\",\"taskId\":\"saved-task\",\"reason\":\"PLAYBACK_UNAVAILABLE\"}", id)
            val state = BrowserMediaHandoffContract.receiptState(receipt, true)
            assertEquals(if (status == "accepted") BrowserMediaHandoffContract.ReceiptState.ACCEPTED
                else BrowserMediaHandoffContract.ReceiptState.REUSED, state)
            assertEquals("saved-task", receipt.taskId)
            assertEquals("playback_unavailable", receipt.reason)
            val message = BrowserMediaHandoffContract.receiptMessage(receipt, state)
            assertTrue(message.contains(if (status == "accepted") "已接受保存任务" else "已复用已有任务"))
            assertTrue(message.contains("播放器或任务页面未能打开"))
            assertTrue(message.contains("不要重复提交"))
        }
    }

    @Test fun acceptanceRequiresSuccessfulActivityResultAndUncertainReasonNeverClaimsSuccess() {
        for (status in listOf("accepted", "reused")) {
            val receipt = BrowserMediaHandoffContract.Receipt(id, status, "task-1", null)
            assertEquals(BrowserMediaHandoffContract.ReceiptState.UNKNOWN_RESULT,
                BrowserMediaHandoffContract.receiptState(receipt, false))
            assertEquals(BrowserMediaHandoffContract.ReceiptState.UNKNOWN_RESULT,
                BrowserMediaHandoffContract.receiptState(receipt.copy(reason = "result_unknown"), true))
        }
        val terminal = BrowserMediaHandoffContract.Receipt(id, "rejected", null, "user_cancelled")
        assertEquals(BrowserMediaHandoffContract.ReceiptState.REJECTED,
            BrowserMediaHandoffContract.receiptState(terminal, false))
        assertEquals("Media 拒绝或暂时无法处理本次请求",
            BrowserMediaHandoffContract.rejectionMessage("token=secret"))
    }

    @Test fun aesPreparationFailuresHaveSpecificMessagesWithoutClaimingDrm() {
        for (reason in listOf("AES128_KEY_INVALID", "AES128_LAYOUT_UNSUPPORTED", "AES128_MANIFEST_INVALID",
            "AES128_LIMIT_EXCEEDED", "ENCRYPTION_UNSUPPORTED")) {
            val receipt = BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"$reason\"}", id)
            assertEquals(reason.lowercase(), receipt.reason)
            assertEquals(BrowserMediaHandoffContract.ReceiptState.REJECTED,
                BrowserMediaHandoffContract.receiptState(receipt, false))
            val message = BrowserMediaHandoffContract.rejectionMessage(receipt.reason)
            assertFalse(message.contains("DRM"))
            assertFalse(message.contains("绕过"))
            assertTrue(message.contains("保存"))
        }
    }

    @Test fun blankPageTitleAndUserAgentAreOmittedToMatchFrozenMediaParser() {
        val prepared = BrowserMediaHandoffContract.prepare("play", "https://example.org/movie.mp4",
            title = "   ", safeHeaders = mapOf("User-Agent" to "   "), requestId = id)
        assertNull(prepared.title)
        assertNull(prepared.requestContext)
        rejected { BrowserMediaHandoffContract.encode(prepared.copy(title = "   ")) }
    }

    @Test fun clipboardRequiresPublicConfirmationAndNeverExportsQueriesOrContext() {
        val public = "https://cdn.example.org/public.mp4"
        assertTrue(BrowserMediaHandoffContract.mayCopyPublicLink(public, true, false, true))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink(public, false, false, true))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink(public, true, true, true))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink(public, true, false, false))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink(url, true, false, true))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink(public + "?id=1", true, false, true))
        assertFalse(BrowserMediaHandoffContract.mayCopyPublicLink("https://user:pass@host/a", true, false, true))
    }

    @Test fun malformedUnicodeAndOversizedMultibytePayloadsAreRejected() {
        for (escaped in listOf("\\uD800", "\\uDC00", "\\u+001", "\\u00GG")) rejected {
            BrowserMediaHandoffContract.decodeReceipt(
                "{\"requestId\":\"$id\",\"status\":\"rejected\",\"reason\":\"$escaped\"}", id)
        }
        val longTitle = "a".repeat(255) + "🎬"
        val prepared = BrowserMediaHandoffContract.prepare("play", "https://example.org/a.mp4", title = longTitle, requestId = id)
        assertEquals(255, prepared.title?.length)
        rejected { BrowserMediaHandoffContract.decodeRequest("{\"title\":\"" + "文".repeat(8192) + "\"}") }
    }
}
