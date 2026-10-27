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
}
