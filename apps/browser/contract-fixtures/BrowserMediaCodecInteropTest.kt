package dev.omniflow.omniflow

import dev.omniflow.media.MediaHandoffContract as Media
import dev.omniflow.omniflow.BrowserMediaHandoffContract as Browser
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Compiles both actual production codecs. This file is not part of either Android application. */
class BrowserMediaCodecInteropTest {
    private val id = "browser-media-interop-001"
    private fun request(operation: String = "play_and_save") = Browser.prepare(operation,
        "https://cdn.example.org/movie.mp4?quality=1080&sig=one%2Btwo&quality=720",
        "Video", "video/mp4", "https://watch.example.org/path?private=session",
        mapOf("User-Agent" to "Browser/1.0", "Referer" to "https://watch.example.org/"), id)

    private fun decodeMediaReceipt(status: String, reason: String? = null) = Browser.decodeReceipt(
        Media.Receipt(id, status, if (status == "rejected") null else "a".repeat(64), reason).toJson(), id)

    @Test fun namespaceLimitsAndEveryMediaOperationMatch() {
        assertEquals(Browser.ACTION, Media.ACTION)
        assertEquals(Browser.TARGET_PACKAGE, Media.TARGET_PACKAGE)
        assertEquals(Browser.EXTRA_REQUEST, Media.EXTRA_REQUEST)
        assertEquals(Browser.VERSION, Media.VERSION)
        assertEquals(Browser.MAX_JSON_BYTES, Media.MAX_BYTES)
        for (operation in listOf("play", "download", "play_and_save")) {
            val original = request(operation)
            val parsed = Media.parse(Browser.encode(original))
            assertNull(parsed.reason)
            assertEquals(original, Browser.decodeRequest(parsed.request!!.toJson()))
        }
        val maxId = request().copy(requestId = "x".repeat(128))
        assertNotNull(Media.parse(Browser.encode(maxId)).request)
    }

    @Test fun libraryHasNoMediaUriOrContext() {
        val original = Browser.prepare("open_library", requestId = id)
        val parsed = Media.parse(Browser.encode(original)).request!!
        assertEquals(Media.Operation.OPEN_LIBRARY, parsed.operation)
        assertNull(parsed.uri)
        assertTrue(parsed.headers.isEmpty())
        assertEquals(original, Browser.decodeRequest(parsed.toJson()))
    }

    @Test fun actualBrowserFixtureIsAcceptedByFrozenMediaCodec() {
        val raw = File(System.getProperty("browser.fixture")).readText()
        val browser = Browser.decodeRequest(raw)
        val media = Media.parse(raw)
        assertNull(media.reason)
        assertEquals(browser, Browser.decodeRequest(media.request!!.toJson()))
    }

    @Test fun exactMediaUriAndScopedContextSurviveBothCodecs() {
        val original = request()
        val parsed = Media.parse(Browser.encode(original)).request!!
        assertEquals(original.uri, parsed.uri)
        assertEquals("https://watch.example.org/", parsed.pageUrl)
        assertEquals(original.requestContext!!.headers, parsed.headers)
        assertTrue(Browser.headersForTarget(original.requestContext, "https://another.example.org/movie.mp4").isEmpty())
        val poisoned = JSONObject(Browser.encode(original))
        poisoned.getJSONObject("requestContext").put("resourceOrigin", "https://another.example.org/")
        assertEquals(Media.Reason.CONTEXT_UNSUPPORTED, Media.parse(poisoned.toString()).reason)
    }

    @Test fun whitespaceTitleAndHeaderDoNotCreateMediaRejectedRequests() {
        val original = Browser.prepare("play", "https://cdn.example.org/a.mp4", title = "   ",
            safeHeaders = mapOf("User-Agent" to "   "), requestId = id)
        assertNull(original.title)
        assertNull(original.requestContext)
        assertNull(Media.parse(Browser.encode(original)).reason)
    }

