package dev.omniflow.omniflow

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BrowserMediaProbeCancellationTest {
    @Test fun cancelledTokenNeverOpensAConnection() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            val cancellation = MediaProbeVerifier.Cancellation().apply { cancel() }
            val result = MediaProbeVerifier.forLocalTests(origin)
                .verify("$origin/video.mp4", emptyMap(), cancellation)
            assertEquals(MediaSniffer.Status.UNVERIFIED, result.state)
            assertTrue(result.evidence.contains("取消"))
            assertEquals(0, result.requestCount)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun cancellingBlockedHeadClosesSocketAndPreventsGet() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            val cancellation = MediaProbeVerifier.Cancellation()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit<MediaProbePolicy.Result> {
                    MediaProbeVerifier.forLocalTests(origin)
                        .verify("$origin/video.mp4", emptyMap(), cancellation)
                }
                assertEquals("HEAD", server.takeRequest(3, TimeUnit.SECONDS)?.method)
                cancellation.cancel()
                val stopped = result.get(1, TimeUnit.SECONDS)
                assertTrue(stopped.evidence.contains("取消"))
                assertEquals(1, stopped.requestCount)
                assertEquals(1, server.requestCount)
            } finally { cancellation.cancel(); executor.shutdownNow() }
        }
    }

    @Test fun cancellingBlockedGetDoesNotPublishAVerifiedSample() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val origin = "http://127.0.0.1:${server.port}"
            val cancellation = MediaProbeVerifier.Cancellation()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit<MediaProbePolicy.Result> {
                    MediaProbeVerifier.forLocalTests(origin)
                        .verify("$origin/video.mp4", emptyMap(), cancellation)
                }
                assertEquals("HEAD", server.takeRequest(3, TimeUnit.SECONDS)?.method)
                assertEquals("GET", server.takeRequest(3, TimeUnit.SECONDS)?.method)
                cancellation.cancel()
                val stopped = result.get(1, TimeUnit.SECONDS)
                assertEquals(MediaSniffer.Status.UNVERIFIED, stopped.state)
                assertTrue(stopped.evidence.contains("取消"))
                assertEquals(2, stopped.requestCount)
                assertEquals(0, stopped.bytesRead)
            } finally { cancellation.cancel(); executor.shutdownNow() }
        }
    }
}
