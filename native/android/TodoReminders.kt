package dev.omniflow.omniflow

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.util.TimeZone

/**
 * Private, on-demand alarm adapter. Ordinary todos create no alarms.
 * A user opt-in + notification permission is required before scheduling.
 * Requested system alarm state is reported, not misrepresented as delivery.
 */
internal object TodoReminders {
    private const val CHANNEL = "omniflow_todos"
    private const val PREFS = "omniflow_todo_preferences"
    private const val OPTED_IN = "reminders_opted_in"
    const val ACTION_FIRE = "dev.omniflow.todos.FIRE"
    const val EXTRA_ITEM = WorkspaceIntentContracts.TODO_ITEM
    const val EXTRA_REVISION = "dev.omniflow.todos.REVISION"
    const val EXTRA_TRIGGER = "dev.omniflow.todos.TRIGGER"
    const val EXTRA_GENERATION = "dev.omniflow.todos.GENERATION"
    const val NOTIFICATION_REQUEST = 3907
    private const val FLAG = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun optedIn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OPTED_IN, false)

    fun setOptedIn(context: Context, enabled: Boolean) {
        if (!context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(OPTED_IN, enabled).commit()) {
            throw TodoRejected("SETTINGS_WRITE_FAILED")
        }
        runCatching { reconcileAll(context) }
    }

    fun granted(context: Context): Boolean {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }
    private fun alarmManager(context: Context) =
        context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun exactAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || alarmManager(context).canScheduleExactAlarms()

    fun status(context: Context): Map<String, Any> = mapOf(
        "optedIn" to optedIn(context),
        "notificationsGranted" to granted(context),
        "exactAllowed" to exactAllowed(context),
        "zone" to TimeZone.getDefault().id,
        "canRequestNotifications" to (Build.VERSION.SDK_INT >= 33),
        "canRequestExact" to (Build.VERSION.SDK_INT >= 31),
        "policy" to if (exactAllowed(context)) "exact_if_allowed" else "inexact_while_idle",
    )

    private fun pending(context: Context, id: String, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(context, 0, Intent(context, TodoAlarmReceiver::class.java).apply {
            action = ACTION_FIRE
            data = Uri.parse("omniflow://todo/alarm/$id")
        }, flags)

    fun dismiss(context: Context, id: String) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id, 1)
    }

    fun cancel(context: Context, id: String) {
        pending(context, id, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
            alarmManager(context).cancel(it); it.cancel()
        }
    }

    fun reconcile(context: Context, id: String) {
        try { reconcileOne(context, id) }
        finally { runCatching { TodoHomeProjectionPublisher.publishTodos(context) } }
    }

    private fun reconcileOne(context: Context, id: String) {
        val store = TodoStore.get(context)
        cancel(context, id)
        val item = store.scheduleSnapshot(id) ?: run {
            dismiss(context, id)
            store.forgetSchedule(id)
            return
        }
        val revision = item["revision"] as Long
        fun mark(state: String, at: Long? = null, snooze: Long? = null) =
            store.scheduleMark(id, revision, at, state, snooze)
        if (item["completedAt"] != null || item["remind"] != true) {
            mark(if (item["completedAt"] != null) "completed" else "off")
            return
        }
        if (!optedIn(context)) { mark("disabled"); return }
        if (!granted(context)) { mark("permission_required"); return }
        val day = item["dueDate"] as String?
        val hour = item["dueTime"] as String?
        if (day == null || hour == null) { mark("no_time"); return }
        val zone = item["zone"] as String? ?: TimeZone.getDefault().id
        val snooze = (item["snoozeUntil"] as Long?)?.takeIf { it > System.currentTimeMillis() }
        if (item["scheduleState"] == "fired" && snooze == null) return
        val trigger = snooze ?: TodoStore.dueMillis(day, hour, zone)
        if (trigger <= System.currentTimeMillis()) { mark("expired"); return }
        createChannel(context)
        val exact = exactAllowed(context)
        val desired = if (exact) "scheduled_exact" else "scheduled_inexact"
        val generation = mark(desired, trigger, snooze)
        if (generation <= 0L) return
        fun pendingFor(epoch: Long) = PendingIntent.getBroadcast(context, 0,
            Intent(context, TodoAlarmReceiver::class.java).apply {
                action = ACTION_FIRE
                data = Uri.parse("omniflow://todo/alarm/$id")
                putExtra(EXTRA_ITEM, id)
                putExtra(EXTRA_REVISION, revision)
                putExtra(EXTRA_TRIGGER, trigger)
                putExtra(EXTRA_GENERATION, epoch)
            }, FLAG)
        val pi = pendingFor(generation)
        try {
            val alarms = alarmManager(context)
            if (exact) {
                if (Build.VERSION.SDK_INT >= 23) alarms.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, trigger, pi
                ) else alarms.setExact(AlarmManager.RTC_WAKEUP, trigger, pi)
            } else {
                if (Build.VERSION.SDK_INT >= 23) alarms.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, trigger, pi
                ) else alarms.set(AlarmManager.RTC_WAKEUP, trigger, pi)
            }
        } catch (_: SecurityException) {
            try {
                val inexactGeneration = mark("scheduled_inexact", trigger, snooze)
                if (inexactGeneration <= 0L) return
                val inexactPi = pendingFor(inexactGeneration)
                if (Build.VERSION.SDK_INT >= 23) alarmManager(context).setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, trigger, inexactPi
                ) else alarmManager(context).set(AlarmManager.RTC_WAKEUP, trigger, inexactPi)
            } catch (_: Exception) { mark("error", null, snooze) }
        } catch (_: Exception) { mark("error", null, snooze) }
    }

    /**
     * Explicit short maintenance job for the generic ZIP host. An opaque
     * offset is a cursor for that one pass, NOT a durable alarm trigger.
     * System boot/time events retain the full Todo-owned reconciliation.
     */
    fun reconcileBounded(context: Context, offset: Int, limit: Int): Int {
        require(offset in 0..50000 && limit in 1..128) { "INVALID_RECONCILE_WINDOW" }
        val store = TodoStore.get(context)
        val ids = (store.pendingIds() + store.knownScheduleIds()).distinct().sorted()
        val page = ids.drop(offset).take(limit)
        for (id in page) {
            if (Thread.currentThread().isInterrupted) break
            runCatching { reconcileOne(context, id) }
        }
        runCatching { TodoHomeProjectionPublisher.publishTodos(context) }
        return page.size
    }

    fun reconcileAll(context: Context) {
        val store = TodoStore.get(context)
        // Include old derived alarm entries: a deleted/completed/disabled task
        // must not retain an alarm across reboot, permission change or upgrade.
        val ids = (store.pendingIds() + store.knownScheduleIds()).distinct()
        for (id in ids) runCatching { reconcileOne(context, id) }
        runCatching { TodoHomeProjectionPublisher.publishTodos(context) }
    }

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "OmniFlow 待办提醒",
                NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun notifyIfCurrent(context: Context, id: String, revision: Long, trigger: Long, generation: Long) {
        try { notifyCurrent(context, id, revision, trigger, generation) }
        finally { runCatching { TodoHomeProjectionPublisher.publishTodos(context) } }
    }

    private fun notifyCurrent(context: Context, id: String, revision: Long, trigger: Long,
        generation: Long) {
        val store = TodoStore.get(context)
        if (!optedIn(context) || !granted(context)) {
            reconcile(context, id)
            return
        }
        val item = store.consumeAlarm(id, revision, trigger, generation) ?: return
        createChannel(context)
        val open = if (ModuleBuildProfile.isCoreOnlyHost(context)) {
            ModuleHostActivity.intentFor(context, "todo", "detail")
                .putExtra(EXTRA_ITEM, id)
        } else {
            // Full shell MainActivity is NOT linked into the independent Core
            // library. Use its frozen explicit component name without a
            // Kotlin class dependency in Todo's separately compiled AAR.
            Intent().setClassName(context.packageName,
                "dev.omniflow.omniflow.MainActivity").apply {
                putExtra("dev.omniflow.workspace.destination", "todos")
                putExtra(EXTRA_ITEM, id)
            }
        }.apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("omniflow://todo/open/$id")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val click = PendingIntent.getActivity(context, id.hashCode(), open, FLAG)
        val title = (item["title"] as? String).orEmpty().take(120)
        val note = Notification.Builder(context).apply {
            if (Build.VERSION.SDK_INT >= 26) setChannelId(CHANNEL)
            setSmallIcon(android.R.drawable.ic_popup_reminder)
            setContentTitle("待办提醒")
            setContentText(title)
            setStyle(Notification.BigTextStyle().bigText(title + "\n点击查看，确认完成或稍后提醒"))
            setAutoCancel(true)
            setContentIntent(click)
            setPriority(Notification.PRIORITY_DEFAULT)
        }.build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id, 1, note)
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:" + context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

/** Explicit alarm PendingIntent and protected system re-arm events only. */
class TodoAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val action = intent.action
        if (action != TodoReminders.ACTION_FIRE && action !in setOf(
                Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync()
        Thread({
            try {
                if (action == TodoReminders.ACTION_FIRE) {
                    val id = intent.getStringExtra(TodoReminders.EXTRA_ITEM)
                    val revision = intent.getLongExtra(TodoReminders.EXTRA_REVISION, -1)
                    val trigger = intent.getLongExtra(TodoReminders.EXTRA_TRIGGER, -1)
                    val generation = intent.getLongExtra(TodoReminders.EXTRA_GENERATION, -1)
                    if (id != null && revision > 0 && trigger > 0 && generation > 0) {
                        runCatching { TodoReminders.notifyIfCurrent(
                            app, TodoStore.validId(id), revision, trigger, generation) }
                    }
                } else {
                    runCatching { TodoReminders.reconcileAll(app) }
                }
            } finally { pending.finish() }
        }, "omniflow-todo-receiver").start()
    }
}
