package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * S00 cross-module observed-head ledger. This is NOT an authority cutover.
 * Stable editable files live in logical folders; separate immutable artifacts
 * preserve history. SAF provides no portable atomic rename, O_EXCL, CAS/fsync.
 */
internal object WorkspaceFileLedger {
    const val MAX_BYTES = 6 * 1024 * 1024
    const val MAX_VERSIONS = 256
    private const val FORMAT = "omniflow.workspace-observed-head.v1"
    private val sha = Regex("[0-9a-f]{64}")
    private val safe = Regex("[A-Za-z0-9._-]{1,100}")
    private val schema = Regex("[A-Za-z0-9._-]{1,48}")
    private val marker = Regex("head-g([1-9][0-9]*)-([0-9a-f]{20})\\.json")
    private val roots = linkedMapOf(
        "b05" to setOf("Notes", "Articles", "Excerpts"),
        "notes" to setOf("Notes"), "articles" to setOf("Articles"),
        "excerpts" to setOf("Excerpts"),
        "todo" to setOf("Tasks", "Calendar"),
        "calendar" to setOf("Calendar"), "rss" to setOf("RSS"),
        "browser" to setOf("Browser"), "router" to setOf("Config"),
        "info" to setOf("RSS", "Config"), "ai" to setOf("AI"),
        "home" to setOf("Config"), "media" to setOf("Media"),
        "backup" to setOf("Backups"), "config" to setOf("Config")
    )
    val logicalRoots: List<String> = listOf("Notes", "Articles", "Excerpts",
        "Tasks", "Calendar", "RSS", "Browser", "Config", "AI", "Media", "Backups")
    val moduleIds: Set<String> get() = roots.keys

    data class Target(
        val module: String, val nativeId: String, val logicalPath: String,
        val sourceRevision: Long, val sourceHash: String, val formatVersion: String
    ) {
        fun validate(): Target {
            require(module in moduleIds) { "INVALID_MODULE" }
            require(nativeId.length in 1..160 &&
                nativeId.none { it.isISOControl() }) { "INVALID_NATIVE_ID" }
            ContentContract.requireUnicode(nativeId)
            require(sourceRevision > 0 && sha.matches(sourceHash)) { "INVALID_SOURCE" }
            require(schema.matches(formatVersion)) { "INVALID_FORMAT_VERSION" }
            val parts = logicalPath.split("/")
            require(parts.size in 2..4 && parts.first() in roots.getValue(module) &&
                parts.drop(1).all { safePart(it) }) { "INVALID_LOGICAL_PATH" }
            require(parts.first() != "Notes" || logicalPath.endsWith(".md")) {
                "INVALID_NOTE_PATH"
            }
            return this
        }
        val idHash: String get() {
            validate()
            return ContentContract.sha256(module + ":" + nativeId)
        }
    }
    private fun safePart(part: String): Boolean =
        safe.matches(part) && !part.startsWith(".") &&
            !part.contains("..") && !part.endsWith(".")

    data class Entry(
        val module: String, val nativeId: String, val logicalPath: String,
        val formatVersion: String, val generation: Long, val sourceRevision: Long,
        val sourceHash: String, val stageName: String, val contentSha256: String,
        val parentCommitSha256: String?
    )
    data class FileRecord(val name: String, val body: String)
    data class Head(val entry: Entry, val sha256: String, val fileName: String)

    fun stageName(target: Target, digest: String): String {
        target.validate()
        require(sha.matches(digest)) { "INVALID_CONTENT_HASH" }
        val result = "data-r${target.sourceRevision}-${digest}.blob"
        require(result.length <= 120) { "INVALID_STAGE_NAME" }
        return result
    }
    fun isPossibleMarker(name: String) = name.startsWith("head-")
    fun isStageFile(name: String) = name.startsWith("data-")

    private fun validate(entry: Entry) {
        val target = Target(entry.module, entry.nativeId, entry.logicalPath,
            entry.sourceRevision, entry.sourceHash, entry.formatVersion).validate()
        require(entry.generation in 1L..MAX_VERSIONS.toLong() &&
            sha.matches(entry.contentSha256) &&
            entry.stageName == stageName(target, entry.contentSha256) &&
            (if (entry.generation == 1L) entry.parentCommitSha256 == null
             else entry.parentCommitSha256 != null &&
                sha.matches(entry.parentCommitSha256))) { "INVALID_HEAD_ENTRY" }
    }

    fun encode(entry: Entry): String {
        validate(entry)
        return "{\"format\":\"$FORMAT\"," +
            "\"module\":${JSONObject.quote(entry.module)}," +
            "\"nativeId\":${JSONObject.quote(entry.nativeId)}," +
            "\"logicalPath\":${JSONObject.quote(entry.logicalPath)}," +
            "\"formatVersion\":${JSONObject.quote(entry.formatVersion)}," +
            "\"generation\":${entry.generation}," +
            "\"sourceRevision\":${entry.sourceRevision}," +
            "\"sourceHash\":${JSONObject.quote(entry.sourceHash)}," +
            "\"stageName\":${JSONObject.quote(entry.stageName)}," +
            "\"contentSha256\":${JSONObject.quote(entry.contentSha256)}," +
            "\"parentCommitSha256\":${entry.parentCommitSha256?.let { JSONObject.quote(it) } ?: "null"}}"
    }
    fun headSha256(entry: Entry) = ContentContract.sha256(encode(entry))
    fun headName(entry: Entry) =
        "head-g${entry.generation}-${headSha256(entry).take(20)}.json"

