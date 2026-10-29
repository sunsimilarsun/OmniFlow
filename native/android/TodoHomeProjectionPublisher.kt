package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.Keep

/** Todo owns the source transaction and ACK. Home receives a bounded mirror only. */
internal object TodoHomeProjectionPublisher {
    fun text(raw: String, limit: Int): String {
        val clean = raw.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(limit)
        return if (clean.lastOrNull()?.isHighSurrogate() == true) clean.dropLast(1) else clean
    }

    fun publishTodos(context: Context, store: TodoStore = TodoStore.get(context),
        now: Long = System.currentTimeMillis()): Boolean = synchronized(store) {
        val capture = captureTodos(context, store, now) ?: return@synchronized false
        check(publishTodoCapture(context, store, capture)) { "Home source changed" }
        true
    }

    internal fun captureTodos(context: Context, store: TodoStore,
        now: Long = System.currentTimeMillis()): TodoHomeCapture? = synchronized(store) {
        val home = OptionalFeaturePorts.homeOrNull(context) ?: return@synchronized null
        val fence = home.captureTodoFence(context, store.homeProjectionInstanceId)
        val db = store.readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val journal = store.homeJournal()
            val projection = store.homeFocusSnapshot(now)
            val todo = projection.first
            val reminder = projection.second
            val raw: Map<String, Any?> = mapOf(
                "schemaVersion" to 2, "updatedAt" to now,
                "todoUpdatedAt" to now, "memosUpdatedAt" to 0L,
                "todoDay" to TodoStore.dayAt(now),
                "todoZone" to java.util.TimeZone.getDefault().id,
                "todo" to mapOf("status" to todo.status,
                    "incompleteCount" to todo.incompleteCount, "overdueCount" to todo.overdueCount,
                    "upcoming" to todo.upcoming.toList(), "itemIds" to todo.itemIds.toList()),
                "nextReminder" to mapOf("status" to reminder.status, "itemId" to reminder.itemId,
                    "title" to reminder.title, "dueAt" to reminder.dueAt),
                "memos" to emptyList<Any>(),
            )
            db.setTransactionSuccessful()
            TodoHomeCapture(journal.stamp, fence, raw)
        } finally { db.endTransaction() }
    }

    internal fun publishTodoCapture(context: Context, store: TodoStore,
        capture: TodoHomeCapture): Boolean = synchronized(store) {
        if (capture.fence.instanceId != store.homeProjectionInstanceId ||
            store.homeJournal().stamp != capture.source) return@synchronized false
        val home = OptionalFeaturePorts.homeOrNull(context) ?: return@synchronized false
        if (!home.publishTodoCandidate(context, capture.fence, capture.source, capture.snapshot))
            return@synchronized false
        if (!store.acknowledgeHome(capture.source)) return@synchronized false
        home.verifyTodoPublished(context, capture.fence, capture.source)
    }
}

internal data class TodoHomeCapture(val source: HomeProjectionStamp,
    val fence: HomeProjectionFence, val snapshot: Map<String, Any?>)
internal data class TodoHomeSummary(val status: String, val incompleteCount: Int,
    val overdueCount: Int, val upcoming: List<String>, val itemIds: List<String>)
internal data class TodoHomeReminder(val status: String, val itemId: String?,
    val title: String, val dueAt: Long)

/** No source DB is opened by construction or by Home's initial frame. */
@Keep
internal class TodoHomeSourcePortAdapter : TodoHomeSourcePort {
    override fun reconcileExisting(context: Context, now: Long): Boolean {
        val app = context.applicationContext
        if (!app.getDatabasePath("omniflow_tasks.db").isFile) return false
        return TodoHomeProjectionPublisher.publishTodos(app, now = now)
    }

    override fun canShowReminders(context: Context): Boolean =
        TodoReminders.optedIn(context) && TodoReminders.granted(context)

    override fun validateOpen(context: Context, itemId: String,
        reminderAt: Long?, now: Long): Boolean {
        val app = context.applicationContext
        if (!app.getDatabasePath("omniflow_tasks.db").isFile) return false
        val id = TodoStore.validId(itemId)
        val store = TodoStore.get(app)
        if (reminderAt == null) {
            val item = store.getItem(id)
            val day = item["dueDate"] as? String ?: return false
            return item["completedAt"] == null && day <= TodoStore.dayAt(now)
        }
        if (reminderAt <= now || !canShowReminders(app)) return false
        val item = store.scheduleSnapshot(id) ?: return false
        return item["completedAt"] == null && item["remind"] == true &&
            item["scheduledFor"] == reminderAt &&
            item["scheduleState"] in setOf("scheduled_exact", "scheduled_inexact") &&
            store.homeReminderIsCurrent(id, reminderAt)
    }
}
