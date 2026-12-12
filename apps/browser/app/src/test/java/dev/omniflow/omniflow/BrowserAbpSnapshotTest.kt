package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class BrowserAbpSnapshotTest {
    private fun rules(value: String): BrowserAbpRules.Compiled {
        val parsed = BrowserAbpRules.compile(value)
        assertNull(parsed.fatalError)
        return parsed.compiled
    }

    @Test fun crossListExceptionsAreAppliedBeforeThePerPageLimit() {
        val blocks = rules((0 until 350).joinToString("\n") { "example.test##.slot$it" })
        val allows = rules((0 until 300).joinToString("\n") { "example.test#@#.slot$it" })
        val snapshot = BrowserAbpRules.Snapshot(listOf(blocks, allows))
        assertEquals((300 until 350).map { ".slot$it" }, snapshot.selectors("https://example.test/article"))
    }

    @Test fun duplicateSelectorsAcrossListsDoNotConsumeTheGlobalBudget() {
        val first = rules((0 until 290).joinToString("\n") { "##.slot$it" })
        val second = rules((0 until 320).joinToString("\n") { "##.slot$it" })
        val snapshot = BrowserAbpRules.Snapshot(listOf(first, second))
        assertEquals((0 until 300).map { ".slot$it" }, snapshot.selectors("https://example.test/"))
    }

    @Test fun unchangedRulesPreserveSnapshotAndCachedSelectors() {
        val first = rules("example.test##.ad\n||ads.test^")
        val snapshot = BrowserAbpRules.Snapshot(listOf(first))
        val css = snapshot.selectors("https://example.test/one")
        val unchanged = snapshot.withRules(listOf(first))
        assertSame(snapshot, unchanged)
        assertSame(css, unchanged.selectors("https://example.test/two?account=changed"))
        val empty = BrowserAbpRules.Snapshot(emptyList())
        assertSame(empty, empty.withRules(emptyList()))
    }

    @Test fun changedRulesProduceANewSnapshotWithoutStaleSelectors() {
        val first = rules("example.test##.old")
        val snapshot = BrowserAbpRules.Snapshot(listOf(first))
        assertEquals(listOf(".old"), snapshot.selectors("https://example.test/"))
        val replacement = snapshot.withRules(listOf(rules("example.test##.new")))
        assertNotSame(snapshot, replacement)
        assertEquals(listOf(".new"), replacement.selectors("https://example.test/"))
        assertEquals(listOf(".old"), snapshot.selectors("https://example.test/"))
        assertTrue(snapshot.withRules(emptyList()).selectors("https://example.test/").isEmpty())
    }

    @Test fun aggregateNetworkExceptionsStillOutrankBlocks() {
        val snapshot = BrowserAbpRules.Snapshot(listOf(rules("||ads.test^\$third-party"), rules("@@||ads.test/allowed")))
        assertEquals(BrowserAbpRules.Decision.ALLOW, snapshot.decide("https://page.test/", "https://ads.test/allowed.js", false))
        assertEquals(BrowserAbpRules.Decision.BLOCK, snapshot.decide("https://page.test/", "https://ads.test/other.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE, snapshot.decide("https://ads.test/", "https://ads.test/other.js", false))
        assertEquals(BrowserAbpRules.Decision.NONE, snapshot.decide("https://page.test/", "https://ads.test/other.js", true))
    }

    @Test fun hostCacheIsBoundedAndResultsAreImmutable() {
        val snapshot = BrowserAbpRules.Snapshot(listOf(rules("##.global")))
        val first = snapshot.selectors("https://first.test/")
        assertTrue(runCatching { (first as MutableList<String>).clear() }.isFailure)
        repeat(16) { snapshot.selectors("https://host$it.test/") }
        val reread = snapshot.selectors("https://first.test/")
        assertNotSame(first, reread)
        assertEquals(first, reread)
    }

    @Test fun concurrentWebViewReadersKeepPerHostExceptionsIsolated() {
        val snapshot = BrowserAbpRules.Snapshot(listOf(rules("##.ad\nprivate.test#@#.ad")))
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 100).map { index -> executor.submit<Boolean> {
                if (index % 2 == 0) snapshot.selectors("https://private.test/$index").isEmpty()
                else snapshot.selectors("https://public.test/$index") == listOf(".ad")
            } }
            tasks.forEach { assertTrue(it.get(10, TimeUnit.SECONDS)) }
        } finally { executor.shutdownNow() }
    }
}
