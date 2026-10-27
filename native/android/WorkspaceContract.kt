package dev.omniflow.omniflow

import java.util.UUID

/**
 * Only UI destinations, not a plugin loader or a side-effect command bus.
 * Pure Kotlin: no Activity, Flutter, WebView, database or network initialization.
 */
internal enum class WorkspaceDestination(val wireValue: String) {
    SETTINGS("settings"),
    SEARCH_CONFIG("search_config"),
    INFO_HUB("info_hub"),
    TODOS("todos"),
    ACTION_HUB("action_hub"),
    RETIRED_MAIL("mail"),
    UNSUPPORTED("unsupported");

    companion object {
        fun fromWire(value: String?): WorkspaceDestination = when (value) {
            null, "", "settings" -> SETTINGS // Existing MainActivity entry.
            "search_config" -> SEARCH_CONFIG
            "info_hub" -> INFO_HUB
            "todos" -> TODOS
            "action_hub" -> ACTION_HUB
            "mail" -> RETIRED_MAIL // Notice only. Never revive authentication.
            else -> UNSUPPORTED // Do not turn arbitrary values into a route.
        }
    }
}

internal data class WorkspaceLaunch(
    val requestId: String,
    val destination: WorkspaceDestination,
) {
    fun toWire(): Map<String, Any> = mapOf(
        "schemaVersion" to 1,
        "requestId" to requestId,
        "destination" to destination.wireValue,
    )
}

/**
 * A bounded, last-request-wins mailbox for navigation ONLY. It is not durable
 * storage and MUST NOT be reused for downloads, saves, sends or AI actions.
 * Native retains a launch until Flutter acknowledges that exact request.
 * A stale acknowledgement cannot erase a newer onNewIntent request.
 */
internal class WorkspaceLaunchMailbox(
    private val sessionId: String = UUID.randomUUID().toString(),
) {
    init {
        require(sessionId.length in 1..64 &&
            sessionId.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' })
    }

    private var revision = 0L
    private var pending: WorkspaceLaunch? = null

    @Synchronized
    fun offer(rawDestination: String?): WorkspaceLaunch {
        check(revision < Long.MAX_VALUE) { "Workspace navigation sequence exhausted" }
        revision += 1
        return WorkspaceLaunch(
            "$sessionId:$revision", WorkspaceDestination.fromWire(rawDestination),
        ).also { pending = it }
    }

    @Synchronized
    fun peek(): WorkspaceLaunch? = pending

    @Synchronized
    fun acknowledge(requestId: String): Boolean {
        if (pending?.requestId != requestId) return false
        pending = null
        return true
    }
}
