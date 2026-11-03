package dev.omniflow.omniflow

/** Bounded UI projections of one ranked query. Changing category performs no Provider calls.
 * Counts describe this candidate batch, not every object installed/stored on the device.
 */
internal object SearchResultWindow {
    const val MAX_RANKED_CANDIDATES = 4096
    data class Page<T>(val items: List<T>, val matched: Int) {
        val truncated get() = matched > items.size
    }
    data class Snapshot<T>(val all: Page<T>, val groups: Map<String, Page<T>>) {
        fun page(scope: String): Page<T> = if (scope == SearchResultScope.ALL) all
            else groups[scope] ?: Page(emptyList(), 0)
    }

    fun <T> build(ordered: List<T>, kind: (T) -> String,
                  limit: Int = SearchCandidatePolicy.DISPLAY_LIMIT,
                  checkCancelled: () -> Unit = {}): Snapshot<T> {
        require(limit in 1..256)
        require(ordered.size <= MAX_RANKED_CANDIDATES) { "搜索候选超过投影上限" }
        val scopes = SearchResultScope.choices.map { it.first }.filter { it != SearchResultScope.ALL }
        val rows = scopes.associateWith { ArrayList<T>(limit) }
        val counts = scopes.associateWith { 0 }.toMutableMap()
        val all = ArrayList<T>(minOf(limit, ordered.size))
        ordered.forEach { item ->
            checkCancelled()
            if (all.size < limit) all += item
            val type = kind(item)
            scopes.forEach { scope ->
                if (SearchResultScope.accepts(scope, type)) {
                    counts[scope] = counts.getValue(scope) + 1
                    val values = rows.getValue(scope)
                    if (values.size < limit) values += item
                }
            }
        }
        checkCancelled()
        return Snapshot(Page(all.toList(), ordered.size), scopes.associateWith { scope ->
            Page(rows.getValue(scope).toList(), counts.getValue(scope))
        })
    }
}