    fun decode(file: FileRecord): Head {
        require(file.body.length <= 4096) { "HEAD_TOO_LARGE" }
        val json = try { JSONObject(file.body) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_HEAD") }
        require(json.length() == 11 && json.optString("format") == FORMAT) {
            "INVALID_HEAD"
        }
        val r = try {
            Entry(json.getString("module"), json.getString("nativeId"),
                json.getString("logicalPath"), json.getString("formatVersion"),
                json.getLong("generation"), json.getLong("sourceRevision"),
                json.getString("sourceHash"), json.getString("stageName"),
                json.getString("contentSha256"),
                if (json.isNull("parentCommitSha256")) null
                    else json.getString("parentCommitSha256"))
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_HEAD") }
        require(marker.matches(file.name) && encode(r) == file.body &&
            headName(r) == file.name) { "INVALID_HEAD" }
        return Head(r, headSha256(r), file.name)
    }

    /** Reject duplicate generation, fork, absent parent, stale source. */
    fun resolve(target: Target, files: List<FileRecord>,
                sourceRevisionFloor: Long = 0L): Head? {
        target.validate()
        require(sourceRevisionFloor >= 0L) { "INVALID_SOURCE_REVISION_FLOOR" }
        require(files.size <= MAX_VERSIONS) { "HISTORY_LIMIT" }
        var previous: Head? = null
        for (head in files.map(::decode).sortedBy { it.entry.generation }) {
            val r = head.entry
            require(r.module == target.module && r.nativeId == target.nativeId &&
                r.logicalPath == target.logicalPath &&
                r.generation == (previous?.entry?.generation ?: 0L) + 1L &&
                r.parentCommitSha256 == previous?.sha256 &&
                r.sourceRevision > (previous?.entry?.sourceRevision ?: sourceRevisionFloor)) {
                "HEAD_CHAIN_CONFLICT"
            }
            previous = head
        }
        return previous
    }

    fun next(target: Target, parent: Head?, digest: String): Entry {
        target.validate()
        require(sha.matches(digest)) { "INVALID_CONTENT_HASH" }
        require(parent == null || (parent.entry.module == target.module &&
            parent.entry.nativeId == target.nativeId &&
            parent.entry.logicalPath == target.logicalPath &&
            target.sourceRevision > parent.entry.sourceRevision)) { "STALE_HEAD" }
        val generation = (parent?.entry?.generation ?: 0L) + 1L
        require(generation <= MAX_VERSIONS) { "HISTORY_LIMIT" }
        return Entry(target.module, target.nativeId, target.logicalPath,
            target.formatVersion, generation, target.sourceRevision,
            target.sourceHash, stageName(target, digest), digest, parent?.sha256)
            .also(::validate)
    }

    fun receipt(target: Target, state: String, contentHash: String?,
        head: Head?, errorCode: String? = null): Map<String, Any?> {
        target.validate()
        return mapOf(
            "protocolVersion" to WorkspaceStorageContractV1.VERSION,
            "protocolFormat" to WorkspaceStorageContractV1.FORMAT,
            "module" to target.module, "nativeId" to target.nativeId,
            "sourceRevision" to target.sourceRevision,
            "sourceHash" to target.sourceHash,
            "destinationLogicalPath" to target.logicalPath,
            "destinationHash" to contentHash,
            "fileFormatVersion" to target.formatVersion,
            "authorityState" to state,
            "checkedAt" to System.currentTimeMillis(),
            "lastErrorCode" to errorCode,
            "headSha256" to head?.sha256,
            "generation" to head?.entry?.generation,
            "sourceRevisionChecked" to false,
            "authorityActivated" to false,
            "providerCasGuaranteed" to false
        )
    }
}

/** Only S00 owns SAF I/O; domain owners own their independent codecs. */
internal interface WorkspaceFilePort {
    fun workspaceGrantStatus(): Map<String, Any?>
    fun workspaceListSnapshot(target: WorkspaceFileLedger.Target): Map<String, Any?>
    fun workspaceStageImmutable(target: WorkspaceFileLedger.Target,
        content: ByteArray): Map<String, Any?>
    fun workspaceCommitObservedHead(target: WorkspaceFileLedger.Target,
        contentSha256: String, expectedParentSha256: String?,
        userConfirmed: Boolean): Map<String, Any?>
    fun workspaceReadVerified(target: WorkspaceFileLedger.Target): Map<String, Any?>
    fun workspaceReconcile(target: WorkspaceFileLedger.Target): Map<String, Any?>
    fun workspacePrepareNextEpoch(
        target: WorkspaceFileLedger.Target, expectedHeadSha256: String,
        confirmed: Boolean
    ): Map<String, Any?>
    fun workspaceListArchive(
        target: WorkspaceFileLedger.Target, cursor: String?,
        limit: Int
    ): Map<String, Any?>
    fun workspaceReadHistoricalVersion(
        target: WorkspaceFileLedger.Target,
        epoch: Int, localGeneration: Int
    ): Map<String, Any?>
    fun workspaceInspectRecovery(
        target: WorkspaceFileLedger.Target
    ): Map<String, Any?>
    fun workspacePreserveEvidence(
        target: WorkspaceFileLedger.Target, kindText: String, epoch: Int?,
        sourceName: String?, expectedObservedSha256: String,
        confirmed: Boolean
    ): Map<String, Any?>
    fun workspaceRestoreStable(
        target: WorkspaceFileLedger.Target,
        expectedHeadSha256: String, confirmed: Boolean
    ): Map<String, Any?>
    fun workspaceDismissPending(
        target: WorkspaceFileLedger.Target, kind: String,
        expectedPendingSha256: String, confirmed: Boolean
    ): Map<String, Any?>
}
