package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * Append-only, file-portable candidate commit chain.
 *
 * SAF cannot guarantee atomic rename or compare-and-swap. Each commit has an
 * immutable generation+digest filename. Readers reject forks, broken parents,
 * noncanonical JSON and missing generations instead of choosing by mtime.
 * This never activates the chain as the writable note store.
 */
internal object OpenNoteCommitChain {
    const val MAX_COMMITS = 256
    private const val FORMAT = "omniflow.note-candidate-commit.v1"
    private val digest = Regex("[0-9a-f]{64}")
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val filename = Regex(
        "note-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-commit-g([1-9][0-9]*)-([0-9a-f]{16})\\.json"
    )

    data class Entry(
        val itemId: String,
        val generation: Long,
        val sourceRevision: Long,
        val candidateName: String,
        val candidateSha256: String,
        val bodySha256: String,
        val parentCommitSha256: String?
    )
    data class FileRecord(val name: String, val body: String)
    data class Head(val entry: Entry, val sha256: String, val fileName: String)

    fun matchesName(name: String, expectedItemId: String): Boolean =
        filename.matchEntire(name)?.groupValues?.get(1) == expectedItemId

    fun isPossibleName(name: String, expectedItemId: String): Boolean =
        name.startsWith("note-$expectedItemId-commit-")

    private fun validate(entry: Entry) {
        require(uuid.matches(entry.itemId) &&
            entry.generation > 0 && entry.sourceRevision > 0 &&
            digest.matches(entry.candidateSha256) &&
            digest.matches(entry.bodySha256) &&
            OpenNoteMigrationPolicy.verifyName(
                entry.itemId, entry.sourceRevision, entry.candidateSha256,
                entry.candidateName) &&
            (if (entry.generation == 1L) entry.parentCommitSha256 == null
             else entry.parentCommitSha256 != null &&
                digest.matches(entry.parentCommitSha256))) { "INVALID_COMMIT" }
    }

    fun encode(entry: Entry): String {
        validate(entry)
        return "{\"format\":\"$FORMAT\"," +
            "\"itemId\":${JSONObject.quote(entry.itemId)}," +
            "\"generation\":${entry.generation}," +
            "\"sourceRevision\":${entry.sourceRevision}," +
            "\"candidate\":${JSONObject.quote(entry.candidateName)}," +
            "\"candidateSha256\":${JSONObject.quote(entry.candidateSha256)}," +
            "\"bodySha256\":${JSONObject.quote(entry.bodySha256)}," +
            "\"parentCommitSha256\":${entry.parentCommitSha256?.let { JSONObject.quote(it) } ?: "null"}}"
    }

    fun sha256(entry: Entry): String = ContentContract.sha256(encode(entry))

    fun fileName(entry: Entry): String =
        "note-${entry.itemId}-commit-g${entry.generation}-${sha256(entry).take(16)}.json"

    fun decode(record: FileRecord): Head {
        require(record.body.length <= 4096) { "INVALID_COMMIT" }
        val obj = try { JSONObject(record.body) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_COMMIT") }
        require(obj.length() == 8 && obj.optString("format") == FORMAT) { "INVALID_COMMIT" }
        val entry = try {
            Entry(
                itemId = obj.getString("itemId"),
                generation = obj.getLong("generation"),
                sourceRevision = obj.getLong("sourceRevision"),
                candidateName = obj.getString("candidate"),
                candidateSha256 = obj.getString("candidateSha256"),
                bodySha256 = obj.getString("bodySha256"),
                parentCommitSha256 = if (obj.isNull("parentCommitSha256")) null
                    else obj.getString("parentCommitSha256")
            )
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_COMMIT") }
        val canonical = encode(entry)
        require(canonical == record.body && fileName(entry) == record.name) { "INVALID_COMMIT" }
        return Head(entry, ContentContract.sha256(canonical), record.name)
    }

    /** No absent generations, forks, missing parents, or silent downgrade. */
    fun resolve(id: String, files: List<FileRecord>): Head? {
        require(uuid.matches(id) && files.size <= MAX_COMMITS) { "INVALID_COMMIT_SET" }
        if (files.isEmpty()) return null
        val history = files.map(::decode).sortedBy { it.entry.generation }
        var previous: Head? = null
        for (head in history) {
            require(head.entry.itemId == id) { "WRONG_COMMIT_OWNER" }
            require(head.entry.generation == (previous?.entry?.generation ?: 0L) + 1L) {
                "BROKEN_COMMIT_GENERATION"
            }
            require(head.entry.parentCommitSha256 == previous?.sha256) {
                "BROKEN_COMMIT_PARENT"
            }
            require(previous == null || head.entry.sourceRevision > previous.entry.sourceRevision) {
                "NON_MONOTONIC_SOURCE"
            }
            previous = head
        }
        return previous
    }

    fun next(
        id: String, previous: Head?, sourceRevision: Long,
        candidateName: String, candidateSha256: String, bodySha256: String
    ): Entry {
        require(uuid.matches(id)) { "INVALID_ID" }
        require(previous == null || previous.entry.itemId == id) { "WRONG_COMMIT_OWNER" }
        require(previous == null ||
            previous.entry.generation < WorkspaceHistorySegments.MAX_GENERATION) {
            "COMMIT_HISTORY_LIMIT"
        }
        require(sourceRevision > (previous?.entry?.sourceRevision ?: 0L)) {
            "NON_MONOTONIC_SOURCE"
        }
        val record = Entry(id, (previous?.entry?.generation ?: 0L) + 1L, sourceRevision,
            candidateName, candidateSha256, bodySha256, previous?.sha256)
        validate(record)
        return record
    }
    /** The original 1..256 flat chain stays untouched. Validate each later
     *  256-entry archive against the prior head's full SHA-256. */
    fun resolveOverflow(
        id: String, index: Int, previous: Head?,
        files: List<FileRecord>
    ): Head? {
        require(uuid.matches(id) &&
            index in 1..WorkspaceHistorySegments.MAX_SEGMENTS &&
            previous?.entry?.generation ==
                WorkspaceHistorySegments.previousGeneration(index) &&
            files.size <= MAX_COMMITS) { "COMMIT_ARCHIVE_PARENT_CONFLICT" }
        var parent = previous
        for (next in files.map(::decode).sortedBy { it.entry.generation }) {
            require(next.entry.itemId == id &&
                next.entry.generation == (parent?.entry?.generation ?: 0L) + 1L &&
                next.entry.parentCommitSha256 == parent?.sha256 &&
                next.entry.sourceRevision >
                    (parent?.entry?.sourceRevision ?: 0L)) {
                "COMMIT_ARCHIVE_CHAIN_CONFLICT"
            }
            parent = next
        }
        return parent
    }

}
