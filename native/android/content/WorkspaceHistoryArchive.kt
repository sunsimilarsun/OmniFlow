package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * Immutable 256-head archive segments for the S00 observed-head ledger.
 * Segment 1 stays in the original folder, untouched. Generations 257+
 * use History/gXXXXXXXX/sXXXXXXXXXX, preserving original markers and blobs.
 * SAF does not provide cross-process O_EXCL, fsync, atomic rename or CAS.
 */
internal object WorkspaceHistoryArchive {
    const val SEGMENT_SIZE = WorkspaceFileLedger.MAX_VERSIONS
    const val SEGMENTS_PER_GROUP = 128
    /** Orphan stages are not silently erased to make room for more writes. */
    const val MAX_STAGES_PER_SEGMENT = 1024
    const val MAX_SEGMENTS_PER_SCAN = 1024
    private const val FORMAT = "omniflow.workspace-history-seal.v1"
    private val sha = Regex("[0-9a-f]{64}")
    private val file = Regex("seal-s([1-9][0-9]*)-g([1-9][0-9]*)-([0-9a-f]{20})\\.json")

    data class Seal(
        val targetHash: String,
        val segment: Long,
        val startGeneration: Long,
        val endGeneration: Long,
        val firstCommitSha256: String,
        val lastCommitSha256: String,
        val previousSealSha256: String?,
        val markerChainSha256: String
    )
    data class FileRecord(val name: String, val body: String)
    data class VerifiedSeal(val data: Seal, val fileName: String, val sha256: String)

    fun segmentFor(generation: Long): Long {
        require(generation > 0) { "INVALID_GENERATION" }
        return 1L + (generation - 1L) / SEGMENT_SIZE
    }

    fun segmentName(segment: Long): String {
        require(segment >= 2 && segment <= Long.MAX_VALUE / SEGMENT_SIZE) {
            "INVALID_ARCHIVE_SEGMENT"
        }
        return "s-" + segment.toString().padStart(10, '0')
    }

    fun groupName(segment: Long): String {
        require(segment >= 2) { "INVALID_ARCHIVE_SEGMENT" }
        return "g-" + (1L + (segment - 2L) / SEGMENTS_PER_GROUP)
            .toString().padStart(8, '0')
    }

    fun isSeal(name: String): Boolean = name.startsWith("seal-")

    fun markerChainDigest(heads: List<WorkspaceFileLedger.Head>): String {
        require(heads.size == SEGMENT_SIZE) { "SEGMENT_NOT_FULL" }
        return ContentContract.sha256(heads.joinToString("\n") {
            it.entry.generation.toString() + ":" + it.sha256 + ":" + it.fileName
        })
    }

    fun make(
        target: WorkspaceFileLedger.Target,
        segment: Long,
        heads: List<WorkspaceFileLedger.Head>,
        previousSealSha256: String?
    ): Seal {
        target.validate()
        require(heads.size == SEGMENT_SIZE) { "SEGMENT_NOT_FULL" }
        val start = (segment - 1L) * SEGMENT_SIZE + 1L
        require(heads.first().entry.generation == start &&
            heads.last().entry.generation == start + SEGMENT_SIZE - 1L &&
            (if (segment == 1L) previousSealSha256 == null
            else previousSealSha256 != null && sha.matches(previousSealSha256))) {
            "ARCHIVE_CHAIN_CONFLICT"
        }
        heads.forEachIndexed { offset, head ->
            require(head.entry.generation == start + offset &&
                head.entry.module == target.module &&
                head.entry.nativeId == target.nativeId &&
                head.entry.logicalPath == target.logicalPath &&
                head.sha256 == WorkspaceFileLedger.headSha256(head.entry) &&
                head.fileName == WorkspaceFileLedger.headName(head.entry)) {
                "ARCHIVE_CHAIN_CONFLICT"
            }
            if (offset > 0) {
                val prior = heads[offset - 1]
                require(head.entry.parentCommitSha256 == prior.sha256 &&
                    head.entry.sourceRevision > prior.entry.sourceRevision) {
                    "ARCHIVE_CHAIN_CONFLICT"
                }
            } else if (segment == 1L) {
                require(head.entry.parentCommitSha256 == null) {
                    "ARCHIVE_CHAIN_CONFLICT"
                }
            }
        }
        return Seal(target.idHash, segment, start, start + SEGMENT_SIZE - 1L,
            heads.first().sha256, heads.last().sha256, previousSealSha256,
            markerChainDigest(heads))
    }

