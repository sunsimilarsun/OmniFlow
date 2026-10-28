package dev.omniflow.omniflow.content

import java.util.Locale

/**
 * Explicit on-demand search of new, file-authoritative Markdown Notes only.
 * Results are scoped to the caller's bounded SAF catalog page, never merged
 * with old Room/FTS records or silently advertised as a complete search.
 *
 * This is a literal Unicode/Latin case-insensitive matcher, NOT a pinyin or
 * semantic-search index. Search-as-you-type must not scan the SAF folder.
 */
internal object PrimaryNoteSearchPolicy {
    const val MAX_QUERY_CODEPOINTS = 128
    const val MAX_TERMS = 12
    const val MAX_SNIPPET_CHARS = 160

    fun terms(input: String): List<String> {
        ContentContract.requireUnicode(input)
        val query = input.trim()
        require(query.isNotEmpty() &&
            query.codePointCount(0, query.length) <= MAX_QUERY_CODEPOINTS &&
            query.none { it.isISOControl() } &&
            query.none { Character.isISOControl(it) }) {
            "PRIMARY_SEARCH_QUERY_INVALID"
        }
        val tokens = query.split(Regex("\\s+")).filter { it.isNotEmpty() }
            .map { it.lowercase(Locale.ROOT) }
        require(tokens.size in 1..MAX_TERMS) { "PRIMARY_SEARCH_QUERY_INVALID" }
        return tokens
    }

    fun matches(title: String, body: String, tags: List<String>,
        tokens: List<String>): Boolean {
        require(tokens.isNotEmpty() && tokens.size <= MAX_TERMS) {
            "PRIMARY_SEARCH_QUERY_INVALID"
        }
        val text = (title + "\n" + body + "\n" + tags.joinToString("\n"))
            .lowercase(Locale.ROOT)
        return tokens.all { text.contains(it) }
    }

    /** For the explicitly requested page only; never return entire body in search. */
    fun snippet(body: String, tokens: List<String>): String {
        if (body.isEmpty()) return ""
        val lowered = body.lowercase(Locale.ROOT)
        val found = tokens.map { lowered.indexOf(it) }.firstOrNull { it >= 0 } ?: 0
        val from = (found - 40).coerceAtLeast(0)
        val until = (from + MAX_SNIPPET_CHARS).coerceAtMost(body.length)
        return body.substring(from, until)
            .replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim()
    }
}
