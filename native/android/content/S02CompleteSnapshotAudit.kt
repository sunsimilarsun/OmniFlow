package dev.omniflow.omniflow.content

/**
 * v2-only supplementary relation-closure audit; delegates base pagination,
 * source collision, coverage, B10 anchor and cycle detection to the existing
 * S02SnapshotAudit. Does not introduce another snapshot reader or store.
 */
internal data class S02CompleteSnapshotPage(
    val snapshotId: String,
    val sourceWatermark: String,
    val pageIndex: Int,
    val isLast: Boolean,
    val records: List<S02CompleteRecord>
)

internal object S02CompleteSnapshotAudit {
    fun inspect(
        evidence: S02SnapshotEvidence,
        pages: List<S02CompleteSnapshotPage>,
        knownExternalIds: Set<String> = emptySet(),
        sourceRecords: Map<String, ContentRecord?> = emptyMap(),
        permissionLostSourceIds: Set<String> = emptySet()
    ): S02AuditReport {
        val base = S02SnapshotAudit.inspect(
            evidence,
            pages.map { page ->
                S02SnapshotPage(page.snapshotId, page.sourceWatermark,
                    page.pageIndex, page.isLast, page.records.map { it.content })
            },
            knownExternalIds,
            sourceRecords,
            permissionLostSourceIds
        )
        val errors = base.reasons.toMutableSet()
        val complete = linkedMapOf<String, S02CompleteRecord>()
        val proposed = mutableListOf<S02CandidateFile>()
        for (page in pages) {
            for (record in page.records) {
                try {
                    S02CompleteRecordCodec.validate(record)
                    if (complete.putIfAbsent(record.content.itemId, record) != null)
                        errors += "DUPLICATE_COMPLETE_RECORD"
                    val json = S02CompleteRecordCodec.encode(record)
                    proposed += S02CandidateFile(record.content.proposedPath(),
                        ContentContract.sha256(json),
                        json.toByteArray(Charsets.UTF_8).size,
                        record.sourceFingerprint)
                } catch (_: Exception) {
                    errors += "S02_V2_RECORD_INVALID"
                }
            }
        }
        for ((id, item) in complete) {
            val c = item.content
            // Every incident edge between two records in this same complete
            // snapshot must be present in BOTH the incoming/outgoing views.
            for (outgoing in c.relations) {
                val target = complete[outgoing.toItemId]
                if (target != null) {
                    if (target.incomingRelations.none { it.fromItemId == id &&
                            it.relationType == outgoing.relationType })
                        errors += "S02_INCOMING_CLOSURE_MISSING"
                } else if (outgoing.toItemId !in knownExternalIds) {
                    errors += "S02_OUTGOING_ENDPOINT_UNPROVEN"
                }
            }
            for (incoming in item.incomingRelations) {
                val origin = complete[incoming.fromItemId]
                if (origin != null) {
                    if (origin.content.relations.none { it.toItemId == id &&
                            it.relationType == incoming.relationType })
                        errors += "S02_OUTGOING_CLOSURE_MISSING"
                } else if (incoming.fromItemId !in knownExternalIds) {
                    errors += "S02_INCOMING_ENDPOINT_UNPROVEN"
                }
            }
        }
        if (proposed.size != pages.sumOf { it.records.size })
            errors += "S02_V2_FILE_COVERAGE_INCOMPLETE"
        return base.copy(
            proposedFiles = proposed,
            partial = errors.isNotEmpty(),
            reasons = errors.toList()
        )
    }
}
