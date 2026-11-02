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

/** Uses the actual system role/service/host checks; never writes secure settings. */
internal object SearchAssistantAccess {
    const val REQUEST_ROLE = 3180
    data class State(val roleHeld: Boolean, val voiceActive: Boolean,
                     val hostStatus: String, val roleQueryFailed: Boolean) {
        val hostGranted get() = hostStatus == "available"
        val effectiveMode get() = SearchAccessPolicy.effectiveMode(voiceActive, hostGranted)
    }

    fun active(context: Context): Boolean = runCatching {
        VoiceInteractionService.isActiveService(context,
            ComponentName(context, SearchVoiceInteractionService::class.java))
    }.getOrDefault(false)

    fun inspect(context: Context): State {
        var roleFailed = false
        val roleHeld = if (Build.VERSION.SDK_INT >= 29) try {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        } catch (_: RuntimeException) { roleFailed = true; false } else false
        val voice = active(context)
        val host = if (Build.VERSION.SDK_INT < 25) "unsupported" else try {
            val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            when {
                launcher == null -> "service_unavailable"
                launcher.hasShortcutHostPermission() -> "available"
                else -> "host_permission_required"
            }
        } catch (_: IllegalStateException) { "user_locked" }
          catch (_: RuntimeException) { "query_failed" }
        return State(roleHeld, voice, host, roleFailed)
    }

    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 29) {
            val role = activity.getSystemService(RoleManager::class.java)
            if (role != null && role.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                !role.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                activity.startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT),
                    REQUEST_ROLE)
                return
            }
        }
        openSettings(activity)
    }

    fun openSettings(activity: Activity) {
        // The user still chooses the provider; returning is not proof of a grant.
        try { activity.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        catch (_: android.content.ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }
}
