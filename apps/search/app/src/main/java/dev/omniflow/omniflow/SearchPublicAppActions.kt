package dev.omniflow.omniflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.MediaStore

/** These Android contracts open a camera mode or an existing list without performing the action. */
internal object SearchPublicAppActions {
    data class Entry(val action: String, val packageName: String, val className: String,
                     val appLabel: String, val label: String)

    private val actions = mapOf(
        MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA to "拍照",
        MediaStore.INTENT_ACTION_VIDEO_CAMERA to "录像",
        AlarmClock.ACTION_SHOW_ALARMS to "查看闹钟"
    )

    @Suppress("DEPRECATION")
    private fun handlers(context: Context, action: String, owner: String? = null): List<Entry> {
        val label = actions[action] ?: return emptyList()
        val request = Intent(action).setPackage(owner)
        val pm = context.packageManager
        val resolved = pm.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved.mapNotNull { row ->
            val info = row.activityInfo ?: return@mapNotNull null
            if (!info.exported || !info.enabled || info.applicationInfo?.enabled != true ||
                info.packageName == context.packageName || (owner != null && owner != info.packageName) ||
                (!info.permission.isNullOrEmpty() && context.checkSelfPermission(info.permission) !=
                    PackageManager.PERMISSION_GRANTED)) return@mapNotNull null
            val appLabel = runCatching { info.applicationInfo.loadLabel(pm).toString() }.getOrNull()
                .orEmpty().filterNot(Char::isISOControl).trim().take(60).ifBlank { info.packageName }
            Entry(action, info.packageName, info.name, appLabel, label)
        }.distinctBy { it.packageName to it.className }
            .sortedWith(compareBy({ it.appLabel }, { it.packageName }, { it.className }))
    }

    fun discover(context: Context): List<Entry> = actions.keys.flatMap { handlers(context, it) }

    private fun target(entry: Entry) = Intent(entry.action).setClassName(entry.packageName, entry.className)

    private fun checkedIntent(context: Context, entry: Entry): Intent {
        val available = handlers(context, entry.action, entry.packageName).any { it.className == entry.className }
        require(available) { "应用已移除或不再公开此功能，请重新扫描" }
        return target(entry)
    }

    fun open(activity: Activity, entry: Entry) {
        activity.startActivity(checkedIntent(activity, entry))
    }

    fun isSaved(entry: Entry, picked: List<NativePickedShortcutStore.Entry>): Boolean {
        if (picked.none { it.owner == entry.packageName }) return false
        val uri = target(entry).toUri(Intent.URI_INTENT_SCHEME)
        return picked.any { it.owner == entry.packageName && it.intentUri == uri }
    }

    fun save(context: Context, entry: Entry) {
        val uri = NativePickedShortcutStore.capture(entry.packageName, checkedIntent(context, entry))
        val name = (entry.appLabel.take(60) + " · " + actions.getValue(entry.action)).take(80)
        NativePickedShortcutStore.add(context, NativePickedShortcutStore.Draft(name, entry.packageName, uri), name)
    }
}
