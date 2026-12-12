package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver

/**
 * System component state is never inferred from a ZIP file name alone.
 *
 * Only a successful registration + signed full re-verification may enable
 * predeclared Media/Home/Todo components. Installation and rollback use this same
 * gate; all entries fail closed when any component is missing.
 */
object ModuleSystemComponentSwitch {
    // An older in-flight verification cannot re-enable components after a
    // completed disable/uninstall. These locks never acquire Runtime's mutation
    // locks; loadSystemComponents only verifies and loads the registered entry.
    private val stateLocks = ModuleHostContractV1.moduleIds.associateWith { Any() }

    fun isActive(context: Context, moduleId: String): Boolean {
        val names = ModuleHostContractV1.systemComponentNames(moduleId)
        if (names.isEmpty() || Build.VERSION.SDK_INT < 28) return false
        return try {
            names.all { name ->
                declared(context, name)
                context.packageManager.getComponentEnabledSetting(component(context, name)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
        } catch (_: Exception) { false }
    }

    fun activateVerified(context: Context, moduleId: String): Boolean {
        val lock = stateLocks[moduleId] ?: return false
        return synchronized(lock) { activateLocked(context, moduleId) }
    }

    private fun activateLocked(context: Context, moduleId: String): Boolean {
        val names = ModuleHostContractV1.systemComponentNames(moduleId)
        if (names.isEmpty() || Build.VERSION.SDK_INT < 28 ||
            !ModuleBuildProfile.isCoreOnlyHost(context)) return false
        return try {
            // Reverification/reinstallation must not undo the user's choice.
            if (!ModulePreferences.isRequestedEnabled(context, moduleId)) {
                deactivate(context, moduleId)
                return true
            }
            val verified = ZipProbeRuntime.loadSystemComponents(context.applicationContext, moduleId)
            if (verified.keys != names || verified.any { (name, type) -> !acceptsType(name, type) }) {
                deactivate(context, moduleId)
                return false
            }
            // Preflight every declaration before enabling any of them.
            names.forEach { declared(context, it) }
            names.forEach { set(context, it, PackageManager.COMPONENT_ENABLED_STATE_ENABLED) }
            isActive(context, moduleId)
        } catch (_: Exception) {
            runCatching { deactivate(context, moduleId) }
            false
        } catch (_: LinkageError) {
            runCatching { deactivate(context, moduleId) }
            false
        } catch (_: AssertionError) {
            runCatching { deactivate(context, moduleId) }
            false
        }
    }

    fun deactivate(context: Context, moduleId: String) {
        val lock = stateLocks[moduleId] ?: return
        synchronized(lock) { deactivateLocked(context, moduleId) }
    }

    private fun deactivateLocked(context: Context, moduleId: String) {
        HomeModuleMutationGuard.requireAllowed(context, moduleId)
        var failure: Exception? = null
        for (name in ModuleHostContractV1.systemComponentNames(moduleId)) {
            try {
                declared(context, name)
                set(context, name, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
            } catch (_: PackageManager.NameNotFoundException) {
                // An absent declaration already cannot receive system work.
            } catch (error: Exception) { failure = error }
        }
        if (failure != null) throw IllegalStateException("MODULE_COMPONENT_STATE_FAILED", failure)
    }

    internal fun acceptsType(name: String, type: Class<*>): Boolean = when (
        ModuleHostContractV1.systemComponentKind(name)
    ) {
        ModuleHostContractV1.ComponentKind.ACTIVITY -> Activity::class.java.isAssignableFrom(type)
        ModuleHostContractV1.ComponentKind.SERVICE -> Service::class.java.isAssignableFrom(type)
        ModuleHostContractV1.ComponentKind.RECEIVER -> BroadcastReceiver::class.java.isAssignableFrom(type)
        null -> false
    }

    private fun component(context: Context, name: String) = ComponentName(context.packageName, name)

    @Suppress("DEPRECATION")
    private fun declared(context: Context, name: String) {
        val pm = context.packageManager
        val component = component(context, name)
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        when (ModuleHostContractV1.systemComponentKind(name)) {
            ModuleHostContractV1.ComponentKind.ACTIVITY -> pm.getActivityInfo(component, flags)
            ModuleHostContractV1.ComponentKind.SERVICE -> pm.getServiceInfo(component, flags)
            ModuleHostContractV1.ComponentKind.RECEIVER -> pm.getReceiverInfo(component, flags)
            null -> throw IllegalArgumentException("UNTRUSTED_COMPONENT")
        }
    }

    private fun set(context: Context, name: String, state: Int) =
        context.packageManager.setComponentEnabledSetting(component(context, name), state, PackageManager.DONT_KILL_APP)
}
