package dev.omniflow.omniflow.content

/**
 * Read-only S02 preflight. This does not open Room, SAF, or claim consistency
 * from a Flutter list/get walk. The B05 owner must eventually supply pages from
 * ONE verified transactionally frozen snapshot and provenance for its watermark.
 */
internal data class S02SnapshotEvidence(
    val snapshotId: String,
    val sourceWatermark: String,
    val expectedEligibleCount: Int,
    val transactionallyFrozen: Boolean,
    // Current B05 Room schema; fail closed on unknown future changes.
    val sourceSchemaVersion: Int = 3
)

internal data class S02SnapshotPage(
    val snapshotId: String,
    val sourceWatermark: String,
    val pageIndex: Int,
    val isLast: Boolean,
    val records: List<S02OpenRecord>
)

internal data class S02CandidateFile(
    val logicalPath: String,
    val fullSha256: String,
    val byteLength: Int,
    // Null for legacy v1 candidates. Only the complete v2 audit can supply this.
    val fullSourceFingerprint: String? = null
)

/**
 * Candidate hash/path means serialized bytes were computed in memory only.
 * No file is staged, reopened, persisted, or activated by this audit.
 */
internal data class S02AuditReport(
    val sourceCount: Int,
    val capturedCount: Int,
    val eligibleCount: Int,
    val coverageCounts: Map<String, Int>,
    val excerptStatusCounts: Map<String, Int>,
    val relationCount: Int,
    val attachmentCount: Int,
    val tombstoneCount: Int,
    val relationCycleCount: Int,
    val proposedFiles: List<S02CandidateFile>,
    val partial: Boolean,
    val reasons: List<String>
)

internal object S02SnapshotAudit {
    fun inspect(
        evidence: S02SnapshotEvidence,
        pages: List<S02SnapshotPage>,
        // B05/S01 integration provides independently resolved references.
        knownExternalIds: Set<String> = emptySet(),
        // containsKey(id) distinguishes known-deleted (null) from not scanned.
        sourceRecords: Map<String, ContentRecord?> = emptyMap(),
        permissionLostSourceIds: Set<String> = emptySet()
    ): S02AuditReport {
        val reasons = linkedSetOf<String>()
        if (evidence.snapshotId.isBlank() || evidence.sourceWatermark.isBlank() ||
            evidence.expectedEligibleCount < 0 || !evidence.transactionallyFrozen)
            reasons += "SNAPSHOT_NOT_PROVEN"
        if (evidence.sourceSchemaVersion !in setOf(3, 4))
            reasons += "UNSUPPORTED_B05_SCHEMA"
        if (pages.isEmpty()) reasons += "MISSING_PAGES"
        val all = mutableListOf<S02OpenRecord>()
        for ((index, page) in pages.withIndex()) {
            if (page.snapshotId != evidence.snapshotId ||
                page.sourceWatermark != evidence.sourceWatermark ||
                page.pageIndex != index || page.isLast != (index == pages.lastIndex))
                reasons += "PAGINATION_OR_WATERMARK_CONFLICT"
            all += page.records
        }
        if (all.size != evidence.expectedEligibleCount)
            reasons += "SOURCE_COUNT_MISMATCH"
        val unique = linkedMapOf<String, S02OpenRecord>()
        val sourceKeys = mutableMapOf<Pair<String, String>, String>()
        val proposed = mutableListOf<S02CandidateFile>()
        val coverage = mutableMapOf<String, Int>()
        var attachments = 0
        var tombstones = 0
        var relations = 0

        for (record in all) {
            if (unique.putIfAbsent(record.itemId, record) != null)
                reasons += "DUPLICATE_ITEM_ID"
            try {
                S02OpenContentCodec.validate(record)
                val encoded = S02OpenContentCodec.encode(record)
                proposed += S02CandidateFile(record.proposedPath(),
                    ContentContract.sha256(encoded), encoded.toByteArray(Charsets.UTF_8).size)
            } catch (_: Exception) {
                reasons += "INVALID_RECORD_OR_CODEC"
                continue
            }
            val key = record.bodyCoverage.name.lowercase()
            coverage[key] = (coverage[key] ?: 0) + 1
            attachments += record.attachments.size
            if (record.deletedAt != null) tombstones++
            relations += record.relations.size
            for (source in record.sources) {
                val tuple = source.owner to source.sourceKey
                val other = sourceKeys.putIfAbsent(tuple, record.itemId)
                if (other != null && other != record.itemId) reasons += "SOURCE_OWNER_KEY_COLLISION"
            }
        }
        if (unique.size != all.size) reasons += "SOURCE_IDENTITY_NOT_UNIQUE"
        val ids = unique.keys
        val statuses = mutableMapOf<String, Int>()
        for (record in unique.values) {
            for (edge in record.relations) {
                if (edge.toItemId !in ids && edge.toItemId !in knownExternalIds)
                    reasons += "RELATION_ENDPOINT_UNRESOLVED"
            }
            val anchor = record.anchor ?: continue
            val state = when {
                anchor.sourceItemId in permissionLostSourceIds -> "permission_lost"
                !sourceRecords.containsKey(anchor.sourceItemId) -> {
                    reasons += "EXCERPT_SOURCE_LOOKUP_UNPROVEN"
                    "unverified"
                }
                record.relations.none {
                    it.relationType == "excerpt_of" && it.toItemId == anchor.sourceItemId
                } -> "orphan"
                else -> anchor.status(sourceRecords[anchor.sourceItemId]).name.lowercase()
            }
            statuses[state] = (statuses[state] ?: 0) + 1
        }
        // Cycles are retained intact. A graph cycle is reported, not "fixed" by
        // deleting one of its edges. B10 decides whether a cycle is acceptable.
        // Bounded-stack DFS: a long chain of article citations must not
        // overflow the JVM stack while auditing a perfectly valid snapshot.
        data class Frame(val id: String, val links: Iterator<String>)
        val state = mutableMapOf<String, Int>() // 1=active, 2=complete
        val stack = ArrayDeque<Frame>()
        var cycles = 0
        for (id in unique.keys) {
            if (state[id] != null) continue
            state[id] = 1
            stack.addLast(Frame(id, unique[id]!!.relations.map { it.toItemId }
                .filter { it in unique }.iterator()))
            while (stack.isNotEmpty()) {
                val frame = stack.last()
                if (!frame.links.hasNext()) {
                    state[frame.id] = 2
                    stack.removeLast()
                    continue
                }
                val child = frame.links.next()
                when (state[child]) {
                    1 -> cycles++
                    2 -> Unit
                    else -> {
                        state[child] = 1
                        stack.addLast(Frame(child, unique[child]!!.relations
                            .map { it.toItemId }.filter { it in unique }.iterator()))
                    }
                }
            }
        }
        return S02AuditReport(
            evidence.expectedEligibleCount,
            all.size,
            unique.size,
            coverage.toSortedMap(),
            statuses.toSortedMap(),
            relations,
            attachments,
            tombstones,
            cycles,
            proposed,
            reasons.isNotEmpty(),
            reasons.toList()
        )
    }
}
