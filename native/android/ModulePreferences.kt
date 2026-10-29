package dev.omniflow.omniflow

import android.content.Context

/**
 * Module toggles are installation-local state; user business files are never
 * removed by disable/enable. Reading is restricted to explicit module access
 * or the user-opened Settings workspace (not the Router's first frame).
 */
object ModulePreferences {
    private const val FILE = "omniflow_modules_v1"
    private const val DISABLED = "disabled_module_ids"

    private fun current(context: Context): Set<String> =
        ModuleCatalog.sanitizedDisabled(
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getStringSet(DISABLED, emptySet()).orEmpty().toSet()
        )

    fun isEnabled(context: Context, id: String): Boolean =
        id in ModuleBuildProfile.installedIds(context) &&
            ModuleCatalog.isEnabled(id, current(context))

    fun list(context: Context): List<Map<String, Any>> {
        ModuleBuildProfile.invalidate() // user-visible discovery after a split install
        val disabled = current(context)
        val installed = ModuleBuildProfile.installedIds(context)
        val builtIn = ModuleBuildProfile.builtInIds(context)
        return ModuleCatalog.modules.map {
            val present = it.id in installed
            it.toWire(present && ModuleCatalog.isEnabled(it.id, disabled), present,
                if (!present) "not_installed" else if (it.id in builtIn) "built_in"
                else "dynamic_split")
        }
    }

    /** Report signed-package membership, never a speculative install state. */
    fun capabilities(context: Context): List<Map<String, Any?>> {
        ModuleBuildProfile.invalidate() // refresh PackageManager splitNames
        return ModuleCapabilityProtocolV1.discover(
            ModuleBuildProfile.installedIds(context), current(context))
    }

    fun resolveCapability(
        context: Context, capabilityId: String, interfaceVersion: Int
    ): ModuleCapabilityProtocolV1.Discovery {
        ModuleBuildProfile.invalidate()
        return ModuleCapabilityProtocolV1.resolve(
            capabilityId, ModuleBuildProfile.installedIds(context),
            current(context), interfaceVersion)
    }

    @Synchronized
    fun setEnabled(context: Context, id: String?, enabled: Boolean?): List<Map<String, Any>> {
        // Reject invalid IDs/states before touching persistent preferences.
        if (id !in ModuleBuildProfile.installedIds(context)) {
            throw IllegalArgumentException("MODULE_NOT_INSTALLED")
        }
        val original = current(context)
        val updated = ModuleCatalog.change(original, id, enabled)
        if (updated != original) {
            val saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putStringSet(DISABLED, updated).commit()
            if (!saved) throw IllegalStateException("MODULE_STATE_NOT_SAVED")
        }
        return list(context)
    }
}
