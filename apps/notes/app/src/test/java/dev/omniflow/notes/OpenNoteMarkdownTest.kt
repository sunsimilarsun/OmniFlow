package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNoteMarkdownTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    @Test fun portableFrontmatterKeepsExactBody() {
        val body = "# 标题\n- [ ] 待办\n"
        val text = OpenNoteMarkdown.render(id, 3, "数学 \"教案\"", body)
        assertEquals(true, text.contains("omni_schema: note.v1"))
        assertEquals(true, text.contains("revision: 3"))
        assertEquals(true, text.endsWith(body))
    }
    @Test fun candidateNameIncludesRevisionAndDigest() {
        assertEquals("note-$id-migration-r3-${"a".repeat(12)}.md",
            OpenNoteMarkdown.candidateName(id, 3, "a".repeat(64)))
    }
    @Test fun unsafeIdentifiersAndNulAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteMarkdown.render("../path", 1, "title", "body")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteMarkdown.render(id, 0, "title", "body")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteMarkdown.render(id, 1, "title", "bad\u0000body")
        }
    }
    private fun metadata(): Map<String, Any?> = mapOf(
        "kind" to "note", "bodyFormat" to "markdown",
        "createdAt" to 1000L, "updatedAt" to 2000L,
        "archivedAt" to 1900L, "readAt" to null,
        "favorite" to true, "inboxPending" to false,
        "sourceLabel" to "manual", "originUrl" to null,
        "tags" to listOf("数学", "教学"),
        "sources" to listOf(mapOf(
            "owner" to "manual", "sourceKey" to "original-source",
            "sourceRevision" to null, "capturedAt" to 1100L, "originalUrl" to null
        )),
        "relations" to listOf(mapOf(
            "toItemId" to "550e8400-e29b-41d4-a716-446655440001",
            "relationType" to "derived_from"
        ))
    )

    @Test fun completeV2SnapshotRetainsMetadataAndBody() {
        val body = "# 计划\\n- [ ] 教学\\n"
        val result = OpenNoteMarkdown.renderV2(id, 4, "课程\\n安排", body, metadata())
        assertEquals(true, result.contains("omni_schema: \"note.v2\""))
        assertEquals(true, result.contains("archived_at_ms: 1900"))
        assertEquals(true, result.contains("favorite: true"))
        assertEquals(true, result.contains("source_links: ["))
        assertEquals(true, result.contains("relations: ["))
        assertEquals(true, result.contains("tags: ["))
        assertEquals(true, result.endsWith(body))
    }

    @Test fun missingOrMalformedV2MetadataNeverBecomesCandidate() {
        assertThrows(IllegalStateException::class.java) {
            OpenNoteMarkdown.renderV2(id, 4, "Title", "Body", mapOf("kind" to "note"))
        }
        val broken = metadata().toMutableMap().apply { remove("relations") }
        val missingRelations = assertThrows(IllegalArgumentException::class.java) {
            OpenNoteMarkdown.renderV2(id, 4, "Title", "Body", broken)
        }
        assertEquals("MISSING_RELATIONS", missingRelations.message)
        val badRelation = metadata().toMutableMap().apply {
            put("relations", listOf(mapOf("toItemId" to "../wrong",
                "relationType" to "derived_from")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteMarkdown.renderV2(id, 4, "Title", "Body", badRelation)
        }
    }

}
