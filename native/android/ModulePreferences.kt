package dev.omniflow.omniflow

import android.content.Context

/**
 * Module toggles are installation-local state; user business files are never
 * removed by disable/enable. Reading is restricted to explicit module access
 * or the user-opened Settings workspace (not the Router's first frame).
 */
internal object ModulePreferences {
    private const val FILE = "omniflow_modules_v1"
    private const val DISABLED = "disabled_module_ids"

    private fun current(context: Context): Set<String> =
        ModuleCatalog.sanitizedDisabled(
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getStringSet(DISABLED, emptySet()).orEmpty().toSet()
        )

    fun isEnabled(context: Context, id: String): Boolean =
        ModuleCatalog.isEnabled(id, current(context))

    /** Single authority for capability decisions in the current bundled build. */
    fun resolve(context: Context, capability: String): CapabilityResolution =
        ModuleCapabilityPolicy.resolve(
            capability, ModuleCapabilityPolicy.bundledModuleIds(), current(context)
        )

    fun list(context: Context): List<Map<String, Any>> {
        val disabled = current(context)
        return ModuleCatalog.modules.map { it.toWire(ModuleCatalog.isEnabled(it.id, disabled)) }
    }

    @Synchronized
    fun setEnabled(context: Context, id: String?, enabled: Boolean?): List<Map<String, Any>> {
        // Reject invalid IDs/states before touching persistent preferences.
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
