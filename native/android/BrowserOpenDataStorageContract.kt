package dev.omniflow.omniflow

import java.nio.charset.StandardCharsets

/**
 * S06 domain DTOs to be mapped to the real S00 storage API AFTER freeze.
 * This is not an S00 implementation, writer, SAF cache or state machine.
 */
internal object BrowserOpenDataStorageContract {
    const val MODULE = "browser"
    const val API_STATUS = "S00_INTERFACE_NOT_FROZEN"

    enum class Authority {
        LEGACY_AUTHORITY, STAGED, VERIFIED, ACTIVATION_PENDING,
        FILE_PRIMARY, CONFLICT, PERMISSION_LOST, MISSING, PARTIAL, TOMBSTONED
    }

    enum class ErrorCode {
        NONE, S00_API_UNAVAILABLE, SNAPSHOT_NOT_ATOMIC, SOURCE_CHANGED,
        SOURCE_INCOMPLETE, UNVERIFIED_OR_MISSING_FILE, UNSAFE_LOGICAL_PATH,
        INVALID_SOURCE_ID, DUPLICATE_ENTITY, DUPLICATE_PATH,
        DESTINATION_HASH_CONFLICT, FILE_SET_INCOMPLETE,
        SAF_PERMISSION_LOST, SAF_UNSUPPORTED, PROVIDER_WRITE_FAILED,
        EXTERNAL_FILE_EDIT, TOMBSTONE_PENDING, UNKNOWN_RECEIPT,
        ACTIVATION_NOT_VERIFIED
    }

    data class SourceSnapshot(
        /** Stable digest/token of ONE source-consistent legacy state snapshot. */
        val sourceRevision: String,
        val sourceSha256: String,
        val complete: Boolean,
        val consistentCaptureConfirmed: Boolean,
        val capturedCount: Int
    )

    data class Entity(
        val nativeId: String,
        val kind: String,
        val sourceHash: String,
        /** Multiple files may belong to the same business script entity. */
        val files: List<DomainFile>
    )

    data class DomainFile(
        val logicalPath: String,
        val utf8: String
    ) {
        val sha256: String get() = BrowserOpenDataBookmarks.sha256(utf8)
        val byteLength: Int get() = utf8.toByteArray(StandardCharsets.UTF_8).size
    }

    /** Preflight-only plan. B1 code NEVER writes the files. */
    data class Plan(
        val snapshot: SourceSnapshot,
        val entities: List<Entity>,
        val errorCodes: List<ErrorCode>,
        val authority: Authority = Authority.LEGACY_AUTHORITY
    ) {
        val canStageViaS00: Boolean get() = errorCodes.isEmpty() &&
            authority == Authority.LEGACY_AUTHORITY
    }

    /**
     * Future S00 mapping must include expected preimage hash/provider version
     * and must reject mismatch; this DTO itself confers no write permission.
     */
    data class FileOperation(
        val module: String = MODULE,
        val nativeId: String,
        val kind: String,
        val destinationLogicalPath: String,
        val fileFormatVersion: String,
        val expectedSourceRevision: String,
        val expectedSourceSha256: String,
        val expectedDestinationSha256: String,
        val expectedDestinationByteLength: Int,
        val expectedExistingHeadSha256: String? = null,
        val expectedProviderIdentity: String? = null,
        val allowOverwrite: Boolean = false
    )

    /** S00 or S09-provided evidence only, NOT created optimistically by S06. */
    data class StorageReceipt(
        val module: String,
        val nativeId: String,
        val sourceRevision: String,
        val sourceHash: String,
        val destinationLogicalPath: String,
        val destinationHash: String,
        val fileFormatVersion: String,
        val authorityState: Authority,
        val checkedAt: Long,
        val lastErrorCode: String?,
        val readBackVerified: Boolean,
        val writerFrozen: Boolean,
        val independentlyReopened: Boolean
    )

    data class Audit(
        val errors: List<ErrorCode>,
        val completedFiles: Int,
        val expectedFiles: Int,
        val authority: Authority
    ) {
        /** A verified candidate isn't an activated primary file. */
        val filePrimaryConfirmed: Boolean get() = authority == Authority.FILE_PRIMARY &&
            errors.isEmpty()
    }

    private val sha = Regex("[a-f0-9]{64}")

