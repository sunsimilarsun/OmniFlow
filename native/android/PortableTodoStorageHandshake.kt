package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets

/** S04 domain requirements for a future S00 Storage API; not an SAF writer. */
internal data class PortableTodoStageRequest(
    val module: String,
    val nativeId: String,
    val logicalPath: String,
    val fileFormatVersion: Int,
    val snapshotId: String,
    val sourceRevision: String,
    val sourceHash: String,
    val expectedHeadSha256: String?,
    /** Optional B1 fields; B2 must bind both to an actual S00 grant/head. */
    val expectedHeadGeneration: Long?,
    val expectedGrantContextId: String?,
    val contentSha256: String,
    val byteLength: Int,
    val taskCount: Int,
    val listCount: Int
)

/**
 * Values of this type MUST originate from S00's verified readback/commit
 * implementation in B2. A caller-constructed DTO proves nothing by itself.
 */
internal data class PortableTodoStorageReceipt(
    val module: String,
    val nativeId: String,
    val sourceRevision: String,
    val sourceHash: String,
    val destinationLogicalPath: String,
    val destinationHash: String,
    val fileFormatVersion: Int,
    val authorityState: String,
    val checkedAt: Long,
    val lastErrorCode: String?,
    val fileLength: Int,
    val headGeneration: Long,
    val grantContextId: String
)

internal data class PortableTodoStorageReview(
    val code: String,
    val actualHash: String? = null,
    val verifiedPayload: Boolean = false,
    /** Never becomes true from pure DTO comparison. Authority is S00's decision. */
    val activated: Boolean = false
)

/**
 * S00 interoperability boundary, fail-closed. Use S00's actual SAF operation
 * to obtain both bytes and receipt. Never call this with simulated readback and
 * then claim a successful migration or Alarm authorization.
 */
internal object PortableTodoStorageHandshake {
    const val LOGICAL_PATH = "Tasks/tasks.json"
    const val MODULE = "todo"
    const val NATIVE_ID = "tasks"

    private val hexHash = Regex("[0-9a-f]{64}")
    private fun reject(code: String): Nothing = throw PortableTodoRejected(code)

    fun stageRequest(
        snapshot: PortableTodoSnapshot,
        expectedHeadSha256: String?,
        expectedHeadGeneration: Long? = null,
        expectedGrantContextId: String? = null
    ): Pair<PortableTodoStageRequest, ByteArray> {
        PortableTodoRules.validate(snapshot)
        if (!snapshot.source.complete) reject("INCOMPLETE_SOURCE_SNAPSHOT")
        if (expectedHeadSha256 != null && !hexHash.matches(expectedHeadSha256))
            reject("INVALID_EXPECTED_HEAD")
        if (expectedHeadGeneration != null && expectedHeadGeneration < 0)
            reject("INVALID_HEAD_GENERATION")
        if (expectedGrantContextId != null &&
            (expectedGrantContextId.isBlank() || expectedGrantContextId.length > 128))
            reject("INVALID_GRANT_CONTEXT")
        val bytes = PortableTodoJson.encode(snapshot).toByteArray(StandardCharsets.UTF_8)
        return Pair(PortableTodoStageRequest(
            module = MODULE, nativeId = NATIVE_ID, logicalPath = LOGICAL_PATH,
            fileFormatVersion = snapshot.schemaVersion, snapshotId = snapshot.snapshotId,
            sourceRevision = snapshot.source.revision, sourceHash = snapshot.source.sha256,
            expectedHeadSha256 = expectedHeadSha256,
            expectedHeadGeneration = expectedHeadGeneration,
            expectedGrantContextId = expectedGrantContextId,
            contentSha256 = PortableTodoRules.sha256(bytes), byteLength = bytes.size,
            taskCount = snapshot.tasks.size, listCount = snapshot.lists.size
        ), bytes)
    }

