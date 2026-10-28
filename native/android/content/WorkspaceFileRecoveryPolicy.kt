package dev.omniflow.omniflow.content

/**
 * Exact, bounded S00 recovery actions. Recovery NEVER means picking the newest
 * file, deleting an orphan, overwriting a stable file or promoting authority.
 * A provider can still race after readback; subsequent reads recheck SHA.
 */
internal object WorkspaceFileRecoveryPolicy {
    const val MAX_PREVIEW_ITEMS = 32
    private val sha = Regex("[0-9a-f]{64}")
    private val evidence = Regex("[A-Za-z0-9._-]{1,120}")

    enum class Kind { STABLE, ENTITY_ARTIFACT }

    enum class Action {
        PRESERVE_EVIDENCE,
        RESTORE_MISSING_STABLE,
        RETRY_OBSERVED_COMMIT,
        PREPARE_NEXT_EPOCH,
        REAUTHORIZE_WORKSPACE,
        MANUAL_REVIEW
    }

    /** Only these local hints may be dismissed without file mutation. */
    fun dismissiblePendingKind(raw: String): String {
        require(raw == "stage" || raw == "evidence") { "PENDING_KIND_BLOCKED" }
        return raw
    }

    fun kind(raw: String): Kind = when (raw) {
        "stable" -> Kind.STABLE
        "entity_artifact" -> Kind.ENTITY_ARTIFACT
        else -> throw IllegalArgumentException("INVALID_EVIDENCE_KIND")
    }

    fun requireSourceName(kind: Kind, sourceName: String?): String? {
        if (kind == Kind.STABLE) {
            require(sourceName == null) { "INVALID_EVIDENCE_SOURCE" }
            return null
        }
        require(sourceName != null && evidence.matches(sourceName) &&
            !sourceName.startsWith(".") && !sourceName.contains("..") &&
            (sourceName.startsWith("data-") ||
                sourceName.startsWith("head-") ||
                sourceName.startsWith("anchor-"))) {
            "INVALID_EVIDENCE_SOURCE"
        }
        return sourceName
    }

    fun preservationName(observedSha256: String): String {
        require(sha.matches(observedSha256)) { "INVALID_EVIDENCE_HASH" }
        return "preserved-$observedSha256.blob"
    }

    fun canOfferRestore(
        observedStablePresent: Boolean, headSha256: String?,
        stageMatchesHead: Boolean, priorArchiveConflict: Boolean
    ): Boolean = !observedStablePresent && headSha256 != null &&
        sha.matches(headSha256) && stageMatchesHead && !priorArchiveConflict

    fun actions(
        permissionLost: Boolean, hasStable: Boolean, hasUnresolvedEvidence: Boolean,
        recoverableMissingStable: Boolean, canArchive: Boolean, hasPending: Boolean
    ): List<String> {
        if (permissionLost) return listOf(Action.REAUTHORIZE_WORKSPACE.name.lowercase())
        val result = mutableListOf<String>()
        if (hasStable || hasUnresolvedEvidence)
            result += Action.PRESERVE_EVIDENCE.name.lowercase()
        if (recoverableMissingStable)
            result += Action.RESTORE_MISSING_STABLE.name.lowercase()
        if (hasPending && hasStable)
            result += Action.RETRY_OBSERVED_COMMIT.name.lowercase()
        if (canArchive) result += Action.PREPARE_NEXT_EPOCH.name.lowercase()
        if (result.isEmpty() || hasUnresolvedEvidence)
            result += Action.MANUAL_REVIEW.name.lowercase()
        return result
    }
}
