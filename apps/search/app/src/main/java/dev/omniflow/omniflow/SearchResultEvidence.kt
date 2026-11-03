package dev.omniflow.omniflow

/** Query-local fields from the SAME stable contact identity/title only; never persisted or mixed across requests. */
internal object SearchResultEvidence {
    fun <T> contacts(items: List<T>, kind: (T) -> String, identity: (T) -> String,
                     title: (T) -> String, subtitle: (T) -> String): Map<String, List<String>> {
        require(items.size <= 8192) { "候选结果过多，未进行无界合并" }
        val groups = items.filter { kind(it) == "contact" }.groupBy(identity)
        return groups.filterKeys { it.isNotBlank() }.mapNotNull { (key, rows) ->
            // A rename during lookup is uncertain; do not combine two observed revisions.
            if (rows.map { SearchQueryBatchPolicy.fold(title(it)) }.distinct().size != 1) null
            else key to rows.map(subtitle).filter { it.length <= 512 }.distinct().take(16)
        }.toMap()
    }
}
