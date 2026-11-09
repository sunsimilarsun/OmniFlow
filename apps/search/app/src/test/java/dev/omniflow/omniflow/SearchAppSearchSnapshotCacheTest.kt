package dev.omniflow.omniflow

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class SearchAppSearchSnapshotCacheTest {
    @Test fun snapshotExpiresAtSixtySecondsAndCannotCrossApplicationIdentity() {
        val time = AtomicLong(10)
        val cache = SearchAppSearchSnapshotCache<Int>(clock = time::get)
        var reads = 0
        fun read(identity: String = "app") = cache.get(identity, {}) { ++reads }
        assertEquals(1, read())
        time.addAndGet(59_999)
        assertEquals(1, read())
        time.incrementAndGet()
        assertEquals(2, read())
        assertEquals(3, read("other-user"))
        cache.invalidate()
        assertEquals(4, read("other-user"))
    }

    @Test fun concurrentQueriesShareOneColdDiscovery() {
        val cache = SearchAppSearchSnapshotCache<Int>()
        val pool = Executors.newFixedThreadPool(6)
        val started = CountDownLatch(6)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        try {
            val futures = (1..6).map {
                pool.submit<Int> {
                    started.countDown()
                    cache.get("app", {}) {
                        reads.incrementAndGet(); reading.countDown()
                        check(release.await(3, TimeUnit.SECONDS)); 42
                    }
                }
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            release.countDown()
            futures.forEach { assertEquals(42, it.get(3, TimeUnit.SECONDS).toInt()) }
            assertEquals(1, reads.get())
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun aCanceledWaiterDoesNotCancelAnotherQueriesDiscovery() {
        val cache = SearchAppSearchSnapshotCache<Int>()
        val pool = Executors.newFixedThreadPool(2)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val waiterChecked = CountDownLatch(1)
        val canceled = AtomicBoolean()
        try {
            val owner = pool.submit<Int> { cache.get("app", {}) {
                reading.countDown(); check(release.await(3, TimeUnit.SECONDS)); 7
            } }
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            val waiter = pool.submit<Int> { cache.get("app", {
                waiterChecked.countDown()
                if (canceled.get()) throw CancellationException()
            }) { error("waiter must share the in-flight result") } }
            assertTrue(waiterChecked.await(2, TimeUnit.SECONDS))
            canceled.set(true)
            val failure = assertThrows(ExecutionException::class.java) { waiter.get(2, TimeUnit.SECONDS) }
            assertTrue(failure.cause is CancellationException)
            release.countDown()
            assertEquals(7, owner.get(2, TimeUnit.SECONDS).toInt())
            assertEquals(7, cache.get("app", {}) { error("owner's snapshot must survive") })
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun invalidationAllowsFreshDiscoveryBeforeOldBinderReturnsAndDiscardsOldResult() {
        val cache = SearchAppSearchSnapshotCache<String>()
        val pool = Executors.newSingleThreadExecutor()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val old = pool.submit<String> { cache.get("app", {}) {
                reading.countDown(); check(release.await(3, TimeUnit.SECONDS)); "old"
            } }
            assertTrue(reading.await(2, TimeUnit.SECONDS))
            cache.invalidate()
            assertEquals("new", cache.get("app", {}) { "new" })
            release.countDown()
            assertEquals("new", old.get(2, TimeUnit.SECONDS))
            assertEquals("new", cache.get("app", {}) { error("stale flight must not clear current cache") })
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun canceledOwnerCannotPublishAndTheNextCallerCanRetry() {
        val cache = SearchAppSearchSnapshotCache<String>()
        var canceled = false
        assertThrows(CancellationException::class.java) {
            cache.get("app", { if (canceled) throw CancellationException() }) { canceled = true; "stale" }
        }
        assertEquals("fresh", cache.get("app", {}) { "fresh" })
    }

    @Test fun failedDiscoveryDoesNotPoisonTheCacheOrPreventRetry() {
        val cache = SearchAppSearchSnapshotCache<String>()
        assertThrows(IllegalStateException::class.java) { cache.get("app", {}) { error("fixture") } }
        assertEquals("recovered", cache.get("app", {}) { "recovered" })
        assertEquals("recovered", cache.get("app", {}) { error("must reuse recovered snapshot") })
    }
}
