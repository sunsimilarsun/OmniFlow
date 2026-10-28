package dev.omniflow.omniflow.content

/**
 * A wire-only S02 adapter for S00 WorkspaceStorageContractV1 (PR #92).
 *
 * IMPORTANT:
 *  - S00 lives on a dependency branch, so this S02-owned file deliberately
 *    does NOT duplicate/import WorkspaceFilePort or invoke SAF/MethodChannel.
 *  - B10 may use the exact channel/method/argument maps AFTER merging S00.
 *  - S00 reports authorityState=staged even for workspaceReadVerified.
 *    An observed immutable head is never a G3 file_primary cutover.
 *  - "b05" owns both Articles/ and Excerpts/ UUIDs in S00's module registry.
 */
internal data class S02WorkspacePortCall(
    val channel: String,
    val method: String,
    val arguments: Map<String, Any?>
)

/** The S00 errorDetail envelope already classifies failures. S02 consumes
 * that classification rather than copying S00's current error-code table. */
internal data class S02WorkspacePortError(
    val code: String,
    val group: String,
    val retryAutomatically: Boolean = false,
    val preserveOriginalFiles: Boolean = true
)

internal data class S02WorkspaceStageObservation(
    val destinationSha256: String,
    val pendingRecovery: Boolean,
    val checkedAt: Long,
    val sourceRevisionChecked: Boolean = false,
    val authorityActivated: Boolean = false
)

internal data class S02WorkspaceObservedFile(
    val record: S02CompleteRecord,
    val headSha256: String,
    val generation: Long,
    val checkedAt: Long,
    val authorityState: String = "staged",
    val sourceRevisionChecked: Boolean = false,
    val authorityActivated: Boolean = false,
    val providerCasGuaranteed: Boolean = false
)

/** A commit marker observed by S00 is STILL a staged artifact, never G3. */
internal data class S02WorkspaceHeadMarker(
    val headSha256: String,
    val generation: Long,
    val checkedAt: Long,
    val authorityActivated: Boolean = false
)

internal object S02WorkspacePortWire {
    const val CHANNEL = "dev.omniflow/documents.v1"
    const val PROTOCOL_VERSION = 1
    const val PROTOCOL_FORMAT = "omniflow.workspace-port.v1"
    const val MODULE = "b05"
    const val FORMAT_TOKEN = "omniflow.s02.content.v2"
    const val MAX_S00_BLOB_BYTES = 6 * 1024 * 1024
    private val SHA = Regex("[0-9a-f]{64}")

    private fun reject(code: String): Nothing = throw S02Rejected(code)

    /** S00's PlatformException details are authoritative for the grouping.
     * If unavailable, the failure is unknown; never silently retry or delete.
     */
    fun bridgeFailure(
        code: String, details: Map<String, Any?>?
    ): S02WorkspacePortError {
        if (code.isBlank() || code.length > 128 ||
            code.any { it.isISOControl() })
            reject("S02_S00_ERROR_INVALID")
        if (details == null) return S02WorkspacePortError(code, "unknown")
        val group = details["errorGroup"] as? String
            ?: reject("S02_S00_ERROR_INVALID")
        if (details["protocolVersion"] != PROTOCOL_VERSION ||
            details["protocolFormat"] != PROTOCOL_FORMAT ||
            group !in setOf("input", "permission", "provider", "conflict",
                "interrupted", "integrity", "limit", "unavailable") ||
            details["retryAutomatically"] != false ||
            details["preserveOriginalFiles"] != true)
            reject("S02_S00_ERROR_INVALID")
        return S02WorkspacePortError(code, group)
    }

