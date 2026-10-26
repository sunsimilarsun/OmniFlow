package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.ContactsContract

/**
 * Local search for the one native Router UI.
 *
 * Only runs after text input, on a worker thread. It never silently requests
 * permissions, indexes personal data, calls Flutter, or initializes WebView.
 * The existing Flutter settings page explicitly requests optional permissions.
 */
internal object NativeLocalSearch {
    data class Item(
        val kind: String,
        val title: String,
        val subtitle: String,
        val packageName: String? = null,
        val id: Long? = null
    )

    data class Result(
        val items: List<Item>,
        val contactsGranted: Boolean,
        val calendarGranted: Boolean
    )

    /** Do not scan contacts, calendars or launcher apps for long text and URLs. */
    fun shouldSearchLocal(input: String): Boolean {
        val text = input.trim()
        if (text.isEmpty() || text.length > 80) return false
        val lower = text.lowercase()
        if ("://" in lower || lower.startsWith("www.") ||
            lower.startsWith("mailto:") || lower.startsWith("tel:")) return false
        if (!text.any(Char::isWhitespace) && ('/' in text || ('@' in text && '.' in text)))
            return false
        return true
    }

    private data class LauncherSnapshot(
        val loadedAtMs: Long, val items: Map<String, String>
    )
    private const val LAUNCHER_TTL_MS = 60000L
    @Volatile private var launcherSnapshot: LauncherSnapshot? = null

    /** Only package names and app labels are cached; never contacts/calendar data. */
    private fun launcherApps(context: Context): Map<String, String> {
        val now = SystemClock.elapsedRealtime()
        launcherSnapshot?.takeIf { now >= it.loadedAtMs && now - it.loadedAtMs < LAUNCHER_TTL_MS }
            ?.let { return it.items }
        return synchronized(this) {
            launcherSnapshot?.takeIf {
                now - it.loadedAtMs in 0 until LAUNCHER_TTL_MS
            }?.let { return@synchronized it.items }
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val pm = context.packageManager
            val matches = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
            val apps = linkedMapOf<String, String>()
            for (entry in matches) {
                val pkg = entry.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                val label = entry.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                apps.putIfAbsent(pkg, label)
            }
            launcherSnapshot = LauncherSnapshot(SystemClock.elapsedRealtime(), apps)
            apps
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun search(context: Context, text: String,
               cancellation: CancellationSignal? = null,
               scopes: SearchScopes = SearchScopes()): Result {
        val term = text.trim().take(120)
        val contactsGranted = granted(context, Manifest.permission.READ_CONTACTS)
        val calendarGranted = granted(context, Manifest.permission.READ_CALENDAR)
        if (!shouldSearchLocal(term)) return Result(emptyList(), contactsGranted, calendarGranted)

        cancellation?.throwIfCanceled()
        val result = ArrayList<Item>(28)
        val apps = if (scopes.apps) launcherApps(context) else emptyMap()
        cancellation?.throwIfCanceled()
        val search = term.lowercase()
        for ((pkg, label) in apps.entries
            .filter { it.value.lowercase().contains(search) || it.key.lowercase().contains(search) }
            .sortedBy { it.value.lowercase() }
            .take(12)) {
            result.add(Item("app", label, "应用", packageName = pkg))
        }

        // One-character LIKE searches are expensive and rarely actionable.
        if (scopes.contacts && contactsGranted && term.length >= 2) {
            val columns = arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            )
            val name = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                columns,
                "$name LIKE ?",
                arrayOf("%$term%"),
                "$name ASC",
                cancellation
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(ContactsContract.Contacts._ID)
                val titleCol = cursor.getColumnIndexOrThrow(name)
                var count = 0
                while (cursor.moveToNext() && count < 8) {
                    val title = cursor.getString(titleCol) ?: continue
                    result.add(Item("contact", title, "联系人", id = cursor.getLong(idCol)))
                    count++
                }
            }
        }

        cancellation?.throwIfCanceled()
        if (scopes.calendar && calendarGranted && term.length >= 2) {
            val columns = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART
            )
            val where = "${CalendarContract.Events.TITLE} LIKE ? AND " +
                "${CalendarContract.Events.DELETED} = 0"
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                columns,
                where,
                arrayOf("%$term%"),
                "${CalendarContract.Events.DTSTART} DESC",
                cancellation
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(CalendarContract.Events._ID)
                val titleCol = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                var count = 0
                while (cursor.moveToNext() && count < 8) {
                    val title = cursor.getString(titleCol) ?: continue
                    result.add(Item("calendar", title, "日历事件", id = cursor.getLong(idCol)))
                    count++
                }
            }
        }

        cancellation?.throwIfCanceled()
        return Result(result, contactsGranted, calendarGranted)
    }

    fun open(activity: Activity, item: Item) {
        val target = when (item.kind) {
            "app" -> {
                val pkg = item.packageName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("应用缺少包名")
                activity.packageManager.getLaunchIntentForPackage(pkg)
                    ?: throw IllegalArgumentException("应用未安装或没有可用启动入口")
            }
            "contact" -> {
                require(granted(activity, Manifest.permission.READ_CONTACTS)) {
                    "尚未获得联系人访问权限"
                }
                val id = item.id?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException("联系人标识无效")
                Intent(
                    Intent.ACTION_VIEW,
                    ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)
                )
            }
            "calendar" -> {
                require(granted(activity, Manifest.permission.READ_CALENDAR)) {
                    "尚未获得日历访问权限"
                }
                val id = item.id?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException("日历事件标识无效")
                Intent(
                    Intent.ACTION_VIEW,
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id)
                )
            }
            else -> throw IllegalArgumentException("未知本机结果类型")
        }
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(target)
    }
}
