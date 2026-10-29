package dev.omniflow.omniflow

import android.content.Context

/** Explicit after-first-draw coordination. Home never opens a task database. */
internal object HomeFocusNativePublisher {
    fun reconcileExisting(context: Context): HomeFocusRecoveryResult {
        val app = context.applicationContext
        val todos = runCatching {
            OptionalFeaturePorts.todoHomeOrNull(app)?.reconcileExisting(app,
                System.currentTimeMillis()) ?: false
        }.getOrDefault(false)
        if (!todos) HomeSnapshotStore.invalidateTodos(app, true)
        // Retired Room memo snapshots are never recaptured.
        HomeSnapshotStore.invalidateMemos(app)
        return HomeFocusRecoveryResult(todos, false)
    }

    fun reminderAvailable(context: Context, focus: HomeFocusSummary, now: Long): Boolean =
        !focus.isTodoStaleAt(now) && focus.nextReminder.status == "ready" &&
            focus.nextReminder.dueAt > now && runCatching {
                OptionalFeaturePorts.todoHomeOrNull(context)?.canShowReminders(context) == true
            }.getOrDefault(false)

    /** A cached ID is only a candidate. Todo rechecks its authoritative entity
     * on explicit click; a missing/disabled module never resolves another item.
     */
    fun resolveClick(context: Context, card: HomeCard, snapshot: HomeFocusSummary?,
        now: Long = System.currentTimeMillis()): HomeFocusOpenTarget? {
        val focus = snapshot ?: return null
        val port = runCatching { OptionalFeaturePorts.todoHomeOrNull(context) }.getOrNull()
            ?: return null
        val id: String
        val reminderAt: Long?
        when (card.kind) {
            HomeCardKind.TODAY_TODO -> {
                if (focus.isTodoStaleAt(now) || focus.todo.status != "ready") return null
                id = focus.todo.itemIds.firstOrNull() ?: return null
                reminderAt = null
            }
            HomeCardKind.NEXT_REMINDER -> {
                if (!reminderAvailable(context, focus, now)) return null
                id = focus.nextReminder.itemId ?: return null
                reminderAt = focus.nextReminder.dueAt
            }
            // Legacy Room memo IDs are not Fresh file-note identities.
            HomeCardKind.PINNED_MEMO -> return null
        }
        return if (runCatching { port.validateOpen(context, id, reminderAt, now) }.getOrDefault(false))
            HomeFocusOpenTarget("todos", id) else null
    }
}

internal object HomeFocusDatePolicy {
    fun dayAt(now: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(now)
}

internal data class HomeFocusOpenTarget(val destination: String, val itemId: String)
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
