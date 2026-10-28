package dev.omniflow.omniflow

/**
 * S08H's pure, *read-only* adapter contract for the future unique S00 writer.
 * These data types are NOT a WorkspaceFilePort implementation or SAF authority.
 * The actual writer/permission/recovery semantics remain owned by S00.
 */
internal data class HomePortableHeadObservation(
    val workspaceId: String,
    val permission: String,            // granted | read_only | permission_lost | unsupported
    val observedFileSha256: String?,   // null: not found on an authorized, complete read
    val expectedFileSha256: String?,   // null: no trusted prior mapping
    val observedLegacyRevision: Long,  // from one consistent local Home snapshot
)

internal class HomePortableStageRequest(
    val workspaceId: String,
    val module: String,
    val logicalPath: String,
    val schemaVersion: Int,
    val sourceRevision: Long,
    val contentSha256: String,
    val utf8ByteCount: Int,
    val expectedFileSha256: String?,
    val canonicalJson: String,
    val disposition: String,           // ready_to_stage | unchanged_candidate | blocked | conflict
    val errorCode: String?,
) {
    /** Avoid accidentally writing full user layout / app labels to logs. */
    override fun toString(): String =
        "HomePortableStageRequest($module,$logicalPath,$disposition,$errorCode)"
}

/**
 * A *reported* S00 operation; check all fields before showing status in S09.
 * S08H must never set authority=file_primary using a staged candidate receipt.
 */
internal data class HomePortableStageReceipt(
    val workspaceId: String,
    val module: String,
    val logicalPath: String,
    val sourceRevision: Long,
    val stageStatus: String,
    val stagedSha256: String?,
    val readBackSha256: String?,
    val readBackBytes: Int?,
)

internal data class HomePortableReceiptAudit(
    val state: String, // staged | verified | permission_lost | conflict | partial | unsupported
    val errorCode: String?,
    val acceptedSha256: String?,
    val authorityState: String = "legacy_authority",
)

internal object HomePortableStoragePlan {
    private val hash = Regex("[0-9a-f]{64}")
    private val workspace = Regex("[A-Za-z0-9_-]{1,90}")
    private val receiptStates = setOf(
        "staged", "verified", "permission_lost", "conflict", "partial", "unsupported"
    )

    private fun demand(ok: Boolean, code: String) {
        if (!ok) throw HomePortableError(code)
    }

    fun prepare(
        candidate: HomePortablePreflight,
        observation: HomePortableHeadObservation,
    ): HomePortableStageRequest {
        val layout = HomePortableLayoutCodec.validate(candidate.layout)
        demand(workspace.matches(observation.workspaceId), "BAD_WORKSPACE_ID")
        demand(observation.observedLegacyRevision >= 0, "BAD_REVISION")
        demand(observation.permission in setOf("granted", "read_only",
            "permission_lost", "unsupported"), "BAD_PERMISSION_STATUS")
        for (digest in listOfNotNull(observation.observedFileSha256,
            observation.expectedFileSha256)) demand(hash.matches(digest), "BAD_HASH")
        val json = HomePortableLayoutJson.encode(layout)
        val payloadHash = HomePortableLayoutJson.sha256(layout)
        val bytes = json.toByteArray(Charsets.UTF_8).size
        val problem = when {
            layout.sourceRevision != observation.observedLegacyRevision ->
                "SOURCE_REVISION_CONFLICT"
            candidate.warnings.contains("DEVICE_RELEASE_QUEUE_PENDING") ->
                "DEVICE_RELEASE_QUEUE_PENDING"
            candidate.warnings.contains("PROVISIONAL_WIDGET_IDS") ->
                "NEEDS_WIDGET_ID_MAPPING"
            observation.permission == "permission_lost" -> "PERMISSION_LOST"
            observation.permission == "read_only" -> "READ_ONLY"
            observation.permission == "unsupported" -> "UNSUPPORTED_PROVIDER"
            observation.observedFileSha256 != observation.expectedFileSha256 ->
                if (observation.expectedFileSha256 == null) "UNTRACKED_EXISTING_FILE"
                else "EXTERNAL_EDIT_CONFLICT"
            else -> null
        }
        val disposition = when {
            problem == null && observation.observedFileSha256 == payloadHash ->
                "unchanged_candidate"
            problem == null -> "ready_to_stage"
            problem in setOf("UNTRACKED_EXISTING_FILE", "EXTERNAL_EDIT_CONFLICT",
                "SOURCE_REVISION_CONFLICT") -> "conflict"
            else -> "blocked"
        }
        return HomePortableStageRequest(
            workspaceId = observation.workspaceId,
            module = "home",
            logicalPath = HomePortableLayoutCodec.FILE_NAME,
            schemaVersion = 1,
            sourceRevision = layout.sourceRevision,
            contentSha256 = payloadHash,
            utf8ByteCount = bytes,
            expectedFileSha256 = observation.expectedFileSha256,
            canonicalJson = json,
            disposition = disposition,
            errorCode = problem,
        )
    }

    /**
     * Check only evidence returned by S00. Staged != verified, verified !=
     * file_primary. An invalid/different receipt does not erase old layout.
     */
    fun audit(request: HomePortableStageRequest, receipt: HomePortableStageReceipt):
        HomePortableReceiptAudit {
        demand(request.disposition == "ready_to_stage" ||
            request.disposition == "unchanged_candidate", "STAGING_NOT_ALLOWED")
        demand(receipt.workspaceId == request.workspaceId && receipt.module == "home" &&
            receipt.logicalPath == request.logicalPath &&
            receipt.sourceRevision == request.sourceRevision, "RECEIPT_IDENTITY_MISMATCH")
        demand(receipt.stageStatus in receiptStates, "UNSUPPORTED_RECEIPT_STATE")
        for (digest in listOfNotNull(receipt.stagedSha256, receipt.readBackSha256))
            demand(hash.matches(digest), "BAD_HASH")
        demand(receipt.readBackBytes == null ||
            receipt.readBackBytes in 0..HomePortableLayoutCodec.MAX_BYTES,
            "BAD_RECEIPT_LENGTH")
        if (receipt.stageStatus == "permission_lost") return HomePortableReceiptAudit(
            "permission_lost", "PERMISSION_LOST", null)
        if (receipt.stageStatus == "unsupported") return HomePortableReceiptAudit(
            "unsupported", "UNSUPPORTED_PROVIDER", null)
        if (receipt.stageStatus == "conflict") return HomePortableReceiptAudit(
            "conflict", "EXTERNAL_EDIT_CONFLICT", null)
        if (receipt.stageStatus == "partial") return HomePortableReceiptAudit(
            "partial", "PARTIAL_STAGE", null)
        if (receipt.stagedSha256 != request.contentSha256)
            return HomePortableReceiptAudit("conflict", "STAGED_HASH_MISMATCH", null)
        if (receipt.stageStatus == "staged")
            return HomePortableReceiptAudit("staged", null, null)
        if (receipt.readBackSha256 != request.contentSha256 ||
            receipt.readBackBytes != request.utf8ByteCount)
            return HomePortableReceiptAudit("conflict", "READ_BACK_MISMATCH", null)
        return HomePortableReceiptAudit("verified", null, request.contentSha256)
    }
}
