package dev.omniflow.omniflow.content

/**
 * B2 adapter handshake, deliberately scoped to observed-head storage,
 * non-destructive archive browsing and preservation-only recovery.
 *
 * This stable v1 surface is NOT file-primary cutover, a source snapshot
 * completeness attestation or a Provider CAS guarantee.
 */
internal object WorkspaceRecoveryContract {
    const val ID = "omniflow.workspace-recovery-port"
    const val VERSION = 1
    const val AUTHORITY = "observed_head_only"
    const val RECOVERY_MUTATION = "append_verified_copy_only"

    val recoveryModes = listOf("orphan_stage", "stable_conflict", "committed_history")

    fun receipt(): Map<String, Any?> = mapOf(
        "contractId" to ID,
        "contractVersion" to VERSION,
        "authorityProtocol" to AUTHORITY,
        "providerCasGuaranteed" to false,
        "historyWindow" to WorkspaceHistorySegments.WINDOW,
        "maxArchiveWindows" to WorkspaceHistorySegments.MAX_SEGMENTS,
        "orphanPageLimit" to WorkspaceRecoveryPolicy.MAX_PAGE,
        "historyPageLimit" to 32,
        "recoveryModes" to recoveryModes,
        "mutatingRecovery" to RECOVERY_MUTATION,
        "statusCompleteness" to "single_record_observation",
        "requiresExplicitConfirmation" to true,
        "legacyAuthorityPreserved" to true
    )
}