    fun encode(seal: Seal): String {
        require(sha.matches(seal.targetHash) && seal.segment >= 1L &&
            seal.segment <= Long.MAX_VALUE / SEGMENT_SIZE &&
            seal.startGeneration == (seal.segment - 1L) * SEGMENT_SIZE + 1L &&
            seal.endGeneration == seal.startGeneration + SEGMENT_SIZE - 1L &&
            sha.matches(seal.firstCommitSha256) &&
            sha.matches(seal.lastCommitSha256) &&
            sha.matches(seal.markerChainSha256) &&
            (if (seal.segment == 1L) seal.previousSealSha256 == null
             else seal.previousSealSha256 != null &&
                sha.matches(seal.previousSealSha256))) { "INVALID_ARCHIVE_SEAL" }
        return "{\"format\":" + JSONObject.quote(FORMAT) + "," +
            "\"targetHash\":" + JSONObject.quote(seal.targetHash) + "," +
            "\"segment\":" + seal.segment + "," +
            "\"startGeneration\":" + seal.startGeneration + "," +
            "\"endGeneration\":" + seal.endGeneration + "," +
            "\"firstCommitSha256\":" + JSONObject.quote(seal.firstCommitSha256) + "," +
            "\"lastCommitSha256\":" + JSONObject.quote(seal.lastCommitSha256) + "," +
            "\"previousSealSha256\":" +
                (seal.previousSealSha256?.let { JSONObject.quote(it) } ?: "null") + "," +
            "\"markerChainSha256\":" + JSONObject.quote(seal.markerChainSha256) + "}"
    }

    fun sealSha256(seal: Seal): String = ContentContract.sha256(encode(seal))
    fun sealName(seal: Seal): String =
        "seal-s" + seal.segment + "-g" + seal.endGeneration + "-" +
            sealSha256(seal).take(20) + ".json"

    fun decode(record: FileRecord): VerifiedSeal {
        require(record.body.length <= 4096) { "INVALID_ARCHIVE_SEAL" }
        val obj = try { JSONObject(record.body) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_SEAL") }
        require(obj.length() == 9 && obj.optString("format") == FORMAT) {
            "INVALID_ARCHIVE_SEAL"
        }
        val seal = try {
            Seal(obj.getString("targetHash"), obj.getLong("segment"),
                obj.getLong("startGeneration"), obj.getLong("endGeneration"),
                obj.getString("firstCommitSha256"),
                obj.getString("lastCommitSha256"),
                if (obj.isNull("previousSealSha256")) null
                    else obj.getString("previousSealSha256"),
                obj.getString("markerChainSha256"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_SEAL") }
        require(file.matches(record.name) && encode(seal) == record.body &&
            sealName(seal) == record.name) { "INVALID_ARCHIVE_SEAL" }
        return VerifiedSeal(seal, record.name, sealSha256(seal))
    }

    fun verify(
        target: WorkspaceFileLedger.Target,
        segment: Long,
        heads: List<WorkspaceFileLedger.Head>,
        previousSealSha256: String?,
        record: FileRecord
    ): VerifiedSeal {
        val verified = decode(record)
        val expected = make(target, segment, heads, previousSealSha256)
        require(encode(expected) == record.body) { "ARCHIVE_SEAL_CONFLICT" }
        return verified
    }
}

/** Canonical sidecar for a user-confirmed, immutable raw-byte recovery copy. */
internal object WorkspaceRecoveryEvidence {
    private const val FORMAT = "omniflow.workspace-recovery-evidence.v1"
    private val sha = Regex("[0-9a-f]{64}")
    data class Entry(
        val targetHash: String,
        val sourceKind: String,
        val originalFileName: String,
        val observedSha256: String,
        val observedHeadSha256: String?
    )
    fun validate(e: Entry) {
        require(sha.matches(e.targetHash) &&
            e.sourceKind in setOf("stable", "orphan_stage") &&
            e.originalFileName.length in 1..120 &&
            e.originalFileName.none { it.isISOControl() || it == '/' || it == '\\' } &&
            sha.matches(e.observedSha256) &&
            (e.observedHeadSha256 == null ||
                sha.matches(e.observedHeadSha256))) { "INVALID_RECOVERY_ENTRY" }
    }
    fun encode(e: Entry): String {
        validate(e)
        return "{\"format\":" + JSONObject.quote(FORMAT) + "," +
            "\"targetHash\":" + JSONObject.quote(e.targetHash) + "," +
            "\"sourceKind\":" + JSONObject.quote(e.sourceKind) + "," +
            "\"originalFileName\":" + JSONObject.quote(e.originalFileName) + "," +
            "\"observedSha256\":" + JSONObject.quote(e.observedSha256) + "," +
            "\"observedHeadSha256\":" +
                (e.observedHeadSha256?.let { JSONObject.quote(it) } ?: "null") + "}"
    }
    fun name(e: Entry): String = "evidence-" +
        ContentContract.sha256(encode(e)).take(20) + ".json"
    fun contentName(e: Entry): String = "bytes-" +
        ContentContract.sha256(encode(e)).take(20) + "-" +
        e.observedSha256.take(32) + ".blob"
    fun decode(name: String, raw: String): Entry {
        require(raw.length <= 4096) { "INVALID_RECOVERY_ENTRY" }
        val obj = try { JSONObject(raw) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_RECOVERY_ENTRY") }
        require(obj.length() == 6 && obj.optString("format") == FORMAT) {
            "INVALID_RECOVERY_ENTRY"
        }
        val entry = try {
            Entry(obj.getString("targetHash"), obj.getString("sourceKind"),
                obj.getString("originalFileName"), obj.getString("observedSha256"),
                if (obj.isNull("observedHeadSha256")) null
                    else obj.getString("observedHeadSha256"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_RECOVERY_ENTRY") }
        require(encode(entry) == raw && name(entry) == name) {
            "INVALID_RECOVERY_ENTRY"
        }
        return entry
    }
}
