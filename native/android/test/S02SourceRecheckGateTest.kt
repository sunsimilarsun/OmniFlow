package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pure B1 re-capture gate fixtures. No Room/SAF runs in these tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class S02SourceRecheckGateTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val otherId = "550e8400-e29b-41d4-a716-446655440001"

    private fun reject(code: String, operation: () -> Any?) {
        try { operation(); fail("Expected $code") }
        catch (e: S02Rejected) { assertEquals(code, e.code) }
    }

    private fun record(itemId: String = id): S02CompleteRecord {
        val content = ContentContract.create(itemId, ContentDraft(
            ContentKind.WEB, "全文记录", "保存正文😀",
            BodyState.EXTRACTED, BodyCoverage.FULL,
            "https://example.org/saved"
        ), 10L)
        return S02CompleteRecordCodec.seal(
            S02OpenContentCodec.fromB05(content, emptyList(), emptyList()),
            emptyList(), emptyList()
        )
    }

    private data class Fixture(
        val value: S02CompleteRecord,
        val evidence: S02SnapshotEvidence,
        val audit: S02AuditReport,
        val pages: List<S02CompleteSnapshotPage>,
        val request: S02StorageStageRequest
    )

    private fun fixture(): Fixture {
        val value = record()
        val watermark = ContentContract.sha256("complete stable source")
        val evidence = S02SnapshotEvidence("s02-tx-1", watermark, 1, true, 3)
        val pages = listOf(S02CompleteSnapshotPage("s02-tx-1", watermark,
            0, true, listOf(value)))
        val audit = S02CompleteSnapshotAudit.inspect(evidence, pages)
        assertFalse(audit.partial)
        val req = S02StorageHandoff.stageRequest(value, evidence, audit)
        return Fixture(value, evidence, audit, pages, req)
    }

    @Test fun exactRecaptureCanBeReviewedButDoesNotFreezeOldWriter() {
        val v = fixture()
        val checked = S02SourceRecheckGate.verify(
            v.request, v.evidence, v.audit, v.pages)
        assertEquals(id, checked.sourceId)
        assertEquals(v.request.sourceRevision, checked.sourceRevision)
        assertEquals(v.request.sourceHash, checked.sourceHash)
        assertEquals(v.request.sourceSnapshotWatermark, checked.snapshotWatermark)
        assertTrue(checked.sourceMatchedAtCapture)
        assertFalse(checked.oldWriterFrozen)
        assertFalse(checked.authorityActivated)
    }

    @Test fun unrelatedFullLibraryWatermarkChangeConservativelyInvalidatesPlan() {
        val v = fixture()
        val changedEvidence = v.evidence.copy(
            sourceWatermark = ContentContract.sha256("other record changed"))
        val changedPages = v.pages.map {
            it.copy(sourceWatermark = changedEvidence.sourceWatermark)
        }
        val changedAudit = S02CompleteSnapshotAudit.inspect(changedEvidence, changedPages)
        assertFalse(changedAudit.partial)
        reject("S02_SOURCE_CHANGED") {
            S02SourceRecheckGate.verify(v.request, changedEvidence, changedAudit, changedPages)
        }
    }

    @Test fun sameRevisionIncomingRelationChangeRejectsSourceHash() {
        val v = fixture()
        val changed = S02CompleteRecordCodec.seal(
            v.value.content, emptyList(),
            listOf(S02IncomingRelation(otherId, "references")))
        val pages = v.pages.map { it.copy(records = listOf(changed)) }
        val audit = S02CompleteSnapshotAudit.inspect(v.evidence, pages,
            knownExternalIds = setOf(otherId))
        assertFalse(audit.partial)
        assertEquals(v.request.sourceRevision, changed.content.revision)
        assertNotEquals(v.request.sourceHash, changed.sourceFingerprint)
        reject("S02_SOURCE_CHANGED") {
            S02SourceRecheckGate.verify(v.request, v.evidence, audit, pages)
        }
    }

    @Test fun revokedOrPartialReadRequiresFreshCompleteSnapshot() {
        val v = fixture()
        reject("S02_RECAPTURE_PARTIAL") {
            S02SourceRecheckGate.verify(v.request, v.evidence,
                v.audit.copy(partial = true, reasons = listOf("PERMISSION_LOST")), v.pages)
        }
        reject("S02_RECAPTURE_PARTIAL") {
            S02SourceRecheckGate.verify(v.request,
                v.evidence.copy(sourceSchemaVersion = 5), v.audit, v.pages)
        }
        reject("S02_RECAPTURE_PARTIAL") {
            S02SourceRecheckGate.verify(v.request,
                v.evidence.copy(transactionallyFrozen = false), v.audit, v.pages)
        }
    }

    @Test fun missingPageOrDuplicateRecordCannotPass() {
        val v = fixture()
        reject("S02_RECAPTURE_PAGINATION") {
            S02SourceRecheckGate.verify(v.request, v.evidence,
                v.audit, v.pages.map { it.copy(pageIndex = 1) })
        }
        reject("S02_RECAPTURE_PAGINATION") {
            S02SourceRecheckGate.verify(v.request, v.evidence,
                v.audit, v.pages.map { it.copy(records = listOf(v.value, v.value)) })
        }
        reject("S02_RECAPTURE_PAGINATION") {
            S02SourceRecheckGate.verify(v.request, v.evidence,
                v.audit, emptyList())
        }
    }

    @Test fun sourceReplacedWithAnotherItemFailsEvenIfCountsMatch() {
        val v = fixture()
        val changed = record(otherId)
        val pages = v.pages.map { it.copy(records = listOf(changed)) }
        val audit = S02CompleteSnapshotAudit.inspect(v.evidence, pages)
        assertFalse(audit.partial)
        reject("S02_RECAPTURE_SOURCE_MISSING") {
            S02SourceRecheckGate.verify(v.request, v.evidence, audit, pages)
        }
    }

    @Test fun missingOrForgedCandidateHashCannotPass() {
        val v = fixture()
        reject("S02_SOURCE_CHANGED") {
            S02SourceRecheckGate.verify(v.request, v.evidence,
                v.audit.copy(proposedFiles = listOf(
                    S02CandidateFile(v.request.destinationLogicalPath,
                        ContentContract.sha256("forged"), v.request.expectedByteLength,
                        v.request.sourceHash)
                )), v.pages)
        }
    }
}
