package dev.omniflow.omniflow

/** Bounded query-local candidate planning. Never indexes or persists personal data. */
internal object SearchCandidatePolicy {
    const val MAX_SOURCE_MATCHES = 512
    const val CONTACT_ROWS_PER_REQUEST = 64
    const val CONTACT_ROWS_PER_QUERY = 512
    const val CALENDAR_ROWS_PER_QUERY = 128
    const val DISPLAY_LIMIT = 56

    data class Plan(val text: String, val terms: List<String>, val phrases: List<String>)
    fun plan(text: String): Plan {
        val parsed = SearchQueryParser.parse(text)
        require(parsed.error == null && parsed.kind == SearchQueryParser.Kind.TEXT) {
            parsed.error ?: "本机联合查询格式无效"
        }
        val terms = SearchQueryBatchPolicy.variants(parsed)
        require(terms.size in 1..16) { "本机联合查询关键词数量无效" }
        return Plan(text, terms, parsed.quotedTerms.map(SearchQueryBatchPolicy::fold).distinct())
    }

    /** Phrase matching is literal within ONE field; transliteration must not bypass it. */
    fun rank(plan: Plan, fields: List<String>, rankTerm: (String) -> Int?, fullNameRank: () -> Int? = { null }): Int? {
        val values = fields.map(SearchQueryBatchPolicy::fold)
        if (!plan.phrases.all { phrase -> values.any { phrase in it } }) return null
        val scores = plan.terms.map { term ->
            rankTerm(term) ?: if (values.any { term in it }) 9 else null
        }
        if (scores.all { it != null }) return scores.filterNotNull().maxOrNull() ?: return null
        // Spaced full-pinyin names are evaluated by the existing app-name matcher, not guessed here.
        return if (plan.phrases.isEmpty()) fullNameRank() else null
    }

    data class Selection<T>(val items: List<T>, val matched: Int) {
        val truncated get() = matched > items.size
    }
    /** Evaluate all bounded input rows before sorting/capping, never cap individual words first. */
    fun <T> select(rows: List<T>, score: (T) -> Int?, order: Comparator<T>, limit: Int = MAX_SOURCE_MATCHES,
                   checkCancelled: () -> Unit = {}): Selection<T> {
        require(limit in 1..4096)
        val accepted = rows.mapNotNull { row ->
            checkCancelled()
            score(row)?.let { it to row }
        }
        checkCancelled()
        val sorted = accepted.sortedWith { a, b ->
            val first = a.first.compareTo(b.first)
            if (first != 0) first else order.compare(a.second, b.second)
        }
        return Selection(sorted.take(limit).map { it.second }, accepted.size)
    }

    /** Counts examined cursor rows (including duplicates/invalid rows), not just useful results. */
    class RowBudget(val maximum: Int) {
        init { require(maximum in 1..4096) }
        var used: Int = 0; private set
        val remaining get() = maximum - used
        fun consume(): Boolean {
            if (remaining == 0) return false
            used++
            return true
        }
    }

    data class TitleSelection(val sql: String, val args: List<String>)
    fun titleSelection(column: String, terms: List<String>): TitleSelection {
        require(Regex("[A-Za-z_][A-Za-z0-9_]*").matches(column))
        require(terms.size in 1..16 && terms.none(String::isBlank))
        return TitleSelection(terms.joinToString(" AND ") { "$column LIKE ? ESCAPE '\\'" },
            terms.map { "%${escapeLike(it)}%" })
    }
    fun escapeLike(term: String): String = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
