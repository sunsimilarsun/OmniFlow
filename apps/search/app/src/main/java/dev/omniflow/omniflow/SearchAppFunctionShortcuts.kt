package dev.omniflow.omniflow

import android.content.Context

/** Built-in, package-bound community recipes. Selection is not evidence of a successful target screen. */
internal object SearchAppFunctionShortcuts {
    const val SOURCE = "内置方案 · 未验证（社区）"

    fun entriesFor(owner: String): List<SearchEntryCatalog.Entry> =
        SearchEntryCatalog.appFunctions.filter { it.packageName == owner }

    fun requireCurrent(entry: SearchEntryCatalog.Entry) {
        require(entry in SearchEntryCatalog.appFunctions && entry.kind == SearchEntryCatalog.Kind.APP_FUNCTION &&
            entry.staticRef == null && entry.adapterId == null && entry.protocolEvidence == null &&
            entry.targetClass == null && entry.urlTemplate.isNotBlank() && "{query}" !in entry.urlTemplate) {
            "内置方案已改变，请重新打开此应用的快捷入口"
        }
    }

    /** Compare execution fields only. User names, IDs, aliases, icons, dock choices and order remain untouched. */
    fun sameTarget(rule: NativeRouteStore.Rule, entry: SearchEntryCatalog.Entry): Boolean {
        val target = SearchEntryCatalog.toRule(entry)
        return rule.mode == target.mode && rule.actionType == target.actionType &&
            rule.packageName == target.packageName && rule.targetClass == target.targetClass &&
            rule.urlTemplate == target.urlTemplate && rule.entryType == target.entryType &&
            rule.intentAction == target.intentAction && rule.queryKey == target.queryKey
    }

    fun matching(entry: SearchEntryCatalog.Entry, rules: List<NativeRouteStore.Rule>) =
        rules.filter { sameTarget(it, entry) }

    private fun enabledMatch(entry: SearchEntryCatalog.Entry, rules: List<NativeRouteStore.Rule>): NativeRouteStore.Rule? {
        val matches = matching(entry, rules)
        require(matches.none { !it.enabled }) { "此功能已有停用的快捷入口，请到来源管理恢复；未重新添加或启用" }
        return matches.firstOrNull()
    }

    private fun requireAvailable(context: Context, entry: SearchEntryCatalog.Entry) {
        val probe = SearchEntryCatalog.probeFunction(context, entry)
        require(probe.testable) { probe.explanation }
    }

    data class Prepared(val route: NativeRouteStore.Resolved, val rules: List<NativeRouteStore.Rule>) {
        // Cached rules are published by the single authoritative store on load/save. No main-thread disk read.
        fun stillCurrent(): Boolean = NativeRouteStore.peekCached() == rules
    }

    fun prepare(context: Context, entry: SearchEntryCatalog.Entry): Prepared {
        requireCurrent(entry)
        val rules = NativeRouteStore.loadAll(context) // Corruption must not become an empty rule list.
        val rule = enabledMatch(entry, rules) ?: SearchEntryCatalog.toRule(entry)
        requireAvailable(context, entry)
        return Prepared(NativeRouteStore.resolve("", rule, listOf(rule), honorAlias = false), rules)
    }

    fun save(context: Context, entry: SearchEntryCatalog.Entry, beforeCommit: () -> Unit) {
        requireCurrent(entry)
        requireAvailable(context, entry)
        NativeRouteStore.update(context) { rules ->
            val existing = enabledMatch(entry, rules)
            val updated = if (existing != null) rules else rules + SearchEntryCatalog.toRule(entry)
            beforeCommit()
            updated
        }
    }
}
