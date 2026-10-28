package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * Append-only, non-destructive archival of 256-generation ledger segments.
 *
 * Segment 1 is the legacy root of each entity's Records directory. After a
 * verified seal, segment 2+ use History/bXXXXXXXX/pXXXXXXXX folders, where
 * each segment has its own existing WorkspaceFileLedger v1 (g1..g256).
 * No old head, blob, stage, original Markdown or evidence file is deleted.
 *
 * The seal links consecutive segments (previous seal and last head digest).
 * A seal is only a verified history checkpoint, NEVER an authority pointer.
 */
internal object WorkspaceHistoryArchive {
    const val SEGMENT_SIZE = WorkspaceFileLedger.MAX_VERSIONS
    private const val FORMAT = "omniflow.workspace-archive-seal.v1"
    private val sha = Regex("[0-9a-f]{64}")
    private val sealName = Regex("seal-s([0-9]{8})-([0-9a-f]{20})\\.json")

    data class Seal(
        val module: String, val nativeId: String, val logicalPath: String,
        val segment: Long, val previousSealSha256: String?,
        val previousHeadSha256: String?, val entriesSha256: String,
        val lastHeadFileName: String, val lastHeadBody: String,
    )
    data class FileRecord(val name: String, val body: String)
    data class SealHead(val seal: Seal, val sha256: String, val fileName: String,
        val lastHead: WorkspaceFileLedger.Head)

    /** All page names are deterministic. No index depends on document ID or mtime. */
    fun bucket(segment: Long): String {
        require(segment > 0 && segment <= 99999999L) { "HISTORY_SEGMENT_RANGE" }
        val number = (segment - 1) / 128
        return "b" + number.toString().padStart(8, '0')
    }
    fun page(segment: Long): String {
        require(segment >= 2 && segment <= 99999999L) { "HISTORY_SEGMENT_RANGE" }
        return "p" + segment.toString().padStart(8, '0')
    }
    fun firstGeneration(segment: Long): Long {
        require(segment > 0 && segment <= 99999999L)
        return (segment - 1) * SEGMENT_SIZE + 1
    }
    fun lastGeneration(segment: Long) = firstGeneration(segment) + SEGMENT_SIZE - 1

    private fun valid(seal: Seal) {
        require(seal.segment in 1L..99999999L &&
            sha.matches(seal.entriesSha256) &&
            (seal.previousSealSha256 == null || sha.matches(seal.previousSealSha256)) &&
            (seal.previousHeadSha256 == null || sha.matches(seal.previousHeadSha256)) &&
            seal.lastHeadBody.length <= 4096 &&
            (if (seal.segment == 1L)
                seal.previousSealSha256 == null && seal.previousHeadSha256 == null
             else seal.previousSealSha256 != null && seal.previousHeadSha256 != null)
        ) { "INVALID_ARCHIVE_SEAL" }
        val decoded = WorkspaceFileLedger.decode(
            WorkspaceFileLedger.FileRecord(seal.lastHeadFileName, seal.lastHeadBody))
        require(decoded.entry.module == seal.module &&
            decoded.entry.nativeId == seal.nativeId &&
            decoded.entry.logicalPath == seal.logicalPath &&
            decoded.entry.generation == SEGMENT_SIZE.toLong()) {
            "ARCHIVE_OWNER_OR_FINAL_GENERATION_MISMATCH"
        }
    }

    fun encode(seal: Seal): String {
        valid(seal)
        fun q(value: String) = JSONObject.quote(value)
        return "{\"format\":\"" + FORMAT + "\"," +
            "\"module\":" + q(seal.module) +
            ",\"nativeId\":" + q(seal.nativeId) +
            ",\"logicalPath\":" + q(seal.logicalPath) +
            ",\"segment\":" + seal.segment +
            ",\"previousSealSha256\":" +
                (seal.previousSealSha256?.let(::q) ?: "null") +
            ",\"previousHeadSha256\":" +
                (seal.previousHeadSha256?.let(::q) ?: "null") +
            ",\"entriesSha256\":" + q(seal.entriesSha256) +
            ",\"lastHeadFileName\":" + q(seal.lastHeadFileName) +
            ",\"lastHeadBody\":" + q(seal.lastHeadBody) + "}"
    }
    fun sha256(seal: Seal) = ContentContract.sha256(encode(seal))
    fun name(seal: Seal) = "seal-s" + seal.segment.toString().padStart(8, '0') +
        "-" + sha256(seal).take(20) + ".json"

