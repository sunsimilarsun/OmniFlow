package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.role.RoleManager
import android.content.pm.PackageManager
import android.os.Build

/** Explicit management operations only; never run this query on Router startup.
 * A ZIP cannot replace Android's default HOME role transaction. Require the user
 * to select a working external launcher before changing executable Home state.
 */
object HomeModuleMutationGuard {
    class Blocked(val code: String, val explanation: String) : IllegalStateException(explanation)

    private fun unresolved() = Blocked("HOME_ROLE_UNRESOLVED",
        "无法确认可用的系统默认桌面，未更改 Home 模块。请先在系统设置中选择其他桌面，再重试。")

    fun rejection(context: Context, moduleId: String, allowFreshInstall: Boolean = false): Blocked? {
        if (moduleId != "home") return null
        if (Build.VERSION.SDK_INT < 28) return Blocked("ANDROID_API_UNSUPPORTED",
            "Home ZIP 需要 Android 9 或更新系统；未更改模块。")
        return try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= 29 &&
                context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true)
                return defaultActive()
            // First install cannot withdraw an active launcher. The caller must
            // prove there is no existing registration; also prove the fixed
            // component is currently disabled before skipping role resolution.
            if (allowFreshInstall) {
                val own = ComponentName(context.packageName, "dev.omniflow.omniflow.OmniHomeActivity")
                @Suppress("DEPRECATION")
                val info = pm.getActivityInfo(own, PackageManager.MATCH_DISABLED_COMPONENTS)
                if (!effectiveEnabled(pm.getComponentEnabledSetting(own), info.enabled)) return null
            }
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addCategory(Intent.CATEGORY_DEFAULT)
            // Public SDK APIs only. An unresolved system chooser is not an
            // actual HOME candidate and therefore cannot authorize mutation.
            @Suppress("DEPRECATION")
            val resolved = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
                ?: return unresolved()
            val selected = ComponentName(resolved.packageName, resolved.name)
            if (selected.packageName == context.packageName) return defaultActive()
            @Suppress("DEPRECATION")
            val candidates = pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY)
            if (candidates.none { it.activityInfo?.let { info ->
                    ComponentName(info.packageName, info.name) == selected } == true }) return unresolved()
            @Suppress("DEPRECATION")
            val info = pm.getActivityInfo(selected, PackageManager.MATCH_DISABLED_COMPONENTS)
            val app = info.applicationInfo ?: return unresolved()
            if (!info.exported || !effectiveEnabled(pm.getComponentEnabledSetting(selected), info.enabled) ||
                !effectiveEnabled(pm.getApplicationEnabledSetting(selected.packageName), app.enabled)) return unresolved()
            null
        } catch (_: Exception) { unresolved() }
    }

    fun requireAllowed(context: Context, moduleId: String) {
        rejection(context, moduleId)?.let { throw it }
    }

    private fun defaultActive() = Blocked("HOME_DEFAULT_ACTIVE",
        "OmniFlow 当前是系统默认桌面。请先在系统设置中选择其他桌面，再停用、卸载、更新或回退 Home；原模块保持不变。")

    private fun effectiveEnabled(setting: Int, declared: Boolean): Boolean = when (setting) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> declared
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }
}
