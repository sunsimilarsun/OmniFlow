package dev.omniflow.omniflow.content

/**
 * Frozen S00 adapter-facing v1 contract, independent of Flutter/Android SDK.
 * All operations are explicit Documents-workspace interactions; NONE can
 * activate file authority, delete original evidence, or obtain SAF permission.
 */
internal object WorkspaceRecoveryContractV1 {
    const val CONTRACT_VERSION = 1
    const val PROVIDER_CAS_GUARANTEED = false
    const val AUTHORITY_ACTIVATION_SUPPORTED = false
    const val INSPECT_PAGE_LIMIT = 24

    enum class SourceKind { STABLE_FILE, STAGE_BLOB, HEAD_MARKER }
    enum class Action { INSPECT, PRESERVE_COPY, ACK_VERIFIED_PENDING, SEAL_FULL_EPOCH, AUDIT_SEALED_EPOCH }
    enum class Disposition {
        VERIFIED, UNTRACKED, ORPHAN, CORRUPT, CHANGED, PERMISSION_LOST,
        PENDING, AMBIGUOUS, SEALED, ARCHIVE_REQUIRED, UNSUPPORTED
    }
    enum class Failure(val wire: String) {
        INVALID_TARGET("INVALID_TARGET"),
        CONFIRMATION_REQUIRED("CONFIRMATION_REQUIRED"),
        STALE_INVENTORY("RECOVERY_INVENTORY_STALE"),
        STALE_CONTENT("RECOVERY_SOURCE_CHANGED"),
        ORPHAN_NOT_FOUND("ORPHAN_NOT_FOUND"),
        UNSAFE_ACTION("UNSAFE_RECOVERY_ACTION"),
        PENDING_NOT_VERIFIED("PENDING_NOT_VERIFIED"),
        ARCHIVE_REQUIRED("ARCHIVE_REQUIRED"),
        EPOCH_INCOMPLETE("EPOCH_INCOMPLETE"),
        EPOCH_ORPHAN("EPOCH_ORPHAN_OR_CONFLICT"),
        EPOCH_CONFLICT("EPOCH_SEAL_CONFLICT"),
        PROVIDER_UNSUPPORTED("UNSAFE_CREATE_COLLISION")
    }

    private val digest = Regex("[a-f0-9]{64}")
    // Corrupt/partial provider-created data/head filenames are precisely the
    // evidence the user must be able to preserve. Constrain only to safe
    // relative leaf names here; actual content and inventory SHA are checked.
    private val stage = Regex("data-[A-Za-z0-9._-]{1,110}")
    private val head = Regex("head-[A-Za-z0-9._-]{1,110}")
    private fun safeLeaf(value: String?) =
        value != null && !value.contains("..") && '/' !in value &&
            '\\\\' !in value && !value.startsWith('.')

    fun allowedSource(kind: SourceKind, fileName: String?): Boolean = when (kind) {
        SourceKind.STABLE_FILE -> fileName == null
        SourceKind.STAGE_BLOB -> safeLeaf(fileName) && stage.matches(fileName!!)
        SourceKind.HEAD_MARKER -> safeLeaf(fileName) && head.matches(fileName!!)
    }
    fun validExpectedSha(value: String) = digest.matches(value)

    fun evidenceName(kind: SourceKind, originalName: String,
        observedSha256: String): String {
        require(allowedSource(kind,
            if (kind == SourceKind.STABLE_FILE) null else originalName) &&
            validExpectedSha(observedSha256)) { "UNSAFE_RECOVERY_ACTION" }
        val nameHash = ContentContract.sha256(originalName).take(16)
        return "evidence-" + kind.name.lowercase(java.util.Locale.ROOT) +
            "-" + observedSha256 + "-" + nameHash + ".blob"
    }

    fun inventoryHash(namesWithIdentity: List<Pair<String, String>>): String =
        ContentContract.sha256(namesWithIdentity
            .map { it.first + "\u0000" + it.second }
            .sorted().joinToString("\n", postfix = "\n"))

    /** No pending-state acknowledgement without a fully read-backed head. */
    fun mayAcknowledgePending(snapshot: Map<String, Any?>,
        expectedHeadSha256: String, expectedSourceRevision: Long): Boolean =
        validExpectedSha(expectedHeadSha256) &&
            snapshot["pendingRecovery"] == true &&
            snapshot["lastErrorCode"] == null &&
            snapshot["headSha256"] == expectedHeadSha256 &&
            (snapshot["headCurrentSourceRevision"] as? Number)?.toLong() ==
                expectedSourceRevision &&
            snapshot["fileObservationMatchesHead"] == true &&
            (snapshot["orphanStageCount"] as? Number)?.toInt() == 0
}
