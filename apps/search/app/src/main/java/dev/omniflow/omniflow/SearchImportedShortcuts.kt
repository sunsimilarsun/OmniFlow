package dev.omniflow.omniflow

import android.content.Context

/** User-imported package-bound recipes. Importing or bookmarking is not target-screen verification. */
internal object SearchImportedShortcuts {
    const val SOURCE = "用户导入 · 未验证"

    /** Compare execution fields only. User names, IDs, aliases, icons, dock choices and order remain untouched. */
    fun sameTarget(rule: NativeRouteStore.Rule, entry: SearchImportedShortcutRegistry.Entry): Boolean {
        val target = SearchImportedShortcutRegistry.toRule(entry)
        return sameTarget(rule, target)
    }

    private fun sameTarget(rule: NativeRouteStore.Rule, target: NativeRouteStore.Rule): Boolean {
        return rule.mode == target.mode && rule.actionType == target.actionType &&
            rule.packageName == target.packageName && rule.targetClass == target.targetClass &&
            rule.urlTemplate == target.urlTemplate && rule.entryType == target.entryType &&
            rule.intentAction == target.intentAction && rule.queryKey == target.queryKey
    }

    fun matching(entry: SearchImportedShortcutRegistry.Entry, rules: List<NativeRouteStore.Rule>): List<NativeRouteStore.Rule> {
        val target = SearchImportedShortcutRegistry.toRule(entry)
        return rules.filter { sameTarget(it, target) }
    }

    private fun enabledMatch(entry: SearchImportedShortcutRegistry.Entry, rules: List<NativeRouteStore.Rule>): NativeRouteStore.Rule? {
        val matches = matching(entry, rules)
        require(matches.none { !it.enabled }) { "此功能已有停用的快捷入口，请到来源管理恢复；未重新添加或启用" }
        return matches.firstOrNull()
    }

    private fun requireAvailable(context: Context, entry: SearchImportedShortcutRegistry.Entry) {
        val probe = SearchEntryCatalog.probeFunction(context, SearchEntryCatalog.Entry(
            "imported:${entry.id}", entry.name, SOURCE, "", SearchEntryCatalog.Kind.APP_FUNCTION,
            entry.uri, entry.packageName))
        require(probe.testable) { probe.explanation }
    }

    data class Prepared(val route: NativeRouteStore.Resolved, val rules: List<NativeRouteStore.Rule>,
                        val imported: SearchImportedShortcutRegistry.Snapshot) {
        // Cached rules are published by the single authoritative store on load/save. No main-thread disk read.
        fun stillCurrent(): Boolean = NativeRouteStore.peekCached() == rules && SearchImportedShortcutRegistry.isCurrent(imported)
    }

    fun prepare(context: Context, entry: SearchImportedShortcutRegistry.Entry): Prepared {
        val imported = SearchImportedShortcutRegistry.requireCurrent(context, entry)
        val rules = NativeRouteStore.loadAll(context) // Corruption must not become an empty rule list.
        val rule = enabledMatch(entry, rules) ?: SearchImportedShortcutRegistry.toRule(entry)
        requireAvailable(context, entry)
        return Prepared(NativeRouteStore.resolve("", rule, listOf(rule), honorAlias = false), rules, imported)
    }

    fun save(context: Context, entry: SearchImportedShortcutRegistry.Entry, beforeCommit: () -> Unit) {
        SearchImportedShortcutRegistry.requireCurrent(context, entry)
        requireAvailable(context, entry)
        // Fixed registry -> route lock order. Replacement cannot slip between validation and the route commit.
        // The PackageManager probe stays outside both locks; beforeCommit only reads privacy and a session token.
        synchronized(SearchImportedShortcutRegistry) {
            val imported = SearchImportedShortcutRegistry.requireCurrent(context, entry)
            NativeRouteStore.update(context) { rules ->
                val existing = enabledMatch(entry, rules)
                val updated = if (existing != null) rules else rules + SearchImportedShortcutRegistry.toRule(entry)
                beforeCommit()
                require(SearchImportedShortcutRegistry.isCurrent(imported)) { "导入候选已改变，未添加旧入口" }
                updated
            }
        }
    }
}
