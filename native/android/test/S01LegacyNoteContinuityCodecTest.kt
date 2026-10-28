package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Code-first B1 regressions; Android/JUnit execution stays in final integration round. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01LegacyNoteContinuityCodecTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val other = "550e8400-e29b-41d4-a716-446655440001"
    private val file = "550e8400-e29b-41d4-a716-446655440002"
    private val body = "## 数学\r\n🌐 emoji 🧩\n\n---\nnot a YAML frontmatter\r\nEnd."
    private val inbound = S01LegacyNoteAudit.Edge(other, id, "derived_from", "web", "note", null, null)
    private val outbound = S01LegacyNoteAudit.Edge(id, file, "references", "note", "file_ref", null, null)

    private fun legacy() = S01LegacyNoteAudit.Note(
        id = id, revision = 7, title = "空 间向量｜复习 🧮", body = body,
        bodyFormat = "markdown", bodyState = "user_authored", bodyCoverage = "full",
        originUrl = "https://example.org/原文?a=1&b=2", sourceLabel = "手动采集",
        storedBodyHash = ContentContract.sha256(body),
        createdAt = 1, updatedAt = 9, readAt = 3, favorite = true,
        inboxPending = false, archivedAt = 8, deletedAt = null,
        // Keep the in-memory ordering too: position is distinct from list index.
        tags = listOf(
            S01LegacyNoteAudit.Tag("tag-2", "向量", "向量", 1),
            S01LegacyNoteAudit.Tag("tag-1", "函数", "函数", 0)
        ),
        sources = listOf(
            S01LegacyNoteAudit.Source("rss", "原始-key?token=private", 4, "rev:1", "https://example.org/?k=private"),
            S01LegacyNoteAudit.Source("web", "web:anchor:20-25", 5, null, null)
        ),
        incoming = listOf(inbound), outgoing = listOf(outbound)
    )

    @Test fun markdownAndLegacySupplementRoundTripExactlyWithoutDroppingMetadata() {
        val original = legacy()
        val pair = S01LegacyNoteContinuityCodec.encode(original)
        val restored = S01LegacyNoteContinuityCodec.decode(pair.markdown, pair.supplement)
        assertEquals(original, restored)
        assertEquals(original.body, restored.body)
        assertEquals(original.tags, restored.tags)
        assertEquals(original.sources, restored.sources)
        assertEquals(original.incoming, restored.incoming)
        assertEquals(original.outgoing, restored.outgoing)
        assertEquals(7L, pair.sourceRevision)
        assertFalse(pair.tombstone)
        assertEquals(S01LegacyNoteAudit.sourceFingerprint(original), pair.sourceHash)
        assertEquals(pair, S01LegacyNoteContinuityCodec.encode(restored))
        assertTrue(pair.markdown.endsWith(body))
        assertFalse("Sidecar must not duplicate user body", pair.supplement.contains(body))
        assertFalse("Sidecar must not duplicate sourceKey", pair.supplement.contains("原始-key"))
    }

    @Test fun originalTombstoneSurvivesForAuditButIsNotStageable() {
        val deleted = legacy().copy(deletedAt = 17, incoming = emptyList(),
            outgoing = emptyList(), sources = emptyList(), tags = emptyList())
        val pair = S01LegacyNoteContinuityCodec.encode(deleted)
        assertTrue(pair.tombstone)
        assertEquals(deleted, S01LegacyNoteContinuityCodec.decode(pair.markdown, pair.supplement))
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteStagingPreflight.transfer(pair)
        }
    }

    @Test fun plainTextAndUnusualUnicodeRemainByteIdentical() {
        val original = legacy().copy(bodyFormat = "plain", title = "组合 e\u0301 / 中文",
            sourceLabel = "\uD83D\uDE0A")
        val pair = S01LegacyNoteContinuityCodec.encode(original)
        assertEquals(original, S01LegacyNoteContinuityCodec.decode(pair.markdown, pair.supplement))
        assertEquals("plain", OpenNotePortableReader.parse(pair.markdown).bodyFormat)
    }

    @Test fun changedBodyOrExternalFrontmatterNeverGetsSilentlyNormalized() {
        val pair = S01LegacyNoteContinuityCodec.encode(legacy())
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.decode(pair.markdown.replace("End.", "End changed."), pair.supplement)
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.decode(
                pair.markdown.replace("omni_schema:", "extra_field: 1\nomni_schema:"), pair.supplement)
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.decode(pair.markdown.replaceFirst("---\n", "---\r\n"), pair.supplement)
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.decode(
                OpenNoteMarkdown.render(id, 7, "old", "old note.v1 body"), pair.supplement)
        }
    }

    @Test fun tamperedSidecarUnknownFieldsUnsupportedVersionsAndDuplicateKeysFailClosed() {
        val pair = S01LegacyNoteContinuityCodec.encode(legacy())
        val original = pair.supplement
        fun cannotDecode(supplement: String) = assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.decode(pair.markdown, supplement)
        }
        cannotDecode(original.replace("\"roomSchema\":3", "\"roomSchema\":4"))
        cannotDecode(original.replace(S01LegacyNoteContinuityCodec.FORMAT,
            "omniflow.s01-note-continuity.v2"))
        cannotDecode(original.replace("\"roomSchema\":3", "\"roomSchema\":3,\"unknown\":0"))
        cannotDecode(original.replace("\"roomSchema\":3", "\"roomSchema\":3,\"roomSchema\":3"))
        cannotDecode(original.replaceFirst("\"sourceHash\":\"", "\"sourceHash\":\"f"))
        cannotDecode(original.replaceFirst("\"storedBodyHash\":\"", "\"storedBodyHash\":\"f"))
        cannotDecode(original.replace("\"position\":1", "\"position\":1.0"))
        cannotDecode(original.replace("\"fromKind\":\"web\"", "\"fromKind\":\"missing\""))
        cannotDecode("{" + "x".repeat(512 * 1024) + "}")
        cannotDecode(original.dropLast(1))
    }

    @Test fun duplicateRelationsSourcesAndInvalidUnicodeCannotProduceLosslessClaim() {
        val original = legacy()
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(sources = original.sources + original.sources[0]))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(incoming = listOf(inbound, inbound)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(tags = original.tags.map { it.copy(position = 0) }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(body = "broken\uD800"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(title = "  "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(tags = original.tags.map {
                if (it.position == 1) it.copy(name = "  向量  ") else it
            }))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteContinuityCodec.encode(original.copy(outgoing = listOf(outbound.copy(toDeletedAt = 10))))
        }
    }
}
