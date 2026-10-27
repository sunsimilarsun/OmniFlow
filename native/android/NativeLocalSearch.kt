package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.icu.text.Transliterator
import java.util.Collections
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import dev.omniflow.omniflow.content.ContentContract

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
        val componentName: String? = null,
        val id: Long? = null,
        val contentId: String? = null,
        val todoId: String? = null,
        val matchType: String? = null,
        val rank: Int = 100
    )

    data class Result(
        val items: List<Item>,
        val contactsGranted: Boolean,
        val calendarGranted: Boolean,
        val appsDiscovered: Int = 0,
        val appsEnabled: Boolean = true,
        val appDiscoveryStatus: String = "not_searched",
        val contentIndexStatus: String = "disabled",
        val todoStatus: String = "disabled"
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

    private data class LauncherEntry(
        val packageName: String, val label: String, val componentName: String?,
        val reading: String?
    )
    private data class LauncherSnapshot(
        val loadedAtMs: Long, val items: List<LauncherEntry>, val status: String
    )
    private const val LAUNCHER_TTL_MS = 60000L
    @Volatile private var launcherSnapshot: LauncherSnapshot? = null

    // ICU transliteration was exposed by Android API 29. Some ROMs omit the
    // Han-Latin ID; in that case native Han and package searches still work.
    // Creating the transformer and computing app readings never happens on the first Router frame.
    private val pinyin by lazy {
        if (Build.VERSION.SDK_INT < 29) null
        else runCatching {
            val ids = Collections.list(Transliterator.getAvailableIDs())
            if ("Han-Latin" in ids && "Latin-ASCII" in ids)
                Transliterator.getInstance("Han-Latin; Latin-ASCII")
            else null
        }.getOrNull()
    }

    private fun reading(label: String): String? {
        if (!label.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN })
            return null
        val transformer = pinyin ?: return null
        return runCatching {
            synchronized(transformer) { transformer.transliterate(label) }
        }.getOrNull()
    }

    /** Scoped same-profile discovery; never request QUERY_ALL_PACKAGES. */
    private fun launcherApps(context: Context): LauncherSnapshot {
        val now = SystemClock.elapsedRealtime()
        launcherSnapshot?.takeIf {
            now - it.loadedAtMs in 0 until LAUNCHER_TTL_MS
        }?.let { return it }
        return synchronized(this) {
            launcherSnapshot?.takeIf {
                now - it.loadedAtMs in 0 until LAUNCHER_TTL_MS
            }?.let { return@synchronized it }
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val pm = context.packageManager
            val primary = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            }
            val entries = linkedMapOf<String, LauncherEntry>()
            for (entry in primary.getOrDefault(emptyList())) {
                val info = entry.activityInfo ?: continue
                val pkg = info.packageName
                if (pkg == context.packageName) continue
                val label = entry.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                entries.putIfAbsent(pkg, LauncherEntry(pkg, label,
                    ComponentName(pkg, info.name).flattenToString(), reading(label)))
            }
            var fallbackFailure: Throwable? = null
            if (entries.isEmpty()) {
                val fallback = runCatching {
                    val launcher = context.getSystemService(Context.LAUNCHER_APPS_SERVICE)
                        as? LauncherApps ?: error("LauncherApps service unavailable")
                    launcher.getActivityList(null, Process.myUserHandle())
                }
                fallbackFailure = fallback.exceptionOrNull()
                for (entry in fallback.getOrDefault(emptyList())) {
                    val pkg = entry.componentName.packageName
                    if (pkg == context.packageName) continue
                    val label = entry.label?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                    entries.putIfAbsent(pkg, LauncherEntry(pkg, label,
                        entry.componentName.flattenToString(), reading(label)))
                }
            }
            val status = when {
                entries.isNotEmpty() -> "available"
                primary.exceptionOrNull() is SecurityException ||
                    fallbackFailure is SecurityException -> "permission_denied"
                primary.isFailure && fallbackFailure != null -> "query_failed"
                else -> "empty"
            }
            LauncherSnapshot(SystemClock.elapsedRealtime(), entries.values.toList(), status)
                .also { launcherSnapshot = it }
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
        if (!shouldSearchLocal(term)) return Result(emptyList(), contactsGranted, calendarGranted, appsEnabled = scopes.apps)

        cancellation?.throwIfCanceled()
        val result = ArrayList<Item>(36)
        val appsSnapshot = if (scopes.apps) launcherApps(context)
            else LauncherSnapshot(0L, emptyList(), "disabled")
        val apps = appsSnapshot.items
        cancellation?.throwIfCanceled()
        val queryReading = reading(term)
        val ranked = apps.mapNotNull { app ->
            val rank = NativeAppNameMatcher.rank(term, app.label, app.packageName,
                app.reading, queryReading) ?: return@mapNotNull null
            rank to app
        }.sortedWith(compareBy<Pair<Int, LauncherEntry>>(
            { it.first }, { it.second.label.lowercase() }, { it.second.packageName }
        )).take(12)
        for ((rank, app) in ranked) {
            val match = when (rank) {
                0 -> "名称精确"; 1 -> "名称前缀"; 2 -> "名称包含"
                3 -> "包名精确"; 4 -> "全拼精确"; 5 -> "全拼前缀"
                6 -> "拼音首字母"; 7 -> "首字母前缀"; 8 -> "拼音包含"
                else -> "包名包含"
            }
            result.add(Item("app", app.label, "应用 · $match", packageName = app.packageName,
                componentName = app.componentName, matchType = match, rank = rank))
        }

        // Read from B05's one Room/FTS4 index, never a copied content store.
        val saved = NativeContentSuggestions.search(
            context, term, scopes.content, scopes.memos, cancellation, ::reading)
        for (hit in saved.hits) {
            cancellation?.throwIfCanceled()
            result.add(Item(hit.kind, hit.title,
                (if (hit.kind == "memo") "备忘录" else "内容库") +
                    " · " + hit.matchType +
                    (if (hit.subtitle.isBlank()) "" else " · " + hit.subtitle),
                contentId = hit.itemId, matchType = hit.matchType, rank = hit.rank))
        }

        val todo = if (scopes.todos) NativeTodoSuggestions.search(
            context, term, cancellation, ::reading, queryReading)
            else NativeTodoSuggestions.Result(emptyList(), "disabled")
        for (hit in todo.hits) {
            cancellation?.throwIfCanceled()
            result.add(Item("todo", hit.title, hit.subtitle, todoId = hit.id,
                matchType = hit.matchType, rank = hit.rank))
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
        return Result(result, contactsGranted, calendarGranted,
            appsDiscovered = apps.size, appsEnabled = scopes.apps,
            appDiscoveryStatus = appsSnapshot.status,
            contentIndexStatus = saved.indexStatus,
            todoStatus = todo.status)
    }

    fun open(activity: Activity, item: Item) {
        val target = when (item.kind) {
            "app" -> {
                val pkg = item.packageName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("应用缺少包名")
                activity.packageManager.getLaunchIntentForPackage(pkg) ?: run {
                    val component = item.componentName?.let(ComponentName::unflattenFromString)
                        ?.takeIf { it.packageName == pkg }
                        ?: throw IllegalArgumentException("应用未安装或没有可用启动入口")
                    val launcher = activity.getSystemService(Context.LAUNCHER_APPS_SERVICE)
                        as? LauncherApps
                        ?: throw IllegalArgumentException("系统无法打开此应用")
                    launcher.startMainActivity(component, Process.myUserHandle(), null, null)
                    return
                }
            }
            "todo" -> {
                // The exact selected UUID is passed to the already existing
                // TodoBridge takeLaunchTarget path, including cold/warm launches.
                val id = TodoStore.validId(item.todoId)
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_DESTINATION, WorkspaceDestination.TODOS.wireValue)
                    putExtra(TodoReminders.EXTRA_ITEM, id)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
                return
            }
            "content", "memo" -> {
                val itemId = item.contentId?.let(ContentContract::uuid)
                    ?: throw IllegalArgumentException("内容引用不存在")
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_DESTINATION,
                        WorkspaceDestination.CONTENT_DETAIL.wireValue)
                    putExtra(MainActivity.EXTRA_CONTENT_ITEM_ID, itemId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
                return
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