    /**
     * Assumes existingBytes were read from the *selected, authorized* S00 tree.
     * This is only a preliminary check, NOT provider-level atomic compare/swap.
     * S00 MUST repeat the comparison at staging and head publication.
     */
    fun compareExisting(
        request: PortableTodoStageRequest,
        existingBytes: ByteArray?,
        grantState: String
    ): PortableTodoStorageReview {
        if (grantState != "granted") return PortableTodoStorageReview(when (grantState) {
            "permission_lost" -> "PERMISSION_LOST"
            "missing" -> "FILE_MISSING_OR_TREE_SWITCHED"
            "unsupported" -> "PROVIDER_UNSUPPORTED"
            "conflict" -> "FILE_CONFLICT"
            else -> "GRANT_NOT_VERIFIED"
        })
        if (existingBytes == null) {
            return PortableTodoStorageReview(
                if (request.expectedHeadSha256 == null) "NO_EXISTING_HEAD" else "MISSING_EXPECTED_HEAD"
            )
        }
        if (existingBytes.size > 16 * 1024 * 1024)
            return PortableTodoStorageReview("EXISTING_FILE_TOO_LARGE")
        val actualHash = PortableTodoRules.sha256(existingBytes)
        if (request.expectedHeadSha256 == null) return PortableTodoStorageReview(
            "EXISTING_FILE_CONFLICT", actualHash)
        if (actualHash != request.expectedHeadSha256) return PortableTodoStorageReview(
            "EXTERNAL_EDIT_CONFLICT", actualHash)
        val existing = try {
            PortableTodoJson.decodeUtf8(existingBytes)
        } catch (_: Exception) {
            return PortableTodoStorageReview("CORRUPT_EXISTING_FILE", actualHash)
        }
        if (!existing.source.complete)
            return PortableTodoStorageReview("INCOMPLETE_EXISTING_FILE", actualHash)
        if (existing.source.revision == request.sourceRevision) {
            if (existing.source.sha256 != request.sourceHash)
                return PortableTodoStorageReview("SOURCE_REVISION_CONFLICT", actualHash)
            if (actualHash != request.contentSha256)
                return PortableTodoStorageReview("UNCHANGED_SOURCE_DIFFERENT_PAYLOAD", actualHash)
        }
        if (actualHash == request.contentSha256) return PortableTodoStorageReview(
            "IDENTICAL_RETRY", actualHash, verifiedPayload = true)
        return PortableTodoStorageReview("STAGE_PERMITTED_AFTER_S00_CAS", actualHash)
    }

    /**
     * Compare a real S00 receipt + independent bytes. Valid results only prove
     * payload compatibility; authorityState=file_primary must still be checked
     * against S00's durable head and old-writer freeze in B2.
     */
    fun reviewReadback(
        request: PortableTodoStageRequest,
        receipt: PortableTodoStorageReceipt?,
        readbackBytes: ByteArray?
    ): PortableTodoStorageReview {
        if (receipt == null || readbackBytes == null)
            return PortableTodoStorageReview("MISSING_READBACK_RECEIPT")
        if (receipt.authorityState in setOf("permission_lost", "missing", "conflict",
                "unsupported", "partial", "snapshot_stale")) {
            return PortableTodoStorageReview("S00_" + receipt.authorityState.uppercase())
        }
        if (receipt.lastErrorCode != null)
            return PortableTodoStorageReview("S00_REPORTED_ERROR")
        if (receipt.authorityState !in setOf("staged", "verified", "activation_pending", "file_primary"))
            return PortableTodoStorageReview("UNSUPPORTED_AUTHORITY_STATE")
        if (request.expectedGrantContextId != null &&
            request.expectedGrantContextId != receipt.grantContextId)
            return PortableTodoStorageReview("GRANT_CONTEXT_CHANGED")
        if (request.expectedHeadGeneration != null &&
            receipt.headGeneration < request.expectedHeadGeneration)
            return PortableTodoStorageReview("HEAD_GENERATION_REGRESSION")
        if (receipt.module != request.module || receipt.nativeId != request.nativeId ||
            receipt.destinationLogicalPath != request.logicalPath ||
            receipt.fileFormatVersion != request.fileFormatVersion ||
            receipt.sourceRevision != request.sourceRevision ||
            receipt.sourceHash != request.sourceHash ||
            receipt.fileLength != request.byteLength ||
            receipt.headGeneration < 0 || receipt.grantContextId.isBlank() ||
            receipt.checkedAt < 0) {
            return PortableTodoStorageReview("RECEIPT_MISMATCH")
        }
        if (readbackBytes.size != request.byteLength ||
            receipt.destinationHash != request.contentSha256 ||
            PortableTodoRules.sha256(readbackBytes) != request.contentSha256) {
            return PortableTodoStorageReview("READBACK_HASH_MISMATCH")
        }
        val parsed = try {
            PortableTodoJson.decodeUtf8(readbackBytes)
        } catch (error: PortableTodoRejected) {
            return PortableTodoStorageReview(
                if (error.code == "INVALID_UTF8") "READBACK_INVALID_UTF8"
                else "READBACK_INVALID_JSON"
            )
        }
        if (parsed.snapshotId != request.snapshotId ||
            parsed.tasks.size != request.taskCount ||
            parsed.lists.size != request.listCount ||
            !parsed.source.complete) {
            return PortableTodoStorageReview("READBACK_ENTITY_MISMATCH")
        }
        return PortableTodoStorageReview(
            if (receipt.authorityState == "file_primary")
                "RECEIPT_CLAIMS_FILE_PRIMARY_UNCONFIRMED"
            else "READBACK_MATCHES_CANDIDATE",
            request.contentSha256, verifiedPayload = true,
            activated = false
        )
    }
}
