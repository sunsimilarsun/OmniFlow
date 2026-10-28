package dev.omniflow.omniflow

import android.content.Context
import dev.omniflow.omniflow.content.ContentDatabase
import java.util.concurrent.Callable

/** No startup registration, background scan or alternate domain store.
 * Called on the domain worker after commit, or on an explicit workspace read.
 * Publication failure never changes a successful source mutation's receipt.
 */
internal object HomeFocusNativePublisher {
    internal val memoLock = Any()
    fun text(raw: String, limit: Int): String {
        val clean = raw.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(limit)
        return if (clean.lastOrNull()?.isHighSurrogate() == true) clean.dropLast(1) else clean
    }

    fun publishTodos(context: Context, store: TodoStore = TodoStore.get(context),
        now: Long = System.currentTimeMillis()) {
        synchronized(store) {
            check(publishTodoCapture(context, store, captureTodos(store, now))) { "Home source changed" }
        }
    }

    internal fun captureTodos(store: TodoStore, now: Long = System.currentTimeMillis()): HomeTodoCapture = synchronized(store) {
        val fence = HomeSnapshotStore.captureFence(true, store.homeProjectionInstanceId)
        val db = store.readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val journal = store.homeJournal()
            val projection = store.homeFocusSnapshot(now)
            val captured = HomeTodoCapture(journal.stamp, fence, HomeFocusSummary(now,
                projection.first, projection.second, emptyList(), now, 0))
            db.setTransactionSuccessful()
            captured
        } finally { db.endTransaction() }
    }

    internal fun publishTodoCapture(context: Context, store: TodoStore, capture: HomeTodoCapture): Boolean = synchronized(store) {
        if (capture.fence.instanceId != store.homeProjectionInstanceId || store.homeJournal().stamp != capture.source)
            return@synchronized false
        if (!HomeSnapshotStore.publishCandidate(context, true, capture.fence, capture.source, capture.snapshot))
            return@synchronized false
        if (!store.acknowledgeHome(capture.source)) return@synchronized false
        HomeSnapshotStore.verifyPublished(context, true, capture.fence, capture.source)
    }

    /** Existing favorite is the explicit selection rule, not a fabricated pin field.
     * Fetch at most 12 summary rows and no bodies/attachments/SAF files.
     */
    fun publishMemos(context: Context, database: ContentDatabase,
        now: Long = System.currentTimeMillis()) = synchronized(memoLock) {
        check(publishMemoCapture(context, database, captureMemos(database, now))) { "Home source changed" }
    }

    internal fun captureMemos(database: ContentDatabase,
        now: Long = System.currentTimeMillis()): HomeMemoCapture = synchronized(memoLock) {
        val fence = HomeSnapshotStore.captureFence(false, database.homeProjectionInstanceId)
        database.runInTransaction(Callable {
            val journal = database.homeJournalInTransaction()
            val rows = database.contentDao().page("note", true, false, false, false,
                null, null, null, null, HomeFocusSnapshotPolicy.MAX_MEMOS)
            HomeMemoCapture(HomeProjectionStamp(journal.storeId, journal.generation), fence,
                HomeFocusSummary(now, HomeTodoSummary("missing", 0, 0, emptyList()),
                    HomeReminderSummary("missing", null, "", 0), rows.map { row ->
                        HomeMemoSummary(row.itemId, "ready", text(row.title, 100).ifBlank { "未命名备忘录" }, "")
                    }, 0, now))
        })
    }

    internal fun publishMemoCapture(context: Context, database: ContentDatabase,
        capture: HomeMemoCapture): Boolean = synchronized(memoLock) {
        if (capture.fence.instanceId != database.homeProjectionInstanceId) return@synchronized false
        val current = database.contentDao().homeJournal() ?: return@synchronized false
        if (HomeProjectionStamp(current.storeId, current.generation) != capture.source) return@synchronized false
        if (!HomeSnapshotStore.publishCandidate(context, false, capture.fence, capture.source, capture.snapshot))
            return@synchronized false
        val acknowledged = database.runInTransaction(Callable {
            database.contentDao().acknowledgeHomeGeneration(capture.source.storeId, capture.source.generation) == 1
        })
        acknowledged && HomeSnapshotStore.verifyPublished(context, false, capture.fence, capture.source)
    }

    /** Explicit after-first-draw work. Never creates an absent business database,
     * traverses SAF, reads bodies or automatically sends/schedules user actions.
     * Always recapture: equal generation in another restored/opened DB is not trust.
     */
    fun reconcileExisting(context: Context): HomeFocusRecoveryResult {
        val app = context.applicationContext
        val todos = app.getDatabasePath("omniflow_tasks.db").isFile && runCatching {
            publishTodos(app); true
        }.getOrDefault(false)
        val memos = app.getDatabasePath(ContentDatabase.NAME).isFile && runCatching {
            publishMemos(app, ContentDatabase.instance(app)); true
        }.getOrDefault(false)
        return HomeFocusRecoveryResult(todos, memos)
    }

    fun reminderAvailable(context: Context, focus: HomeFocusSummary, now: Long): Boolean =
        !focus.isTodoStaleAt(now) && focus.nextReminder.status == "ready" &&
            focus.nextReminder.dueAt > now && TodoReminders.optedIn(context) &&
            TodoReminders.granted(context)

    /** Explicit click only: re-check the real entity, never resolve by title or
     * redirect to a different item when a cached target has disappeared.
     */
    fun resolveClick(context: Context, card: HomeCard, snapshot: HomeFocusSummary?,
        now: Long = System.currentTimeMillis(), memoDatabase: ContentDatabase? = null): HomeFocusOpenTarget? {
        val focus = snapshot ?: return null
        return when (card.kind) {
            HomeCardKind.TODAY_TODO -> {
                if (focus.isTodoStaleAt(now) || focus.todo.status != "ready") return null
                val id = focus.todo.itemIds.firstOrNull() ?: return null
                val item = runCatching { TodoStore.get(context).getItem(id) }.getOrNull() ?: return null
                val day = item["dueDate"] as? String ?: return null
                if (item["completedAt"] != null || day > TodoStore.dayAt(now)) return null
                HomeFocusOpenTarget("todos", id)
            }
            HomeCardKind.NEXT_REMINDER -> {
                if (!reminderAvailable(context, focus, now)) return null
                val id = focus.nextReminder.itemId ?: return null
                val item = TodoStore.get(context).scheduleSnapshot(id) ?: return null
                if (item["completedAt"] != null || item["remind"] != true ||
                    item["scheduledFor"] != focus.nextReminder.dueAt ||
                    item["scheduleState"] !in setOf("scheduled_exact", "scheduled_inexact") ||
                    !TodoStore.get(context).homeReminderIsCurrent(id, focus.nextReminder.dueAt)) return null
                HomeFocusOpenTarget("todos", id)
            }
            HomeCardKind.PINNED_MEMO -> {
                if (focus.isMemoStaleAt(now)) return null
                val id = card.itemId ?: return null
                if (focus.memos.none { it.itemId == id && it.status == "ready" }) return null
                val row = (memoDatabase ?: ContentDatabase.instance(context)).contentDao().item(id) ?: return null
                if (row.kind != "note" || !row.favorite || row.deletedAt != null ||
                    row.archivedAt != null) return null
                HomeFocusOpenTarget("content_detail", id)
            }
        }
    }
}

