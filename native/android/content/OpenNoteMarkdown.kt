package dev.omniflow.omniflow.content

import org.json.JSONObject

/** Portable Markdown migration candidate. Legacy Room remains authoritative
 * until a separate verified cutover; this encoder performs no file I/O. */
internal object OpenNoteMarkdown {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val sha = Regex("[0-9a-f]{64}")
    fun render(id: String, revision: Long, title: String, body: String): String {
        require(uuid.matches(id) && revision > 0) { "INVALID_ID_OR_REVISION" }
        require(!title.contains('\u0000') && !body.contains('\u0000')) { "INVALID_TEXT" }
        // JSON-quoted strings are valid YAML double-quoted scalars.
        return "---\nomni_schema: note.v1\nid: ${JSONObject.quote(id)}\n" +
            "revision: $revision\ntitle: ${JSONObject.quote(title)}\n---\n\n" + body
    }
    fun candidateName(id: String, revision: Long, contentHash: String): String {
        require(uuid.matches(id) && revision > 0 && sha.matches(contentHash)) {
            "INVALID_ID_OR_HASH"
        }
        return "note-$id-migration-r$revision-${contentHash.take(12)}.md"
    }
    /**
     * Lossless B05 note snapshot envelope for the future file-authoritative
     * migration. YAML 1.2 flow collections use JSON-compatible syntax. The
     * body bytes after frontmatter are not normalized or silently truncated.
     * Unknown/missing metadata is rejected instead of creating an incomplete
     * 'fully migrated' file.
     */
    fun renderV2(
        id: String, revision: Long, title: String, body: String,
        metadata: Map<String, Any?>
    ): String {
        require(uuid.matches(id) && revision > 0) { "INVALID_ID_OR_REVISION" }
        ContentContract.requireUnicode(title)
        ContentContract.requireUnicode(body)
        require(metadata["kind"] == "note") { "INVALID_KIND" }
        val format = metadata["bodyFormat"] as? String ?: error("MISSING_FORMAT")
        require(format == "plain" || format == "markdown") { "INVALID_FORMAT" }
        val created = validTime(metadata, "createdAt", required = true)
        val updated = validTime(metadata, "updatedAt", required = true)
        require(created != null && updated != null && updated >= created) {
            "INVALID_TIMESTAMP"
        }
        val archived = validTime(metadata, "archivedAt")
        val read = validTime(metadata, "readAt")
        val favorite = metadata["favorite"] as? Boolean ?: error("MISSING_FAVORITE")
        val inbox = metadata["inboxPending"] as? Boolean ?: error("MISSING_INBOX")
        val sourceLabel = metadata["sourceLabel"] as? String ?: error("MISSING_SOURCE_LABEL")
        ContentContract.requireUnicode(sourceLabel)
        require(sourceLabel.length <= 256) { "INVALID_SOURCE_LABEL" }
        val origin = metadata["originUrl"]?.let {
            it as? String ?: error("INVALID_ORIGIN")
        }
        origin?.let { ContentContract.requireUnicode(it) }
        val tags = (metadata["tags"] as? List<*>) ?: error("MISSING_TAGS")
        require(tags.size <= ContentContract.MAX_TAGS && tags.all { it is String }) {
            "INVALID_TAGS"
        }
        val tagValues = tags.map { ContentContract.tag(it as String).display }
        require(metadata.containsKey("sources") && metadata.containsKey("relations")) {
            "MISSING_RELATIONS"
        }
        val sources = (metadata["sources"] as? List<*>) ?: error("INVALID_SOURCES")
        val relations = (metadata["relations"] as? List<*>) ?: error("INVALID_RELATIONS")
        require(sources.size <= 128 && relations.size <= 128) { "TOO_MANY_RELATIONS" }

        val sourceArray = org.json.JSONArray()
        sources.forEach { raw ->
            val map = raw as? Map<*, *> ?: error("INVALID_SOURCE")
            val owner = map["owner"] as? String ?: error("INVALID_SOURCE_OWNER")
            val key = map["sourceKey"] as? String ?: error("INVALID_SOURCE_KEY")
            ContentContract.sourceFingerprint(owner, key)
            val revisionValue = map["sourceRevision"]?.let {
                it as? String ?: error("INVALID_SOURCE_REVISION")
            }
            val captured = (map["capturedAt"] as? Number)?.toLong()
                ?: error("INVALID_SOURCE_TIMESTAMP")
            require(captured >= 0) { "INVALID_SOURCE_TIMESTAMP" }
            val original = map["originalUrl"]?.let {
                it as? String ?: error("INVALID_SOURCE_URL")
            }
            original?.let { ContentContract.requireUnicode(it) }
            sourceArray.put(JSONObject().put("owner", owner).put("sourceKey", key)
                .put("sourceRevision", revisionValue ?: JSONObject.NULL)
                .put("capturedAt", captured)
                .put("originalUrl", original ?: JSONObject.NULL))
        }
        val relationArray = org.json.JSONArray()
        relations.forEach { raw ->
            val map = raw as? Map<*, *> ?: error("INVALID_RELATION")
            val target = ContentContract.uuid(map["toItemId"] as? String
                ?: error("INVALID_RELATION_ID"))
            val type = map["relationType"] as? String ?: error("INVALID_RELATION_TYPE")
            require(Regex("[a-z][a-z0-9_]{0,31}").matches(type)) {
                "INVALID_RELATION_TYPE"
            }
            relationArray.put(JSONObject().put("toItemId", target)
                .put("relationType", type))
        }
        val bodyHash = ContentContract.sha256(body)
        val out = StringBuilder()
        out.append("---\n")
        out.append("omni_schema: \"note.v2\"\n")
        out.append("id: ").append(JSONObject.quote(id)).append('\n')
        out.append("revision: ").append(revision).append('\n')
        out.append("title: ").append(JSONObject.quote(title)).append('\n')
        out.append("body_format: ").append(JSONObject.quote(format)).append('\n')
        out.append("body_sha256: ").append(JSONObject.quote(bodyHash)).append('\n')
        out.append("created_at_ms: ").append(created).append('\n')
        out.append("updated_at_ms: ").append(updated).append('\n')
        out.append("archived_at_ms: ").append(archived ?: "null").append('\n')
        out.append("read_at_ms: ").append(read ?: "null").append('\n')
        out.append("favorite: ").append(favorite).append('\n')
        out.append("inbox_pending: ").append(inbox).append('\n')
        out.append("source_label: ").append(JSONObject.quote(sourceLabel)).append('\n')
        out.append("origin_url: ").append(origin?.let { JSONObject.quote(it) } ?: "null").append('\n')
        out.append("tags: ").append(org.json.JSONArray(tagValues)).append('\n')
        out.append("source_links: ").append(sourceArray).append('\n')
        out.append("relations: ").append(relationArray).append('\n')
        out.append("---\n\n").append(body)
        return out.toString()
    }

    private fun validTime(metadata: Map<String, Any?>, key: String,
                          required: Boolean = false): Long? {
        val raw = metadata[key]
        if (raw == null) {
            if (required) error("MISSING_$key")
            return null
        }
        val parsed = (raw as? Number)?.toLong() ?: error("INVALID_$key")
        require(parsed >= 0) { "INVALID_$key" }
        return parsed
    }

}
