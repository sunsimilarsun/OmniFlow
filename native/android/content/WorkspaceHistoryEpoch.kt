package dev.omniflow.omniflow.content

import org.json.JSONObject

/** Non-destructive observed-history segmentation. Archived files are NEVER removed. */
internal object WorkspaceHistoryEpoch {
    const val SEGMENT_SIZE = 256
    const val MAX_EPOCHS = 512
    const val MAX_GENERATION = 131072L // 512 epochs * 256 versions
    const val EPOCHS_FOLDER = "Epochs"
    const val SEAL_NAME = "epoch-seal-v1.json"
    const val ANCHOR_NAME = "epoch-anchor-v1.json"
    private const val SEAL_FORMAT = "omniflow.workspace-epoch-seal.v1"
    private const val ANCHOR_FORMAT = "omniflow.workspace-epoch-anchor.v1"
    private val digest = Regex("[a-f0-9]{64}")
    private val folderPattern = Regex("epoch-([0-9]{6})")

    data class Seal(
        val module: String, val identityHash: String, val epoch: Int,
        val endGeneration: Long, val endHeadSha256: String,
        val headNamesHash: String, val stageNamesHash: String,
        val previousSealSha256: String?
    )
    data class Anchor(
        val module: String, val identityHash: String, val epoch: Int,
        val previousSealSha256: String, val previousHeadSha256: String
    )

    fun epochFor(generation: Long): Int {
        require(generation in 1L..MAX_GENERATION) { "EPOCH_LIMIT" }
        return ((generation - 1L) / SEGMENT_SIZE + 1L).toInt()
    }
    fun firstGeneration(epoch: Int): Long {
        require(epoch in 1..MAX_EPOCHS) { "EPOCH_LIMIT" }
        return (epoch - 1L) * SEGMENT_SIZE + 1L
    }
    fun folderName(epoch: Int): String {
        require(epoch in 2..MAX_EPOCHS) { "EPOCH_LIMIT" }
        return "epoch-" + epoch.toString().padStart(6, '0')
    }
    fun parseFolder(name: String): Int? {
        val e = folderPattern.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        return e.takeIf { it in 2..MAX_EPOCHS && folderName(it) == name }
    }
    private fun namesHash(names: List<String>) =
        ContentContract.sha256(names.sorted().joinToString("\n", postfix = "\n"))

    fun makeSeal(target: WorkspaceFileLedger.Target, epoch: Int,
        markers: List<WorkspaceFileLedger.FileRecord>,
        stages: List<String>, precedingSeal: String?): Seal {
        target.validate()
        require(epoch in 1 until MAX_EPOCHS) { "EPOCH_LIMIT" }
        require(markers.size == SEGMENT_SIZE && stages.size == SEGMENT_SIZE &&
            stages.distinct().size == stages.size) { "EPOCH_INCOMPLETE" }
        val sorted = markers.map(WorkspaceFileLedger::decode)
            .sortedBy { it.entry.generation }
        require(sorted.map { it.entry.stageName }.toSet() == stages.toSet() &&
            sorted.first().entry.generation == firstGeneration(epoch) &&
            sorted.last().entry.generation == firstGeneration(epoch) + SEGMENT_SIZE - 1L &&
            sorted.all { it.entry.module == target.module &&
                it.entry.nativeId == target.nativeId &&
                it.entry.logicalPath == target.logicalPath } &&
            sorted.zipWithNext().all { (a, b) ->
                b.entry.generation == a.entry.generation + 1 &&
                b.entry.parentCommitSha256 == a.sha256 &&
                b.entry.sourceRevision > a.entry.sourceRevision
            }) { "EPOCH_CHAIN_OR_ORPHAN_CONFLICT" }
        require(if (epoch == 1) precedingSeal == null else
            precedingSeal != null && digest.matches(precedingSeal)) {
            "PREVIOUS_SEAL_REQUIRED"
        }
        return Seal(target.module, target.idHash, epoch,
            sorted.last().entry.generation, sorted.last().sha256,
            namesHash(markers.map { it.name }), namesHash(stages), precedingSeal)
    }

