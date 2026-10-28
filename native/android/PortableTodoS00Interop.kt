package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets

/**
 * Domain-side, pure-data binding for the REAL S00 observed-head MethodChannel
 * contract in PR #92 (WorkspaceFileLedger / DocumentsWorkspaceBridge).
 *
 * NO direct S00 dependency is introduced in B1 because that PR is not merged
 * into this branch. B10 owns the actual bridge call, grant, UI and host sync.
 * S00's observed bytes remain STAGED evidence, never file-primary authority.
 */
internal data class PortableTodoS00Envelope(
    val targetArgs: Map<String, Any>,
    val content: ByteArray,
    val contentSha256: String,
    /** Hash of S00's parent COMMIT JSON, NOT hash of Tasks/tasks.json bytes. */
    val expectedParentCommitSha256: String?
) {
    fun stageArgs(): Map<String, Any> =
        targetArgs + ("content" to content.copyOf())

    /** Only B2 UI may request an explicit user-confirmed observed head. */
    fun observedHeadArgs(userConfirmed: Boolean): Map<String, Any?> =
        targetArgs + mapOf(
            "contentSha256" to contentSha256,
            "expectedParentSha256" to expectedParentCommitSha256,
            "confirmed" to userConfirmed
        )
}

internal data class PortableTodoS00Review(
    val code: String,
    val payloadSha256: String? = null,
    val commitHeadSha256: String? = null,
    val generation: Long? = null,
    val verifiedStagedBytes: Boolean = false,
    /** Must remain false until real old-writer-freeze + G3 is implemented. */
    val authorityActivated: Boolean = false
)

internal object PortableTodoS00Interop {
    const val PORT_FORMAT = "tasks-json-v1"
    /** S00 WorkspaceStorageContractV1 in PR #92, not Todo JSON schema v1. */
    const val PROTOCOL_VERSION = 1
    const val PROTOCOL_FORMAT = "omniflow.workspace-port.v1"
    const val S00_MAX_BYTES = 6 * 1024 * 1024
    const val MODULE = "todo"
    const val NATIVE_ID = "tasks"
    const val LOGICAL_PATH = "Tasks/tasks.json"

    private val sha = Regex("[0-9a-f]{64}")
    private fun reject(code: String): Nothing = throw PortableTodoRejected(code)

    /**
     * S00 requires a POSITIVE NUMERIC source generation; Todo's v1
     * source.revision is an opaque string. The caller must supply a genuine,
     * separately audited monotonic sequence from the future B2 coordinator.
     *
     * Do not infer it from timestamps, max(todo.revision), a row offset,
     * SQLite's PRAGMA data_version, or the private alarm generation.
     */
    fun prepare(
        snapshot: PortableTodoSnapshot,
        auditedSourceSequence: Long,
        expectedParentCommitSha256: String?,
        /** Verified previous S00 head sourceRevision; required for any revision. */
        previousCommittedSourceSequence: Long? = null
    ): PortableTodoS00Envelope {
        PortableTodoRules.validate(snapshot)
        if (!snapshot.source.complete) reject("INCOMPLETE_SOURCE_SNAPSHOT")
        if (auditedSourceSequence < 1) reject("S00_SOURCE_SEQUENCE_REQUIRED")
        if (expectedParentCommitSha256 != null &&
            !sha.matches(expectedParentCommitSha256))
            reject("INVALID_PARENT_COMMIT_HASH")
        if (expectedParentCommitSha256 != null && previousCommittedSourceSequence == null)
            reject("PREVIOUS_SOURCE_SEQUENCE_REQUIRED")
        if (expectedParentCommitSha256 == null && previousCommittedSourceSequence != null)
            reject("UNEXPECTED_PREVIOUS_SEQUENCE")
        if (previousCommittedSourceSequence != null &&
            (previousCommittedSourceSequence < 1 ||
                auditedSourceSequence <= previousCommittedSourceSequence))
            reject("SOURCE_SEQUENCE_NOT_MONOTONIC")
        val content = PortableTodoJson.encode(snapshot).toByteArray(StandardCharsets.UTF_8)
        if (content.size > S00_MAX_BYTES) reject("S00_STAGE_LIMIT_EXCEEDED")
        val hash = PortableTodoRules.sha256(content)
        return PortableTodoS00Envelope(
            targetArgs = mapOf(
                "module" to MODULE,
                "nativeId" to NATIVE_ID,
                "logicalPath" to LOGICAL_PATH,
                "sourceRevision" to auditedSourceSequence,
                "sourceHash" to snapshot.source.sha256,
                "formatVersion" to PORT_FORMAT
            ),
            content = content, contentSha256 = hash,
            expectedParentCommitSha256 = expectedParentCommitSha256
        )
    }

