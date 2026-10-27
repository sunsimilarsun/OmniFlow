package dev.omniflow.omniflow.content

import org.json.JSONObject

/**
 * File-authoritative records for NEW standalone Markdown notes only.
 *
 * Immutable .md payloads and commit markers live together in the user's SAF
 * Notes folder; SQLite is not involved. Do not use this format to activate
 * legacy B05 notes without a separately verified migration.
 */
internal object OpenNotePrimaryChain {
    const val MAX_REVISIONS = 256
    private const val FORMAT = "omniflow.note-primary-commit.v1"
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val sha = Regex("[0-9a-f]{64}")
    private val marker = Regex(
        "note-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})-primary-g([1-9][0-9]*)-([0-9a-f]{16})\\.json"
    )

    data class Record(
        val id: String, val generation: Long, val noteRevision: Long,
        val markdownName: String, val markdownSha256: String, val bodySha256: String,
        val parentSha256: String?
    )
    data class File(val name: String, val content: String)
    data class Head(val record: Record, val sha256: String, val name: String)

    fun markdownName(id: String, revision: Long, digest: String): String {
        require(uuid.matches(id) && revision in 1L..MAX_REVISIONS.toLong() && sha.matches(digest)) {
            "INVALID_FILE_ID"
        }
        return "note-$id-v$revision-${digest.take(12)}.md"
    }

    fun noteIdFromMarker(name: String): String? = marker.matchEntire(name)?.groupValues?.get(1)

    fun isMarkerLike(name: String, id: String): Boolean =
        name.startsWith("note-$id-primary-")

    private fun validate(r: Record) {
        require(uuid.matches(r.id) && r.generation in 1L..MAX_REVISIONS.toLong() &&
            r.noteRevision == r.generation &&
            sha.matches(r.markdownSha256) && sha.matches(r.bodySha256) &&
            markdownName(r.id, r.noteRevision, r.markdownSha256) == r.markdownName &&
            (if (r.generation == 1L) r.parentSha256 == null
                else r.parentSha256 != null && sha.matches(r.parentSha256))) {
            "INVALID_PRIMARY_RECORD"
        }
    }

    fun encode(r: Record): String {
        validate(r)
        return "{\"format\":\"$FORMAT\",\"id\":${JSONObject.quote(r.id)}," +
            "\"generation\":${r.generation},\"revision\":${r.noteRevision}," +
            "\"markdownName\":${JSONObject.quote(r.markdownName)}," +
            "\"markdownSha256\":${JSONObject.quote(r.markdownSha256)}," +
            "\"bodySha256\":${JSONObject.quote(r.bodySha256)}," +
            "\"parentSha256\":${r.parentSha256?.let { JSONObject.quote(it) } ?: "null"}}"
    }

    fun digest(r: Record): String = ContentContract.sha256(encode(r))
    fun markerName(r: Record): String =
        "note-${r.id}-primary-g${r.generation}-${digest(r).take(16)}.json"

    fun decode(file: File): Head {
        require(file.content.length <= 4096) { "INVALID_PRIMARY_RECORD" }
        val json = try { JSONObject(file.content) }
            catch (_: Exception) { throw IllegalArgumentException("INVALID_PRIMARY_RECORD") }
        require(json.length() == 8 && json.optString("format") == FORMAT) {
            "INVALID_PRIMARY_RECORD"
        }
        val record = try {
            Record(
                json.getString("id"), json.getLong("generation"),
                json.getLong("revision"), json.getString("markdownName"),
                json.getString("markdownSha256"), json.getString("bodySha256"),
                if (json.isNull("parentSha256")) null else json.getString("parentSha256")
            )
        } catch (_: Exception) { throw IllegalArgumentException("INVALID_PRIMARY_RECORD") }
        require(encode(record) == file.content && markerName(record) == file.name) {
            "INVALID_PRIMARY_RECORD"
        }
        return Head(record, digest(record), file.name)
    }

    fun resolve(id: String, files: List<File>): Head? {
        require(uuid.matches(id) && files.size <= MAX_REVISIONS) { "INVALID_PRIMARY_CHAIN" }
        if (files.isEmpty()) return null
        val chain = files.map(::decode).sortedBy { it.record.generation }
        var previous: Head? = null
        for (head in chain) {
            require(head.record.id == id &&
                head.record.generation == (previous?.record?.generation ?: 0L) + 1L &&
                head.record.parentSha256 == previous?.sha256) {
                "BROKEN_PRIMARY_CHAIN"
            }
            previous = head
        }
        return previous
    }

    fun next(id: String, parent: Head?, markdownHash: String, bodyHash: String): Record {
        require(uuid.matches(id) && (parent == null || parent.record.id == id)) {
            "INVALID_PRIMARY_ID"
        }
        val generation = (parent?.record?.generation ?: 0L) + 1L
        require(generation in 1L..MAX_REVISIONS.toLong()) { "PRIMARY_HISTORY_LIMIT" }
        val name = markdownName(id, generation, markdownHash)
        val entry = Record(id, generation, generation, name, markdownHash, bodyHash, parent?.sha256)
        validate(entry)
        return entry
    }
}
