package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Source-only regression suite; Android/JUnit/SAF tests await central acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01LegacyNoteBatchReconciliationTest {
    private val a = "550e8400-e29b-41d4-a716-446655440000"
    private val b = "550e8400-e29b-41d4-a716-446655440001"
    private val c = "550e8400-e29b-41d4-a716-446655440002"

    private fun note(id: String, deleted: Boolean = false) =
        S01LegacyNoteAudit.Note(id, 1, "高考笔记", "正弦函数\r\n🧩", "markdown",
            "user_authored", "full", null, "", ContentContract.sha256("正弦函数\r\n🧩"),
            1, 2, null, false, true, null, if (deleted) 3 else null,
            emptyList(), emptyList(), emptyList(), emptyList())

    private fun snapshot(vararg notes: S01LegacyNoteAudit.Note, time: Long = 20) =
        S01LegacyNoteAudit.Snapshot(3, time, notes.toList(), 0)

    @Test fun completeObservedMarkdownIsStillOnlyPartialWithoutSidecarAndWriterFreeze() {
        val original = note(a)
        val bundle = S01LegacyNoteContinuityCodec.encode(original)
        val receipt = mapOf<String, Any?>(
            "protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "b05", "nativeId" to a, "sourceRevision" to 1L,
            "sourceHash" to bundle.sourceHash, "destinationLogicalPath" to "Notes/note-$a.md",
            "destinationHash" to bundle.markdownSha256, "fileFormatVersion" to "note.v2",
            "authorityState" to "staged", "checkedAt" to 25L,
            "lastErrorCode" to null, "headSha256" to "b".repeat(64),
            "generation" to 1L, "sourceRevisionChecked" to false,
            "authorityActivated" to false, "providerCasGuaranteed" to false,
            "pendingRecovery" to false, "fileObservationMatchesHead" to true,
            "stableObservedSha256" to bundle.markdownSha256,
            "state" to "observed_bytes", "content" to bundle.markdown.toByteArray(Charsets.UTF_8)
        )
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(original, time = 21), listOf(bundle), mapOf(a to receipt))
        assertEquals(1, report.stagedCount)
        assertEquals(1, report.markdownObservedCount)
        assertEquals(0, report.blockedCount)
        assertEquals("legacy_authority", report.authorityState)
        assertFalse(report.canClaimFullMigration)
        assertFalse(report.canClaimFilePrimary)
        assertEquals("MARKDOWN_OBSERVED_COMPANION_REQUIRED", report.entries.single().code)
    }

    @Test fun sameRevisionIncomingEdgeDriftInvalidatesOldSource() {
        val original = note(a)
        val newEdge = S01LegacyNoteAudit.Edge(b, a, "derived_from", "web", "note", null, null)
        val latest = original.copy(incoming = listOf(newEdge))
        val bundle = S01LegacyNoteContinuityCodec.encode(original)
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), S01LegacyNoteAudit.Snapshot(3, 21, listOf(latest), 1),
            listOf(bundle), emptyMap())
        assertEquals(1, report.changedSourceCount)
        assertEquals("SOURCE_CHANGED", report.entries.single().code)
    }

    @Test fun sourceGrowthEvenWithMatchingOriginalRowsBlocksFullCoverage() {
        val original = note(a)
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(original, note(b), time = 21), emptyList(), emptyMap())
        assertEquals(1, report.sourceCount)
        assertEquals(2, report.observedSourceCount)
        assertEquals(1, report.newSourceCount)
        assertEquals(1, report.blockedCount)
        assertEquals("NEW_SOURCE_SINCE_SNAPSHOT", report.entries.last().code)
    }

    @Test fun deletedOriginalsKeepTombstoneButDoNotBecomeActiveNotes() {
        val deleted = note(a, deleted = true)
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(deleted, note(b)), snapshot(deleted, note(b), time = 21),
            emptyList(), emptyMap())
        assertEquals(1, report.tombstoneCount)
        assertEquals(1, report.eligibleCount)
        assertEquals("TOMBSTONED", report.entries.first().code)
        assertEquals("CANDIDATE_MISSING", report.entries.last().code)
    }

    @Test fun previouslyDeletedNoteMustNotHideAnUnexpectedFileReceipt() {
        val deleted = note(a, deleted = true)
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(deleted), snapshot(deleted, time = 21), emptyList(),
            mapOf(a to emptyMap()))
        assertEquals("TOMBSTONE_CANDIDATE_CONFLICT", report.entries.single().code)
        assertEquals(1, report.blockedCount)
        assertEquals(1, report.tombstoneCount)
    }

    @Test fun invalidAndDuplicatedCandidateOrOrphanReceiptFailClosed() {
        val original = note(a)
        val candidate = S01LegacyNoteContinuityCodec.encode(original)
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteBatchReconciliation.inspect(
                snapshot(original), snapshot(original, time = 21),
                listOf(candidate, candidate), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteBatchReconciliation.inspect(
                snapshot(original), snapshot(original, time = 21),
                listOf(candidate.copy(itemId = b)), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteBatchReconciliation.inspect(
                snapshot(original), snapshot(original, time = 21),
                emptyList(), mapOf(c to emptyMap()))
        }
    }

    @Test fun invalidBundleAndPermissionLossRemainPerRecordBlocked() {
        val original = note(a)
        val candidate = S01LegacyNoteContinuityCodec.encode(original)
        val invalid = candidate.copy(sourceHash = "a".repeat(64))
        val failed = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(original, time = 21), listOf(invalid), emptyMap())
        assertEquals("INVALID_BUNDLE", failed.entries.single().code)
        assertEquals(1, failed.blockedCount)
        val deniedReceipt = mapOf<String, Any?>(
            "protocolVersion" to 1, "protocolFormat" to "omniflow.workspace-port.v1",
            "module" to "b05", "nativeId" to a, "sourceRevision" to 1L,
            "sourceHash" to candidate.sourceHash, "destinationLogicalPath" to "Notes/note-$a.md",
            "destinationHash" to null, "fileFormatVersion" to "note.v2",
            "authorityState" to "permission_lost", "checkedAt" to 24L,
            "lastErrorCode" to "PERMISSION_REVOKED", "headSha256" to null,
            "generation" to null, "sourceRevisionChecked" to false,
            "authorityActivated" to false, "providerCasGuaranteed" to false
        )
        val denied = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(original, time = 21),
            listOf(candidate), mapOf(a to deniedReceipt))
        assertEquals("PERMISSION_LOST", denied.entries.single().code)
        assertEquals("PERMISSION_REVOKED", denied.entries.single().providerError)
        assertEquals(1, denied.blockedCount)
    }

    @Test fun brokenOriginalBodyAndRemovalBetweenSnapshotsBlockBothMigrationAndSummary() {
        val original = note(a)
        val damaged = original.copy(body = "另一段正文")
        val invalid = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(damaged), snapshot(damaged, time = 21), emptyList(), emptyMap())
        assertEquals("SOURCE_INVALID", invalid.entries.single().code)
        assertEquals(1, invalid.changedSourceCount)
        val removed = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(time = 21), emptyList(), emptyMap())
        assertEquals("SOURCE_MISSING", removed.entries.single().code)
        assertEquals(1, removed.changedSourceCount)
    }

    @Test fun sourceFingerprintKeepsRawSourceSecretsOutOfStatusProjection() {
        val original = note(a).copy(
            sources = listOf(S01LegacyNoteAudit.Source("rss", "token=very-private", 2,
                null, "https://private.example?secret=1")))
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(original), snapshot(original, time = 21), emptyList(), emptyMap())
        assertEquals(1, report.unresolvedLegacyNotes)
        val safeSummary = report.summary().toString()
        assertFalse(safeSummary.contains("token=very-private"))
        assertFalse(safeSummary.contains("private.example"))
        assertFalse(safeSummary.contains("正弦函数"))
        assertEquals("legacy_authority", report.summary()["authorityState"])
        assertEquals(false, report.summary()["canClaimFilePrimary"])
    }

    @Test fun emptySnapshotNeverClaimsAuthorityAndContainsNoPrivateNoteText() {
        val report = S01LegacyNoteBatchReconciliation.inspect(
            snapshot(), snapshot(time = 21), emptyList(), emptyMap())
        assertEquals(0, report.sourceCount)
        assertEquals(0, report.entries.size)
        assertEquals(0, report.eligibleCount)
        assertFalse(report.canClaimFullMigration)
        assertFalse(report.canClaimFilePrimary)
    }
}
