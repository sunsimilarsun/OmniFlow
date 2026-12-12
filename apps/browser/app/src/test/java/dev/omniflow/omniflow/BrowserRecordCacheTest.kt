package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class BrowserRecordCacheTest {
    private data class Page(val url: String, val title: String = "Title")
    private class Backend(raw: String? = null) {
        val raw = AtomicReference(raw)
        var writes = 0
        var decodes = 0
        var readFails = false
        var writeFails = false
        fun cache(maxItems: Int = 100, maxChars: Int = 4096) = BrowserRecordCache(
            maxItems, maxChars,
            read = { if (readFails) throw ClassCastException("wrong preference type") else raw.get() },
            write = { value ->
                if (writeFails) throw IllegalStateException("storage failure")
                raw.set(value); writes++
            },
            decode = { value -> decodes++; Page(value.getString("url"), value.getString("title")) },
            encode = { page: Page -> JSONObject().put("url", page.url).put("title", page.title) }
        )
    }
    private fun json(vararg pages: Page): String = JSONArray(pages.map {
        JSONObject().put("url", it.url).put("title", it.title)
    }).toString()

    @Test fun unchangedPayloadIsDecodedOnceAndExternalRepairInvalidatesCache() {
        val first = Page("https://example.test/a?signature=one")
        val backend = Backend(json(first))
        val cache = backend.cache()
        val initial = cache.list()
        repeat(200) { assertSame(initial, cache.list()) }
        assertEquals(1, backend.decodes)
        backend.raw.set(json(Page("https://example.test/b?signature=two")))
        assertNotSame(initial, cache.list())
        assertEquals(2, backend.decodes)
        assertEquals("https://example.test/b?signature=two", cache.list().single().url)
    }

    @Test fun historyBudgetEvictsOnlyOldestAndNeverTruncatesSignedUrls() {
        val backend = Backend()
        val cache = backend.cache(maxChars = 550)
        val urls = (0..20).map { "https://example.test/video/$it?sig=" + "a%2Fb+C&z=1".repeat(8) }
        for (url in urls) {
            cache.mutate(trimOldest = true) { listOf(Page(url, "\"title\"\n")) + it }
            assertTrue(backend.raw.get()!!.length <= 550)
            assertEquals(url, cache.list().first().url)
        }
        val saved = cache.list()
        assertTrue(saved.size < urls.size)
        assertEquals(urls.takeLast(saved.size).reversed(), saved.map { it.url })
        assertEquals(saved, backend.cache(maxChars = 550).list())
    }

    @Test fun bookmarkOverflowRejectsBeforeWriteAndKeepsAllExistingEntries() {
        val initial = Page("https://example.test/keep?account=a")
        val backend = Backend(json(initial))
        val cache = backend.cache(maxChars = 160)
        val previous = cache.list()
        val oldPayload = backend.raw.get()
        val outcome = runCatching {
            cache.mutate(trimOldest = false) { listOf(Page("https://example.test/" + "x".repeat(100))) + it }
        }
        assertTrue(outcome.isFailure)
        assertEquals(0, backend.writes)
        assertEquals(oldPayload, backend.raw.get())
        assertSame(previous, cache.list())
    }

    @Test fun malformedPayloadAndWrongPreferenceTypeCannotBeSilentlyOverwritten() {
        val backend = Backend("{broken json")
        val cache = backend.cache()
        var transformCalled = false
        assertTrue(runCatching { cache.mutate(true) { transformCalled = true; emptyList() } }.isFailure)
        assertFalse(transformCalled)
        assertEquals("{broken json", backend.raw.get())
        assertEquals(0, backend.writes)
        assertNotNull(cache.loadError)
        backend.readFails = true
        assertTrue(runCatching { cache.mutate(true) { emptyList() } }.isFailure)
        assertEquals(0, backend.writes)
        backend.readFails = false
        backend.raw.set(json(Page("https://repaired.test/")))
        assertEquals("https://repaired.test/", cache.list().single().url)
        assertNull(cache.loadError)
    }

    @Test fun transientReadFailureDoesNotPoisonTheEarlierGoodSnapshot() {
        val backend = Backend(json(Page("https://example.test/")))
        val cache = backend.cache()
        val first = cache.list()
        backend.readFails = true
        assertTrue(cache.list().isEmpty())
        assertNotNull(cache.loadError)
        backend.readFails = false
        assertSame(first, cache.list())
        assertNull(cache.loadError)
    }

    @Test fun failedWriteDoesNotAdvanceTheCache() {
        val backend = Backend(json(Page("https://example.test/keep")))
        val cache = backend.cache()
        val first = cache.list()
        backend.writeFails = true
        assertTrue(runCatching { cache.mutate(false) { listOf(Page("https://example.test/new")) } }.isFailure)
        backend.writeFails = false
        assertSame(first, cache.list())
        assertEquals(0, backend.writes)
    }

    @Test fun returnedListsCannotMutateCachedOrStoredRecords() {
        val backend = Backend(json(Page("https://example.test/")))
        val cache = backend.cache()
        val list = cache.list()
        assertTrue(runCatching { (list as MutableList<Page>).clear() }.isFailure)
        assertEquals(1, cache.list().size)
        assertEquals(0, backend.writes)
    }

    @Test fun concurrentReadModifyWriteDoesNotLoseRecords() {
        val backend = Backend()
        val cache = backend.cache(maxItems = 100, maxChars = 10000)
        val executor = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val jobs = (0 until 80).map { number ->
                executor.submit {
                    start.await()
                    cache.list()
                    cache.mutate(false) { it + Page("https://example.test/$number") }
                }
            }
            start.countDown()
            jobs.forEach { it.get(10, TimeUnit.SECONDS) }
            assertEquals(80, cache.list().size)
            assertEquals(80, cache.list().map { it.url }.toSet().size)
            assertEquals(cache.list(), backend.cache(maxChars = 10000).list())
        } finally { executor.shutdownNow() }
    }

    @Test fun explicitClearRecoversCorruptStore() {
        val backend = Backend("invalid")
        val cache = backend.cache()
        cache.list()
        assertNotNull(cache.loadError)
        cache.clear()
        assertNull(backend.raw.get())
        assertNull(cache.loadError)
        cache.mutate(false) { listOf(Page("https://example.test/new")) }
        assertEquals(1, cache.list().size)
    }
}
