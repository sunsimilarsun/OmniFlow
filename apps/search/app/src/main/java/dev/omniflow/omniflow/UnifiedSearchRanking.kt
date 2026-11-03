package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/**
 * Deterministic cross-provider result ordering.
 *
 * Provider ranks are meaningful only within their provider. Text relevance
 * and a stable tie-breaker are applied across providers; no result executes here.
 * This pure Kotlin component can be reused by the future independent Search APK.
 */
internal object UnifiedSearchRanking {
    private data class Row<T>(
        val value: T, val key: String, val relevance: Int, val kindOrder: Int,
        val title: String, val index: Int
    )

    private val kindOrder = mapOf(
        "calculator" to 0, "shortcut" to 1, "configured_shortcut" to 2,
        "app" to 3, "contact" to 4, "todo" to 5,
        "setting" to 6, "calendar" to 7, "web" to 8
    )

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()

    fun <T> order(
        items: List<T>,
        query: String,
        identity: (T) -> String,
        kind: (T) -> String,
        title: (T) -> String,
        subtitle: (T) -> String,
        providerRank: (T) -> Int,
        limit: Int = 56,
        fullQueryAppHits: Set<T> = emptySet()
    ): List<T> {
        require(limit in 1..256) { "SEARCH_RESULT_LIMIT_INVALID" }
        val parsed = SearchQueryParser.parse(query)
        val needle = fold(parsed.text)
        val terms = parsed.terms.map(::fold).filter(String::isNotEmpty)
        val rows = items.mapIndexedNotNull { index, item ->
            val key = identity(item)
            if (key.isBlank()) return@mapIndexedNotNull null
            val name = fold(title(item))
            val description = fold(subtitle(item))
            val rank = providerRank(item)
            val visibleTermsMatch = terms.size > 1 && terms.all { it in name || it in description }
            // Only the launcher pass over the complete input can vouch for
            // a phonetic match that is absent from the displayed Chinese text.
            if (terms.size > 1 && !visibleTermsMatch &&
                !(kind(item) == "app" && item in fullQueryAppHits))
                return@mapIndexedNotNull null
            val score = when {
                needle.isNotEmpty() && name == needle -> 0
                needle.isNotEmpty() && name.startsWith(needle) -> 10
                needle.isNotEmpty() && name.contains(needle) -> 20
                visibleTermsMatch -> 24
                rank in 0..9 -> 30 + rank * 2
                needle.isNotEmpty() && needle in description -> 60
                terms.isNotEmpty() && terms.any { it in name || it in description } -> 70
                else -> 90
            }
            Row(item, key, score, kindOrder[kind(item)] ?: 20, name, index)
        }
        val ordered = rows.filter { it.relevance < 90 }.sortedWith(
            compareBy<Row<T>>({ it.relevance }, { it.kindOrder }, { it.title }, { it.key }, { it.index })
        )
        val seen = HashSet<String>()
        return ordered.asSequence().filter { seen.add(it.key) }
            .take(limit).map { it.value }.toList()
    }
}
