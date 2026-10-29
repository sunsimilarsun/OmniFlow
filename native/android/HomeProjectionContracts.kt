package dev.omniflow.omniflow

import android.content.Context

/** Source identity and process lease for a bounded, display-only mirror. */
data class HomeProjectionStamp(val storeId: String, val generation: Long) {
    init { require(java.util.UUID.fromString(storeId).toString() == storeId && generation >= 0) }
}

data class HomeProjectionJournalState(val stamp: HomeProjectionStamp, val acknowledged: Long) {
    init { require(acknowledged in -1..stamp.generation) }
    val pending get() = acknowledged != stamp.generation
}

data class HomeProjectionFence(val instanceId: String, val epoch: Long)

/** Home owns mirrors; domain modules retain their own authoritative storage. */
interface HomeProjectionPort {
    fun updateRss(context: Context, titles: List<String>, updatedAt: Long)
    fun updateInfoCards(context: Context, cards: List<Map<*, *>>)
    fun updateFocusCards(context: Context, raw: Map<*, *>)
    fun captureTodoFence(context: Context, instanceId: String): HomeProjectionFence
    fun invalidateTodos(context: Context, redact: Boolean)
    fun publishTodoCandidate(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp, raw: Map<*, *>): Boolean
    fun verifyTodoPublished(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp): Boolean
}

/** Invoked after Home's first draw or an explicit click, never during startup.
 * Does not create an absent task database, expose task bodies, or execute tasks.
 */
interface TodoHomeSourcePort {
    fun reconcileExisting(context: Context, now: Long): Boolean
    fun canShowReminders(context: Context): Boolean
    fun validateOpen(context: Context, itemId: String, reminderAt: Long?, now: Long): Boolean
}
