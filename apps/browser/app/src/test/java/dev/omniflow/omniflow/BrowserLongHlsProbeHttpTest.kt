package dev.omniflow.omniflow

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real HTTP responses distinguish automatic sampling from a complete user-requested HLS read. */
class BrowserLongHlsProbeHttpTest {
    private fun playlist(tail: String = "#EXT-X-ENDLIST\n") = buildString {
        append("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-KEY:METHOD=AES-128,URI=\"content.key\"\n")
        repeat(291) { append("#EXTINF:6,\nsegment-$it-${"x".repeat(150)}.bin\n") }
        append(tail)
    }.toByteArray()

    private class Server(val response: (RecordedRequest) -> MockResponse) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    return response(request)
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val origin = "http://127.0.0.1:${server.port}"
        val url = "$origin/index.m3u8"
        fun verifier(save: Boolean) = MediaProbeVerifier.forLocalTests(origin, forSaving = save)
        override fun close() = server.shutdown()
    }

    private fun body(bytes: ByteArray) = MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl")
        .setBody(Buffer().write(bytes))

    @Test fun automaticPartialRangeAndOneFullSaveGetHaveDifferentEvidenceAndNoMediaFetches() {
        val bytes = playlist()
        assertTrue(bytes.size > MediaProbePolicy.MAX_RESPONSE_BYTES)
        Server { request -> when {
            request.method == "HEAD" -> MockResponse().setHeader("Content-Length", bytes.size)
            request.getHeader("Range") != null -> body(bytes.copyOf(MediaProbePolicy.MAX_RESPONSE_BYTES))
                .setResponseCode(206).setHeader("Content-Range", "bytes 0-32767/${bytes.size}")
            else -> body(bytes)
        } }.use { s ->
            val automatic = s.verifier(false).verify(s.url, emptyMap())
            assertEquals(MediaSniffer.Status.UNSUPPORTED, automatic.state)
            assertEquals(MediaProbePolicy.MAX_RESPONSE_BYTES, automatic.bytesRead)
            assertTrue(automatic.manifest!!.needsFullReadForSave)
            assertFalse(automatic.manifest.aes128SaveEligible)
            assertEquals(2, automatic.requestCount)
            val before = s.requests.size
            val save = s.verifier(true).verify(s.url, mapOf("Cookie" to "synthetic-secret"))
            assertEquals(MediaSniffer.Status.ENCRYPTED, save.state)
            assertTrue(save.manifest!!.aes128SaveEligible)
            assertFalse(save.manifest.needsFullReadForSave)
            assertEquals(291, save.manifest.segmentCount)
            assertEquals(256, save.manifest.segmentUrls.size)
            assertEquals(bytes.size, save.bytesRead)
            assertEquals(1, save.requestCount)
            assertEquals(1, s.requests.size - before)
            assertEquals("GET", s.requests.last().method)
            assertNull(s.requests.last().getHeader("Range"))
            assertTrue(s.requests.all { it.path == "/index.m3u8" && it.getHeader("Cookie") == null })
        }
    }

    @Test fun protectionBeyondTheAutomaticSampleCannotBecomeACompleteSaveProof() {
        val bytes = playlist("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://synthetic\"\n#EXTINF:6,\ntail.bin\n#EXT-X-ENDLIST\n")
        Server { request -> if (request.method == "HEAD") MockResponse() else body(bytes) }.use { s ->
            val automatic = s.verifier(false).verify(s.url, emptyMap())
            assertEquals(MediaSniffer.Status.UNSUPPORTED, automatic.state)
            assertTrue(automatic.manifest!!.needsFullReadForSave)
            val full = s.verifier(true).verify(s.url, emptyMap())
            assertEquals(MediaSniffer.Status.PROTECTED, full.state)
            assertFalse(full.manifest!!.aes128SaveEligible)
            assertFalse(full.manifest.needsFullReadForSave)
            assertFalse(full.evidence.contains("skd://"))
        }
    }

    @Test fun eofAndPartialContentMustActuallyCoverTheWholeRepresentation() {
        val bytes = playlist()
        for (mode in listOf("chunked", "full206", "wrongEnd", "partial206", "encoding")) {
            Server { when (mode) {
                "chunked" -> MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl")
                    .setChunkedBody(Buffer().write(bytes), 8096)
                "full206" -> body(bytes).setResponseCode(206).setHeader("Content-Range", "bytes 0-${bytes.size - 1}/${bytes.size}")
                "wrongEnd" -> body(bytes).setResponseCode(206).setHeader("Content-Range", "bytes 0-${bytes.size - 2}/${bytes.size}")
                "partial206" -> body(bytes.copyOf(32768)).setResponseCode(206).setHeader("Content-Range", "bytes 0-32767/${bytes.size}")
                else -> body(bytes).setHeader("Content-Encoding", "br")
            } }.use { s ->
                val result = s.verifier(true).verify(s.url, emptyMap())
                assertEquals(mode, mode in setOf("chunked", "full206"), result.manifest?.aes128SaveEligible == true)
                assertFalse(result.manifest?.needsFullReadForSave == true)
                assertEquals(1, result.requestCount)
                if (mode == "encoding") assertTrue(result.evidence.contains("内容编码"))
                assertEquals(1, s.requests.size)
            }
        }
    }

    @Test fun oversizeHlsStopsAtOneLookaheadByteAndCannotRequestAnEndlessLargerRead() {
        val bytes = playlist() + "#".repeat(BrowserMediaManifest.MAX_MANIFEST_BYTES).toByteArray()
        Server { body(bytes) }.use { s ->
            val result = s.verifier(true).verify(s.url, emptyMap())
            assertEquals(BrowserMediaManifest.MAX_MANIFEST_BYTES + 1, result.bytesRead)
            assertEquals(MediaSniffer.Status.UNSUPPORTED, result.state)
            assertFalse(result.manifest!!.aes128SaveEligible)
            assertFalse(result.manifest.needsFullReadForSave)
            assertEquals(1, s.requests.size)
        }
    }

    @Test fun savingAProgressiveVideoStillReadsOnlyTheSmallSample() {
        val bytes = byteArrayOf(0, 0, 0, 12, 102, 116, 121, 112, 105, 115, 111, 109) + ByteArray(4 * 1024 * 1024)
        Server { MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(bytes)) }.use { s ->
            val result = s.verifier(true).verify(s.url, emptyMap())
            assertEquals("VIDEO", result.kind)
            assertEquals(MediaProbePolicy.MAX_RESPONSE_BYTES, result.bytesRead)
            assertEquals(1, result.requestCount)
            assertNull(s.requests.single().getHeader("Range"))
        }
    }

    @Test fun cancellingAFullManifestReadClosesItWithoutAuthorizingSaving() {
        val arrived = CountDownLatch(1)
        Server {
            arrived.countDown()
            body(playlist()).throttleBody(4096, 250, TimeUnit.MILLISECONDS)
        }.use { s ->
            val pool = Executors.newSingleThreadExecutor()
            val cancellation = MediaProbeVerifier.Cancellation()
            try {
                val future = pool.submit<MediaProbePolicy.Result> { s.verifier(true).verify(s.url, emptyMap(), cancellation) }
                assertTrue(arrived.await(3, TimeUnit.SECONDS))
                cancellation.cancel()
                val result = future.get(3, TimeUnit.SECONDS)
                assertFalse(result.manifest?.aes128SaveEligible == true)
                assertTrue(result.evidence.contains("取消"))
                assertEquals(1, s.requests.size)
            } finally { cancellation.cancel(); pool.shutdownNow() }
        }
    }
}
