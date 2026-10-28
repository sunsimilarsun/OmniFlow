package dev.omniflow.omniflow.content

/**
 * Read-only, redacted coverage of one B05 NOTE migration attempt.
 *
 * This is not a third note store, a command journal or an authority state machine.
 * Both snapshots MUST have come from S01LegacyNoteRoomSnapshot.capture (one
 * consistent transaction each); the second snapshot only detects drift observed
 * at the time of that read. A future SAF operation requires another live check.
 * No body, sourceKey, URL, tag name, provider locator or raw file bytes are
 * included in this report, which can be shown to S09/B10 as *partial* evidence.
 */
internal object S01LegacyNoteBatchReconciliation {
    data class Item(
        val itemId: String, val sourceRevision: Long,
        val sourceHash: String?, val code: String,
        val providerError: String? = null
    )

    data class Report(
        val original: S01LegacyNoteStagingPreflight.SnapshotWatermark,
        val observed: S01LegacyNoteStagingPreflight.SnapshotWatermark,
        val sourceCount: Int, val observedSourceCount: Int,
        val eligibleCount: Int, val tombstoneCount: Int,
        val candidateCount: Int, val stagedCount: Int,
        val markdownObservedCount: Int, val changedSourceCount: Int,
        val newSourceCount: Int, val blockedCount: Int,
        val entries: List<Item>
    ) {
        val authorityState: String get() = "legacy_authority"
        /** No durable S00 two-artifact receipt, old-writer freeze or G3 evidence. */
        val canClaimFullMigration: Boolean get() = false
        val canClaimFilePrimary: Boolean get() = false
        /** All still-live eligible B05 notes still require a durable paired-artifact
         * receipt plus writer freeze, even when their Markdown was observed. */
        val unresolvedLegacyNotes: Int get() = eligibleCount

        /** Safe aggregate for S09. Do not expose sourceKeys, URLs, raw payloads,
         * provider locators or untrusted exception messages via a status tile. */
        fun summary(): Map<String, Any?> = mapOf(
            "module" to "b05.note", "authorityState" to authorityState,
            "sourceCount" to sourceCount,
            "observedSourceCount" to observedSourceCount,
            "eligibleCount" to eligibleCount, "tombstoneCount" to tombstoneCount,
            "candidateCount" to candidateCount, "stagedCount" to stagedCount,
            "markdownObservedCount" to markdownObservedCount,
            "changedSourceCount" to changedSourceCount,
            "newSourceCount" to newSourceCount,
            "blockedCount" to blockedCount,
            "unresolvedLegacyNotes" to unresolvedLegacyNotes,
            "canClaimFullMigration" to false, "canClaimFilePrimary" to false,
            "baselineAuditSha256" to original.auditManifestSha256,
            "observedAuditSha256" to observed.auditManifestSha256
        )
    }

    fun inspect(
        baseline: S01LegacyNoteAudit.Snapshot,
        latest: S01LegacyNoteAudit.Snapshot,
        candidates: List<S01LegacyNoteContinuityCodec.Bundle>,
        observedReceipts: Map<String, Map<String, Any?>>
    ): Report {
        val sourceAudit = S01LegacyNoteAudit.audit(baseline)
        val latestAudit = S01LegacyNoteAudit.audit(latest)
        // An incomplete snapshot must never be turned into a successful batch.
        val baselineItems = baseline.notes.associateBy { it.id }
        val latestItems = latest.notes.associateBy { it.id }
        val candidateItems = candidates.associateBy { it.itemId }
        require(candidateItems.size == candidates.size) { "DUPLICATE_MIGRATION_CANDIDATE" }
        require(candidateItems.keys.all { it in baselineItems }) { "ORPHAN_MIGRATION_CANDIDATE" }
        require(observedReceipts.keys.all { it in baselineItems }) { "ORPHAN_MIGRATION_RECEIPT" }
        val latestAudits = latestAudit.entries.associateBy { it.id }
        val initialAudits = sourceAudit.entries.associateBy { it.id }

        val rows = baselineItems.values.map { before ->
            val entry = initialAudits.getValue(before.id)
            val now = latestItems[before.id]
            val nowEntry = latestAudits[before.id]
            val code: String
            var error: String? = null
            when {
                entry.state == "conflict" -> code = "SOURCE_INVALID"
                now == null || nowEntry == null -> code = "SOURCE_MISSING"
                nowEntry.state == "conflict" -> code = "SOURCE_INVALID"
                nowEntry.state != entry.state || entry.sourceHash == null ||
                    entry.sourceHash != nowEntry.sourceHash ||
                    before.revision != now.revision -> code = "SOURCE_CHANGED"
                entry.state == "tombstoned" &&
                    (candidateItems.containsKey(before.id) || observedReceipts.containsKey(before.id)) ->
                    code = "TOMBSTONE_CANDIDATE_CONFLICT"
                entry.state == "tombstoned" -> code = "TOMBSTONED"
                candidateItems[before.id] == null -> code = "CANDIDATE_MISSING"
                else -> {
                    val verdict = S01WorkspaceReceiptVerifier.evaluate(
                        candidateItems.getValue(before.id), now,
                        observedReceipts[before.id])
                    code = verdict.code.name
                    error = verdict.providerError
                }
            }
            Item(before.id, before.revision, entry.sourceHash, code, error)
        }.toMutableList()

        // New notes written since the source transaction also prohibit a
        // falsely complete whole-database migration, even when every old row
        // has an otherwise valid observed Markdown head.
        for (newId in latestItems.keys - baselineItems.keys) {
            val current = latestAudits.getValue(newId)
            rows += Item(newId, current.revision, current.sourceHash,
                "NEW_SOURCE_SINCE_SNAPSHOT")
        }
        rows.sortBy { it.itemId }
        val changedCodes = setOf("SOURCE_MISSING", "SOURCE_CHANGED", "SOURCE_INVALID")
        val stagedCodes = setOf("STAGED_NOT_READBACK", "MARKDOWN_OBSERVED_COMPANION_REQUIRED")
        val safePendingCodes = setOf("NO_RECEIPT", "NOT_STAGED", "CANDIDATE_MISSING", "TOMBSTONED")
        return Report(
            S01LegacyNoteStagingPreflight.watermark(sourceAudit),
            S01LegacyNoteStagingPreflight.watermark(latestAudit),
            sourceAudit.sourceCount, latestAudit.sourceCount,
            sourceAudit.eligibleCount, sourceAudit.tombstoneCount,
            candidates.size,
            rows.count { it.code in stagedCodes },
            rows.count { it.code == "MARKDOWN_OBSERVED_COMPANION_REQUIRED" },
            rows.count { it.code in changedCodes },
            rows.count { it.code == "NEW_SOURCE_SINCE_SNAPSHOT" },
            rows.count { it.code !in safePendingCodes && it.code !in stagedCodes },
            rows.toList()
        )
    }
}
