package dev.omniflow.omniflow

import java.util.UUID

/**
 * Only UI destinations, not a plugin loader or a side-effect command bus.
 * Pure Kotlin: no Activity, Flutter, WebView, database or network initialization.
 */
/**
 * Stable Core-owned Intent extras. Optional Todo reuses these exact legacy
 * wire values; Core never depends on its scheduler implementation.
 */
internal object WorkspaceIntentContracts {
    const val TODO_ITEM = "dev.omniflow.todos.ITEM_ID"
}

internal enum class WorkspaceDestination(val wireValue: String) {
    SETTINGS("settings"),
    SEARCH_CONFIG("search_config"),
    INFO_HUB("info_hub"),
    TODOS("todos"),
    ACTION_HUB("action_hub"),
    AI_HANDOFF("ai_handoff"),
    UNSUPPORTED("unsupported");

    companion object {
        fun fromWire(value: String?): WorkspaceDestination = when (value) {
            null, "", "settings" -> SETTINGS // Existing MainActivity entry.
            "search_config" -> SEARCH_CONFIG
            "info_hub" -> INFO_HUB
            "todos" -> TODOS
            "action_hub" -> ACTION_HUB
            "ai_handoff" -> AI_HANDOFF
            // Retired domains are unknown routes, not modules or tombstone UI.
            else -> UNSUPPORTED // Do not turn arbitrary values into a route.
        }
    }
}

internal data class WorkspaceLaunch(
    val requestId: String,
    val destination: WorkspaceDestination,
    val aiInput: String? = null,
    val todoItemId: String? = null,
    val aiRequestId: String? = null,
    val aiAutoSendAllowed: Boolean = false,
) {
    fun toWire(): Map<String, Any> = buildMap {
        put("schemaVersion", 1)
        put("requestId", requestId)
        put("destination", destination.wireValue)
        if (aiInput != null) put("aiInput", aiInput)
        if (todoItemId != null) put("todoItemId", todoItemId)
        if (aiRequestId != null) {
            put("aiRequestId", aiRequestId)
            put("aiAutoSendAllowed", aiAutoSendAllowed)
        }
    }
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
    private val uuid = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    )

    @Synchronized
    fun offer(rawDestination: String?, aiInput: String? = null,
              todoItemId: String? = null,
              aiRequestId: String? = null, aiAutoSendAllowed: Boolean = false): WorkspaceLaunch {
        check(revision < Long.MAX_VALUE) { "Workspace navigation sequence exhausted" }
        revision += 1
        val dest = WorkspaceDestination.fromWire(rawDestination)
        val verifiedTodo = todoItemId?.takeIf { uuid.matches(it) }
        // Only an explicitly requested AI workspace may carry text. It is never
        // a command, network instruction, approval, or source of ambient input.
        val validatedText = aiInput?.takeIf {
            it.isNotBlank() && it.length <= 16_000 && !it.contains('\u0000')
        }
        val destination = when {
            aiRequestId != null && (dest != WorkspaceDestination.AI_HANDOFF ||
                !Regex("router-ai-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(aiRequestId)) ->
                WorkspaceDestination.UNSUPPORTED
            aiAutoSendAllowed && (aiRequestId == null || validatedText == null) ->
                WorkspaceDestination.UNSUPPORTED
            todoItemId != null && (dest != WorkspaceDestination.TODOS || verifiedTodo == null) ->
                WorkspaceDestination.UNSUPPORTED
            aiInput != null && (dest != WorkspaceDestination.AI_HANDOFF ||
                validatedText == null) -> WorkspaceDestination.UNSUPPORTED
            else -> dest
        }
        return WorkspaceLaunch(
            requestId = "$sessionId:$revision",
            destination = destination,
            aiInput = if (destination == WorkspaceDestination.AI_HANDOFF) validatedText else null,
            todoItemId = if (destination == WorkspaceDestination.TODOS) verifiedTodo else null,
            aiRequestId = if (destination == WorkspaceDestination.AI_HANDOFF) aiRequestId else null,
            aiAutoSendAllowed = destination == WorkspaceDestination.AI_HANDOFF && aiAutoSendAllowed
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
