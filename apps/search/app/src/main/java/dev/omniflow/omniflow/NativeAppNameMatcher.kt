package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/** Pure, deterministic search ranking. Android transliteration is injected by the caller. */
object NativeAppNameMatcher {
    private data class QueryKey(val text: String, val reading: String?)
    private data class TargetKey(val label: String, val packageName: String, val reading: String?)
    private data class Query(val needle: String, val latin: String)
    private data class Target(val title: String, val packageName: String, val full: String, val initials: String)
    // These are pure text transformations, never cached permissions, routes or search results.
    // The complete reading is part of the key: a names-only pass cannot poison phonetic matches.
    private val queries = SearchPreparedTextCache<QueryKey, Query>(128)
    private val targets = SearchPreparedTextCache<TargetKey, Target>(1024)
    private val wordBoundary = Regex("[^\\p{L}\\p{N}]+")

    private fun fold(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

    private fun compact(value: String): String = buildString {
        for (char in fold(value)) if (char.isLetterOrDigit()) append(char)
    }

    // Only join name fragments separated by whitespace. The ranker's compact
    // representation deliberately removes punctuation and cannot prove that
    // a required literal such as "!!!" was matched.
    internal fun isSpacedNameQuery(query: String): Boolean {
        val text = fold(query)
        return text.length in 1..80 && text.any(Char::isWhitespace) &&
            text.any { it in 'a'..'z' } &&
            text.all { it.isLetterOrDigit() || it.isWhitespace() }
    }

    /**
     * Lower scores are better. A Han-character match always takes precedence
     * over a phonetic match; package-name substrings remain a last resort.
     * [reading] is a space-separated Latin transcription of [label], and
     * [queryReading] optionally transcribes a mixed Han/Latin query.
     */
    fun rank(query: String, label: String, packageName: String,
             reading: String? = null, queryReading: String? = null): Int? {
        if (query.isBlank() || query.length > 80) return null
        val preparedQuery = queries.get(QueryKey(query, queryReading), query.length + (queryReading?.length ?: 0)) {
            Query(fold(query), compact(queryReading ?: query))
        }
        val preparedTarget = targets.get(TargetKey(label, packageName, reading),
            label.length + packageName.length + (reading?.length ?: 0)) {
            val words = fold(reading ?: label).split(wordBoundary).filter(String::isNotEmpty)
            Target(fold(label), fold(packageName), words.joinToString(""), words.joinToString("") { it.take(1) })
        }
        val needle = preparedQuery.needle
        val title = preparedTarget.title
        val pkg = preparedTarget.packageName
        if (title == needle) return 0
        if (title.startsWith(needle)) return 1
        if (title.contains(needle)) return 2
        if (pkg == needle) return 3

        val latinQuery = preparedQuery.latin
        if (latinQuery.isNotEmpty()) {
            val full = preparedTarget.full
            val initials = preparedTarget.initials
            if (full == latinQuery) return 4
            if (full.startsWith(latinQuery)) return 5
            if (initials == latinQuery) return 6
            if (initials.startsWith(latinQuery)) return 7
            if (full.contains(latinQuery)) return 8
        }
        if (pkg.contains(needle)) return 9
        return null
    }
}