internal data class HomeFocusOpenTarget(val destination: String, val itemId: String)
internal data class HomeTodoCapture(val source: HomeProjectionStamp, val fence: HomeProjectionFence,
    val snapshot: HomeFocusSummary)
internal data class HomeMemoCapture(val source: HomeProjectionStamp, val fence: HomeProjectionFence,
    val snapshot: HomeFocusSummary)
internal data class HomeFocusRecoveryResult(val todos: Boolean, val memos: Boolean)

/** One lifecycle timer at a real display boundary, not a polling interval. */
internal object HomeFocusClockPolicy {
    fun nextBoundary(now: Long, focus: HomeFocusSummary?): Long {
        val midnight = java.util.Calendar.getInstance().apply {
            timeInMillis = now; add(java.util.Calendar.DAY_OF_MONTH, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val reminder = focus?.nextReminder?.takeIf { it.status == "ready" && it.dueAt > now }?.dueAt
        return minOf(midnight, reminder ?: midnight)
    }
}

internal class HomeFocusBoundaryTimer(
    private val handler: android.os.Handler,
    private val now: () -> Long = System::currentTimeMillis,
    private val onBoundary: () -> Unit,
) {
    internal var scheduledAt: Long? = null
        private set
    private val callback = Runnable { scheduledAt = null; onBoundary() }
    fun arm(focus: HomeFocusSummary?) {
        cancel()
        val time = now()
        val boundary = HomeFocusClockPolicy.nextBoundary(time, focus)
        scheduledAt = boundary
        handler.postDelayed(callback, maxOf(1L, boundary - time))
    }
    fun cancel() { handler.removeCallbacks(callback); scheduledAt = null }
}
