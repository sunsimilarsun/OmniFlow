package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNotePortableReaderTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val metadata = mapOf<String, Any?>(
        "kind" to "note", "bodyFormat" to "markdown",
        "createdAt" to 100L, "updatedAt" to 120L,
        "archivedAt" to null, "readAt" to 115L,
        "favorite" to true, "inboxPending" to false,
        "sourceLabel" to "阅读笔记", "originUrl" to null,
        "tags" to listOf("数学", "复习"),
        "sources" to listOf(mapOf<String, Any?>(
            "owner" to "manual", "sourceKey" to "notes/1",
            "sourceRevision" to null, "capturedAt" to 101L,
            "originalUrl" to null
        )),
        "relations" to listOf(mapOf(
            "toItemId" to "550e8400-e29b-41d4-a716-446655440001",
            "relationType" to "derived_from"
        ))
    )

    @Test fun roundTripRecoversAllFieldsWithoutRoom() {
        val body = "# 三角函数\n\n- [x] 复习\n---\n"
        val raw = OpenNoteMarkdown.renderV2(id, 8, "课程纪要", body, metadata)
        val decoded = OpenNotePortableReader.parse(raw)
        assertEquals(id, decoded.id)
        assertEquals(8L, decoded.revision)
        assertEquals("课程纪要", decoded.title)
        assertEquals(body, decoded.body)
        assertEquals("markdown", decoded.bodyFormat)
        assertEquals(listOf("数学", "复习"), decoded.metadata["tags"])
        assertEquals(null, decoded.metadata["archivedAt"])
        assertEquals(true, decoded.metadata["favorite"])
        assertEquals(metadata["sources"], decoded.metadata["sources"])
        assertEquals(metadata["relations"], decoded.metadata["relations"])
        assertEquals(raw, decoded.canonicalText)
    }

    @Test fun alteredBytesAndDuplicateMetadataAreRejected() {
        val original = OpenNoteMarkdown.renderV2(id, 1, "题目", "正文", metadata)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePortableReader.parse(original + "另一个版本")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePortableReader.parse(original.replace(
                "revision: 1\n", "revision: 1\nrevision: 1\n"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePortableReader.parse(original.replace(
                "omni_schema: \"note.v2\"", "omni_schema: \"unknown.v3\""))
        }
    }
}
