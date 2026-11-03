package dev.omniflow.omniflow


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
        val title: String, val index: Int, val pinned: Boolean
    )

    private val kindOrder = mapOf(
        "calculator" to 0, "shortcut" to 1, "static_shortcut" to 1,
        "picked_shortcut" to 2, "configured_shortcut" to 2,
        "app" to 3, "contact" to 4, "todo" to 5,
        "setting" to 6, "calendar" to 7, "web" to 8
    )

    private fun fold(text: String): String =
        SearchQueryBatchPolicy.fold(text)

    fun <T> order(
        items: List<T>,
        query: String,
        identity: (T) -> String,
        kind: (T) -> String,
        title: (T) -> String,
        subtitle: (T) -> String,
        providerRank: (T) -> Int,
        limit: Int = 56,
        fullQueryAppHits: Set<T> = emptySet(),
        pinned: (T) -> Boolean = { false },
        extraSearchText: (T) -> String = { "" },
        extraSearchFields: (T) -> List<String> = { emptyList() },
        queryEvidence: Map<String, List<String>> = emptyMap(),
        verifiedTermMatches: Set<T> = emptySet(),
        checkCancelled: () -> Unit = {}
    ): List<T> {
        checkCancelled()
        require(limit in 1..SearchResultWindow.MAX_RANKED_CANDIDATES) { "SEARCH_RESULT_LIMIT_INVALID" }
        val parsed = SearchQueryParser.parse(query)
        if (parsed.error != null) return emptyList()
        val needle = fold(parsed.terms.singleOrNull() ?: parsed.text)
        val terms = parsed.terms.map(::fold).filter(String::isNotEmpty).distinct()
        val phrases = parsed.quotedTerms.map(::fold).distinct()
        val rows = items.mapIndexedNotNull { index, item ->
            checkCancelled()
            val key = identity(item)
            if (key.isBlank()) return@mapIndexedNotNull null
            val name = fold(title(item))
            val description = fold(subtitle(item))
            val extra = fold(extraSearchText(item))
            val fields = (listOf(name, description, extra) + extraSearchFields(item).map(::fold) +
                queryEvidence[key].orEmpty().map(::fold)).filter(String::isNotEmpty)
            val rank = providerRank(item)
            val visibleTermsMatch = terms.size > 1 && terms.all { term -> fields.any { term in it } }
            if (phrases.any { literal -> fields.none { literal in it } }) return@mapIndexedNotNull null
            // Only the launcher pass over the complete input can vouch for
            // a phonetic match that is absent from the displayed Chinese text.
            if (terms.size > 1 && !visibleTermsMatch && item !in verifiedTermMatches &&
                !(kind(item) == "app" && item in fullQueryAppHits))
                return@mapIndexedNotNull null
            val score = when {
                needle.isNotEmpty() && name == needle -> 0
                needle.isNotEmpty() && name.startsWith(needle) -> 10
                needle.isNotEmpty() && name.contains(needle) -> 20
                needle.isNotEmpty() && fields.drop(2).any { it == needle } -> 22
                visibleTermsMatch -> 24
                rank in 0..9 -> 30 + rank * 2
                needle.isNotEmpty() && fields.any { needle in it } -> 60
                terms.isNotEmpty() && terms.any { it in name || it in description } -> 70
                else -> 90
            }
            Row(item, key, score, kindOrder[kind(item)] ?: 20, name, index, pinned(item))
        }
        checkCancelled()
        val comparator = compareBy<Row<T>>({ it.relevance }, { if (it.pinned) 0 else 1 },
            { it.kindOrder }, { it.title }, { it.key }, { it.index })
        var comparisons = 0
        val ordered = rows.filter { it.relevance < 90 }.sortedWith { a, b ->
            if (++comparisons % 64 == 0) checkCancelled()
            comparator.compare(a, b)
        }
        checkCancelled()
        val seen = HashSet<String>()
        return ordered.asSequence().filter { checkCancelled(); seen.add(it.key) }
            .take(limit).map { it.value }.toList().also { checkCancelled() }
    }
}