    fun validatePlan(snapshot: SourceSnapshot, entities: List<Entity>): Plan {
        val errors = mutableListOf<ErrorCode>()
        if (!snapshot.consistentCaptureConfirmed)
            errors.add(ErrorCode.SNAPSHOT_NOT_ATOMIC)
        if (!snapshot.complete || snapshot.capturedCount != entities.size ||
            entities.isEmpty())
            errors.add(ErrorCode.SOURCE_INCOMPLETE)
        if (snapshot.sourceRevision.isBlank() ||
            !sha.matches(snapshot.sourceSha256))
            errors.add(ErrorCode.SOURCE_CHANGED)
        if (entities.map { it.kind to it.nativeId }.distinct().size != entities.size)
            errors.add(ErrorCode.DUPLICATE_ENTITY)
        val paths = entities.flatMap { it.files.map(DomainFile::logicalPath) }
        if (paths.distinct().size != paths.size)
            errors.add(ErrorCode.DUPLICATE_PATH)
        if (entities.any {
                it.nativeId.isBlank() || it.nativeId.length > 160 ||
                it.nativeId.any { ch -> ch.isISOControl() } || it.kind.isBlank() ||
                !sha.matches(it.sourceHash) || it.files.isEmpty()
            }) errors.add(ErrorCode.INVALID_SOURCE_ID)
        if (paths.any { !BrowserOpenDataChanges.validLogicalPath(it) })
            errors.add(ErrorCode.UNSAFE_LOGICAL_PATH)
        return Plan(snapshot, entities, errors.distinct())
    }

    /** Generated only from a source-consistent plan, never from a mock save. */
    fun requests(plan: Plan): List<FileOperation> {
        if (!plan.canStageViaS00) return emptyList()
        return plan.entities.flatMap { entity ->
            entity.files.map { file ->
                FileOperation(
                    nativeId = entity.nativeId,
                    kind = entity.kind,
                    destinationLogicalPath = file.logicalPath,
                    fileFormatVersion = when {
                        file.logicalPath.endsWith("bookmarks.html") -> "netscape-html+omniflow-1"
                        file.logicalPath.endsWith("index.json") -> "omniflow-userscripts-index-1"
                        file.logicalPath.endsWith("config.json") -> "omniflow-browser-filters-2"
                        else -> "utf8-original-1"
                    },
                    expectedSourceRevision = plan.snapshot.sourceRevision,
                    expectedSourceSha256 = entity.sourceHash,
                    expectedDestinationSha256 = file.sha256,
                    expectedDestinationByteLength = file.byteLength
                )
            }
        }
    }

    fun audit(
        plan: Plan,
        receipts: List<StorageReceipt>,
        requireFilePrimary: Boolean = false
    ): Audit {
        if (!plan.canStageViaS00) return Audit(
            plan.errorCodes.ifEmpty { listOf(ErrorCode.SOURCE_INCOMPLETE) }, 0,
            plan.entities.sumOf { it.files.size }, Authority.LEGACY_AUTHORITY)
        val expected = requests(plan)
        val byPath = expected.associateBy { it.destinationLogicalPath }
        val errors = mutableListOf<ErrorCode>()
        if (receipts.size != expected.size ||
            receipts.map { it.destinationLogicalPath }.distinct().size != receipts.size)
            errors.add(ErrorCode.FILE_SET_INCOMPLETE)
        val verified = HashSet<String>()
        for (receipt in receipts) {
            val file = byPath[receipt.destinationLogicalPath]
            if (file == null || receipt.module != MODULE ||
                receipt.nativeId != file.nativeId ||
                receipt.sourceRevision != file.expectedSourceRevision ||
                receipt.sourceHash != file.expectedSourceSha256 ||
                receipt.fileFormatVersion != file.fileFormatVersion) {
                errors.add(ErrorCode.UNKNOWN_RECEIPT); continue
            }
            if (!sha.matches(receipt.destinationHash) ||
                receipt.destinationHash != file.expectedDestinationSha256) {
                errors.add(ErrorCode.DESTINATION_HASH_CONFLICT); continue
            }
            if (!receipt.readBackVerified || !receipt.independentlyReopened ||
                receipt.authorityState !in setOf(Authority.VERIFIED, Authority.FILE_PRIMARY)) {
                errors.add(ErrorCode.UNVERIFIED_OR_MISSING_FILE); continue
            }
            if (receipt.lastErrorCode != null) {
                errors.add(ErrorCode.UNKNOWN_RECEIPT); continue
            }
            verified.add(receipt.destinationLogicalPath)
        }
        if (verified.size != expected.size) errors.add(ErrorCode.FILE_SET_INCOMPLETE)
        val primary = errors.isEmpty() && expected.isNotEmpty() && receipts.all {
            it.authorityState == Authority.FILE_PRIMARY && it.writerFrozen &&
                it.readBackVerified && it.independentlyReopened
        }
        if (requireFilePrimary && !primary) errors.add(ErrorCode.ACTIVATION_NOT_VERIFIED)
        // Even fully verified files remain legacy-authority until S00 proves
        // durable cutover, old-writer freeze and independent restart recovery.
        return Audit(errors.distinct(), verified.size, expected.size,
            if (primary) Authority.FILE_PRIMARY else Authority.LEGACY_AUTHORITY)
    }
}
