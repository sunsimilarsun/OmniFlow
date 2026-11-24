package dev.omniflow.omniflow

/** Presentation identity only. This never grants permission or performs discovery/IO. */
internal object SearchIconTarget {
    fun key(item: NativeLocalSearch.Item): String? = when (item.kind) {
        "app" -> item.packageName?.let { "app:$it" }
        "configured_shortcut" -> item.routeRuleId?.let(SearchProductPolicy::routeKey)
        "picked_shortcut" -> item.shortcutId?.let(SearchProductPolicy::pickedKey)
        "static_shortcut" -> item.routeRuleId?.let(SearchProductPolicy::staticKey)
        "shortcut" -> if (item.packageName != null && item.shortcutId != null)
            "system:" + item.packageName + "/" + item.shortcutId else null
        else -> null
    }

    fun validOverrideKey(key: String): Boolean {
        if (key.length !in 1..1600 || key.any(Char::isISOControl)) return false
        val id = key.substringAfter(':', "")
        return when {
            key.startsWith("app:") -> SourceIconSpec.validPackage(id)
            key.startsWith("picked:") -> id.isNotBlank() && id.length <= 200
            key.startsWith("quick:") -> SearchQuickActionStore.validId(id)
            key.startsWith("static:") -> id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' }
            key.startsWith("system:") -> '/' in id && SourceIconSpec.validPackage(id.substringBefore('/')) &&
                id.substringAfter('/').length in 1..1024
            else -> false // Rules and controls have existing, single authoritative stores.
        }
    }

    fun fallback(rule: NativeRouteStore.Rule): String =
        rule.packageName?.let { "app:$it" } ?: if (rule.iconKey != "globe") rule.iconKey
        else when (rule.id.lowercase(java.util.Locale.ROOT)) {
            "google" -> "google"
            "bing" -> "bing"
            "bilibili" -> "bilibili"
            "zhihu" -> "zhihu"
            else -> rule.iconKey
        }

    fun fallback(item: NativeLocalSearch.Item): String? =
        item.configuredRule?.let(::fallback) ?: item.packageName?.let { "app:$it" }

    fun resolve(targetKey: String?, prefs: SearchUiPreferences, overrides: Map<String, String>,
                fallback: String?, buttons: Map<String, String> = emptyMap()): String? = when {
        targetKey == null -> fallback
        targetKey.startsWith("rule:") -> prefs.sourceIcons[targetKey.removePrefix("rule:")] ?: fallback
        targetKey in SearchButtonIconPolicy.targets -> buttons[targetKey] ?: fallback
        else -> overrides[targetKey] ?: fallback
    }
}
