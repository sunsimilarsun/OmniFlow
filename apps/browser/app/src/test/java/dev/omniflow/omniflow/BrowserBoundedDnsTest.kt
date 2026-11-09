package dev.omniflow.omniflow

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class BrowserBoundedDnsTest {
    private val publicAddress = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))
    private fun deadline(ms: Long) = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
    private fun awaitIgnoringInterrupts(gate: CountDownLatch) {
        while (true) try { gate.await(); return } catch (_: InterruptedException) { /* Simulated OS resolver. */ }
    }

    @Test fun resolvesUsingInjectedProductionBoundary() {
        BrowserBoundedDns { listOf(publicAddress) }.use { resolver ->
            assertEquals(listOf(publicAddress), resolver.lookup("public.example", deadline(500)))
        }
    }

    @Test fun expiredDeadlineDoesNotStartAResolverTask() {
        val started = AtomicInteger()
        BrowserBoundedDns { started.incrementAndGet(); listOf(publicAddress) }.use { resolver ->
            try { resolver.lookup("public.example", System.nanoTime() - 1); fail("expired DNS allowed") }
            catch (_: SocketTimeoutException) { }
            assertEquals(0, started.get())
        }
    }

    @Test fun blockedOsResolverCannotHoldCallerBeyondRemainingDeadline() {
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val resolver = BrowserBoundedDns {
            awaitIgnoringInterrupts(release)
            completed.countDown()
            listOf(publicAddress)
        }
        try {
            val started = System.nanoTime()
            try { resolver.lookup("blocked.example", deadline(120)); fail("blocked DNS returned") }
            catch (_: SocketTimeoutException) { }
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("elapsed=$elapsed", elapsed in 80..900)
            assertEquals(1L, completed.count) // The OS-like delegate is still blocked; caller already returned.
        } finally { release.countDown(); resolver.close() }
    }

    @Test fun twoStuckDaemonWorkersCauseFastRejectionAndRecoverAfterRelease() {
        val arrived = CountDownLatch(2)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(2)
        val started = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val resolver = BrowserBoundedDns {
            started.incrementAndGet()
            val count = active.incrementAndGet(); peak.updateAndGet { old -> maxOf(old, count) }
            arrived.countDown()
            awaitIgnoringInterrupts(release)
            active.decrementAndGet(); finished.countDown()
            listOf(publicAddress)
        }
        val callers = Executors.newFixedThreadPool(2)
        try {
            val attempts = (0..1).map {
                callers.submit<Boolean> {
                    try { resolver.lookup("blocked.example", deadline(200)); false }
                    catch (_: SocketTimeoutException) { true }
                }
            }
            assertTrue(arrived.await(1, TimeUnit.SECONDS))
            assertTrue(attempts.all { it.get(1, TimeUnit.SECONDS) })
            assertEquals(2, active.get())
            val rejectedAt = System.nanoTime()
            repeat(20) {
                try { resolver.lookup("overflow.example", deadline(500)); fail("queued another DNS lookup") }
                catch (_: UnknownHostException) { }
            }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - rejectedAt) < 400)
            assertEquals(2, started.get())
            assertEquals(2, peak.get())
            release.countDown()
            assertTrue(finished.await(1, TimeUnit.SECONDS))
            // A worker can be between finishing its cancelled task and accepting a handoff.
            val until = deadline(1000)
            var recovered: List<InetAddress>? = null
            while (recovered == null && System.nanoTime() < until) {
                try { recovered = resolver.lookup("recovered.example", until) }
                catch (_: UnknownHostException) { Thread.sleep(5) }
            }
            assertEquals(listOf(publicAddress), recovered)
            assertTrue(peak.get() <= BrowserBoundedDns.MAX_WORKERS)
        } finally { release.countDown(); callers.shutdownNow(); resolver.close() }
    }

    @Test fun verifierReturnsWithinBudgetAndCancelledDnsCannotStartLateHttp() {
        val requests = AtomicInteger()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.incrementAndGet()
                    return MockResponse().setResponseCode(200)
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val release = CountDownLatch(1)
        val finished = CountDownLatch(2)
        val resolver = BrowserBoundedDns {
            awaitIgnoringInterrupts(release)
            finished.countDown()
            listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        }
        try {
            val base = "http://localhost:${server.port}"
            val verifier = MediaProbeVerifier.forLocalTests(base, dnsResolver = resolver)
            val start = System.nanoTime()
            val result = verifier.verify("$base/movie.mp4", emptyMap())
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertEquals(MediaSniffer.Status.UNVERIFIED, result.state)
            assertTrue("elapsed=$elapsed", elapsed < MediaProbePolicy.TOTAL_TIMEOUT_MS + 500)
            assertEquals(0, requests.get())
            release.countDown()
            assertTrue(finished.await(1, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertEquals(0, requests.get()) // DNS completion has no continuation capable of starting HTTP.
            println("Blocked DNS verifier returned in ${elapsed}ms, late HTTP requests=${requests.get()}, workers<=2")
        } finally { release.countDown(); resolver.close(); server.shutdown() }
    }
}
