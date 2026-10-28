package dev.omniflow.omniflow.content

import org.json.JSONArray
import org.json.JSONObject

/**
 * B1-only codec: a canonical note.v2 Markdown document plus a lossless Room-v3
 * metadata supplement. No files, grants, databases, indexes or writer state are
 * accessed here. The supplement is NOT a standalone restore/activation receipt.
 *
 * note.v2 is already the S00/S01 markdown format. Its public fields preserve
 * body, display tags, sources and outgoing relation identities. The supplement
 * preserves legacy tag IDs/order/normalized names, inbound edges, full endpoint
 * descriptors and the deletion tombstone without inventing new note fields.
 * Both blobs may contain private source keys/URLs: require explicit export scope
 * approval at the S00/B10 boundary before persisting outside app memory.
 */
internal object S01LegacyNoteContinuityCodec {
    const val FORMAT = "omniflow.s01-note-continuity.v1"
    const val MARKDOWN_FORMAT = "note.v2"
    private const val MAX_SIDECAR_BYTES = 512 * 1024
    private val rootFields = setOf(
        "format", "roomSchema", "id", "revision", "sourceHash", "markdownSha256",
        "storedBodyHash", "bodyState", "bodyCoverage", "deletedAt", "tags", "incoming", "outgoing"
    )
    private val tagFields = setOf("id", "name", "normalized", "position")
    private val edgeFields = setOf(
        "from", "to", "type", "fromKind", "toKind", "fromDeletedAt", "toDeletedAt"
    )
    private val sha = Regex("[0-9a-f]{64}")

    data class Bundle(
        val itemId: String, val sourceRevision: Long, val sourceHash: String,
        val markdown: String, val markdownSha256: String,
        val supplement: String, val supplementSha256: String,
        val tombstone: Boolean
    )

    private fun quote(value: String): String {
        ContentContract.requireUnicode(value)
        return JSONObject.quote(value)
    }
    private fun quoteNullable(value: String?): String = value?.let(::quote) ?: "null"
    private fun numericNullable(value: Long?): String = value?.toString() ?: "null"

    private fun tagsJson(tags: List<S01LegacyNoteAudit.Tag>): String = tags.joinToString(",", "[", "]") {
        "{\"id\":${quote(it.id)},\"name\":${quote(it.name)}," +
            "\"normalized\":${quote(it.normalized)},\"position\":${it.position}}"
    }
    private fun edgesJson(edges: List<S01LegacyNoteAudit.Edge>): String = edges.joinToString(",", "[", "]") {
        "{\"from\":${quote(it.from)},\"to\":${quote(it.to)},\"type\":${quote(it.type)}," +
            "\"fromKind\":${quote(it.fromKind)},\"toKind\":${quote(it.toKind)}," +
            "\"fromDeletedAt\":${numericNullable(it.fromDeletedAt)}," +
            "\"toDeletedAt\":${numericNullable(it.toDeletedAt)}}"
    }

    private fun supplement(note: S01LegacyNoteAudit.Note, sourceHash: String, markdownHash: String): String =
        "{\"format\":${quote(FORMAT)},\"roomSchema\":3," +
            "\"id\":${quote(note.id)},\"revision\":${note.revision}," +
            "\"sourceHash\":${quote(sourceHash)},\"markdownSha256\":${quote(markdownHash)}," +
            "\"storedBodyHash\":${quote(note.storedBodyHash)}," +
            "\"bodyState\":${quote(note.bodyState)},\"bodyCoverage\":${quote(note.bodyCoverage)}," +
            "\"deletedAt\":${numericNullable(note.deletedAt)}," +
            "\"tags\":${tagsJson(note.tags)},\"incoming\":${edgesJson(note.incoming)}," +
            "\"outgoing\":${edgesJson(note.outgoing)}}"

