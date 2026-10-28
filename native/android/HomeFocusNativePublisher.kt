package dev.omniflow.omniflow

import android.content.Context
import dev.omniflow.omniflow.content.ContentDatabase

/** No startup registration, background scan or alternate domain store.
 * Called on the domain worker after commit, or on an explicit workspace read.
 * Publication failure never changes a successful source mutation's receipt.
 */
internal object HomeFocusNativePublisher {
    fun text(raw: String, limit: Int): String {
        val clean = raw.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(limit)
        return if (clean.lastOrNull()?.isHighSurrogate() == true) clean.dropLast(1) else clean
    }

    fun publishTodos(context: Context, store: TodoStore = TodoStore.get(context),
        now: Long = System.currentTimeMillis()) {
        synchronized(store) {
            val projection = store.homeFocusSnapshot(now)
            HomeSnapshotStore.updateTodoFocus(context.applicationContext,
                projection.first, projection.second, now)
        }
    }

    /** Existing favorite is the explicit selection rule, not a fabricated pin field.
     * Fetch at most 12 summary rows and no bodies/attachments/SAF files.
     */
    @Synchronized fun publishMemos(context: Context, database: ContentDatabase,
        now: Long = System.currentTimeMillis()) {
        val rows = database.contentDao().page("note", true, false, false, false,
            null, null, null, null, HomeFocusSnapshotPolicy.MAX_MEMOS)
        HomeSnapshotStore.updateMemoFocus(context.applicationContext, rows.map { row ->
            HomeMemoSummary(row.itemId, "ready", text(row.title, 100).ifBlank { "未命名备忘录" }, "")
        }, now)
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
