package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchAccessCacheTest {
    private class Source : NativeShortcutSearch.Source {
        override val supported = true
        var permission = true
        var revokeOnRead = false
        var reads = 0
        override val queryFlags = 13
        override val fallbackReason = "bounded fallback"
        var rows = List(1200) {
            NativeShortcutSearch.Entry("example.app", "id${it / 2}", "标题$it", true, false)
        }
        override fun permitted() = permission
        override fun read(): List<NativeShortcutSearch.Entry> {
            reads++
            if (revokeOnRead) permission = false
            return rows
        }
    }
    @Test fun truncationIsObservableInsteadOfPretendingTheListIsComplete() {
        val result = NativeShortcutSearch.Cache().read("one", Source(), 0, null)
        assertEquals(1200, result.returnedCount)
        assertEquals(600, result.usableCount)
        assertEquals(512, result.entries.size)
        assertTrue(result.truncated)
        assertEquals(13, result.queryFlags)
        assertEquals("bounded fallback", result.fallbackReason)
    }
    @Test fun revokeDuringQueryDiscardsResults() {
        val source = Source().apply { revokeOnRead = true }
        val result = NativeShortcutSearch.Cache().read("one", source, 0, null)
        assertTrue(result.entries.isEmpty())
        assertEquals("host_permission_required", result.status)
    }
    @Test fun roleIdentityChangesForceARead() {
        val source = Source()
        val cache = NativeShortcutSearch.Cache()
        cache.read("uid:standard", source, 0, null)
        cache.read("uid:standard", source, 10, null)
        cache.read("uid:assistant", source, 20, null)
        assertEquals(2, source.reads)
    }
    @Test fun invalidEntriesDoNotInflateUsableCount() {
        val source = Source().apply {
            rows = listOf(
                NativeShortcutSearch.Entry("example.app", "good", "有效", false, true),
                NativeShortcutSearch.Entry("", "bad", "无包名", false, true),
                NativeShortcutSearch.Entry("example.app", "", "无标识", false, true),
                NativeShortcutSearch.Entry("example.app", "empty", "", false, true))
        }
        val result = NativeShortcutSearch.Cache().read("one", source, 0, null)
        assertEquals(4, result.returnedCount)
        assertEquals(1, result.usableCount)
        assertFalse(result.truncated)
    }
}
