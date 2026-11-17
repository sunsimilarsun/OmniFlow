package dev.omniflow.omniflow

/** Management rows use the same icon identity as search results, without enabling execution. */
internal object SearchAppearanceTargets {
    fun item(row: SearchEntryPresentation.Row): NativeLocalSearch.Item = when {
        row.systemRef != null -> NativeLocalSearch.Item("shortcut", row.name, row.origin,
            packageName = row.systemRef.owner, shortcutId = row.systemRef.id)
        row.picked != null -> NativeLocalSearch.Item("picked_shortcut", row.name, row.origin,
            packageName = row.picked.owner, shortcutId = row.picked.id)
        row.staticRef != null -> NativeLocalSearch.Item("static_shortcut", row.name, row.origin,
            packageName = row.staticRef.owner, componentName = row.staticRef.launcher, routeRuleId = row.staticRef.key)
        else -> NativeLocalSearch.Item("configured_shortcut", row.name, row.origin,
            packageName = row.rule?.packageName, componentName = row.rule?.targetClass,
            routeRuleId = row.rule?.id).also { item -> row.rule?.let(item::bindConfiguredRoute) }
    }
}
