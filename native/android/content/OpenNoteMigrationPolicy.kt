package dev.omniflow.omniflow.content

/**
 * Pure policy for an immutable SAF migration candidate. None of these states
 * grants authority to replace a Room record or to execute an Android action.
 */
internal object OpenNoteMigrationPolicy {
    enum class Decision { NEW, RETRY, ADVANCE, STALE_REVISION, REVISION_CONFLICT }
    enum class SourceCheck { CURRENT, CHANGED, UNVERIFIED }
    data class Name(val id: String, val revision: Long, val digestPrefix: String)

    private val idPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val candidatePattern = Regex(
        "note-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-migration-r([1-9][0-9]*)-([0-9a-f]{12})\\.md"
    )

    fun parseName(name: String): Name? {
        val match = candidatePattern.matchEntire(name) ?: return null
        val revision = match.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        return Name(match.groupValues[1], revision, match.groupValues[3])
    }

    fun decide(
        previousRevision: Long?, previousHash: String?,
        newRevision: Long, newHash: String
    ): Decision {
        require(newRevision > 0 && hashPattern.matches(newHash)) { "INVALID_NEW_CANDIDATE" }
        if (previousRevision == null) {
            require(previousHash == null) { "INVALID_PREVIOUS_CANDIDATE" }
            return Decision.NEW
        }
        require(previousRevision > 0 && previousHash != null &&
            hashPattern.matches(previousHash)) { "INVALID_PREVIOUS_CANDIDATE" }
        if (newRevision < previousRevision) return Decision.STALE_REVISION
        if (newRevision == previousRevision) {
            return if (previousHash == newHash) Decision.RETRY else Decision.REVISION_CONFLICT
        }
        return Decision.ADVANCE
    }

    fun source(
        candidateRevision: Long, candidateBodyHash: String?,
        currentRevision: Long?, currentBodyHash: String?
    ): SourceCheck {
        require(candidateRevision > 0) { "INVALID_CANDIDATE_REVISION" }
        if (candidateBodyHash == null || currentRevision == null || currentBodyHash == null)
            return SourceCheck.UNVERIFIED
        require(hashPattern.matches(candidateBodyHash) && hashPattern.matches(currentBodyHash)) {
            "INVALID_SOURCE_HASH"
        }
        return if (candidateRevision == currentRevision && candidateBodyHash == currentBodyHash)
            SourceCheck.CURRENT else SourceCheck.CHANGED
    }

    fun verifyName(id: String, revision: Long, digest: String, filename: String): Boolean {
        if (!idPattern.matches(id) || revision <= 0 || !hashPattern.matches(digest)) return false
        return parseName(filename) == Name(id, revision, digest.take(12))
    }
}
