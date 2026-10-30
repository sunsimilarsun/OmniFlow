package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

/** Deterministic HTTPS URLConnection double. No real credentials/network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AiZipTransportTest {
    private class FakeConnection(
        private val code: Int = 200,
        private val mime: String = "text/event-stream",
        private val response: String = "",
    ) : HttpsURLConnection(URL("https://example.org/v1/chat/completions")) {
        val written = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() { }
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getOutputStream(): OutputStream = written
        override fun getInputStream(): InputStream = ByteArrayInputStream(response.toByteArray(Charsets.UTF_8))
        override fun getResponseCode(): Int = code
        override fun getContentType(): String = mime
    }

    private val config = AiZipConfig(
        "https://example.org", "https://example.org/v1/chat/completions", "test-model", 0.5, 200, 10
    )

    private val prompt = JSONArray().put(JSONObject().put("role", "user").put("content", "你好"))

    private fun failed(code: String, action: () -> Unit) {
        assertEquals(code,
            assertThrows(AiZipTransportFailure::class.java) { action() }.code)
    }

    @Test fun incrementalUtf8SseRequiresDoneAndUsesRealRequestParameters() {
        val wire = "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\n" +
            "data: [DONE]\n\n"
        val conn = FakeConnection(response = wire)
        val transcript = mutableListOf<String>()
        val result = AiZipTransport { conn }.complete(config, "test-key", prompt, { transcript.add(it) })
        assertEquals("你好", result)
        assertEquals(listOf("你", "你好"), transcript)
        assertTrue(conn.disconnected)
        assertFalse(conn.instanceFollowRedirects)
        assertEquals("Bearer test-key", conn.getRequestProperty("Authorization"))
        val request = JSONObject(String(conn.written.toByteArray(), Charsets.UTF_8))
        assertEquals("test-model", request.getString("model"))
        assertTrue(request.getBoolean("stream"))
        assertEquals(200, request.getInt("max_tokens"))
        assertEquals("你好", request.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test fun missingDoneIsUncertainEvenWithPartialText() {
        val conn = FakeConnection(response = "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n")
        val observed = mutableListOf<String>()
        failed("STREAM_INCOMPLETE_UNKNOWN") {
            AiZipTransport { conn }.complete(config, "key", prompt, { observed.add(it) })
        }
        assertEquals(listOf("partial"), observed)
        assertTrue(conn.disconnected)
    }

    @Test fun userStopInterruptsStreamWithoutReplayingTransport() {
        val conn = FakeConnection(response =
            "data: {\"choices\":[{\"delta\":{\"content\":\"first\"}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"second\"}}]}\n\n" +
            "data: [DONE]\n\n")
        var opened = 0
        val transport = AiZipTransport { opened++; conn }
        failed("CANCELLED") {
            transport.complete(config, "key", prompt, { transport.cancel() })
        }
        assertEquals(1, opened)
        assertTrue(conn.disconnected)
    }

    @Test fun nonSuccessStatusNeverLeaksProviderErrorBodyOrFollowsRedirect() {
        val cases = listOf(401 to "INVALID_CREDENTIALS", 429 to "RATE_LIMITED",
            302 to "REDIRECT_REJECTED", 500 to "SERVER_UNKNOWN",
            504 to "TIMEOUT_UNKNOWN", 400 to "INVALID_REQUEST")
        for ((status, expected) in cases) {
            val conn = FakeConnection(code = status, response = "private-key-or-provider-error-body")
            failed(expected) { AiZipTransport { conn }.complete(config, "key", prompt, {}) }
            assertFalse(conn.instanceFollowRedirects)
            assertTrue(conn.disconnected)
        }
    }

    @Test fun wrongContentTypeAndBrokenEventDoNotCountAsSuccessfulCompletion() {
        failed("PROTOCOL_ERROR") {
            AiZipTransport { FakeConnection(mime = "application/json", response = "{}") }
                .complete(config, "key", prompt, {})
        }
        failed("PROTOCOL_ERROR") {
            AiZipTransport { FakeConnection(response = "data: {NOT_JSON}\n\ndata: [DONE]\n\n") }
                .complete(config, "key", prompt, {})
        }
    }

    @Test fun injectedKeyWithNewlineCannotReachConnection() {
        var opened = false
        failed("KEY_MISSING") {
            AiZipTransport { opened = true; FakeConnection() }
                .complete(config, "key\r\nInjected: value", prompt, {})
        }
        assertFalse(opened)
    }
}
