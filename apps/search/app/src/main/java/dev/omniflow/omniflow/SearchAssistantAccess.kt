package dev.omniflow.omniflow

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.provider.Settings
import android.service.voice.VoiceInteractionService

/** Requests a system role; never writes secure settings or assumes a grant on return. */
internal object SearchAssistantAccess {
    const val REQUEST_ROLE = 3180
    data class State(val roleHeld: Boolean, val voiceActive: Boolean,
                     val hostStatus: String, val roleQueryFailed: Boolean,
                     val voiceQueryFailed: Boolean = false) {
        val hostGranted get() = hostStatus == "available"
        val effectiveMode get() = SearchAccessPolicy.effectiveMode(voiceActive, hostGranted)
        val needsReselection get() = roleHeld && !roleQueryFailed && !voiceQueryFailed && !voiceActive
    }

    fun active(context: Context): Boolean = activeOrNull(context) == true

    fun activeOrNull(context: Context): Boolean? = try {
        VoiceInteractionService.isActiveService(context,
            ComponentName(context, SearchVoiceInteractionService::class.java))
    } catch (_: RuntimeException) { null }

    fun inspect(context: Context): State {
        var roleFailed = false
        val roleHeld = if (Build.VERSION.SDK_INT >= 29) try {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        } catch (_: RuntimeException) { roleFailed = true; false } else false
        val voice = activeOrNull(context)
        val host = if (Build.VERSION.SDK_INT < 25) "unsupported" else try {
            val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            when {
                launcher == null -> "service_unavailable"
                launcher.hasShortcutHostPermission() -> "available"
                else -> "host_permission_required"
            }
        } catch (_: IllegalStateException) { "user_locked" }
          catch (_: RuntimeException) { "query_failed" }
        return State(roleHeld, voice == true, host, roleFailed, voiceQueryFailed = voice == null)
    }

    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 29) {
            // OEM role controllers can fail even when the role is advertised as available.
            val launched = runCatching {
                val role = activity.getSystemService(RoleManager::class.java)
                if (role != null && role.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                    !role.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                    activity.startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT),
                        REQUEST_ROLE)
                    true
                } else false
            }.getOrDefault(false)
            if (launched) return
        }
        openSettings(activity)
    }

    /** Explicit recovery action: Android's settings remain responsible for the user's selection. */
    fun reselect(activity: Activity) = openSettings(activity)

    fun openSettings(activity: Activity) {
        // No resolveActivity preflight: a filtered query is not proof the system cannot open it.
        val actions = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        for (action in actions) {
            try { activity.startActivity(Intent(action)); return }
            catch (_: android.content.ActivityNotFoundException) { }
            catch (_: SecurityException) { }
        }
        throw IllegalStateException("系统未提供可用的助手设置入口，请手动打开系统默认应用设置")
    }
}