    /** The caller must separately obtain the user's authorization to publish source
     * metadata. Encoding alone neither implies permission nor writes anything. */
    fun encode(note: S01LegacyNoteAudit.Note): Bundle {
        val audit = S01LegacyNoteAudit.inspect(note)
        require(audit.state == "legacy_authority" || audit.state == "tombstoned") {
            "LEGACY_NOTE_CONFLICT:${audit.errorCode ?: "UNKNOWN"}"
        }
        val sourceHash = audit.sourceHash ?: error("SOURCE_HASH_MISSING")
        require(note.title.isNotBlank()) { "INVALID_LEGACY_TITLE" }
        // Keep the actual S01/S00 Markdown v2 codec: do not implement a second YAML parser.
        val markdown = OpenNoteMarkdown.renderV2(note.id, note.revision, note.title, note.body,
            mapOf(
                "kind" to "note", "bodyFormat" to note.bodyFormat,
                "createdAt" to note.createdAt, "updatedAt" to note.updatedAt,
                "archivedAt" to note.archivedAt, "readAt" to note.readAt,
                "favorite" to note.favorite, "inboxPending" to note.inboxPending,
                "sourceLabel" to note.sourceLabel, "originUrl" to note.originUrl,
                "tags" to note.tags.sortedBy { it.position }.map { it.name },
                "sources" to note.sources.map {
                    mapOf("owner" to it.owner, "sourceKey" to it.key,
                        "capturedAt" to it.capturedAt, "sourceRevision" to it.revision,
                        "originalUrl" to it.originalUrl)
                },
                "relations" to note.outgoing.map {
                    mapOf("toItemId" to it.to, "relationType" to it.type)
                }
            )
        )
        // Existing strict parser independently verifies the exact body hash and
        // canonical YAML subset. No acceptance of arbitrary external frontmatter.
        val parsed = OpenNotePortableReader.parse(markdown)
        val metadata = parsed.metadata
        require(parsed.id == note.id && parsed.revision == note.revision &&
            parsed.title == note.title && parsed.body == note.body &&
            parsed.bodyHash == note.storedBodyHash && parsed.bodyFormat == note.bodyFormat &&
            metadata["createdAt"] == note.createdAt && metadata["updatedAt"] == note.updatedAt &&
            metadata["archivedAt"] == note.archivedAt && metadata["readAt"] == note.readAt &&
            metadata["favorite"] == note.favorite && metadata["inboxPending"] == note.inboxPending &&
            metadata["originUrl"] == note.originUrl && metadata["sourceLabel"] == note.sourceLabel &&
            metadata["tags"] == note.tags.sortedBy { it.position }.map { it.name } &&
            metadata["sources"] == note.sources.map {
                mapOf("owner" to it.owner, "sourceKey" to it.key,
                    "sourceRevision" to it.revision, "capturedAt" to it.capturedAt,
                    "originalUrl" to it.originalUrl)
            } &&
            metadata["relations"] == note.outgoing.map {
                mapOf("toItemId" to it.to, "relationType" to it.type)
            }) { "NOTE_MARKDOWN_ROUNDTRIP" }
        val markdownHash = ContentContract.sha256(markdown)
        val sidecar = supplement(note, sourceHash, markdownHash)
        require(sidecar.toByteArray(Charsets.UTF_8).size <= MAX_SIDECAR_BYTES) {
            "NOTE_SUPPLEMENT_TOO_LARGE"
        }
        return Bundle(note.id, note.revision, sourceHash, markdown, markdownHash,
            sidecar, ContentContract.sha256(sidecar), note.deletedAt != null)
    }

    private fun reject(code: String): Nothing = throw IllegalArgumentException(code)
    private fun shape(obj: JSONObject, fields: Set<String>) {
        if (obj.length() != fields.size || !fields.all(obj::has)) reject("NOTE_SUPPLEMENT_FIELDS")
    }
    private fun string(obj: JSONObject, key: String): String =
        (obj.opt(key) as? String)?.also(ContentContract::requireUnicode) ?: reject("NOTE_SUPPLEMENT_TEXT")
    private fun number(obj: JSONObject, key: String): Long {
        val raw = obj.opt(key)
        if (raw !is Number) reject("NOTE_SUPPLEMENT_NUMBER")
        val parsed = raw.toLong()
        if (parsed < 0 || raw.toString() != parsed.toString()) reject("NOTE_SUPPLEMENT_NUMBER")
        return parsed
    }
    private fun optionalNumber(obj: JSONObject, key: String): Long? =
        if (obj.opt(key) == JSONObject.NULL) null else number(obj, key)
    private fun objArray(obj: JSONObject, key: String): JSONArray =
        obj.optJSONArray(key) ?: reject("NOTE_SUPPLEMENT_ARRAY")

    private fun parseTags(raw: JSONArray): List<S01LegacyNoteAudit.Tag> {
        if (raw.length() > ContentContract.MAX_TAGS) reject("NOTE_TAG_LIMIT")
        return (0 until raw.length()).map { index ->
            val item = raw.optJSONObject(index) ?: reject("NOTE_SUPPLEMENT_TAG")
            shape(item, tagFields)
            val pos = number(item, "position")
            if (pos > Int.MAX_VALUE) reject("NOTE_SUPPLEMENT_TAG")
            S01LegacyNoteAudit.Tag(string(item, "id"), string(item, "name"),
                string(item, "normalized"), pos.toInt())
        }
    }
    private fun parseEdges(raw: JSONArray): List<S01LegacyNoteAudit.Edge> {
        if (raw.length() > 128) reject("NOTE_RELATION_LIMIT")
        return (0 until raw.length()).map { index ->
            val item = raw.optJSONObject(index) ?: reject("NOTE_SUPPLEMENT_EDGE")
            shape(item, edgeFields)
            S01LegacyNoteAudit.Edge(string(item, "from"), string(item, "to"),
                string(item, "type"), string(item, "fromKind"), string(item, "toKind"),
                optionalNumber(item, "fromDeletedAt"), optionalNumber(item, "toDeletedAt"))
        }
    }