    /**
     * Validates even manually supplied stage requests. Prevents changing the
     * stable B05 identity, file category or source fingerprint at the bridge.
     */
    private fun validatedBytes(request: S02StorageStageRequest): ByteArray {
        if (request.module != MODULE ||
            request.fileFormat != S02CompleteRecordCodec.FORMAT ||
            request.fileFormatVersion != S02CompleteRecordCodec.SCHEMA_VERSION)
            reject("S02_S00_TARGET_INCOMPATIBLE")
        val itemId = try { ContentContract.uuid(request.nativeId) }
            catch (_: ContentRejected) { reject("S02_S00_TARGET_INCOMPATIBLE") }
        if (itemId != request.nativeId || request.sourceRevision < 1L ||
            !SHA.matches(request.sourceHash) || !SHA.matches(request.sourceBodyHash) ||
            !SHA.matches(request.expectedFileSha256) ||
            request.sourceSnapshotId.isBlank() ||
            !SHA.matches(request.sourceSnapshotWatermark) ||
            !request.requirePersistedGrant)
            reject("S02_S00_TARGET_INCOMPATIBLE")
        val expectedPath = when (request.kind) {
            "web", "rss", "ai_summary" -> "Articles/$itemId.json"
            "note" -> "Excerpts/$itemId.json"
            else -> reject("S02_S00_TARGET_INCOMPATIBLE")
        }
        if (request.destinationLogicalPath != expectedPath)
            reject("S02_S00_TARGET_INCOMPATIBLE")
        val bytes = request.payloadUtf8.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_S00_BLOB_BYTES || bytes.size != request.expectedByteLength ||
            ContentContract.sha256(request.payloadUtf8) != request.expectedFileSha256)
            reject("S02_S00_PAYLOAD_MISMATCH")
        val record = S02CompleteRecordCodec.decodeComplete(request.payloadUtf8)
        if (record.content.itemId != itemId ||
            record.content.kind.name.lowercase() != request.kind ||
            record.content.revision != request.sourceRevision ||
            record.content.bodyHash != request.sourceBodyHash ||
            record.content.deletedAt != null ||
            record.sourceFingerprint != request.sourceHash ||
            record.content.proposedPath() != request.destinationLogicalPath)
            reject("S02_S00_PAYLOAD_MISMATCH")
        return bytes
    }

    /** S00 WorkspaceFileLedger.Target requires exactly six keys.
     * sourceSnapshotId/watermark are kept on the S02 request, not misrepresented
     * as S00 receipt fields, because its v1 port does not expose them. */
    fun target(request: S02StorageStageRequest): Map<String, Any?> {
        validatedBytes(request)
        return linkedMapOf(
            "module" to MODULE,
            "nativeId" to request.nativeId,
            "logicalPath" to request.destinationLogicalPath,
            "sourceRevision" to request.sourceRevision,
            "sourceHash" to request.sourceHash,
            "formatVersion" to FORMAT_TOKEN
        )
    }

    fun stageCall(request: S02StorageStageRequest): S02WorkspacePortCall {
        val bytes = validatedBytes(request)
        return S02WorkspacePortCall(CHANNEL, "workspaceStageImmutable",
            target(request) + mapOf("content" to bytes))
    }

    fun listCall(request: S02StorageStageRequest): S02WorkspacePortCall =
        S02WorkspacePortCall(CHANNEL, "workspaceListSnapshot", target(request))

    fun readCall(request: S02StorageStageRequest): S02WorkspacePortCall =
        S02WorkspacePortCall(CHANNEL, "workspaceReadVerified", target(request))

    fun reconcileCall(request: S02StorageStageRequest): S02WorkspacePortCall =
        S02WorkspacePortCall(CHANNEL, "workspaceReconcile", target(request))

    /**
     * S00 observed-head publication is explicit/confirmed; it does not freeze
     * B05 or grant G3 authority. The caller must recapture and recheck the
     * entire B05 source BEFORE creating this request.
     */
    fun observedCommitCall(
        request: S02StorageStageRequest,
        recheck: S02SourceRecheck,
        expectedParentSha256: String?,
        userConfirmed: Boolean
    ): S02WorkspacePortCall {
        if (!userConfirmed) reject("S02_S00_CONFIRMATION_REQUIRED")
        if (!recheck.sourceMatchedAtCapture || recheck.authorityActivated ||
            recheck.sourceId != request.nativeId ||
            recheck.sourceRevision != request.sourceRevision ||
            recheck.sourceHash != request.sourceHash ||
            recheck.snapshotWatermark != request.sourceSnapshotWatermark)
            reject("S02_SOURCE_CHANGED")
        if (expectedParentSha256 != null && !SHA.matches(expectedParentSha256))
            reject("S02_S00_INVALID_PARENT")
        return S02WorkspacePortCall(CHANNEL, "workspaceCommitObservedHead",
            target(request) + mapOf(
                "contentSha256" to request.expectedFileSha256,
                "expectedParentSha256" to expectedParentSha256,
                "confirmed" to true))
    }

    private fun mapString(source: Map<String, Any?>, name: String): String =
        source[name] as? String ?: reject("S02_S00_RECEIPT_INVALID")

    private fun mapNumber(source: Map<String, Any?>, name: String): Long =
        when (val value = source[name]) {
            is Int -> value.toLong()
            is Long -> value
            else -> reject("S02_S00_RECEIPT_INVALID")
        }

    private fun mapBool(source: Map<String, Any?>, name: String): Boolean =
        source[name] as? Boolean ?: reject("S02_S00_RECEIPT_INVALID")

    /**
     * S00 v1 has authorityActivated=false, sourceRevisionChecked=false and
     * providerCasGuaranteed=false even after successful observed-head read.
     * Reject unexpected claims rather than promoting them to file_primary.
     */
    private fun coreReceipt(
        request: S02StorageStageRequest,
        receipt: Map<String, Any?>
    ): Long {
        validatedBytes(request)
        if (mapNumber(receipt, "protocolVersion") != PROTOCOL_VERSION.toLong() ||
            mapString(receipt, "protocolFormat") != PROTOCOL_FORMAT ||
            mapString(receipt, "module") != MODULE ||
            mapString(receipt, "nativeId") != request.nativeId ||
            mapString(receipt, "destinationLogicalPath") != request.destinationLogicalPath ||
            mapString(receipt, "fileFormatVersion") != FORMAT_TOKEN ||
            mapNumber(receipt, "sourceRevision") != request.sourceRevision ||
            mapString(receipt, "sourceHash") != request.sourceHash)
            reject("S02_S00_RECEIPT_IDENTITY")
        val checkedAt = mapNumber(receipt, "checkedAt")
        if (checkedAt < 0 || mapBool(receipt, "authorityActivated") ||
            mapBool(receipt, "sourceRevisionChecked") ||
            mapBool(receipt, "providerCasGuaranteed"))
            reject("S02_S00_AUTHORITY_UNSUPPORTED")
        val error = receipt["lastErrorCode"]
        if (error != null) {
            if (error !is String) reject("S02_S00_RECEIPT_INVALID")
            if (error in setOf("PERMISSION_REVOKED", "UNCONFIGURED", "READ_ONLY"))
                reject("S02_PERMISSION_LOST")
            reject("S02_STORAGE_ERROR")
        }
        when (mapString(receipt, "authorityState")) {
            "permission_lost" -> reject("S02_PERMISSION_LOST")
            "conflict", "partial", "missing" -> reject("S02_STORAGE_CONFLICT")
            "staged" -> Unit
            else -> reject("S02_S00_AUTHORITY_UNSUPPORTED")
        }
        return checkedAt
    }

    /**
     * Stage receipt is pending evidence only, not readback verification.
     * A stage still needs explicit observed-head publication and readback.
     */
    fun inspectStageReceipt(
        request: S02StorageStageRequest,
        receipt: Map<String, Any?>
    ): S02WorkspaceStageObservation {
        val checkedAt = coreReceipt(request, receipt)
        if (mapString(receipt, "state") != "staged" ||
            mapString(receipt, "destinationHash") != request.expectedFileSha256 ||
            !mapBool(receipt, "pendingRecovery"))
            reject("S02_S00_STAGE_NOT_OBSERVED")
        return S02WorkspaceStageObservation(
            request.expectedFileSha256, pendingRecovery = true, checkedAt = checkedAt)
    }

    /** The observed-head marker itself has NO user-content readback bytes.
     * A subsequent workspaceReadVerified + source recapture remains mandatory.
     */
    fun inspectCommitReceipt(
        request: S02StorageStageRequest,
        receipt: Map<String, Any?>
    ): S02WorkspaceHeadMarker {
        val checkedAt = coreReceipt(request, receipt)
        if (mapString(receipt, "state") != "observed_head" ||
            mapString(receipt, "destinationHash") != request.expectedFileSha256)
            reject("S02_S00_COMMIT_NOT_OBSERVED")
        val hash = mapString(receipt, "headSha256")
        val generation = mapNumber(receipt, "generation")
        if (!SHA.matches(hash) || generation < 1L)
            reject("S02_S00_COMMIT_NOT_OBSERVED")
        return S02WorkspaceHeadMarker(hash, generation, checkedAt)
    }

    /**
     * Validate S00 workspaceReadVerified response. It proves only that S00
     * observed consistent stable+head+stage bytes at that instant; it does not
     * bind a fresh B05 source snapshot or activate file authority.
     */
    fun inspectObservedRead(
        request: S02StorageStageRequest,
        receipt: Map<String, Any?>
    ): S02WorkspaceObservedFile {
        val checkedAt = coreReceipt(request, receipt)
        if (mapString(receipt, "state") != "observed_bytes" ||
            mapBool(receipt, "pendingRecovery") ||
            !mapBool(receipt, "fileObservationMatchesHead") ||
            mapNumber(receipt, "headCurrentSourceRevision") != request.sourceRevision ||
            mapString(receipt, "destinationHash") != request.expectedFileSha256)
            reject("S02_S00_READBACK_UNVERIFIED")
        val headSha = mapString(receipt, "headSha256")
        val generation = mapNumber(receipt, "generation")
        if (!SHA.matches(headSha) || generation < 1L)
            reject("S02_S00_READBACK_UNVERIFIED")
        val bytes = receipt["content"] as? ByteArray
            ?: reject("S02_S00_READBACK_MISSING")
        if (bytes.size != request.expectedByteLength ||
            bytes.size > MAX_S00_BLOB_BYTES)
            reject("S02_S00_READBACK_HASH")
        val exact = S02StrictJson.decodeUtf8(bytes)
        if (exact != request.payloadUtf8 ||
            ContentContract.sha256(exact) != request.expectedFileSha256)
            reject("S02_S00_READBACK_HASH")
        val decoded = S02CompleteRecordCodec.decodeComplete(exact)
        if (decoded.content.itemId != request.nativeId ||
            decoded.content.revision != request.sourceRevision ||
            decoded.sourceFingerprint != request.sourceHash ||
            decoded.content.bodyHash != request.sourceBodyHash ||
            decoded.content.proposedPath() != request.destinationLogicalPath)
            reject("S02_S00_READBACK_IDENTITY")
        return S02WorkspaceObservedFile(decoded, headSha,
            generation, checkedAt)
    }
}
