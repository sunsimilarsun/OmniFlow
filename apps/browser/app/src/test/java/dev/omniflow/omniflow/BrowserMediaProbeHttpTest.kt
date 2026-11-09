package dev.omniflow.omniflow

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Executes the production verifier against real local HTTP sockets; no Android/player claims. */
class BrowserMediaProbeHttpTest {
    private lateinit var server: HttpServer
    private lateinit var peer: HttpServer
    private val workers = Executors.newCachedThreadPool { Thread(it, "media-http-fixture").apply { isDaemon = true } }
    private lateinit var base: String
    private lateinit var peerBase: String
    private lateinit var verifier: MediaProbeVerifier
    private val secretsObserved = AtomicInteger()
    private val slowStreamSent = AtomicInteger()
    private val slowStreamClosed = CountDownLatch(1)
    private var arrivals = CountDownLatch(2)
    private var release = CountDownLatch(1)
    private val mp4 = byteArrayOf(0, 0, 0, 12, 102, 116, 121, 112, 105, 115, 111, 109)
    private fun box(type: String, data: ByteArray): ByteArray = java.nio.ByteBuffer.allocate(8 + data.size)
        .putInt(data.size + 8).put(type.toByteArray(Charsets.US_ASCII)).put(data).array()

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        peer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        base = "http://127.0.0.1:${server.address.port}"
        peerBase = "http://127.0.0.1:${peer.address.port}"
        server.executor = workers; peer.executor = workers
        server.createContext("/") { serve(it) }; peer.createContext("/") { serve(it) }
        server.start(); peer.start()
        verifier = MediaProbeVerifier.forLocalTests(base, peerBase)
    }

    @After fun tearDown() {
        release.countDown()
        server.stop(0); peer.stop(0); workers.shutdownNow()
    }

    private fun serve(exchange: HttpExchange) {
        try {
            if (exchange.requestHeaders["Cookie"] != null || exchange.requestHeaders["Authorization"] != null)
                secretsObserved.incrementAndGet()
            val head = exchange.requestMethod == "HEAD"
            var code = 200
            var type = "video/mp4"
            var body = mp4
            when (exchange.requestURI.path) {
                "/head405" -> if (head) code = 405
                "/head403" -> if (head) code = 403
                "/headHtml" -> if (head) type = "text/html"
                "/forbidden", "/stream-failure" -> code = 403
                "/expired" -> code = 410
                "/redirect" -> { code = 302; exchange.responseHeaders.add("Location", "/plain") }
                "/cross" -> { code = 302; exchange.responseHeaders.add("Location", "$peerBase/plain") }
                "/methodRedirect" -> {
                    code = 302
                    exchange.responseHeaders.add("Location", if (head) "/forbidden" else "/plain")
                }
                "/loop" -> { code = 302; exchange.responseHeaders.add("Location", "/loop") }
                "/ua" -> if (exchange.requestHeaders.getFirst("User-Agent") != "Browser-Test") code = 403
                "/big", "/slowBig" -> { body = ByteArray(4 * 1024 * 1024); mp4.copyInto(body) }
                "/nestedPssh" -> body = mp4 + box("moov", box("pssh", ByteArray(16)))
                "/encryptedVideo" -> body = mp4 + box("moov", box("trak", box("mdia", box("minf", box("stbl",
                    box("stsd", ByteArray(4) + byteArrayOf(0, 0, 0, 1) + box("encv", ByteArray(78))))))))
                "/encryptedAudio" -> { type = "audio/mp4"; body = mp4 + box("moov", box("stsd",
                    ByteArray(4) + byteArrayOf(0, 0, 0, 1) + box("enca", ByteArray(28)))) }
                "/sinf" -> body = mp4 + box("moov", box("sinf", ByteArray(12)))
                "/mdatText" -> body = mp4 + box("mdat", "pssh sinf encv enca are not box headers here".toByteArray())
                "/mp4XmlMetadata" -> body = mp4 + box("free", "<MPD type='static'><Period/></MPD>".toByteArray())
                "/slow" -> Thread.sleep(3000)
                "/hold" -> { arrivals.countDown(); release.await(2, TimeUnit.SECONDS) }
                "/hls" -> {
                    type = "application/vnd.apple.mpegurl"
                    body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=80000,RESOLUTION=160x90\nlow.m3u8\n".toByteArray()
                }
                "/hlsProtected" -> {
                    type = "application/vnd.apple.mpegurl"
                    body = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://private-key\"\n#EXTINF:2,\nseg.ts".toByteArray()
                }
                "/hlsLarge" -> {
                    type = "application/vnd.apple.mpegurl"
                    body = ("#EXTM3U\n#EXT-X-TARGETDURATION:2\n" + "# comment\n".repeat(4000) +
                        "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://outside-limit\"").toByteArray()
                }
                "/dash" -> { type = "application/dash+xml"; body = "<MPD><Period/></MPD>".toByteArray() }
                "/dashProtected" -> {
                    type = "application/dash+xml"
                    body = "<MPD><ContentProtection schemeIdUri='urn:uuid:test'/></MPD>".toByteArray()
                }
            }
            exchange.responseHeaders.add("Content-Type", type)
            exchange.responseHeaders.add("Content-Length", body.size.toString())
            exchange.sendResponseHeaders(code, if (head || code in 300..499) -1 else body.size.toLong())
            if (!head && code !in 300..499) exchange.responseBody.use { output ->
                if (exchange.requestURI.path == "/slowBig") {
                    for (offset in body.indices step 4096) {
                        output.write(body, offset, minOf(4096, body.size - offset)); output.flush()
                        slowStreamSent.addAndGet(minOf(4096, body.size - offset))
                        Thread.sleep(5)
                    }
                } else output.write(body)
            }
        } catch (_: Exception) {
            // Bounded clients intentionally close large/slow response streams early.
        } finally {
            exchange.close()
            if (exchange.requestURI.path == "/slowBig" && exchange.requestMethod == "GET") slowStreamClosed.countDown()
        }
    }

    @Test fun noExtensionResponseAndHeadFallbacksUseRealGet() {
        for (path in listOf("plain", "head405", "head403", "headHtml")) {
            val result = verifier.verify("$base/$path", emptyMap())
            assertEquals(path, MediaSniffer.Status.VERIFIED, result.state)
            assertEquals(2, result.requestCount)
            assertEquals(12, result.bytesRead)
            assertEquals(12L, result.sizeBytes)
        }
    }

    @Test fun redirectsAreFiniteAndCrossOriginNeverCarriesCredentials() {
        val result = verifier.verify("$base/cross", mapOf("Cookie" to "sid=secret", "Authorization" to "Bearer secret",
            "Referer" to "https://source.example/private?token=secret", "User-Agent" to "Browser-Test"))
        assertEquals(MediaSniffer.Status.VERIFIED, result.state)
        assertEquals("$peerBase/plain", result.finalUrl)
        assertEquals(3, result.requestCount)
        assertEquals(0, secretsObserved.get())
        assertFalse(result.evidence.contains("secret"))
        val loop = verifier.verify("$base/loop", emptyMap())
        assertEquals(MediaSniffer.Status.UNVERIFIED, loop.state)
        assertTrue(loop.requestCount <= MediaProbePolicy.MAX_EXCHANGES)
    }

    @Test fun forbiddenAndExpiredLinksHaveDistinctStates() {
        assertEquals(MediaSniffer.Status.NEEDS_CONTEXT, verifier.verify("$base/forbidden", emptyMap()).state)
        assertEquals(MediaSniffer.Status.EXPIRED, verifier.verify("$base/expired", emptyMap()).state)
    }

    @Test fun aPlayableLaterHttpClueIsReachedAfterTwelveForbiddenEndpoints() {
        val sniffer = MediaSniffer()
        repeat(12) { sniffer.observePotentialRequest("$base/stream-failure?id=$it", false, "GET") }
        val usable = "$base/stream-success?quality=kept"
        sniffer.observePotentialRequest(usable, false, "GET")
        val first = sniffer.probeTargets()
        assertEquals(12, first.size)
        for (target in first) {
            val result = verifier.verify(target.url, target.safeHeaders)
            assertEquals(MediaSniffer.Status.NEEDS_CONTEXT, result.state)
            sniffer.observeProbeResult(target.url, result, target.contextIdentity, target.pageGeneration)
        }
        val next = sniffer.probeTargets().single()
        assertEquals(usable, next.url)
        val result = verifier.verify(next.url, next.safeHeaders)
        assertEquals(MediaSniffer.Status.VERIFIED, result.state)
        sniffer.observeProbeResult(next.url, result, next.contextIdentity, next.pageGeneration)
        assertEquals(usable, sniffer.snapshot().single().url)
        assertTrue(sniffer.snapshot().single().canHandoff)
    }

    @Test fun headAndGetMayRedirectToDifferentResources() {
        val result = verifier.verify("$base/methodRedirect", emptyMap())
        assertEquals(MediaSniffer.Status.VERIFIED, result.state)
        assertEquals("$base/plain", result.finalUrl)
        assertEquals(3, result.requestCount)
    }

    @Test fun requiredSafeUserAgentCanBeProvidedWithoutCredentials() {
        assertEquals(MediaSniffer.Status.NEEDS_CONTEXT, verifier.verify("$base/ua", emptyMap()).state)
        assertEquals(MediaSniffer.Status.VERIFIED,
            verifier.verify("$base/ua", mapOf("User-Agent" to "Browser-Test", "Cookie" to "secret")).state)
        assertEquals(0, secretsObserved.get())
    }

    @Test fun serverIgnoringRangeCannotExceedSampleBudget() {
        val result = verifier.verify("$base/big", emptyMap())
        assertEquals(MediaSniffer.Status.VERIFIED, result.state)
        assertEquals(MediaProbePolicy.MAX_RESPONSE_BYTES, result.bytesRead)
        assertEquals(4 * 1024 * 1024L, result.sizeBytes)
    }

    @Test fun sampleLimitCancelsSlowLargeResponseBeforeConnectionReuseDrain() {
        val result = verifier.verify("$base/slowBig", emptyMap())
        assertEquals(MediaSniffer.Status.VERIFIED, result.state)
        assertEquals(MediaProbePolicy.MAX_RESPONSE_BYTES, result.bytesRead)
        assertTrue("server did not see an early close", slowStreamClosed.await(2, TimeUnit.SECONDS))
        // Actual socket prefetch is not zero. The controlled 4 MiB slow stream must stop early,
        // independently of the verifier's own sample-byte counter.
        assertTrue("server bytes=${slowStreamSent.get()}", slowStreamSent.get() in 32768..131072)
        println("Controlled slow-stream server bytes=${slowStreamSent.get()}, app sample=${result.bytesRead}, source=4194304")
    }

    @Test fun hlsMetadataAndDrmAreClassifiedFromNetworkBytes() {
        val master = verifier.verify("$base/hls", emptyMap())
        assertEquals(MediaSniffer.Status.VERIFIED, master.state)
        assertEquals("MASTER", master.playlistType)
        assertEquals("$base/low.m3u8", master.manifest!!.variants.single().url)
        val protected = verifier.verify("$base/hlsProtected", emptyMap())
        assertEquals(MediaSniffer.Status.PROTECTED, protected.state)
        assertFalse(protected.evidence.contains("private-key"))
        assertEquals(MediaSniffer.Status.UNSUPPORTED, verifier.verify("$base/hlsLarge", emptyMap()).state)
    }

    @Test fun dashHasExplicitRecognitionOnlyAndProtectionStates() {
        assertEquals(MediaSniffer.Status.UNSUPPORTED, verifier.verify("$base/dash", emptyMap()).state)
        assertEquals(MediaSniffer.Status.PROTECTED, verifier.verify("$base/dashProtected", emptyMap()).state)
    }

    @Test fun nestedMp4ProtectionMarkersAreBlockedWithoutScanningArbitraryPayload() {
        for (path in listOf("nestedPssh", "encryptedVideo", "encryptedAudio", "sinf")) {
            val result = verifier.verify("$base/$path", emptyMap())
            assertEquals(path, MediaSniffer.Status.PROTECTED, result.state)
        }
        assertEquals(MediaSniffer.Status.VERIFIED, verifier.verify("$base/mdatText", emptyMap()).state)
        assertEquals("VIDEO", verifier.verify("$base/mp4XmlMetadata", emptyMap()).kind)
    }

    @Test fun totalTimeoutBoundsSlowServersWithoutMarkingLinkDead() {
        val start = System.nanoTime()
        val result = verifier.verify("$base/slow", emptyMap())
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertEquals(MediaSniffer.Status.UNVERIFIED, result.state)
        assertTrue("elapsed=$elapsed", elapsed < MediaProbePolicy.TOTAL_TIMEOUT_MS + 1500)
        assertTrue(result.requestCount <= 2)
    }

    @Test fun concurrentVerificationHasAProcessWideLimit() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<MediaProbePolicy.Result> { verifier.verify("$base/hold", emptyMap()) }
            val second = pool.submit<MediaProbePolicy.Result> { verifier.verify("$base/hold", emptyMap()) }
            assertTrue(arrivals.await(1500, TimeUnit.MILLISECONDS))
            val third = MediaProbeVerifier.forLocalTests(base).verify("$base/plain", emptyMap())
            assertEquals(0, third.requestCount)
            assertEquals(MediaSniffer.Status.UNVERIFIED, third.state)
            release.countDown()
            assertEquals(MediaSniffer.Status.VERIFIED, first.get(5, TimeUnit.SECONDS).state)
            assertEquals(MediaSniffer.Status.VERIFIED, second.get(5, TimeUnit.SECONDS).state)
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun productionVerifierDoesNotInheritTheLoopbackTestException() {
        val result = MediaProbeVerifier().verify("$base/plain", emptyMap())
        assertNotEquals(MediaSniffer.Status.VERIFIED, result.state)
        try { MediaProbeVerifier.forLocalTests("http://192.168.1.1:1234"); fail("private LAN allowed") }
        catch (_: IllegalArgumentException) { }
        assertNotEquals(MediaSniffer.Status.VERIFIED,
            MediaProbeVerifier.forLocalTests(base).verify("$base/cross", emptyMap()).state)
    }
}