    /**
     * Validate a result from S00.workspaceReadVerified, which yields a
     * Map<String,Any?> with raw content bytes, a content hash, a distinct
     * commit HEAD hash, and flags sourceRevisionChecked=false and
     * authorityActivated=false. This function NEVER certifies G3.
     */
    fun reviewObserved(
        request: PortableTodoS00Envelope,
        receipt: Map<String, Any?>
    ): PortableTodoS00Review {
        val error = receipt["lastErrorCode"] as? String
        if (error != null) return PortableTodoS00Review("S00_ERROR_" + error)
        if (receipt["protocolVersion"] != PROTOCOL_VERSION ||
            receipt["protocolFormat"] != PROTOCOL_FORMAT)
            return PortableTodoS00Review("S00_PROTOCOL_MISMATCH")
        if (receipt["authorityState"] != "staged")
            return PortableTodoS00Review("S00_NOT_STAGED")
        if (receipt["authorityActivated"] != false ||
            receipt["sourceRevisionChecked"] != false ||
            receipt["providerCasGuaranteed"] != false)
            return PortableTodoS00Review("UNSUPPORTED_S00_AUTHORITY_CLAIM")
        for (key in listOf("module", "nativeId", "logicalPath", "sourceHash")) {
            val s00Key = if (key == "logicalPath") "destinationLogicalPath" else key
            if (receipt[s00Key] != request.targetArgs[key])
                return PortableTodoS00Review("S00_TARGET_MISMATCH")
        }
        if (receipt["fileFormatVersion"] != request.targetArgs["formatVersion"] ||
            (receipt["sourceRevision"] as? Number)?.toLong() !=
                request.targetArgs["sourceRevision"])
            return PortableTodoS00Review("S00_TARGET_MISMATCH")
        val blob = receipt["content"] as? ByteArray
            ?: return PortableTodoS00Review("S00_MISSING_BYTES")
        if (blob.size != request.content.size || blob.size > S00_MAX_BYTES)
            return PortableTodoS00Review("S00_BYTE_LENGTH_MISMATCH")
        val digest = PortableTodoRules.sha256(blob)
        if (receipt["destinationHash"] != request.contentSha256 ||
            digest != request.contentSha256 ||
            !blob.contentEquals(request.content))
            return PortableTodoS00Review("S00_CONTENT_CHANGED")
        fun integer(value: Any?): Long? = when (value) {
            is Long -> value
            is Int -> value.toLong()
            else -> null
        }
        val generation = integer(receipt["generation"])
        val commitSha = receipt["headSha256"] as? String
        if (generation == null || generation !in 1L..256L ||
            commitSha == null || !sha.matches(commitSha))
            return PortableTodoS00Review("S00_HEAD_MISSING")
        // S00 starts local generation 1 again after sealing each 256-entry
        // epoch. Older v1 receipts omit epoch metadata and describe epoch 1;
        // newer receipts must supply a consistent epoch/global pair.
        val epoch: Long
        val globalGeneration: Long
        if (receipt["headEpoch"] == null && receipt["globalGeneration"] == null) {
            epoch = 1L
            globalGeneration = generation
        } else {
            epoch = integer(receipt["headEpoch"])
                ?: return PortableTodoS00Review("S00_HEAD_MISSING")
            globalGeneration = integer(receipt["globalGeneration"])
                ?: return PortableTodoS00Review("S00_HEAD_MISSING")
            if (epoch !in 1L..512L ||
                globalGeneration != (epoch - 1L) * 256L + generation)
                return PortableTodoS00Review("S00_HEAD_MISSING")
        }
        val expected = request.expectedParentCommitSha256
        if (expected == null && globalGeneration != 1L)
            return PortableTodoS00Review("S00_UNEXPECTED_GENERATION")
        if (expected != null && globalGeneration <= 1L)
            return PortableTodoS00Review("S00_PARENT_COMMIT_MISMATCH")
        val decoded = try {
            PortableTodoJson.decodeUtf8(blob)
        } catch (_: PortableTodoRejected) {
            return PortableTodoS00Review("S00_CONTENT_INVALID")
        }
        if (decoded.source.sha256 != request.targetArgs["sourceHash"] ||
            decoded.source.complete != true)
            return PortableTodoS00Review("S00_SOURCE_MISMATCH")
        return PortableTodoS00Review(
            code = "S00_STAGED_BYTES_MATCH",
            payloadSha256 = digest,
            commitHeadSha256 = commitSha,
            generation = generation,
            verifiedStagedBytes = true,
            authorityActivated = false
        )
    }
}
