package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class NativeShortcutSearchTest {
    private class Source : NativeShortcutSearch.Source {
        override var supported = true
        var permission = true
        var reads = 0
        var rows = listOf(NativeShortcutSearch.Entry("app", "scan", "扫一扫", true, false))
        override fun permitted() = permission
        override fun read(): List<NativeShortcutSearch.Entry> { reads++; return rows }
    }

    @Test fun unavailableHostNeverQueriesAndRevocationDiscardsCachedRows() {
        val source = Source()
        val cache = NativeShortcutSearch.Cache()
        source.permission = false
        assertEquals("host_permission_required", cache.read("one", source, 0, null).status)
        assertEquals(0, source.reads)
        source.permission = true
        assertEquals(1, cache.read("one", source, 10, null).entries.size)
        source.permission = false
        assertTrue(cache.read("one", source, 20, null).entries.isEmpty())
        source.permission = true
        cache.read("one", source, 30, null)
        assertEquals(2, source.reads)
    }

    @Test fun cacheIsShortLivedAndIsolatedByApplicationAndProfile() {
        val source = Source()
        val cache = NativeShortcutSearch.Cache()
        cache.read("one", source, 0, null)
        cache.read("one", source, 19_999, null)
        assertEquals(1, source.reads)
        cache.read("one", source, 20_000, null)
        cache.read("two", source, 20_001, null)
        assertEquals(3, source.reads)
        cache.invalidate()
        cache.read("two", source, 20_002, null)
        assertEquals(4, source.reads)
    }

    @Test fun duplicateIdsAndHugeListsAreBoundedWithoutInventedEntries() {
        val source = Source()
        source.rows = List(2000) { NativeShortcutSearch.Entry("app", "id${it / 2}", "标题$it", false, true) }
        val result = NativeShortcutSearch.Cache().read("one", source, 0, null)
        assertEquals(512, result.entries.size)
        assertEquals(512, result.entries.map { it.id }.toSet().size)
        source.supported = false
        assertEquals("unsupported", NativeShortcutSearch.Cache().read("one", source, 0, null).status)
    }
}