    fun decode(file: FileRecord): SealHead {
        require(file.body.toByteArray(Charsets.UTF_8).size <= 8192) {
            "ARCHIVE_SEAL_TOO_LARGE"
        }
        val raw = try { JSONObject(file.body) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_SEAL") }
        require(raw.length() == 10 && raw.optString("format") == FORMAT &&
            sealName.matches(file.name)) { "INVALID_ARCHIVE_SEAL" }
        val seal = try {
            Seal(raw.getString("module"), raw.getString("nativeId"),
                raw.getString("logicalPath"), raw.getLong("segment"),
                if (raw.isNull("previousSealSha256")) null else
                    raw.getString("previousSealSha256"),
                if (raw.isNull("previousHeadSha256")) null else
                    raw.getString("previousHeadSha256"),
                raw.getString("entriesSha256"),
                raw.getString("lastHeadFileName"), raw.getString("lastHeadBody"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_SEAL") }
        val text = encode(seal)
        require(text == file.body && name(seal) == file.name) {
            "INVALID_ARCHIVE_SEAL"
        }
        return SealHead(seal, sha256(seal), file.name,
            WorkspaceFileLedger.decode(WorkspaceFileLedger.FileRecord(
                seal.lastHeadFileName, seal.lastHeadBody)))
    }

    /**
     * Must be called only after physically verifying every referenced stage
     * file's exact bytes and the 256 full marker records. A candidate with
     * unreviewed orphan/partial data must not be sealed.
     */
    fun seal(target: WorkspaceFileLedger.Target,
        segment: Long, records: List<WorkspaceFileLedger.FileRecord>,
        previous: SealHead?): Seal {
        target.validate()
        require(segment == (previous?.seal?.segment ?: 0L) + 1L &&
            records.size == SEGMENT_SIZE) { "UNSEALED_OR_PARTIAL_SEGMENT" }
        val final = WorkspaceFileLedger.resolve(target, records)
            ?: throw IllegalArgumentException("EMPTY_ARCHIVE_SEGMENT")
        if (previous != null) {
            val first = records.map(WorkspaceFileLedger::decode)
                .first { it.entry.generation == 1L }
            require(first.entry.sourceRevision > previous.lastHead.entry.sourceRevision &&
                previous.lastHead.entry.module == target.module &&
                previous.lastHead.entry.nativeId == target.nativeId &&
                previous.lastHead.entry.logicalPath == target.logicalPath) {
                "ARCHIVE_PARENT_OR_SOURCE_CONFLICT"
            }
        }
        val markerDigest = ContentContract.sha256(
            records.map(WorkspaceFileLedger::decode)
                .sortedBy { it.entry.generation }
                .joinToString("\n") { it.sha256 })
        return Seal(target.module, target.nativeId, target.logicalPath,
            segment, previous?.sha256, previous?.lastHead?.sha256,
            markerDigest, final.fileName, WorkspaceFileLedger.encode(final.entry))
            .also(::valid)
    }

    /** Do not trust arbitrary highest-segment filename or last-modified time. */
    fun resolve(target: WorkspaceFileLedger.Target,
        files: List<FileRecord>): SealHead? {
        target.validate()
        require(files.size <= 2000) { "ARCHIVE_INDEX_TOO_LARGE" }
        var previous: SealHead? = null
        for (seal in files.map(::decode).sortedBy { it.seal.segment }) {
            require(seal.seal.module == target.module &&
                seal.seal.nativeId == target.nativeId &&
                seal.seal.logicalPath == target.logicalPath &&
                seal.seal.segment == (previous?.seal?.segment ?: 0L) + 1L &&
                seal.seal.previousSealSha256 == previous?.sha256 &&
                seal.seal.previousHeadSha256 == previous?.lastHead?.sha256 &&
                (previous == null ||
                    seal.lastHead.entry.sourceRevision > previous.lastHead.entry.sourceRevision)) {
                "ARCHIVE_CHAIN_CONFLICT"
            }
            previous = seal
        }
        return previous
    }

    /**
     * A fully sealed segment is logically archived, but files remain in place.
     * The next segment may start only if its predecessor seal is present and
     * successfully reopened from the provider. No destructive compaction.
     */
    fun nextSegment(previous: SealHead?): Long =
        (previous?.seal?.segment ?: 0L) + 1L
}
