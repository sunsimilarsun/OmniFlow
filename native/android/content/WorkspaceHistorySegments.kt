package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * S00 append-only overflow history. Existing generations 1..256 stay in
 * their original SAF folder. Generation 257 onward lives under
 * History/page-00000/segment-00000001, then bounded 256-record segments.
 * Never moves, deletes, truncates or silently selects conflicting records.
 * This is observed/staged history, NOT active file-primary authority.
 */
internal object WorkspaceHistorySegments {
    const val PER_SEGMENT = WorkspaceFileLedger.MAX_VERSIONS
    const val MAX_SEGMENTS = 65535
    const val MAX_GENERATION = (MAX_SEGMENTS.toLong() + 1L) * PER_SEGMENT
    private const val FORMAT = "omniflow.workspace-history-anchor.v1"
    private val sha = Regex("[0-9a-f]{64}")
    private val anchorFile = Regex("anchor-([0-9a-f]{20})\\.json")
    private val segmentPattern = Regex("segment-([0-9]{8})")
    private val pagePattern = Regex("page-([0-9]{5})")

    fun segment(generation: Long): Int {
        require(generation in 1L..MAX_GENERATION) { "HISTORY_LIMIT" }
        return ((generation - 1L) / PER_SEGMENT).toInt()
    }
    fun firstGeneration(index: Int): Long {
        require(index in 0..MAX_SEGMENTS) { "INVALID_SEGMENT" }
        return index.toLong() * PER_SEGMENT + 1L
    }
    fun previousGeneration(index: Int) = firstGeneration(index) - 1L
    fun pageName(index: Int): String {
        require(index in 1..MAX_SEGMENTS) { "INVALID_SEGMENT" }
        return "page-" + ((index - 1) / PER_SEGMENT).toString().padStart(5, '0')
    }
    fun segmentName(index: Int): String {
        require(index in 1..MAX_SEGMENTS) { "INVALID_SEGMENT" }
        return "segment-" + index.toString().padStart(8, '0')
    }
    fun parsePage(text: String): Int? {
        val number = pagePattern.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return number.takeIf { it in 0..((MAX_SEGMENTS - 1) / PER_SEGMENT) }
    }
    fun parseSegment(text: String, page: Int): Int? {
        val number = segmentPattern.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return number.takeIf {
            it in 1..MAX_SEGMENTS && (it - 1) / PER_SEGMENT == page
        }
    }

    data class Anchor(
        val module: String, val nativeId: String, val logicalPath: String,
        val segment: Int, val parentGeneration: Long,
        val parentSha256: String, val parentSourceRevision: Long
    )
    data class AnchorFile(val name: String, val content: String)

    fun fromParent(
        target: WorkspaceFileLedger.Target, parent: WorkspaceFileLedger.Head
    ): Anchor {
        target.validate()
        val index = segment(parent.entry.generation + 1L)
        require(index > 0 &&
            parent.entry.generation == previousGeneration(index) &&
            parent.entry.module == target.module &&
            parent.entry.nativeId == target.nativeId &&
            parent.entry.logicalPath == target.logicalPath) {
            "ARCHIVE_PARENT_CONFLICT"
        }
        return Anchor(target.module, target.nativeId, target.logicalPath, index,
            parent.entry.generation, parent.sha256, parent.entry.sourceRevision)
    }

    fun encode(a: Anchor): String {
        require(a.module in WorkspaceFileLedger.moduleIds &&
            a.nativeId.isNotBlank() && a.nativeId.length <= 160 &&
            a.logicalPath.isNotBlank() && a.segment in 1..MAX_SEGMENTS &&
            a.parentGeneration == previousGeneration(a.segment) &&
            sha.matches(a.parentSha256) && a.parentSourceRevision > 0) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        return "{\"format\":\"" + FORMAT + "\"," +
            "\"module\":" + JSONObject.quote(a.module) + "," +
            "\"nativeId\":" + JSONObject.quote(a.nativeId) + "," +
            "\"logicalPath\":" + JSONObject.quote(a.logicalPath) + "," +
            "\"segment\":" + a.segment + "," +
            "\"parentGeneration\":" + a.parentGeneration + "," +
            "\"parentSha256\":" + JSONObject.quote(a.parentSha256) + "," +
            "\"parentSourceRevision\":" + a.parentSourceRevision + "}"
    }
    fun anchorName(a: Anchor) =
        "anchor-" + ContentContract.sha256(encode(a)).take(20) + ".json"

    fun decode(file: AnchorFile): Anchor {
        require(file.content.toByteArray(Charsets.UTF_8).size <= 4096 &&
            anchorFile.matches(file.name)) { "INVALID_ARCHIVE_ANCHOR" }
        val obj = try { JSONObject(file.content) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_ANCHOR") }
        require(obj.length() == 8 && obj.optString("format") == FORMAT) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        val value = try {
            Anchor(obj.getString("module"), obj.getString("nativeId"),
                obj.getString("logicalPath"), obj.getInt("segment"),
                obj.getLong("parentGeneration"), obj.getString("parentSha256"),
                obj.getLong("parentSourceRevision"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_ANCHOR") }
        require(encode(value) == file.content && anchorName(value) == file.name) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        return value
    }

    fun verifyAnchor(
        target: WorkspaceFileLedger.Target, parent: WorkspaceFileLedger.Head?,
        index: Int, files: List<AnchorFile>
    ) {
        require(index in 1..MAX_SEGMENTS && files.size == 1) {
            "ARCHIVE_ANCHOR_MISSING_OR_FORKED"
        }
        val actual = decode(files.single())
        require(parent != null &&
            parent.entry.generation == previousGeneration(index) &&
            actual == fromParent(target, parent)) { "ARCHIVE_PARENT_CONFLICT" }
    }

    /**
     * Validate a complete or final partial segment against the prior hash.
     * The next segment may only exist if this segment has all 256 records.
     */
    fun resolveOverflow(
        target: WorkspaceFileLedger.Target, index: Int,
        parent: WorkspaceFileLedger.Head?,
        files: List<WorkspaceFileLedger.FileRecord>
    ): WorkspaceFileLedger.Head? {
        target.validate()
        require(index in 1..MAX_SEGMENTS &&
            files.size <= PER_SEGMENT &&
            parent?.entry?.generation == previousGeneration(index)) {
            "ARCHIVE_PARENT_CONFLICT"
        }
        var previous = parent
        for (head in files.map(WorkspaceFileLedger::decode)
            .sortedBy { it.entry.generation }) {
            val entry = head.entry
            require(entry.module == target.module &&
                entry.nativeId == target.nativeId &&
                entry.logicalPath == target.logicalPath &&
                entry.generation == (previous?.entry?.generation ?: 0L) + 1L &&
                entry.parentCommitSha256 == previous?.sha256 &&
                entry.sourceRevision > (previous?.entry?.sourceRevision ?: 0L)) {
                "ARCHIVE_HEAD_CONFLICT"
            }
            previous = head
        }
        return previous
    }
    fun nextSegmentIndex(parent: WorkspaceFileLedger.Head?): Int =
        segment((parent?.entry?.generation ?: 0L) + 1L)
}