    /** A lossless rehydrate. Every byte of Markdown and supplement must be
     * canonical and consistent with the complete B05 source fingerprint.
     * On any external edit/corruption both original blobs remain untouched. */
    fun decode(markdown: String, supplement: String): S01LegacyNoteAudit.Note {
        if (supplement.toByteArray(Charsets.UTF_8).size > MAX_SIDECAR_BYTES) {
            reject("NOTE_SUPPLEMENT_TOO_LARGE")
        }
        val root = try { JSONObject(supplement) } catch (_: Exception) {
            reject("INVALID_NOTE_SUPPLEMENT")
        }
        shape(root, rootFields)
        if (string(root, "format") != FORMAT || number(root, "roomSchema") != 3L) {
            reject("UNSUPPORTED_NOTE_SUPPLEMENT")
        }
        val parsed = OpenNotePortableReader.parse(markdown)
        val id = string(root, "id")
        val revision = number(root, "revision")
        val storedBodyHash = string(root, "storedBodyHash")
        val sourceHash = string(root, "sourceHash")
        if (id != parsed.id || revision != parsed.revision ||
            string(root, "markdownSha256") != ContentContract.sha256(markdown) ||
            storedBodyHash != parsed.bodyHash || !sha.matches(sourceHash)) {
            reject("NOTE_METADATA_CONFLICT")
        }
        val tags = parseTags(objArray(root, "tags"))
        val incoming = parseEdges(objArray(root, "incoming"))
        val outgoing = parseEdges(objArray(root, "outgoing"))
        val meta = parsed.metadata
        val displayedTags = (meta["tags"] as? List<*>) ?: reject("NOTE_MARKDOWN_TAGS")
        if (displayedTags != tags.sortedBy { it.position }.map { it.name }) {
            reject("NOTE_METADATA_CONFLICT")
        }
        val displayedOutgoing = (meta["relations"] as? List<*>) ?: reject("NOTE_MARKDOWN_RELATIONS")
        if (displayedOutgoing != outgoing.map {
                mapOf("toItemId" to it.to, "relationType" to it.type)
            }) reject("NOTE_METADATA_CONFLICT")
        val sources = (meta["sources"] as? List<*>)?.map { raw ->
            val map = raw as? Map<*, *> ?: reject("NOTE_MARKDOWN_SOURCES")
            S01LegacyNoteAudit.Source(
                map["owner"] as? String ?: reject("NOTE_MARKDOWN_SOURCES"),
                map["sourceKey"] as? String ?: reject("NOTE_MARKDOWN_SOURCES"),
                (map["capturedAt"] as? Number)?.toLong() ?: reject("NOTE_MARKDOWN_SOURCES"),
                map["sourceRevision"] as? String, map["originalUrl"] as? String
            )
        } ?: reject("NOTE_MARKDOWN_SOURCES")
        fun time(key: String): Long = (meta[key] as? Number)?.toLong()
            ?: reject("NOTE_MARKDOWN_TIME")
        fun optionalTime(key: String): Long? = (meta[key] as? Number)?.toLong()
        val note = S01LegacyNoteAudit.Note(id, revision, parsed.title, parsed.body,
            parsed.bodyFormat, string(root, "bodyState"), string(root, "bodyCoverage"),
            meta["originUrl"] as? String,
            meta["sourceLabel"] as? String ?: reject("NOTE_MARKDOWN_SOURCE_LABEL"),
            storedBodyHash, time("createdAt"), time("updatedAt"), optionalTime("readAt"),
            meta["favorite"] as? Boolean ?: reject("NOTE_MARKDOWN_FLAGS"),
            meta["inboxPending"] as? Boolean ?: reject("NOTE_MARKDOWN_FLAGS"),
            optionalTime("archivedAt"), optionalNumber(root, "deletedAt"),
            tags, sources, incoming, outgoing)
        val verified = encode(note)
        if (verified.sourceHash != sourceHash || verified.markdown != markdown ||
            verified.supplement != supplement) reject("NOTE_METADATA_CONFLICT")
        return note
    }
}
