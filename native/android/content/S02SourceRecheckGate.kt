package dev.omniflow.omniflow.content

/**
 * S02 B1 domain-only re-capture guard, intended for B10 to call after any
 * staging/readback and before requesting observed-head publication.
 *
 * The pages/evidence must come from a fresh S02LegacyRoomSnapshot.capture()
 * over the existing B05 Room DB. This guard verifies that the COMPLETE
 * transaction fingerprint has not changed, including incoming edges, source
 * links and referenced original-text status. It does NOT freeze future Room
 * writes, certify the SAF Provider, or activate file_primary.
 */
internal data class S02SourceRecheck(
    val sourceId: String,
    val sourceRevision: Long,
    val sourceHash: String,
    val snapshotWatermark: String,
    val sourceMatchedAtCapture: Boolean = true,
    val oldWriterFrozen: Boolean = false,
    val authorityActivated: Boolean = false
)

internal object S02SourceRecheckGate {
    fun verify(
        request: S02StorageStageRequest,
        freshEvidence: S02SnapshotEvidence,
        freshAudit: S02AuditReport,
        freshPages: List<S02CompleteSnapshotPage>
    ): S02SourceRecheck {
        if (freshAudit.partial || freshEvidence.sourceSchemaVersion !in setOf(3, 4) ||
            !freshEvidence.transactionallyFrozen ||
            freshEvidence.expectedEligibleCount <= 0 ||
            freshAudit.sourceCount != freshEvidence.expectedEligibleCount ||
            freshAudit.capturedCount != freshEvidence.expectedEligibleCount ||
            freshAudit.proposedFiles.size != freshAudit.eligibleCount)
            throw S02Rejected("S02_RECAPTURE_PARTIAL")

        val records = mutableListOf<S02CompleteRecord>()
        for ((i, page) in freshPages.withIndex()) {
            if (page.snapshotId != freshEvidence.snapshotId ||
                page.sourceWatermark != freshEvidence.sourceWatermark ||
                page.pageIndex != i ||
                page.isLast != (i == freshPages.lastIndex))
                throw S02Rejected("S02_RECAPTURE_PAGINATION")
            records += page.records
        }
        if (records.size != freshEvidence.expectedEligibleCount ||
            records.map { it.content.itemId }.toSet().size != records.size)
            throw S02Rejected("S02_RECAPTURE_PAGINATION")

        // Conservative by design: even an unrelated source-record edit
        // changes the full-library watermark and forces a fresh plan.
        if (freshEvidence.snapshotId != request.sourceSnapshotId ||
            freshEvidence.sourceWatermark != request.sourceSnapshotWatermark)
            throw S02Rejected("S02_SOURCE_CHANGED")

        val fresh = records.singleOrNull { it.content.itemId == request.nativeId }
            ?: throw S02Rejected("S02_RECAPTURE_SOURCE_MISSING")
        S02StorageHandoff.requireUnchangedSource(request, fresh)
        val nowBytes = S02CompleteRecordCodec.encode(fresh)
        if (fresh.content.deletedAt != null ||
            freshAudit.proposedFiles.count {
                it.logicalPath == request.destinationLogicalPath &&
                    it.fullSha256 == request.expectedFileSha256 &&
                    it.byteLength == request.expectedByteLength &&
                    it.fullSourceFingerprint == request.sourceHash
            } != 1 ||
            ContentContract.sha256(nowBytes) != request.expectedFileSha256 ||
            nowBytes != request.payloadUtf8)
            throw S02Rejected("S02_SOURCE_CHANGED")

        return S02SourceRecheck(request.nativeId,
            request.sourceRevision, request.sourceHash,
            request.sourceSnapshotWatermark)
    }
}
