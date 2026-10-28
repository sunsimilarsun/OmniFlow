package dev.omniflow.omniflow

/**
 * S06 portable-data state and CAS preflight. DTOs only: S00 alone owns SAF
 * publication, durable tombstones and cross-process conflict resolution.
 * Never treat a missing file or revoked tree grant as user deletion.
 */
internal object BrowserOpenDataChanges {
    enum class State {
        LEGACY_AUTHORITY, STAGED, VERIFIED, CONFLICT,
        PERMISSION_LOST, MISSING, TOMBSTONED
    }
    data class FileEvidence(
        val logicalPath: String,
        val expectedSha256: String,
        val currentSha256: String?,
        val grantValid: Boolean,
        val exists: Boolean
    )
    data class Decision(
        val state: State,
        val errorCode: String?,
        val canWrite: Boolean,
        val preserveLocalDraft: Boolean = true
    )
    data class DeletionIntent(
        val logicalPath: String,
        val nativeId: String,
        val expectedSourceSha256: String,
        val state: State = State.TOMBSTONED,
        val removeOriginalBytes: Boolean = false
    )

    private val fullHash = Regex("[a-f0-9]{64}")
    private val logicalFile = Regex(
        """Browser/(?:bookmarks\.html|userscripts/(?:index\.json|[a-f0-9]{64}\.user\.js|original/[a-f0-9]{64}\.js\.txt)|filters/(?:config\.json|local/[0-9a-fA-F-]{36}\.txt))"""
    )

    fun validLogicalPath(path: String): Boolean =
        !path.contains("..") && logicalFile.matches(path)

    fun inspect(evidence: FileEvidence): Decision {
        if (!validLogicalPath(evidence.logicalPath)) return Decision(
            State.CONFLICT, "UNSAFE_LOGICAL_PATH", false)
        if (!evidence.grantValid) return Decision(
            State.PERMISSION_LOST, "SAF_PERMISSION_LOST", false)
        if (!evidence.exists) return Decision(
            State.MISSING, "FILE_MISSING_NOT_DELETE", false)
        if (!fullHash.matches(evidence.expectedSha256) ||
            evidence.currentSha256 == null ||
            !fullHash.matches(evidence.currentSha256)) return Decision(
            State.CONFLICT, "INVALID_OR_MISSING_REVISION", false)
        if (evidence.expectedSha256 != evidence.currentSha256) return Decision(
            State.CONFLICT, "EXTERNAL_FILE_EDIT", false)
        // Hash-match is only a B1 preflight, NOT an Android SAF atomic CAS.
        return Decision(State.VERIFIED, null, false)
    }

    /** Does not delete a record. S00/B10 must persist a confirmed tombstone. */
    fun proposeDelete(
        nativeId: String,
        evidence: FileEvidence,
        explicitlyConfirmed: Boolean
    ): Pair<DeletionIntent?, Decision> {
        val check = inspect(evidence)
        if (check.state != State.VERIFIED) return null to check
        if (!explicitlyConfirmed || nativeId.isBlank() || nativeId.length > 160)
            return null to Decision(State.LEGACY_AUTHORITY, "DELETE_NOT_CONFIRMED", false)
        val intent = DeletionIntent(
            logicalPath = evidence.logicalPath,
            nativeId = nativeId,
            expectedSourceSha256 = evidence.expectedSha256
        )
        return intent to Decision(State.TOMBSTONED,
            "TOMBSTONE_INTENT_ONLY", false)
    }
}
