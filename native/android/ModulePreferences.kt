package dev.omniflow.omniflow

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Module toggles are installation-local state; user business files are never
 * removed by disable/enable. Reading is restricted to explicit module access
 * or the user-opened Settings workspace (not the Router's first frame).
 */
object ModulePreferences {
    private const val FILE = "omniflow_modules_v1"
    private const val DISABLED = "disabled_module_ids"
    private val observers = CopyOnWriteArraySet<(String) -> Unit>()

    private fun switchableIds(context: Context): Set<String> =
        if (ModuleBuildProfile.isCoreOnlyHost(context)) ModuleHostContractV1.moduleIds
        else ModuleCatalog.builtInSwitchableIds

    private fun current(context: Context, switchable: Set<String> = switchableIds(context)): Set<String> =
        ModuleCatalog.sanitizedDisabled(
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .getStringSet(DISABLED, emptySet()).orEmpty().toSet(), switchable
        )

    /** User preference only; activation must not recursively query component state. */
    fun isRequestedEnabled(context: Context, id: String): Boolean {
        val switchable = switchableIds(context)
        return ModuleCatalog.isEnabled(id, current(context, switchable), switchable)
    }

    fun isEnabled(context: Context, id: String): Boolean =
        ModuleBuildProfile.isInstalled(context, id) &&
            isRequestedEnabled(context, id) &&
            (!ModuleBuildProfile.isCoreOnlyHost(context) ||
             !ModuleHostContractV1.needsSpecialSystemHost(id) ||
             ModuleSystemComponentSwitch.isActive(context, id))

    fun observe(observer: (String) -> Unit) { observers.add(observer) }
    fun removeObserver(observer: (String) -> Unit) { observers.remove(observer) }

    private fun notifyChanged(id: String) {
        for (observer in observers) runCatching { observer(id) }
    }

    /** Runtime calls this after registration/recovery; it never changes user preferences. */
    fun notifyAvailabilityChanged(id: String) {
        if (ModuleCatalog.find(id) != null) notifyChanged(id)
    }

    fun list(context: Context): List<Map<String, Any>> {
        val coreOnly = ModuleBuildProfile.isCoreOnlyHost(context)
        val switchable = switchableIds(context)
        val disabled = current(context, switchable)
        val installed = ModuleBuildProfile.installedIds(context)
        val builtIn = ModuleBuildProfile.builtInIds(context)
        return ModuleCatalog.modules.map {
            val present = it.id in installed
            val enabled = present && ModuleCatalog.isEnabled(it.id, disabled, switchable) &&
                (!coreOnly || !ModuleHostContractV1.needsSpecialSystemHost(it.id) ||
                 ModuleSystemComponentSwitch.isActive(context, it.id))
            it.toWire(enabled, present,
                if (!present) "not_installed" else if (it.id in builtIn) "built_in"
                else "signed_zip", present && it.id in switchable)
        }
    }

    /** Report signed-package membership, never a speculative install state. */
    fun capabilities(context: Context): List<Map<String, Any?>> {
        val installed = ModuleBuildProfile.installedIds(context)
        val disabled = current(context)
        val notReady = inactiveSystemHosts(context, installed)
        return (ModuleCapabilityProtocolV1.coreCapabilities + ModuleCatalog.modules.flatMap { it.capabilities })
            .sorted().map { capability ->
                readiness(ModuleCapabilityProtocolV1.resolve(capability, installed, disabled), notReady).toWire()
            }
    }

    fun resolveCapability(
        context: Context, capabilityId: String, interfaceVersion: Int
    ): ModuleCapabilityProtocolV1.Discovery {
        val installed = ModuleBuildProfile.installedIds(context)
        return readiness(ModuleCapabilityProtocolV1.resolve(
            capabilityId, installed, current(context), interfaceVersion), inactiveSystemHosts(context, installed))
    }

    private fun inactiveSystemHosts(context: Context, installed: Set<String>): Set<String> =
        if (!ModuleBuildProfile.isCoreOnlyHost(context)) emptySet()
        else installed.filterTo(linkedSetOf()) {
            ModuleHostContractV1.needsSpecialSystemHost(it) && !ModuleSystemComponentSwitch.isActive(context, it)
        }

    private fun readiness(value: ModuleCapabilityProtocolV1.Discovery, notReady: Set<String>) =
        if (value.available && value.moduleId in notReady)
            value.copy(code = ModuleCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE)
        else value

    @Synchronized
    fun setEnabled(context: Context, id: String?, enabled: Boolean?): List<Map<String, Any>> {
        // Reject invalid IDs/states before touching persistent preferences.
        val switchable = switchableIds(context)
        val original = current(context)
        val updated = ModuleCatalog.change(original, id, enabled, switchable)
        if (id == null || !ModuleBuildProfile.isInstalled(context, id)) {
            throw IllegalArgumentException("MODULE_NOT_INSTALLED")
        }
        val moduleId = id
        val special = ModuleBuildProfile.isCoreOnlyHost(context) &&
            ModuleHostContractV1.needsSpecialSystemHost(moduleId)
        // Check before any preference write, including activation failure paths.
        // A currently default HOME must retain both its toggle and code identity.
        if (special) HomeModuleMutationGuard.requireAllowed(context, moduleId)
        // Role selection may change between the preflight and component update.
        // Finish Home deactivation before persisting a disabled preference.
        val homeDeactivated = special && moduleId == "home" && enabled == false
        if (homeDeactivated) ModuleSystemComponentSwitch.deactivate(context, moduleId)
        var saved = true
        if (updated != original) {
            saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putStringSet(DISABLED, updated).commit()
        }
        // A failed commit can still change the in-memory preference. Revoke
        // execution first; never claim that already-running work was undone.
        if (enabled == false || !saved) {
            if (!saved && enabled == true) {
                context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                    .putStringSet(DISABLED, original + moduleId).commit()
            }
            try { if (special && !homeDeactivated) ModuleSystemComponentSwitch.deactivate(context, moduleId) }
            finally { notifyChanged(moduleId) }
            if (!saved) throw IllegalStateException("MODULE_STATE_NOT_SAVED")
        } else if (special && !ModuleSystemComponentSwitch.activateVerified(context, moduleId)) {
            context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putStringSet(DISABLED, updated + moduleId).commit()
            runCatching { ModuleSystemComponentSwitch.deactivate(context, moduleId) }
            notifyChanged(moduleId)
            throw IllegalStateException("MODULE_HOST_NOT_READY")
        } else notifyChanged(moduleId)
        return list(context)
    }
}
