package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * User-initiated local search only. No persistent index, no telemetry, no
 * background scan, no READ_* permission requests until the user taps Enable.
 */
class SystemSearchBridge(private val activity: Activity) {
    private val requestCode = 3047
    private var pending: MethodChannel.Result? = null

    fun handle(call: MethodCall, result: MethodChannel.Result): Boolean {
        when (call.method) {
            "searchLocalContent" -> {
                val query = (call.argument<String>("query") ?: "").trim().take(120)
                if (query.isEmpty()) {
                    result.success(mapOf("items" to emptyList<Any>(),
                        "contactsGranted" to granted(Manifest.permission.READ_CONTACTS),
                        "calendarGranted" to granted(Manifest.permission.READ_CALENDAR)))
                } else {
                    try {
                        result.success(search(query))
                    } catch (e: Exception) {
                        result.error("LOCAL_SEARCH_FAILED", e.message ?: "本机搜索失败", null)
                    }
                }
                return true
            }
            "requestLocalPermission" -> {
                val kind = call.argument<String>("kind")
                val permission = when (kind) {
                    "contact" -> Manifest.permission.READ_CONTACTS
                    "calendar" -> Manifest.permission.READ_CALENDAR
                    else -> {
                        result.error("INVALID_PERMISSION", "仅支持联系人和日历授权", null)
                        return true
                    }
                }
                if (granted(permission)) {
                    result.success(true)
                } else if (pending != null) {
                    result.error("REQUEST_PENDING", "已有授权请求等待处理", null)
                } else {
                    pending = result
                    activity.requestPermissions(arrayOf(permission), requestCode)
                }
                return true
            }
            "openLocalResult" -> {
                val kind = call.argument<String>("kind")
                val id = call.argument<Number>("id")?.toLong()
                val pkg = call.argument<String>("packageName")
                try {
                    val intent = when (kind) {
                        "app" -> {
                            if (pkg.isNullOrBlank() || !isLaunchable(pkg)) {
                                result.error("NO_HANDLER", "应用不可用或已卸载", null)
                                return true
                            }
                            activity.packageManager.getLaunchIntentForPackage(pkg)
                                ?: throw IllegalArgumentException("应用没有可用启动入口")
                        }
                        "contact" -> {
                            if (!granted(Manifest.permission.READ_CONTACTS) ||
                                id == null || id <= 0) {
                                result.error("PERMISSION_REQUIRED", "请先授权联系人访问", null)
                                return true
                            }
                            Intent(Intent.ACTION_VIEW,
                                ContentUris.withAppendedId(
                                    ContactsContract.Contacts.CONTENT_URI, id))
                        }
                        "calendar" -> {
                            if (!granted(Manifest.permission.READ_CALENDAR) ||
                                id == null || id <= 0) {
                                result.error("PERMISSION_REQUIRED", "请先授权日历访问", null)
                                return true
                            }
                            Intent(Intent.ACTION_VIEW,
                                ContentUris.withAppendedId(
                                    CalendarContract.Events.CONTENT_URI, id))
                        }
                        else -> {
                            result.error("INVALID_RESULT", "不支持的搜索结果类型", null)
                            return true
                        }
                    }
                    activity.startActivity(intent)
                    result.success(null)
                } catch (e: SecurityException) {
                    result.error("SECURITY", "系统拒绝打开此项目", null)
                } catch (e: Exception) {
                    result.error("NO_HANDLER", e.message ?: "无法打开此项目", null)
                }
                return true
            }
        }
        return false
    }

    fun onPermissionsResult(code: Int, permissions: Array<out String>,
                            grants: IntArray): Boolean {
        if (code != requestCode) return false
        val callback = pending
        pending = null
        callback?.success(grants.isNotEmpty() && grants[0] == PackageManager.PERMISSION_GRANTED)
        return true
    }

    private fun granted(permission: String) =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun launchableApps(): Map<String, String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            activity.packageManager.queryIntentActivities(
                launcher, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.queryIntentActivities(launcher, 0)
        }
        val unique = linkedMapOf<String, String>()
        for (entry in matches) {
            val pkg = entry.activityInfo?.packageName ?: continue
            if (pkg == activity.packageName) continue
            val label = entry.loadLabel(activity.packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: pkg
            unique.putIfAbsent(pkg, label)
        }
        return unique
    }

    private fun isLaunchable(pkg: String): Boolean = launchableApps().containsKey(pkg)

    private fun search(term: String): Map<String, Any> {
        val found = mutableListOf<Map<String, Any>>()
        val lower = term.lowercase()
        val apps = launchableApps().entries
            .filter { it.value.lowercase().contains(lower) || it.key.lowercase().contains(lower) }
            .sortedBy { it.value.lowercase() }.take(12)
        for ((pkg, label) in apps) {
            found.add(mapOf("kind" to "app", "title" to label,
                "subtitle" to "应用", "packageName" to pkg))
        }

        val contactsAllowed = granted(Manifest.permission.READ_CONTACTS)
        if (contactsAllowed) {
            val columns = arrayOf(ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val where = "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?"
            activity.contentResolver.query(ContactsContract.Contacts.CONTENT_URI,
                columns, where, arrayOf("%$term%"),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val nameCol = cursor.getColumnIndexOrThrow(
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                var count = 0
                while (cursor.moveToNext() && count < 8) {
                    val title = cursor.getString(nameCol) ?: continue
                    found.add(mapOf("kind" to "contact", "title" to title,
                        "subtitle" to "联系人", "id" to cursor.getLong(idCol)))
                    count++
                }
            }
        }

        val calendarAllowed = granted(Manifest.permission.READ_CALENDAR)
        if (calendarAllowed) {
            val columns = arrayOf(CalendarContract.Events._ID,
                CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART)
            val where = "${CalendarContract.Events.TITLE} LIKE ? AND " +
                "${CalendarContract.Events.DELETED} = 0"
            activity.contentResolver.query(CalendarContract.Events.CONTENT_URI,
                columns, where, arrayOf("%$term%"),
                "${CalendarContract.Events.DTSTART} DESC")?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(CalendarContract.Events._ID)
                val titleCol = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                val startCol = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
                var count = 0
                while (cursor.moveToNext() && count < 8) {
                    val title = cursor.getString(titleCol) ?: continue
                    found.add(mapOf("kind" to "calendar", "title" to title,
                        "subtitle" to "日历事件", "id" to cursor.getLong(idCol),
                        "startMillis" to cursor.getLong(startCol)))
                    count++
                }
            }
        }
        return mapOf("items" to found,
            "contactsGranted" to contactsAllowed,
            "calendarGranted" to calendarAllowed)
    }
}
