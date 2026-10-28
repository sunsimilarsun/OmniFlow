package dev.omniflow.omniflow.content

/**
 * Pure, bounded classification used by the existing S00 SAF writer.
 * Orphan means "not referenced by a verified observed head"; it does NOT
 * mean obsolete, safe to delete, nor that the legacy business source changed.
 */
internal object WorkspaceOrphanRecovery {
    private val stagePattern = Regex("data-r([1-9][0-9]*)-([0-9a-f]{64})\\.blob")
    private val sha = Regex("[0-9a-f]{64}")

    data class Stage(
        val segment: Int, val name: String, val documentId: String
    )
    enum class Kind {
        REFERENCED, UNCOMMITTED, POSSIBLE_FORK, INVALID_NAME,
        WRONG_SEGMENT, MISSING_SOURCE, UNVERIFIED
    }
    data class Observation(
        val segment: Int, val name: String, val documentId: String,
        val revision: Long?, val expectedSha256: String?,
        val kind: Kind,
        val actions: List<String>
    ) {
        fun wire(): Map<String, Any?> = mapOf(
            "segment" to segment, "name" to name,
            "revision" to revision, "expectedSha256" to expectedSha256,
            "state" to kind.name.lowercase(java.util.Locale.ROOT),
            "allowedActions" to actions,
            "authority" to "none"
        )
    }

    fun stageRevision(name: String): Long? =
        stagePattern.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()
    fun stageHash(name: String): String? =
        stagePattern.matchEntire(name)?.groupValues?.get(2)

    /**
     * A stage record is never trusted just because its filename is valid:
     * the byte read-back is mandatory before retry/adoption or copying.
     */
    fun classify(
        target: WorkspaceFileLedger.Target,
        stages: List<Stage>,
        heads: List<WorkspaceFileLedger.Head>,
        pending: Boolean
    ): List<Observation> {
        target.validate()
        require(stages.size <= 2000 * 16) { "RECOVERY_SCAN_LIMIT" }
        val references = heads.map { WorkspaceHistorySegments.segment(it.entry.generation) to
            it.entry.stageName }.toSet()
        val byRevision = stages.groupBy { it.segment to stageRevision(it.name) }
        val seen = mutableSetOf<Pair<Int, String>>()
        return stages.sortedWith(compareBy<Stage> { it.segment }.thenBy { it.name })
            .map { stage ->
                val id = stage.segment to stage.name
                val revision = stageRevision(stage.name)
                val digest = stageHash(stage.name)
                val dup = !seen.add(id) ||
                    (revision != null &&
                        (byRevision[stage.segment to revision]?.size ?: 0) > 1)
                val kind = when {
                    revision == null || digest == null || !sha.matches(digest) ->
                        Kind.INVALID_NAME
                    stage.segment !in 0..WorkspaceHistorySegments.MAX_SEGMENTS ->
                        Kind.WRONG_SEGMENT
                    references.contains(id) -> Kind.REFERENCED
                    dup -> Kind.POSSIBLE_FORK
                    heads.isNotEmpty() &&
                        revision <= heads.maxOf { it.entry.sourceRevision } ->
                        Kind.UNCOMMITTED
                    else -> Kind.UNVERIFIED
                }
                Observation(
                    stage.segment, stage.name, stage.documentId, revision,
                    digest, kind,
                    when (kind) {
                        Kind.REFERENCED -> listOf("inspect")
                        Kind.INVALID_NAME, Kind.WRONG_SEGMENT ->
                            listOf("inspect", "preserve_copy")
                        Kind.POSSIBLE_FORK, Kind.UNCOMMITTED ->
                            listOf("inspect", "preserve_copy")
                        Kind.MISSING_SOURCE, Kind.UNVERIFIED ->
                            listOf("inspect", "preserve_copy",
                                if (pending) "retry_after_source_recheck"
                                else "review_new_stage")
                    }
                )
            }
    }

    /** No irreversible operations are currently authorized. */
    fun validateCopyRequest(
        name: String, expectedSha256: String, confirmed: Boolean
    ) {
        require(confirmed) { "CONFIRMATION_REQUIRED" }
        require(name.length in 1..120 &&
            !name.startsWith(".") && !name.contains("/") &&
            !name.contains("\\") && !name.contains("..") &&
            sha.matches(expectedSha256)) { "INVALID_RECOVERY_REQUEST" }
    }

    fun preservedName(sha256: String): String {
        require(sha.matches(sha256)) { "INVALID_CONTENT_HASH" }
        return "preserved-" + sha256 + ".blob"
    }

    /** Conflict remains visible after a byte-for-byte preservation copy. */
    fun preservationReceipt(
        target: WorkspaceFileLedger.Target, copyHash: String,
        originalName: String, unchanged: Boolean
    ): Map<String, Any?> {
        target.validate()
        require(sha.matches(copyHash) && originalName.length in 1..120) {
            "INVALID_RECOVERY_RECEIPT"
        }
        return mapOf(
            "state" to "preserved_copy",
            "module" to target.module,
            "nativeId" to target.nativeId,
            "logicalPath" to target.logicalPath,
            "copiedSha256" to copyHash,
            "originalName" to originalName,
            "unchanged" to unchanged,
            "originalPreserved" to true,
            "oldBusinessDataPreserved" to true,
            "conflictResolved" to false,
            "authorityState" to "legacy_authority",
            "providerCasGuaranteed" to false
        )
    }
}
