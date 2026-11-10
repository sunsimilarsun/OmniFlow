package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SearchPreparedMatchingTest {
    /** Frozen pre-cache behavior provides a differential oracle, including package precedence,
     * NFKC, mixed Han/Latin input, punctuation, initials and the 80-character boundary. */
    private fun originalRank(query: String, label: String, packageName: String,
                             reading: String?, queryReading: String?): Int? {
        fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()
        fun compact(value: String) = fold(value).filter(Char::isLetterOrDigit)
        if (query.isBlank() || query.length > 80) return null
        val needle = fold(query)
        val title = fold(label)
        val pkg = fold(packageName)
        if (title == needle) return 0
        if (title.startsWith(needle)) return 1
        if (title.contains(needle)) return 2
        if (pkg == needle) return 3
        val latinQuery = compact(queryReading ?: query)
        if (latinQuery.isNotEmpty()) {
            val words = fold(reading ?: label).split(Regex("[^\\p{L}\\p{N}]+")).filter(String::isNotEmpty)
            val full = words.joinToString("")
            val initials = words.joinToString("") { it.take(1) }
            if (full == latinQuery) return 4
            if (full.startsWith(latinQuery)) return 5
            if (initials == latinQuery) return 6
            if (initials.startsWith(latinQuery)) return 7
            if (full.contains(latinQuery)) return 8
        }
        return if (pkg.contains(needle)) 9 else null
    }

    @Test fun preparedMatchingIsEquivalentToExistingRanksAcrossColdAndWarmCalls() {
        val labels = listOf("微信", "微讯", "Wei Notes", "ＱＱ", "Ａ b－C", "A\tB  C", "Café Maps", "🙂计划", "")
        val queries = listOf("微", "微信", "wei", "Wei XIN", "wx", "w", "xin", "wei信", "ｑｑ", "a-b", "ab", "!!!",
            "org.example.target", "example", "café", "🙂", "", " ", "a".repeat(80), "a".repeat(81))
        val readings = listOf(null, "wei xin", "wei xun", "  WEI---Xin  ", "")
        repeat(2) {
            for (label in labels) for (query in queries) for (reading in readings) {
                val queryReading = "wei xin".takeIf { query == "wei信" }
                assertEquals("query=$query; label=$label; reading=$reading",
                    originalRank(query, label, "org.example.target", reading, queryReading),
                    NativeAppNameMatcher.rank(query, label, "org.example.target", reading, queryReading))
            }
        }
    }

    @Test fun changedReadingsAndTargetsDoNotReuseNamesOnlyPreparation() {
        assertNull(NativeAppNameMatcher.rank("weixin", "微信", "org.example.chat"))
        assertEquals(4, NativeAppNameMatcher.rank("weixin", "微信", "org.example.chat", "wei xin"))
        assertNull(NativeAppNameMatcher.rank("weixin", "微信", "org.example.chat", "xin hang"))
        assertEquals(3, NativeAppNameMatcher.rank("org.example.chat", "微信", "org.example.chat"))
        assertNull(NativeAppNameMatcher.rank("org.example.chat", "微信", "org.example.changed"))
        assertNull(NativeAppNameMatcher.rank("wei信", "微信", "org.example.chat", "wei xin"))
        assertEquals(4, NativeAppNameMatcher.rank("wei信", "微信", "org.example.chat", "wei xin", "wei xin"))
    }

    @Test fun cachedSharedFoldKeepsWhitespaceUnicodeAndOversizeSemantics() {
        val inputs = listOf(" ＡＢＣ　 微讯  ", "one\t\n two", "é\u0301 Café", "İ I ı", "a\u00A0b", "",
            "Ａ\t".repeat(3000))
        repeat(2) {
            inputs.forEach { value ->
                val expected = Normalizer.normalize(value, Normalizer.Form.NFKC)
                    .lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
                assertEquals(expected, SearchQueryBatchPolicy.fold(value))
            }
        }
    }

    @Test fun memoBoundsEntriesAndRetainedCharactersWhileCachingNull() {
        val cache = SearchPreparedTextCache<String, String?>(2, 6)
        var calls = 0
        fun read(key: String, size: Int = key.length) = cache.get(key, size) { calls++; key.takeUnless { it == "nil" } }
        assertNull(read("nil")); assertNull(read("nil")); assertEquals(1, calls)
        read("abc")
        read("nil") // Keep nil recent so the next entry evicts abc.
        read("de")
        assertNull(read("nil")); assertEquals(3, calls)
        read("abc"); assertEquals(4, calls)
        read("oversized", 7); read("oversized", 7); assertEquals(6, calls)
        val byCharacters = SearchPreparedTextCache<String, String>(10, 5)
        var prepared = 0
        fun weighted(key: String) = byCharacters.get(key, key.length) { prepared++; key }
        weighted("abc"); weighted("def"); weighted("abc")
        assertEquals("Character budget must apply even below the entry limit", 3, prepared)
    }

    @Test fun invalidationDuringPreparationCannotRepopulateAnOldGeneration() {
        val cache = SearchPreparedTextCache<String, String>(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old = FutureTask { cache.get("name", 4) {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            "old"
        } }
        Thread(old, "test-preparation-invalidation").apply { isDaemon = true }.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cache.clear()
            assertEquals("new", cache.get("name", 4) { "new" })
            release.countDown()
            assertEquals("old", old.get(5, TimeUnit.SECONDS))
            assertEquals("new", cache.get("name", 4) { error("The new generation was overwritten") })
        } finally { release.countDown() }
    }

    @Test fun failedPreparationDoesNotCacheASuccessOrDisplaceAValidEntry() {
        val cache = SearchPreparedTextCache<String, String>(1)
        assertEquals("ok", cache.get("ok", 2) { "ok" })
        assertThrows(IllegalStateException::class.java) { cache.get("bad", 3) { error("failed") } }
        assertEquals("ok", cache.get("ok", 2) { error("A failed preparation evicted this entry") })
        assertEquals("recovered", cache.get("bad", 3) { "recovered" })
    }
}
