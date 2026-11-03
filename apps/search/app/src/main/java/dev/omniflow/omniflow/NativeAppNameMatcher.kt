package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/** Pure, deterministic search ranking. Android transliteration is injected by the caller. */
object NativeAppNameMatcher {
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
        val needle = fold(query)
        val title = fold(label)
        val pkg = fold(packageName)
        if (title == needle) return 0
        if (title.startsWith(needle)) return 1
        if (title.contains(needle)) return 2
        if (pkg == needle) return 3

        val latinQuery = compact(queryReading ?: query)
        if (latinQuery.isNotEmpty()) {
            val readingWords = fold(reading ?: label)
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter(String::isNotEmpty)
            val full = readingWords.joinToString("")
            val initials = readingWords.joinToString("") { it.take(1) }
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
