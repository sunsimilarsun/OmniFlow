package dev.omniflow.omniflow

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Core-only contract implemented by a trusted, compile-time feature module.
 * A feature owns its MethodCall handling and storage; Core owns only the
 * channel name, first-call routing, lifecycle and deterministic error states.
 */
interface WorkspaceFeatureBridge {
    fun dispatch(call: MethodCall, result: MethodChannel.Result)
    fun close()
    fun onPermissionResult(requestCode: Int) {}
}

/**
 * Allowlisted native providers. These are class-name strings, never runtime
 * downloaded class names or arbitrary reflection from user-controlled input.
 * A null channelName means methods reside on Core's router channel.
 */
internal data class WorkspaceFeatureSpec(
    val moduleId: String,
    val className: String,
    val channelName: String?,
    val activityConstructor: Boolean = false,
    val genericActivityConstructor: Boolean = false
)

internal object WorkspaceFeatureContracts {
    const val ROUTER_CHANNEL = "dev.omniflow/router"
    val specs = listOf(
        WorkspaceFeatureSpec("notes",
            "dev.omniflow.omniflow.content.DocumentsWorkspaceBridge",
            "dev.omniflow/documents.v1"),
        WorkspaceFeatureSpec("todo",
            "dev.omniflow.omniflow.TodoBridge",
            "dev.omniflow/todos.v1", activityConstructor = true),
        WorkspaceFeatureSpec("actions",
            "dev.omniflow.omniflow.ActionBridge",
            "dev.omniflow/actions.v1", activityConstructor = true),
        WorkspaceFeatureSpec("ai",
            "dev.omniflow.omniflow.RouterAiDraftBridge",
            "dev.omniflow/router_ai_drafts.v1"),
        WorkspaceFeatureSpec("media",
            "dev.omniflow.omniflow.MediaWorkspaceBridge",
            null, activityConstructor = true, genericActivityConstructor = true)
    )
    private val byId = specs.associateBy { it.moduleId }
    private val byChannel = specs.filter { it.channelName != null }
        .associateBy { it.channelName!! }

    init {
        check(specs.map { it.moduleId }.distinct().size == specs.size)
        check(byChannel.size == specs.count { it.channelName != null })
    }

    fun forModule(id: String): WorkspaceFeatureSpec? = byId[id]
    fun forChannel(channel: String): WorkspaceFeatureSpec? = byChannel[channel]
}
