package dev.omniflow.omniflow

/** Optional phonetic work may fail independently; it never reinstates a denied or empty source. */
internal object SearchLocalEnrichment {
    private val temporaryFailures = setOf("query_failed", "service_unavailable", "timeout")

    fun reconcile(first: NativeLocalSearch.JointResult?, enriched: NativeLocalSearch.JointResult): NativeLocalSearch.JointResult {
        if (first == null || !enriched.result.appsEnabled) return enriched
        val sources = listOf(
            Triple("app", "应用", enriched.result.appDiscoveryStatus),
            Triple("picked_shortcut", "创建器入口", enriched.result.pickedShortcutStatus),
            Triple("configured_shortcut", "自定义入口", enriched.result.configuredShortcutsStatus))
        val retained = sources.filter { (kind, _, status) ->
            status in temporaryFailures && first.result.items.any { it.kind == kind }
        }
        if (retained.isEmpty()) return enriched
        val kinds = retained.map { it.first }.toSet()
        // Reuse original Item instances: configured routes carry an additional bound identity.
        val items = enriched.result.items.filterNot { it.kind in kinds } + first.result.items.filter { it.kind in kinds }
        val verified = enriched.verifiedMatches.filterNot { it.kind in kinds }.toSet() +
            first.verifiedMatches.filter { it.kind in kinds }
        return enriched.copy(result = enriched.result.copy(items = items), verifiedMatches = verified,
            warnings = (enriched.warnings + first.warnings + retained.map { (_, label, _) ->
                "$label 拼音补充暂时失败，已保留先返回的结果"
            }).distinct())
    }
}
