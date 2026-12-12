package dev.omniflow.omniflow

import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class BrowserMediaAutoVerifierTest {
    private class ManualExecutor : AbstractExecutorService() {
        val queue = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); queue.add(command) }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> {
            stopped = true
            return queue.toMutableList().also { queue.clear() }
        }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }
    private fun page(count: Int = 1): MediaSniffer = MediaSniffer().also { sniffer ->
        sniffer.beginPage("https://example.com/page")
        repeat(count) { sniffer.observeRequest("https://example.com/video$it.mp4", false) }
    }
    private fun verified() = MediaProbePolicy.Result("VIDEO", "测试媒体响应")

    @Test fun repeatedObservationsDoNotQueueOrVerifyTheSameCandidateTwice() {
        val workers = ManualExecutor()
        val probes = AtomicInteger()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, _ ->
            probes.incrementAndGet(); verified()
        }).use { auto ->
            val sniffer = page()
            repeat(20) { auto.scan(sniffer) {} }
            assertEquals(1, workers.queue.size)
            workers.runAll()
            repeat(20) { auto.scan(sniffer) {} }
            workers.runAll()
            assertEquals(1, probes.get())
            assertEquals(1, auto.snapshot(sniffer).attempted)
            assertFalse(auto.isBusy)
            assertEquals(MediaSniffer.Status.VERIFIED, sniffer.snapshot().single().status)
        }
    }

    @Test fun automaticFailuresAreNotRetriedAndNewUrlsCannotBypassPageBudget() {
        val workers = ManualExecutor()
        val probes = AtomicInteger()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, _ ->
            probes.incrementAndGet(); MediaProbePolicy.Result(null, "临时失败")
        }).use { auto ->
            val sniffer = page(30)
            repeat(5) { auto.scan(sniffer) {}; workers.runAll() }
            assertEquals(MediaProbePolicy.MAX_AUTO_PROBES_PER_PAGE, probes.get())
            assertTrue(auto.snapshot(sniffer).limitReached)
            assertEquals(0, auto.snapshot(sniffer).queued)
            assertFalse(auto.isBusy)
        }
    }

    @Test fun pausedQueuedWorkDoesNotStartAndReturningKeepsAttemptedLedger() {
        val workers = ManualExecutor()
        val probes = AtomicInteger()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, _ ->
            probes.incrementAndGet(); MediaProbePolicy.Result(null, "临时失败")
        }).use { auto ->
            val sniffer = page(2)
            auto.scan(sniffer) {}
            workers.queue.removeFirst().run()
            auto.pause()
            workers.runAll()
            assertEquals(1, probes.get())
            auto.scan(sniffer) {}
            workers.runAll()
            assertEquals(2, probes.get())
            assertEquals(2, auto.snapshot(sniffer).attempted)
        }
    }

    @Test fun navigationDropsQueuedWorkAndStartsANewBudget() {
        val workers = ManualExecutor()
        val urls = mutableListOf<String>()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { target, _ ->
            urls += target.url; verified()
        }).use { auto ->
            val sniffer = page()
            auto.scan(sniffer) {}
            sniffer.beginPage("https://example.com/new")
            sniffer.observeRequest("https://example.com/new.mp4", false)
            workers.runAll()
            assertTrue(urls.isEmpty())
            auto.scan(sniffer) {}
            workers.runAll()
            assertEquals(listOf("https://example.com/new.mp4"), urls)
            assertEquals(1, auto.snapshot(sniffer).attempted)
        }
    }

    @Test fun switchingTabsCancelsOldQueueWithoutMixingResultsOrBudgets() {
        val workers = ManualExecutor()
        val urls = mutableListOf<String>()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { target, _ ->
            urls += target.url; verified()
        }).use { auto ->
            val first = page()
            val second = MediaSniffer().apply {
                beginPage("https://second.example/page")
                observeRequest("https://second.example/video.mp4", false)
            }
            auto.scan(first) {}
            auto.scan(second) {}
            workers.runAll()
            assertEquals(listOf("https://second.example/video.mp4"), urls)
            assertEquals(0, auto.snapshot(first).attempted)
            assertEquals(MediaSniffer.Status.UNVERIFIED, first.snapshot().single().status)
            auto.scan(first) {}
            workers.runAll()
            assertEquals(2, urls.size)
        }
    }

    @Test fun queuedUiCallbacksAreDiscardedAfterPause() {
        val workers = ManualExecutor()
        val deliveries = ArrayDeque<Runnable>()
        val updates = AtomicInteger()
        BrowserMediaAutoVerifier(Executor { deliveries.add(it) }, workers, { _, _ -> verified() }).use { auto ->
            auto.scan(page()) { updates.incrementAndGet() }
            workers.runAll()
            assertFalse(deliveries.isEmpty())
            auto.pause()
            while (deliveries.isNotEmpty()) deliveries.removeFirst().run()
            assertEquals(0, updates.get())
        }
    }

    @Test fun protectedBlobDoesNotCancelUnrelatedQueuedRequests() {
        val workers = ManualExecutor()
        val probes = AtomicInteger()
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, _ ->
            probes.incrementAndGet(); verified()
        }).use { auto ->
            val sniffer = page(2)
            auto.scan(sniffer) {}
            sniffer.observeDom("blob:https://example.com/protected", "protected")
            workers.runAll()
            assertEquals(2, probes.get())
            assertEquals(2, sniffer.snapshot().count { it.canDownload })
            assertEquals(1, sniffer.snapshot().count { it.status == MediaSniffer.Status.PROTECTED })
            assertFalse(auto.isBusy)
        }
    }

    @Test fun parsedMasterAddsChildrenToSameBoundedQueue() {
        val workers = ManualExecutor()
        val urls = mutableListOf<String>()
        val master = "https://example.com/master.m3u8"
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { target, _ ->
            urls += target.url
            if (target.url == master) MediaProbePolicy.Result("HLS", "主清单",
                manifest = BrowserMediaManifest.parseHls(master,
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\nvideo.m3u8\n", true))
            else MediaProbePolicy.Result("HLS", "子清单")
        }).use { auto ->
            val sniffer = MediaSniffer().apply {
                beginPage("https://example.com/page")
                observeRequest(master, false)
            }
            auto.scan(sniffer) {}
            workers.runAll()
            assertEquals(listOf(master, "https://example.com/video.m3u8"), urls)
            assertEquals(2, auto.snapshot(sniffer).attempted)
        }
    }

    @Test fun concurrentWorkersStopOnPauseAndNeverDeliverTheirStaleResults() {
        val workers = Executors.newFixedThreadPool(2)
        val entered = CountDownLatch(2)
        val left = CountDownLatch(2)
        val requests = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val sniffer = page(4)
        BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, cancellation ->
            requests.incrementAndGet()
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            entered.countDown()
            try {
                while (!cancellation.isCancelled) Thread.sleep(10)
            } catch (_: InterruptedException) {
                assertTrue(cancellation.isCancelled)
            } finally { active.decrementAndGet(); left.countDown() }
            verified()
        }).use { auto ->
            auto.scan(sniffer) {}
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            auto.pause()
            assertTrue(left.await(3, TimeUnit.SECONDS))
            assertEquals(2, requests.get())
            assertEquals(2, peak.get())
            assertTrue(sniffer.snapshot().all { it.status == MediaSniffer.Status.UNVERIFIED })
            assertFalse(auto.isBusy)
        }
    }

    @Test fun closedControllerCannotRestartWork() {
        val workers = ManualExecutor()
        val probes = AtomicInteger()
        val auto = BrowserMediaAutoVerifier(Executor(Runnable::run), workers, { _, _ ->
            probes.incrementAndGet(); verified()
        })
        val sniffer = page()
        auto.scan(sniffer) {}
        auto.close()
        auto.scan(sniffer) {}
        workers.runAll()
        assertEquals(0, probes.get())
        assertFalse(auto.isBusy)
    }
}
