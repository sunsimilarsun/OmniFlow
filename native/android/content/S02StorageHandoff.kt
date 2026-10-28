package dev.omniflow.omniflow.content

/**
 * S02 domain request/receipt data for the existing S00 observed-head port.
 * S00 WorkspaceFileLedger registers B05 as module "b05", not "s02".
 * The distinct S02WorkspacePortWire adapter validates current S00 response
 * maps; that port reports staged/observed bytes and NEVER file_primary.
 * This file opens no SAF document and does not define a competing Storage API.
 * The concrete S00 method names, provider requirements and error mapping must
 * be bound by its owner after the physical authority contract is frozen.
 */
internal data class S02StorageStageRequest(
    val module: String,
    val nativeId: String,
    val kind: String,
    val sourceRevision: Long,
    val sourceHash: String,
    val sourceBodyHash: String,
    val sourceSnapshotId: String,
    val sourceSnapshotWatermark: String,
    val destinationLogicalPath: String,
    val fileFormat: String,
    val fileFormatVersion: Int,
    val payloadUtf8: String,
    val expectedByteLength: Int,
    val expectedFileSha256: String,
    val requirePersistedGrant: Boolean
)

/** S00 B2 must provide the actual persisted, independently reopened bytes;
 * an optimistic stage/write acknowledgment is not a verified readback. */
internal data class S02StorageReadback(
    val module: String,
    val nativeId: String,
    val sourceRevision: Long,
    val sourceHash: String,
    val sourceSnapshotId: String,
    val sourceSnapshotWatermark: String,
    val destinationLogicalPath: String,
    val fileFormatVersion: Int,
    val reportedFileSha256: String,
    val reportedByteLength: Int,
    val authorityState: String,
    val checkedAt: Long,
    val persistedGrantValid: Boolean,
    val readBackBytes: ByteArray?,
    val lastErrorCode: String?
)

/**
 * B1 provides values for the S00 staging boundary and validates readback
 * receipts; B1 never fabricates an S00 receipt or file-primary status.
 */
internal object S02StorageHandoff {
    fun stageRequest(
        value: S02CompleteRecord,
        snapshot: S02SnapshotEvidence,
        audit: S02AuditReport
    ): S02StorageStageRequest {
        val c = S02CompleteRecordCodec.validate(value).content
        if (!snapshot.transactionallyFrozen || snapshot.snapshotId.isBlank() ||
            snapshot.sourceWatermark.isBlank() || snapshot.expectedEligibleCount < 1 ||
            snapshot.sourceSchemaVersion !in setOf(3, 4))
            throw S02Rejected("S02_SNAPSHOT_NOT_PROVEN")
        if (c.deletedAt != null) throw S02Rejected("S02_TOMBSTONE_NOT_STAGED")
        val bytes = S02CompleteRecordCodec.encode(value)
        val candidateSha = ContentContract.sha256(bytes)
        if (audit.partial || audit.sourceCount != snapshot.expectedEligibleCount ||
            audit.capturedCount != snapshot.expectedEligibleCount ||
            audit.proposedFiles.size != audit.eligibleCount ||
            audit.proposedFiles.count {
                it.logicalPath == c.proposedPath() &&
                    it.fullSha256 == candidateSha &&
                    it.fullSourceFingerprint == value.sourceFingerprint &&
                    it.byteLength == bytes.toByteArray(Charsets.UTF_8).size
            } != 1)
            throw S02Rejected("S02_AUDIT_NOT_VERIFIED")
        return S02StorageStageRequest(
            module = "b05",
            nativeId = c.itemId,
            kind = c.kind.name.lowercase(),
            sourceRevision = c.revision,
            sourceHash = value.sourceFingerprint,
            sourceBodyHash = c.bodyHash,
            sourceSnapshotId = snapshot.snapshotId,
            sourceSnapshotWatermark = snapshot.sourceWatermark,
            destinationLogicalPath = c.proposedPath(),
            fileFormat = S02CompleteRecordCodec.FORMAT,
            fileFormatVersion = S02CompleteRecordCodec.SCHEMA_VERSION,
            payloadUtf8 = bytes,
            expectedByteLength = bytes.toByteArray(Charsets.UTF_8).size,
            expectedFileSha256 = ContentContract.sha256(bytes),
            requirePersistedGrant = true
        )
    }

    /** A same-revision incoming link or source tuple change is a source
     * conflict. The old ContentRecord revision/bodyHash is insufficient. */
    fun requireUnchangedSource(
        request: S02StorageStageRequest,
        fresh: S02CompleteRecord
    ) {
        S02CompleteRecordCodec.validate(fresh)
        if (fresh.content.itemId != request.nativeId ||
            fresh.content.revision != request.sourceRevision ||
            fresh.content.bodyHash != request.sourceBodyHash ||
            fresh.sourceFingerprint != request.sourceHash)
            throw S02Rejected("S02_SOURCE_CHANGED")
    }

    /**
     * Checks evidence without advancing storage authority or disabling B05
     * writes. A success here is only file-byte/format readback evidence.
     */
    fun verifiedReadback(
        request: S02StorageStageRequest,
        response: S02StorageReadback
    ): S02CompleteRecord {
        if (!response.persistedGrantValid ||
            response.authorityState == "permission_lost")
            throw S02Rejected("S02_PERMISSION_LOST")
        if (response.authorityState == "conflict")
            throw S02Rejected("S02_STORAGE_CONFLICT")
        if (response.lastErrorCode != null)
            throw S02Rejected("S02_STORAGE_ERROR")
        if (response.authorityState != "verified")
            throw S02Rejected("S02_READBACK_NOT_VERIFIED")
        if (response.checkedAt < 0 ||
            response.module != request.module || response.nativeId != request.nativeId ||
            response.sourceRevision != request.sourceRevision ||
            response.sourceHash != request.sourceHash ||
            response.sourceSnapshotId != request.sourceSnapshotId ||
            response.sourceSnapshotWatermark != request.sourceSnapshotWatermark ||
            response.destinationLogicalPath != request.destinationLogicalPath ||
            response.fileFormatVersion != request.fileFormatVersion)
            throw S02Rejected("S02_READBACK_IDENTITY_MISMATCH")
        val bytes = response.readBackBytes ?: throw S02Rejected("S02_READBACK_MISSING")
        if (bytes.size != request.expectedByteLength ||
            response.reportedByteLength != bytes.size ||
            response.reportedFileSha256 != request.expectedFileSha256)
            throw S02Rejected("S02_READBACK_HASH_MISMATCH")
        val strict = S02StrictJson.decodeUtf8(bytes)
        if (ContentContract.sha256(strict) != request.expectedFileSha256 ||
            strict != request.payloadUtf8)
            throw S02Rejected("S02_READBACK_HASH_MISMATCH")
        val decoded = S02CompleteRecordCodec.decodeComplete(strict)
        if (decoded.sourceFingerprint != request.sourceHash ||
            decoded.content.itemId != request.nativeId ||
            decoded.content.revision != request.sourceRevision)
            throw S02Rejected("S02_READBACK_IDENTITY_MISMATCH")
        return decoded
    }
}
