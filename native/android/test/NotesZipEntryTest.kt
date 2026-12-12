package dev.omniflow.modules

import dev.omniflow.omniflow.ModuleHostContractV1
import dev.omniflow.omniflow.ZipProbePolicy
import dev.omniflow.omniflow.content.PrimaryNoteSearchPolicy
import org.junit.Assert.*
import org.junit.Test

/** Core 13 hosted ABI and pure Notes search rules; no mock Room or SAF writer. */
class NotesZipEntryTest {
    @Test fun fixedEntryReportsExactIdentityAndRoutes() {
        val entry = HostedModuleEntry()
        assertEquals("notes", entry.moduleId)
        assertEquals("OMNIFLOW_HOSTED_V1:notes", entry.selfTest())
        assertEquals(ZipProbePolicy.entryClass("notes"),
            "dev.omniflow.modules.HostedModuleEntry")
        for (route in listOf("library", "editor", "reader", "content")) {
            assertTrue(ModuleHostContractV1.acceptsScreen("notes", route))
        }
        assertFalse(ModuleHostContractV1.acceptsScreen("notes", "migration"))
    }

    @Test fun indexJobUsesFixedAction() {
        val entry = HostedModuleEntry()
        assertNotNull(entry.createJob("index"))
        assertNull(entry.createJob("delete"))
        assertNull(entry.createJob("background_sync"))
        assertTrue(ModuleHostContractV1.acceptsJob("notes", "index"))
        assertFalse(ModuleHostContractV1.acceptsJob("notes", "bulk_restore"))
    }

    @Test fun literalChineseQueryMatchesBodyTitleAndTags() {
        val tokens = PrimaryNoteSearchPolicy.terms("函数 单调")
        assertTrue(PrimaryNoteSearchPolicy.matches(
            "数学笔记", "复合函数的单调性", listOf("高三"), tokens))
        assertFalse(PrimaryNoteSearchPolicy.matches(
            "数列", "等比数列求和", listOf("数学"), tokens))
        assertEquals("literal_unicode",
            if (PrimaryNoteSearchPolicy.terms("圆锥曲线").size == 1)
                "literal_unicode" else "invalid")
    }

    @Test fun queryAndSnippetAreBounded() {
        val tokens = PrimaryNoteSearchPolicy.terms("导数")
        val snippet = PrimaryNoteSearchPolicy.snippet(
            "前置正文".repeat(200) + "导数不等式" + "后续正文".repeat(200), tokens)
        assertTrue(snippet.length <= PrimaryNoteSearchPolicy.MAX_SNIPPET_CHARS)
        try {
            PrimaryNoteSearchPolicy.terms("x".repeat(129))
            fail("Oversized query must be rejected")
        } catch (_: IllegalArgumentException) { /* expected */ }
    }
}
