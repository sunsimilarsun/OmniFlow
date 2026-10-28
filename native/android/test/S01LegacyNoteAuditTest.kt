package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test

/** Sources only until the consolidated Android/JUnit verification round. */
class S01LegacyNoteAuditTest {
    private val first = "550e8400-e29b-41d4-a716-446655440000"
    private val second = "550e8400-e29b-41d4-a716-446655440001"
    private val text = "中文\r\nemoji 🤖\n--- not YAML ---"
    private val edge = S01LegacyNoteAudit.Edge(second, first, "derived_from",
        "web", "note", null, null)

    private fun note(id: String = first) = S01LegacyNoteAudit.Note(
        id = id, revision = 3, title = "课程笔记", body = text,
        bodyFormat = "markdown", bodyState = "user_authored", bodyCoverage = "full",
        originUrl = null, sourceLabel = "导入", storedBodyHash = ContentContract.sha256(text),
        createdAt = 12, updatedAt = 17, readAt = 16, favorite = true,
        inboxPending = false, archivedAt = 17, deletedAt = null,
        tags = listOf(
            S01LegacyNoteAudit.Tag("tag-2", "空间向量", "空间向量", 1),
            S01LegacyNoteAudit.Tag("tag-1", "函数", "函数", 0)
        ),
        sources = listOf(S01LegacyNoteAudit.Source("rss", "原始/键🔑", 15, "rev:2", null)),
        incoming = listOf(edge), outgoing = emptyList()
    )

    @Test fun archivedNoteAndIncomingEdgeAreAuditedWithoutBodyExport() {
        val saved = note()
        val report = S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(
            3, 42, listOf(saved), 1))
        assertEquals(1, report.sourceCount)
        assertEquals(1, report.eligibleCount)
        assertEquals(1, report.relationCount)
        assertEquals(0, report.stagedCount)
        assertEquals("legacy_authority", report.entries.single().state)
        assertEquals(1, report.entries.single().incomingCount)
        assertEquals(1, report.entries.single().sourceLinkCount)
        assertFalse(report.entries.single().sourceHash.orEmpty().contains(text))
        assertFalse(report.entries.single().sourceHash.orEmpty().contains("原始/键"))
    }

    @Test fun fingerprintDoesNotDependOnQueryRowOrdering() {
        val a = note()
        val b = a.copy(tags = a.tags.reversed(),
            sources = a.sources.reversed(), incoming = a.incoming.reversed())
        assertEquals(S01LegacyNoteAudit.sourceFingerprint(a),
            S01LegacyNoteAudit.sourceFingerprint(b))
    }

    @Test fun sameRevisionAndBodyCanStillChangeIncomingRelations() {
        val before = S01LegacyNoteAudit.inspect(note().copy(incoming = emptyList()))
        val after = S01LegacyNoteAudit.inspect(note())
        assertEquals(before.revision, after.revision)
        assertEquals(before.storedBodyHash, after.storedBodyHash)
        assertFalse(S01LegacyNoteAudit.isSameSource(before, after))
        assertTrue(S01LegacyNoteAudit.isSameSource(after, S01LegacyNoteAudit.inspect(note())))
    }

    @Test fun corruptedBodyAndDuplicateTagOrderBecomeConflicts() {
        val original = note()
        assertEquals("BODY_HASH_MISMATCH", S01LegacyNoteAudit.inspect(
            original.copy(body = original.body + "外部改动")).errorCode)
        assertEquals("TAG_INTEGRITY", S01LegacyNoteAudit.inspect(
            original.copy(tags = original.tags.map { it.copy(position = 0) })).errorCode)
    }

    @Test fun tombstoneIsKeptForAuditNotActivated() {
        val deleted = note().copy(deletedAt = 19, incoming = emptyList(), tags = emptyList(),
            sources = emptyList())
        val report = S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(3, 99,
            listOf(deleted), 0))
        assertEquals("tombstoned", report.entries.single().state)
        assertEquals(1, report.tombstoneCount)
        assertEquals(1, report.skippedCount)
        assertEquals(0, report.eligibleCount)
        assertEquals(0, report.activatedCount)
    }

    @Test fun malformedOrDeletedRelationEndpointFailsClosed() {
        val broken = note().copy(incoming = listOf(edge.copy(fromDeletedAt = 24)))
        assertEquals("RELATION_INTEGRITY", S01LegacyNoteAudit.inspect(broken).errorCode)
        val missing = note().copy(incoming = listOf(edge.copy(fromKind = "missing")))
        assertEquals("RELATION_INTEGRITY", S01LegacyNoteAudit.inspect(missing).errorCode)
    }

    @Test fun snapshotRejectsUnsupportedSchemaAndDuplicateIdentity() {
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(5, 10, listOf(note()), 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(3, 10,
                listOf(note(), note().copy(revision = 4)), 2))
        }
    }
}
