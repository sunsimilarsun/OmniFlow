package dev.omniflow.omniflow.content

import org.json.JSONObject
import java.util.Locale

/**
 * Non-destructive epoch extension for WorkspaceFileLedger v1.
 * Epoch 1 remains in the existing folder with unchanged head-g1..g256.
 * Epochs 2+ live under epochs/e000002, each with an immutable anchor
 * referencing the fully committed previous 256-head epoch. No old file is
 * overwritten, moved or deleted. "Archived" means linked and sealed in place.
 *
 * An anchor proves observed integrity, not atomic CAS or file-primary authority.
 */
internal object WorkspaceFileEpochs {
    const val MAX_EPOCHS = 512
    const val MAX_PAGE_SIZE = 20
    private const val FORMAT = "omniflow.workspace-epoch-anchor.v1"
    private val sha = Regex("[0-9a-f]{64}")
    private val anchorFile = Regex("anchor-([0-9a-f]{20})\\.json")
    private val directory = Regex("e([0-9]{6})")
    private val stageFile = Regex("data-r([1-9][0-9]*)-([0-9a-f]{64})\\.blob")

    data class Anchor(
        val module: String, val nativeId: String, val logicalPath: String,
        val epoch: Int, val previousHeadSha256: String,
        val previousSourceRevision: Long, val previousVersionCount: Int
    )
    data class AnchorFile(val name: String, val body: String)
    data class Stage(val revision: Long, val sha256: String)
    data class Summary(
        val epoch: Int, val committedVersions: Int, val headSha256: String?,
        val archived: Boolean, val stagedFiles: Int, val orphanFiles: Int
    )
    data class Page(
        val items: List<Summary>, val nextCursor: String?,
        val snapshotDigest: String, val totalSegments: Int,
        val totalCommittedVersions: Int
    )

    fun epochDir(epoch: Int): String {
        require(epoch in 2..MAX_EPOCHS) { "ARCHIVE_LIMIT" }
        return "e" + "%06d".format(Locale.ROOT, epoch)
    }
    fun parseEpochDir(name: String): Int? {
        val matched = directory.matchEntire(name) ?: return null
        val number = matched.groupValues[1].toIntOrNull() ?: return null
        return number.takeIf { it in 2..MAX_EPOCHS && epochDir(it) == name }
    }
    fun parseStageName(name: String): Stage? {
        val parts = stageFile.matchEntire(name) ?: return null
        val rev = parts.groupValues[1].toLongOrNull() ?: return null
        return if (rev != null && rev > 0) Stage(rev, parts.groupValues[2]) else null
    }
    fun isPossibleAnchor(name: String) = name.startsWith("anchor-")
    fun isPossibleEpoch(name: String) = name.startsWith("e")

    private fun validate(anchor: Anchor) {
        require(anchor.epoch in 2..MAX_EPOCHS &&
            sha.matches(anchor.previousHeadSha256) &&
            anchor.previousSourceRevision > 0 &&
            anchor.previousVersionCount == WorkspaceFileLedger.MAX_VERSIONS) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        WorkspaceFileLedger.Target(
            anchor.module, anchor.nativeId, anchor.logicalPath,
            anchor.previousSourceRevision, anchor.previousHeadSha256, "anchor.v1"
        ).validate()
    }
    fun fromPrevious(
        target: WorkspaceFileLedger.Target, epoch: Int,
        previous: WorkspaceFileLedger.Head
    ): Anchor {
        target.validate()
        require(previous.entry.module == target.module &&
            previous.entry.nativeId == target.nativeId &&
            previous.entry.logicalPath == target.logicalPath &&
            previous.entry.generation == WorkspaceFileLedger.MAX_VERSIONS.toLong()) {
            "ARCHIVE_REQUIRES_FULL_SEGMENT"
        }
        return Anchor(target.module, target.nativeId, target.logicalPath, epoch,
            previous.sha256, previous.entry.sourceRevision,
            previous.entry.generation.toInt()).also(::validate)
    }
    fun encode(anchor: Anchor): String {
        validate(anchor)
        return "{\"format\":\"$FORMAT\"," +
            "\"module\":${JSONObject.quote(anchor.module)}," +
            "\"nativeId\":${JSONObject.quote(anchor.nativeId)}," +
            "\"logicalPath\":${JSONObject.quote(anchor.logicalPath)}," +
            "\"epoch\":${anchor.epoch}," +
            "\"previousHeadSha256\":${JSONObject.quote(anchor.previousHeadSha256)}," +
            "\"previousSourceRevision\":${anchor.previousSourceRevision}," +
            "\"previousVersionCount\":${anchor.previousVersionCount}}"
    }
    fun anchorSha256(anchor: Anchor) = ContentContract.sha256(encode(anchor))
    fun anchorName(anchor: Anchor): String =
        "anchor-${anchorSha256(anchor).take(20)}.json"

