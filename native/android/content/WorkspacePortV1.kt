package dev.omniflow.omniflow.content

/**
 * Frozen S00 v1 WIRE contract for domain staging, observation and recovery.
 *
 * Not an authority contract: no method can activate file_primary, freeze
 * legacy Room/Prefs writers or claim Android SAF atomic CAS. Domain adapters
 * must provide independently captured coherent source revision + full SHA256.
 * The existing no-version MethodChannel path is compatibility-only.
 */
internal object WorkspacePortV1 {
    const val VERSION = "omniflow.workspace-port.v1"

    val methods = setOf(
        "workspaceGrantStatus", "workspaceListSnapshot",
        "workspaceStageImmutable", "workspaceCommitObservedHead",
        "workspaceReadVerified", "workspaceReconcile",
        "workspaceInspectRecovery", "workspacePreserveOrphan",
        "workspaceRetryOrphanStage", "workspaceRepairArchiveAnchor"
    )

    val moduleRoots: Map<String, Set<String>> = linkedMapOf(
        "b05" to setOf("Notes", "Articles", "Excerpts"),
        "notes" to setOf("Notes"),
        "articles" to setOf("Articles"),
        "excerpts" to setOf("Excerpts"),
        "todo" to setOf("Tasks", "Calendar"),
        "calendar" to setOf("Calendar"),
        "rss" to setOf("RSS"),
        "info" to setOf("RSS", "Config"),
        "router" to setOf("Config"),
        "browser" to setOf("Browser"),
        "ai" to setOf("AI"),
        "home" to setOf("Config"),
        "media" to setOf("Media"),
        "backup" to setOf("Backups"),
        "config" to setOf("Config")
    )

    val failureCodes = setOf(
        "INVALID_INPUT", "INVALID_CONTRACT_VERSION", "INVALID_TARGET",
        "INVALID_PARENT", "INVALID_CURSOR", "INVALID_RECOVERY_REQUEST",
        "INVALID_RECOVERY_TARGET", "INVALID_ARCHIVE_REPAIR",
        "UNCONFIGURED", "PERMISSION_REVOKED", "READ_ONLY",
        "PROVIDER_UNAVAILABLE", "WORKSPACE_MISSING", "WORKSPACE_RENAMED",
        "DIRECTORY_TOO_LARGE", "STABLE_MISSING", "STABLE_CHANGED_CONFLICT",
        "STABLE_CHANGED_DURING_COMMIT", "UNTRACKED_STABLE_FILE",
        "UNSAFE_REPLACE_UNSUPPORTED", "UNSAFE_CREATE_COLLISION",
        "SOURCE_IDENTITY_CONFLICT", "STALE_HEAD", "HEAD_CHAIN_CONFLICT",
        "HEAD_REVISION_CONFLICT", "HEAD_PENDING_CONFLICT", "HISTORY_LIMIT",
        "STAGE_MISSING", "STAGE_CHANGED", "STAGE_REVISION_CONFLICT",
        "STAGE_NAME_CONFLICT", "PENDING_RECOVERY",
        "ARCHIVE_FOLDER_CONFLICT", "ARCHIVE_PAGE_CONFLICT",
        "ARCHIVE_SEGMENT_CONFLICT", "ARCHIVE_SEGMENT_GAP",
        "ARCHIVE_SEGMENT_MISSING", "ARCHIVE_PARENT_CONFLICT",
        "ARCHIVE_PARENT_MISSING", "ARCHIVE_ANCHOR_CONFLICT",
        "ARCHIVE_REPAIR_REQUIRES_REVIEW", "RECOVERY_FILE_MISSING",
        "RECOVERY_FILE_AMBIGUOUS", "RECOVERY_SOURCE_CHANGED",
        "RECOVERY_COPY_MISSING", "RECOVERY_READBACK_MISMATCH",
        "ORPHAN_SOURCE_NOT_CURRENT", "ORPHAN_NOT_CURRENT_SEGMENT",
        "CONFIRMATION_REQUIRED", "UNVERIFIED_OR_CONFLICTED",
        "WRITE_UNCERTAIN", "STATE_NOT_SAVED",
        "CONTENT_TOO_LARGE_OR_INVALID"
    )

    fun checkVersion(value: Any?) {
        if (value != null && value != VERSION)
            throw DocumentsFailure("INVALID_CONTRACT_VERSION")
    }

    fun validateMethod(method: String) {
        require(method in methods) { "INVALID_WORKSPACE_METHOD" }
    }

    fun canonicalTarget(target: WorkspaceFileLedger.Target): WorkspaceFileLedger.Target {
        require(target.module in moduleRoots &&
            target.logicalPath.substringBefore("/") in
                moduleRoots.getValue(target.module)) { "INVALID_MODULE_PATH" }
        return target.validate()
    }

    /** Wire-facing response invariants. Durable staged != authoritative. */
    fun decorate(receipt: Map<String, Any?>): Map<String, Any?> =
        receipt + mapOf(
            "contractVersion" to VERSION,
            "authorityActivated" to false,
            "providerCasGuaranteed" to false
        )
}
