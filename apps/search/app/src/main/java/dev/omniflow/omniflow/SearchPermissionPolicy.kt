package dev.omniflow.omniflow

/** Permission decisions use a fresh platform grant check, never a saved success flag. */
internal object SearchPermissionPolicy {
    enum class Action { ENABLE, REQUEST, OPEN_SETTINGS }

    fun action(granted: Boolean, requestedBefore: Boolean, showRationale: Boolean): Action = when {
        granted -> Action.ENABLE
        requestedBefore && !showRationale -> Action.OPEN_SETTINGS
        else -> Action.REQUEST
    }

    fun dataKey(value: String?): String? = value?.takeIf { it == "contacts" || it == "calendar" }
}

/** An explicit button action is consumed before launching another Activity or starting su.
 * Restored Activities must never replay that action, even if Android restores the original Intent.
 */
internal class SearchAuthorizationRequest(action: String?, restored: Boolean = false) {
    private var pending = if (restored) null else action?.takeIf { it == "assistant" || it == "root" }

    fun consume(): String? = pending.also { pending = null }
}
