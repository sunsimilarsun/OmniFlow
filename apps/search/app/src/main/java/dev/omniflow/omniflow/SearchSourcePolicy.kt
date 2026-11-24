package dev.omniflow.omniflow

/**
 * Search v0.21: the floating dock is a collection of direct-search actions,
 * not a selector. One-click shortcuts remain searchable results/settings entries.
 * Pure policy for JVM tests; independent of Android UI and the old Core.
 */
internal object SearchSourcePolicy {
    /** Advanced actions are explicit shortcuts, including templates that prompt at invocation. */
    fun isConfiguredShortcut(actionType: String, entryType: String = ""): Boolean =
        actionType in setOf("activity", "deepLink", "intent", "shell") ||
            actionType == "app_search" && entryType in setOf("open_only", "search_page")

    fun acceptsQuery(actionType: String, entryType: String = ""): Boolean =
        actionType == "url" || (actionType == "app_search" &&
            entryType in setOf("public_intent", "public_deeplink",
                "public_activity", "public_web"))

    fun showInDock(actionType: String, entryType: String, enabled: Boolean,
                   showInDock: Boolean): Boolean =
        enabled && showInDock && acceptsQuery(actionType, entryType)

    data class Entry(val id: String, val actionType: String, val entryType: String,
                     val enabled: Boolean)

    /**
     * An explicitly configured invalid/disabled default is not silently replaced.
     * With no configured default, the first enabled search action is a safe initial choice.
     */
    fun defaultId(configuredId: String?, entries: List<Entry>): String? {
        if (configuredId != null)
            return entries.firstOrNull {
                it.id == configuredId && it.enabled && acceptsQuery(it.actionType, it.entryType)
            }?.id
        return entries.firstOrNull {
            it.enabled && acceptsQuery(it.actionType, it.entryType)
        }?.id
    }
}
