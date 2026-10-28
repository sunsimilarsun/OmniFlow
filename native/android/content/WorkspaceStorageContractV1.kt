package dev.omniflow.omniflow.content

/**
 * Frozen B2 adapter envelope, not a declaration that any authority migration
 * or real SAF Provider was tested. Native S00 is the sole writer; adapters
 * contribute only validated immutable bytes and existing domain identities.
 */
internal object WorkspaceStorageContractV1 {
    const val VERSION = 1
    const val FORMAT = "omniflow.workspace-port.v1"
    const val CHANNEL = "dev.omniflow/documents.v1"

    val targetKeys: List<String> = listOf(
        "module", "nativeId", "logicalPath", "sourceRevision",
        "sourceHash", "formatVersion"
    )
    val receiptKeys: List<String> = listOf(
        "protocolVersion", "protocolFormat", "module", "nativeId",
        "sourceRevision", "sourceHash", "destinationLogicalPath",
        "destinationHash", "fileFormatVersion", "authorityState",
        "checkedAt", "lastErrorCode", "headSha256", "generation",
        "sourceRevisionChecked", "authorityActivated",
        "providerCasGuaranteed"
    )
    val methods: List<String> = listOf(
        "workspaceGrantStatus", "workspaceListSnapshot",
        "workspaceStageImmutable", "workspaceCommitObservedHead",
        "workspaceReadVerified", "workspaceReconcile",
        "workspacePrepareNextEpoch", "workspaceListArchive",
        "workspaceReadHistoricalVersion",
        "workspaceInspectRecovery", "workspacePreserveEvidence",
        "workspaceRestoreStable", "workspaceDismissPending"
    )
    enum class ErrorGroup {
        INPUT, PERMISSION, PROVIDER, CONFLICT,
        INTERRUPTED, INTEGRITY, LIMIT, UNAVAILABLE
    }
    private val errorGroups: Map<String, ErrorGroup> = mapOf(
        "INVALID_INPUT" to ErrorGroup.INPUT,
        "INVALID_TARGET" to ErrorGroup.INPUT,
        "INVALID_EPOCH" to ErrorGroup.INPUT,
        "INVALID_EVIDENCE_SOURCE" to ErrorGroup.INPUT,
        "INVALID_HASH" to ErrorGroup.INPUT,
        "INVALID_PARENT" to ErrorGroup.INPUT,
        "CONFIRMATION_REQUIRED" to ErrorGroup.INPUT,
        "PERMISSION_REVOKED" to ErrorGroup.PERMISSION,
        "UNCONFIGURED" to ErrorGroup.PERMISSION,
        "READ_ONLY" to ErrorGroup.PERMISSION,
        "WORKSPACE_RENAMED" to ErrorGroup.CONFLICT,
        "WORKSPACE_REPLACED" to ErrorGroup.CONFLICT,
        "STABLE_CHANGED_CONFLICT" to ErrorGroup.CONFLICT,
        "SOURCE_IDENTITY_CONFLICT" to ErrorGroup.CONFLICT,
        "UNTRACKED_STABLE_FILE" to ErrorGroup.CONFLICT,
        "HEAD_REVISION_CONFLICT" to ErrorGroup.CONFLICT,
        "HEAD_CHAIN_CONFLICT" to ErrorGroup.CONFLICT,
        "ARCHIVE_CHAIN_CONFLICT" to ErrorGroup.CONFLICT,
        "ARCHIVE_ANCHOR_CONFLICT" to ErrorGroup.CONFLICT,
        "ARCHIVE_GAP_OR_FORK" to ErrorGroup.CONFLICT,
        "ARCHIVE_SOURCE_ROLLBACK" to ErrorGroup.CONFLICT,
        "EVIDENCE_CHANGED" to ErrorGroup.CONFLICT,
        "EVIDENCE_COPY_CONFLICT" to ErrorGroup.CONFLICT,
        "STABLE_EXISTS_NO_OVERWRITE" to ErrorGroup.CONFLICT,
        "STALE_HEAD" to ErrorGroup.CONFLICT,
        "STAGE_REVISION_CONFLICT" to ErrorGroup.CONFLICT,
        "STAGE_CHANGED" to ErrorGroup.INTEGRITY,
        "HEAD_MARKER_CONFLICT" to ErrorGroup.INTEGRITY,
        "ARCHIVE_PARENT_CONFLICT" to ErrorGroup.INTEGRITY,
        "RESTORE_UNCERTAIN" to ErrorGroup.INTEGRITY,
        "UNVERIFIED_OR_CONFLICTED" to ErrorGroup.INTEGRITY,
        "ARCHIVE_ANCHOR_PENDING" to ErrorGroup.INTERRUPTED,
        "ARCHIVE_PENDING_RECOVERY" to ErrorGroup.INTERRUPTED,
        "PENDING_KIND_BLOCKED" to ErrorGroup.INPUT,
        "PENDING_NOT_FOUND" to ErrorGroup.UNAVAILABLE,
        "PENDING_CHANGED" to ErrorGroup.CONFLICT,
        "PENDING_RECOVERY" to ErrorGroup.INTERRUPTED,
        "RECOVERY_PENDING" to ErrorGroup.INTERRUPTED,
        "HEAD_PENDING_CONFLICT" to ErrorGroup.INTERRUPTED,
        "EVIDENCE_PENDING_CONFLICT" to ErrorGroup.INTERRUPTED,
        "RESTORE_PENDING_CONFLICT" to ErrorGroup.INTERRUPTED,
        "WRITE_UNCERTAIN" to ErrorGroup.INTERRUPTED,
        "STAGE_MISSING" to ErrorGroup.UNAVAILABLE,
        "STABLE_MISSING" to ErrorGroup.UNAVAILABLE,
        "HEAD_MISSING" to ErrorGroup.UNAVAILABLE,
        "EVIDENCE_SOURCE_MISSING" to ErrorGroup.UNAVAILABLE,
        "PROVIDER_UNAVAILABLE" to ErrorGroup.PROVIDER,
        "UNSAFE_CREATE_COLLISION" to ErrorGroup.PROVIDER,
        "UNEXPECTED_FOLDER_NAME" to ErrorGroup.PROVIDER,
        "ARCHIVE_NOT_READY" to ErrorGroup.UNAVAILABLE,
        "ARCHIVE_REQUIRED" to ErrorGroup.LIMIT,
        "ARCHIVE_LIMIT" to ErrorGroup.LIMIT,
        "HISTORY_LIMIT" to ErrorGroup.LIMIT,
        "DIRECTORY_TOO_LARGE" to ErrorGroup.LIMIT,
        "CONTENT_TOO_LARGE_OR_INVALID" to ErrorGroup.LIMIT,
        "HISTORY_MISSING" to ErrorGroup.UNAVAILABLE,
        "HISTORY_CHANGED" to ErrorGroup.INTEGRITY,
        "INVALID_GLOBAL_GENERATION" to ErrorGroup.INPUT,
        "ARCHIVE_CURSOR_INVALID" to ErrorGroup.INPUT,
        "ARCHIVE_DIRECTORY_CONFLICT" to ErrorGroup.CONFLICT,
        "ARCHIVE_EPOCH_MISSING" to ErrorGroup.UNAVAILABLE,
        "ARCHIVE_PENDING_CONFLICT" to ErrorGroup.INTERRUPTED,
        "ARCHIVE_SOURCE_CHANGED" to ErrorGroup.CONFLICT,
        "HEAD_CHANGED_DURING_READ" to ErrorGroup.INTEGRITY,
        "INVALID_TREE" to ErrorGroup.INPUT,
        "LEDGER_FOLDER_CONFLICT" to ErrorGroup.CONFLICT,
        "LEDGER_UNAVAILABLE" to ErrorGroup.UNAVAILABLE,
        "RESTORE_HEAD_CHANGED" to ErrorGroup.CONFLICT,
        "SOURCE_CHANGED_DURING_PRESERVATION" to ErrorGroup.CONFLICT,
        "STABLE_CHANGED_DURING_COMMIT" to ErrorGroup.CONFLICT,
        "STABLE_CHANGED_DURING_READ" to ErrorGroup.CONFLICT,
        "STABLE_DIRECTORY_CONFLICT" to ErrorGroup.CONFLICT,
        "STABLE_DIRECTORY_MISSING" to ErrorGroup.UNAVAILABLE,
        "STATE_NOT_SAVED" to ErrorGroup.INTERRUPTED,
        "WORKSPACE_MISSING" to ErrorGroup.UNAVAILABLE
    )

    /** The generic port can never return a G3 file-primary success. */
    fun envelope(data: Map<String, Any?>): Map<String, Any?> {
        require(data["authorityActivated"] != true &&
            data["authorityState"] != "file_primary") { "UNSAFE_AUTHORITY_CLAIM" }
        return data + mapOf<String, Any?>(
            "protocolVersion" to VERSION,
            "protocolFormat" to FORMAT,
            "authorityActivated" to false,
            "providerCasGuaranteed" to false
        )
    }

    fun errorDetail(code: String): Map<String, Any?> = mapOf(
        "protocolVersion" to VERSION, "protocolFormat" to FORMAT,
        "errorGroup" to (errorGroups[code] ?: ErrorGroup.PROVIDER).name.lowercase(),
        "retryAutomatically" to false,
        "preserveOriginalFiles" to true
    )
}