    fun decode(file: AnchorFile): Anchor {
        require(file.body.length <= 4096 && anchorFile.matches(file.name)) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        val json = try { JSONObject(file.body) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_ANCHOR") }
        require(json.length() == 8 && json.optString("format") == FORMAT) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        val result = try {
            Anchor(
                json.getString("module"), json.getString("nativeId"),
                json.getString("logicalPath"), json.getInt("epoch"),
                json.getString("previousHeadSha256"),
                json.getLong("previousSourceRevision"),
                json.getInt("previousVersionCount")
            )
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_ARCHIVE_ANCHOR") }
        require(encode(result) == file.body && anchorName(result) == file.name) {
            "INVALID_ARCHIVE_ANCHOR"
        }
        return result
    }
    fun verify(
        target: WorkspaceFileLedger.Target, epoch: Int,
        previous: WorkspaceFileLedger.Head?, anchors: List<AnchorFile>
    ): Anchor {
        target.validate()
        require(anchors.size == 1 && previous != null) {
            "ARCHIVE_ANCHOR_MISSING_OR_FORK"
        }
        val anchor = decode(anchors.single())
        require(anchor == fromPrevious(target, epoch, previous)) {
            "ARCHIVE_PARENT_CONFLICT"
        }
        return anchor
    }
    fun globalGeneration(epoch: Int, generation: Long): Long {
        require(epoch in 1..MAX_EPOCHS &&
            generation in 1..WorkspaceFileLedger.MAX_VERSIONS.toLong()) {
            "INVALID_GLOBAL_GENERATION"
        }
        return (epoch - 1L) * WorkspaceFileLedger.MAX_VERSIONS + generation
    }
    fun page(summaries: List<Summary>, cursor: String?, limit: Int): Page {
        require(limit in 1..MAX_PAGE_SIZE && summaries.size <= MAX_EPOCHS &&
            summaries.withIndex().all { (index, item) ->
                item.epoch == index + 1 &&
                    item.committedVersions in 0..WorkspaceFileLedger.MAX_VERSIONS &&
                    (item.headSha256 == null || sha.matches(item.headSha256)) &&
                    item.stagedFiles >= 0 && item.orphanFiles >= 0 &&
                    (!item.archived || item.committedVersions ==
                        WorkspaceFileLedger.MAX_VERSIONS)
            }) { "INVALID_ARCHIVE_PAGE" }
        val snapshot = summaries.joinToString("|") {
            "${it.epoch}:${it.committedVersions}:${it.headSha256 ?: "-"}:" +
                "${it.archived}:${it.stagedFiles}:${it.orphanFiles}"
        }
        val digest = ContentContract.sha256("omniflow-archive-page.v1|" + snapshot)
        val start = if (cursor == null) 0 else {
            val parts = Regex("([0-9]+):([0-9a-f]{64})").matchEntire(cursor)
                ?: throw IllegalArgumentException("INVALID_ARCHIVE_CURSOR")
            require(parts.groupValues[2] == digest) { "ARCHIVE_CURSOR_STALE" }
            parts.groupValues[1].toIntOrNull()
                ?: throw IllegalArgumentException("INVALID_ARCHIVE_CURSOR")
        }
        require(start in 0..summaries.size) { "INVALID_ARCHIVE_CURSOR" }
        val end = (start + limit).coerceAtMost(summaries.size)
        return Page(summaries.subList(start, end),
            if (end < summaries.size) "$end:$digest" else null,
            digest, summaries.size, summaries.sumOf { it.committedVersions })
    }
}
