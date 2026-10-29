package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * System component state is never inferred from a ZIP file name alone.
 *
 * Only a successful registration + signed full re-verification may enable
 * predeclared Media/Home components. Installation and rollback use this same
 * gate; all entries fail closed when any component is missing.
 */
object ModuleSystemComponentSwitch {
    fun isActive(context: Context, moduleId: String): Boolean {
        val names = ModuleHostContractV1.systemComponentNames(moduleId)
        if (names.isEmpty() || Build.VERSION.SDK_INT < 28) return false
        val pm = context.packageManager
        return names.all { name ->
            pm.getComponentEnabledSetting(ComponentName(context.packageName, name)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
    }

    fun activateVerified(context: Context, moduleId: String): Boolean {
        val names = ModuleHostContractV1.systemComponentNames(moduleId)
        if (names.isEmpty() || Build.VERSION.SDK_INT < 28) return false
        // Must be registered and verified; do not call from Core startup.
        if (ZipProbeRuntime.registeredVersion(context, moduleId) == null) return false
        val app = context.applicationContext
        return try {
            if (!ZipProbeRuntime.verifiedSystemHostReady(app, moduleId)) {
                setAll(context, names, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
                return false
            }
            for (name in names) ZipProbeRuntime.loadSystemComponent(app, name)
            setAll(context, names, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            isActive(context, moduleId)
        } catch (_: Exception) {
            runCatching { setAll(context, names, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
            false
        } catch (_: LinkageError) {
            runCatching { setAll(context, names, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
            false
        }
    }

    fun deactivate(context: Context, moduleId: String) {
        val names = ModuleHostContractV1.systemComponentNames(moduleId)
        if (names.isEmpty()) return
        setAll(context, names, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }

    private fun setAll(context: Context, names: Set<String>, state: Int) {
        val pm = context.packageManager
        for (name in names) {
            val component = ComponentName(context.packageName, name)
            @Suppress("DEPRECATION")
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS
            when {
                name.endsWith("Activity") -> pm.getActivityInfo(component, flags)
                name.endsWith("Receiver") -> pm.getReceiverInfo(component, flags)
                else -> pm.getServiceInfo(component, flags)
            }
            pm.setComponentEnabledSetting(
                component, state, PackageManager.DONT_KILL_APP
            )
        }
    }
}