    @Test fun uppercaseFrozenMediaRejectionCodesGetSpecificSafeBrowserFeedback() {
        val reasons = listOf(Media.Reason.CONTEXT_UNSUPPORTED, Media.Reason.AUTH_REFRESH_REQUIRED,
            Media.Reason.LOW_SPACE, "WAITING_WIFI", "DRM_UNSUPPORTED", "NETWORK_TIMEOUT", "EMPTY_RESOURCE")
        for (reason in reasons) {
            val decoded = decodeMediaReceipt("rejected", reason)
            assertEquals(reason.lowercase(java.util.Locale.ROOT), decoded.reason)
            val state = Browser.receiptState(decoded, false)
            assertEquals(Browser.ReceiptState.REJECTED, state)
            assertNotEquals(Browser.rejectionMessage(null), Browser.receiptMessage(decoded, state))
        }
        assertTrue(Browser.rejectionMessage("waiting_wifi").contains("尚未接受或加入后台队列"))
    }

    @Test fun rejectedUncertainOrInProgressReceiptRetainsPendingRequestState() {
        for (reason in listOf(Media.Reason.RESULT_UNKNOWN, Media.Reason.REQUEST_IN_PROGRESS,
            Media.Reason.IDEMPOTENCY_CONFLICT)) {
            val receipt = decodeMediaReceipt("rejected", reason)
            assertEquals("rejected", receipt.status) // Media deliberately uses rejected on the wire.
            assertEquals(Browser.ReceiptState.UNKNOWN_RESULT, Browser.receiptState(receipt, false))
            assertEquals(id, receipt.requestId)
        }
    }

    @Test fun reusedPausedAndFailedTasksAreNotDescribedAsRunning() {
        val paused = decodeMediaReceipt("reused", Media.Reason.TASK_PAUSED)
        val failed = decodeMediaReceipt("reused", Media.Reason.TASK_FAILED)
        assertEquals(Browser.ReceiptState.REUSED, Browser.receiptState(paused, true))
        assertTrue(Browser.receiptMessage(paused, Browser.receiptState(paused, true)).contains("没有自动继续下载"))
        assertTrue(Browser.receiptMessage(failed, Browser.receiptState(failed, true)).contains("已有失败任务"))
    }

    @Test fun receiptWireShapeAndAndroidResultInterpretationMatch() {
        for (status in listOf("accepted", "reused", "rejected")) {
            val raw = Media.Receipt(id, status).toJson()
            assertFalse(JSONObject(raw).has("version"))
            val decoded = Browser.decodeReceipt(raw, id)
            val expected = Browser.ReceiptState.valueOf(status.uppercase(java.util.Locale.ROOT))
            assertEquals(expected, Browser.receiptState(decoded, status != "rejected"))
        }
        val accepted = decodeMediaReceipt("accepted")
        assertEquals(Browser.ReceiptState.UNKNOWN_RESULT, Browser.receiptState(accepted, false))
    }

    @Test fun mismatchedIdsAndArbitraryReasonTextCannotBePresentedAsSuccessOrSecrets() {
        assertTrue(runCatching { Browser.decodeReceipt(Media.Receipt("wrong", "accepted").toJson(), id) }.isFailure)
        val secret = decodeMediaReceipt("rejected", "Cookie=secret;https://host/path?token=secret")
        assertEquals("unavailable", secret.reason)
        assertFalse(Browser.receiptMessage(secret, Browser.receiptState(secret, false)).contains("secret"))
    }

    @Test fun ipv6CanonicalScopeMatchesFrozenReceiver() {
        val original = Browser.prepare("play", "https://[2001:db8::1]:8443/movie.mp4", requestId = id,
            safeHeaders = mapOf("User-Agent" to "Browser/1.0"))
        val parsed = Media.parse(Browser.encode(original))
        assertNull(parsed.reason)
        assertEquals(original, Browser.decodeRequest(parsed.request!!.toJson()))
    }
}