    fun encode(value: Seal): String {
        require(value.module in WorkspaceFileLedger.moduleIds &&
            digest.matches(value.identityHash) &&
            value.epoch in 1 until MAX_EPOCHS &&
            value.endGeneration == firstGeneration(value.epoch) + SEGMENT_SIZE - 1L &&
            listOf(value.endHeadSha256, value.headNamesHash,
                value.stageNamesHash).all(digest::matches) &&
            (if (value.epoch == 1) value.previousSealSha256 == null else
                value.previousSealSha256 != null &&
                    digest.matches(value.previousSealSha256))) { "INVALID_EPOCH_SEAL" }
        val p = value.previousSealSha256?.let { JSONObject.quote(it) } ?: "null"
        return "{\"format\":\"$SEAL_FORMAT\"," +
            "\"module\":${JSONObject.quote(value.module)}," +
            "\"identityHash\":${JSONObject.quote(value.identityHash)}," +
            "\"epoch\":${value.epoch},\"endGeneration\":${value.endGeneration}," +
            "\"endHeadSha256\":${JSONObject.quote(value.endHeadSha256)}," +
            "\"headNamesHash\":${JSONObject.quote(value.headNamesHash)}," +
            "\"stageNamesHash\":${JSONObject.quote(value.stageNamesHash)}," +
            "\"previousSealSha256\":$p}"
    }
    fun sealHash(value: Seal) = ContentContract.sha256(encode(value))
    fun decodeSeal(text: String): Seal {
        require(text.length in 1..4096) { "INVALID_EPOCH_SEAL" }
        val j = JSONObject(text)
        require(j.length() == 9 && j.getString("format") == SEAL_FORMAT) {
            "INVALID_EPOCH_SEAL"
        }
        val s = Seal(j.getString("module"), j.getString("identityHash"),
            j.getInt("epoch"), j.getLong("endGeneration"),
            j.getString("endHeadSha256"), j.getString("headNamesHash"),
            j.getString("stageNamesHash"),
            if (j.isNull("previousSealSha256")) null
                else j.getString("previousSealSha256"))
        require(encode(s) == text) { "NONCANONICAL_EPOCH_SEAL" }
        return s
    }
    fun verifySeal(target: WorkspaceFileLedger.Target, value: Seal,
        markers: List<WorkspaceFileLedger.FileRecord>,
        stages: List<String>, precedingSeal: String?): Boolean =
        value == makeSeal(target, value.epoch, markers, stages, precedingSeal)

    fun anchor(target: WorkspaceFileLedger.Target, seal: Seal): Anchor {
        require(seal.module == target.module && seal.identityHash == target.idHash &&
            seal.epoch in 1 until MAX_EPOCHS) { "INVALID_EPOCH_ANCHOR" }
        return Anchor(target.module, target.idHash, seal.epoch + 1,
            sealHash(seal), seal.endHeadSha256)
    }
    fun encode(value: Anchor): String {
        require(value.module in WorkspaceFileLedger.moduleIds &&
            value.epoch in 2..MAX_EPOCHS &&
            listOf(value.identityHash, value.previousSealSha256,
                value.previousHeadSha256).all(digest::matches)) { "INVALID_EPOCH_ANCHOR" }
        return "{\"format\":\"$ANCHOR_FORMAT\"," +
            "\"module\":${JSONObject.quote(value.module)}," +
            "\"identityHash\":${JSONObject.quote(value.identityHash)}," +
            "\"epoch\":${value.epoch}," +
            "\"previousSealSha256\":${JSONObject.quote(value.previousSealSha256)}," +
            "\"previousHeadSha256\":${JSONObject.quote(value.previousHeadSha256)}}"
    }
    fun decodeAnchor(text: String): Anchor {
        require(text.length in 1..4096) { "INVALID_EPOCH_ANCHOR" }
        val j = JSONObject(text)
        require(j.length() == 6 && j.getString("format") == ANCHOR_FORMAT) {
            "INVALID_EPOCH_ANCHOR"
        }
        val a = Anchor(j.getString("module"), j.getString("identityHash"),
            j.getInt("epoch"), j.getString("previousSealSha256"),
            j.getString("previousHeadSha256"))
        require(encode(a) == text) { "NONCANONICAL_EPOCH_ANCHOR" }
        return a
    }
}
