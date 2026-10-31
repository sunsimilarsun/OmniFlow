package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Discover only installed, exported activities voluntarily advertising
 * ACTION_CREATE_SHORTCUT. Unlike LauncherApps.getShortcuts(), this does not
 * require Search to become the system's default HOME app.
 */
internal object NativeShortcutPicker {
    data class Provider(val packageName: String, val className: String, val label: String)

    @Suppress("DEPRECATION")
    fun discover(context: Context): List<Provider> {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_CREATE_SHORTCUT), 0)
            .asSequence()
            .filter { row -> row.activityInfo?.exported == true &&
                row.activityInfo?.enabled == true &&
                row.activityInfo?.applicationInfo?.enabled == true &&
                row.activityInfo?.permission.let { it.isNullOrBlank() ||
                    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } &&
                row.activityInfo?.packageName != context.packageName }
            .mapNotNull { row ->
                val info = row.activityInfo ?: return@mapNotNull null
                val title = runCatching { row.loadLabel(pm)?.toString() }
                    .getOrNull()?.filterNot(Char::isISOControl)?.trim()?.takeIf(String::isNotBlank)
                    ?: info.packageName
                Provider(info.packageName, info.name, title.take(80))
            }
            .distinctBy { it.packageName to it.className }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }, { it.className }))
            .take(80).toList()
    }

    fun createIntent(provider: Provider): Intent {
        require(provider.packageName.isNotBlank() && provider.className.isNotBlank()) {
            "快捷方式创建入口已失效"
        }
        return Intent(Intent.ACTION_CREATE_SHORTCUT)
            .setClassName(provider.packageName, provider.className)
    }
}
