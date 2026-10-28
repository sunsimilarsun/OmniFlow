package dev.omniflow.omniflow.content

/**
 * S00 policy only. Recoverable means a fresh, exact-hash candidate may be
 * PRESERVED AS A SEPARATE COPY after user confirmation; it never authorizes
 * delete, import, marker promotion, legacy writer freeze or authority cutover.
 *
 * Parsing uses the existing WorkspaceFileLedger stage naming convention.
 */
internal object WorkspaceRecoveryPolicy {
    const val MAX_PAGE = 20
    private val stage = Regex("data-r([1-9][0-9]*)-([0-9a-f]{64})\\.blob")
    private val shaPattern = Regex("[0-9a-f]{64}")

    data class Candidate(
        val segment: Int,
        val name: String,
        val revision: Long,
        val declaredSha256: String
    ) {
        val reference: String get() = segment.toString() + ":" + name
    }

    fun candidate(segment: Int, filename: String): Candidate? {
        if (segment !in 1..WorkspaceHistorySegments.MAX_SEGMENTS) return null
        val match = stage.matchEntire(filename) ?: return null
        val revision = match.groupValues[1].toLongOrNull() ?: return null
        if (revision < 1L) return null
        return Candidate(segment, filename, revision, match.groupValues[2])
    }

    fun fingerprint(headSha256: String?, allReferences: List<String>): String {
        if (headSha256 != null) require(shaPattern.matches(headSha256)) {
            "RECOVERY_BAD_HEAD_HASH"
        }
        require(allReferences.size <=
            WorkspaceHistorySegments.MAX_GENERATIONS) { "RECOVERY_INVENTORY_LIMIT" }
        require(allReferences.size == allReferences.toSet().size) {
            "RECOVERY_DUPLICATE_REFERENCE"
        }
        // Length-prefixed to avoid combining distinct filename tuples that
        // contain delimiters. Does not authenticate disk bytes; action rereads.
        val canon = listOf(headSha256 ?: "none") + allReferences.sorted()
        val bytes = buildString {
            for (part in canon) append(part.length).append(':').append(part)
        }
        return ContentContract.sha256(bytes)
    }

    fun mayPreserveOrphan(
        candidate: Candidate?,
        observedSha256: String?,
        committedReferences: Set<String>
    ): Boolean =
        candidate != null &&
        candidate.reference !in committedReferences &&
        observedSha256 == candidate.declaredSha256

    fun evidenceName(observedSha256: String): String {
        require(shaPattern.matches(observedSha256)) { "RECOVERY_INVALID_HASH" }
        return "preserved-" + observedSha256 + ".blob"
    }

    /** No merge winner can be elected by clock, filename or documentId. */
    fun stableConflictMayPreserve(error: String?): Boolean =
        error in setOf("STABLE_CHANGED_CONFLICT",
            "UNTRACKED_STABLE_FILE", "STABLE_CHANGED_DURING_READ",
            "STABLE_CHANGED_DURING_COMMIT")
}
