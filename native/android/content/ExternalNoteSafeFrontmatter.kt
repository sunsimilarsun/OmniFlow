package dev.omniflow.omniflow.content

/**
 * Conservative review of externally edited YAML-style frontmatter.
 *
 * This is NOT a general YAML parser. It recognizes only two opt-in fields
 * (title: JSON double-quoted scalar, tags: JSON quoted string array) and an
 * optional markdown body_format. All original bytes, including unknown fields
 * and line endings, are still kept as the NEW NOTE's unmodified body.
 *
 * Identity, revision, sources, relations, timing and permissions are NEVER
 * read from external frontmatter as trusted business attributes.
 */
internal object ExternalNoteSafeFrontmatter {
    enum class State { NONE, SAFE, PARTIAL, UNSUPPORTED }
    data class Review(
        val state: State,
        val title: String?,
        val tags: List<String>?,
        val protectedKeys: List<String>,
        val unknownKeys: List<String>,
        val identityConflict: Boolean
    ) {
        val canUseSafeFields: Boolean
            get() = state in setOf(State.SAFE, State.PARTIAL) && !identityConflict
        val rawTextPreserved: Boolean get() = true
        val sourceOrRelationTrusted: Boolean get() = false
    }

    private val names = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
    private val protected = setOf("id", "revision", "omni_schema", "body_sha256",
        "source_links", "relations", "source_label", "origin_url",
        "created_at_ms", "updated_at_ms", "archived_at_ms", "read_at_ms",
        "favorite", "inbox_pending", "source", "permissions", "owner",
        "parent_id", "family_id")
    private const val MAX_HEADER = 8192
    private const val MAX_FIELDS = 40
    private const val MAX_TAGS = 32

    private fun quoted(text: String, start: Int): Pair<String, Int>? {
        if (start >= text.length || text[start] != '"') return null
        val result = StringBuilder()
        var at = start + 1
        while (at < text.length) {
            val c = text[at++]
            when (c) {
                '"' -> return result.toString() to at
                '\\' -> {
                    if (at == text.length) return null
                    when (val escape = text[at++]) {
                        '"', '\\', '/' -> result.append(escape)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000c')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            if (at + 4 > text.length) return null
                            val hex = text.substring(at, at + 4)
                            val numeric = hex.toIntOrNull(16) ?: return null
                            result.append(numeric.toChar())
                            at += 4
                        }
                        else -> return null
                    }
                }
                else -> {
                    if (c.code < 32) return null
                    result.append(c)
                }
            }
        }
        return null
    }

    private fun scalar(raw: String): String? {
        val result = quoted(raw, 0) ?: return null
        if (result.second != raw.length) return null
        return try {
            ContentContract.requireUnicode(result.first)
            result.first
        } catch (_: Exception) { null }
    }

    private fun parseTags(raw: String): List<String>? {
        if (!raw.startsWith("[") || !raw.endsWith("]")) return null
        val values = mutableListOf<String>()
        var at = 1
        val end = raw.length - 1
        while (true) {
            while (at < end && raw[at] == ' ') at++
            if (at == end) return values
            if (values.size >= MAX_TAGS) return null
            val (value, next) = quoted(raw, at) ?: return null
            if (value.isBlank() || value.length > 64 || value.any { it.isISOControl() }) return null
            try { ContentContract.requireUnicode(value) }
            catch (_: Exception) { return null }
            values += value
            at = next
            while (at < end && raw[at] == ' ') at++
            if (at == end) return values
            if (raw[at] != ',') return null
            at++
            if (at == end) return null // no trailing commas
        }
    }

    fun inspect(expectedId: String, raw: String): Review {
        require(ContentContract.uuid(expectedId) == expectedId) { "EXTERNAL_YAML_IDENTITY" }
        if (!raw.startsWith("---\n") && !raw.startsWith("---\r\n")) {
            return Review(State.NONE, null, null, emptyList(), emptyList(), false)
        }
        if (raw.length > 2 * 1024 * 1024) return Review(
            State.UNSUPPORTED, null, null, emptyList(), emptyList(), false)
        val headerEnd = raw.indexOf("\n---\n", 4).takeIf { it >= 4 }
            ?: raw.indexOf("\n---\r\n", 4).takeIf { it >= 4 }
            ?: return Review(State.UNSUPPORTED, null, null, emptyList(), emptyList(), false)
        if (headerEnd > MAX_HEADER) return Review(
            State.UNSUPPORTED, null, null, emptyList(), emptyList(), false)
        val header = raw.substring(if (raw.startsWith("---\r\n")) 5 else 4, headerEnd)
        val lines = header.split('\n').map { it.removeSuffix("\r") }
        if (lines.size > MAX_FIELDS) return Review(
            State.UNSUPPORTED, null, null, emptyList(), emptyList(), false)
        val seen = mutableSetOf<String>()
        val protectedKeys = mutableListOf<String>()
        val unknown = mutableListOf<String>()
        var title: String? = null
        var tags: List<String>? = null
        var identityConflict = false
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon <= 0 || colon + 1 >= line.length ||
                    line[colon + 1] != ' ' ||
                    !names.matches(line.substring(0, colon))) {
                return Review(State.UNSUPPORTED, null, null,
                    protectedKeys, unknown, identityConflict)
            }
            val key = line.substring(0, colon)
            if (!seen.add(key)) {
                return Review(State.UNSUPPORTED, null, null,
                    protectedKeys, unknown, identityConflict)
            }
            val value = line.substring(colon + 2)
            when (key) {
                "title" -> {
                    title = scalar(value)
                    if (title.isNullOrBlank() || title.length > 300 ||
                            title.any { it.isISOControl() }) {
                        return Review(State.UNSUPPORTED, null, null,
                            protectedKeys, unknown, identityConflict)
                    }
                }
                "tags" -> {
                    tags = parseTags(value)
                    val distinctNormalized = try {
                        tags != null && tags.map { ContentContract.tag(it).normalized }
                            .toSet().size == tags.size
                    } catch (_: Exception) { false }
                    if (!distinctNormalized) {
                        return Review(State.UNSUPPORTED, null, null,
                            protectedKeys, unknown, identityConflict)
                    }
                }
                "body_format" -> {
                    if (value != "\"markdown\"") return Review(
                        State.UNSUPPORTED, null, null, protectedKeys, unknown, identityConflict)
                }
                else -> {
                    if (key in protected) {
                        protectedKeys += key
                        if (key == "id" && scalar(value) != expectedId) identityConflict = true
                    } else unknown += key
                }
            }
        }
        val state = if (protectedKeys.isEmpty() && unknown.isEmpty()) State.SAFE else State.PARTIAL
        return Review(state, title, tags, protectedKeys.toList(), unknown.toList(), identityConflict)
    }

    fun wire(review: Review): Map<String, Any?> = mapOf(
        "state" to review.state.name.lowercase(java.util.Locale.ROOT),
        "safeTitle" to review.title, "safeTags" to review.tags,
        "protectedKeys" to review.protectedKeys, "unknownKeys" to review.unknownKeys,
        "identityConflict" to review.identityConflict,
        "canUseSafeFields" to review.canUseSafeFields,
        "rawTextPreserved" to true, "protectedFieldsApplied" to false
    )
}
