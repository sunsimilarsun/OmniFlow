package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.Keep

/** Home owns display-only projections. Other modules retain their own data. */
@Keep
internal class HomeProjectionPortAdapter : HomeProjectionPort {
    override fun updateRss(context: Context, titles: List<String>, updatedAt: Long) {
        HomeSnapshotStore.updateRss(context, titles, updatedAt)
    }

    override fun updateInfoCards(context: Context, cards: List<Map<*, *>>) {
        HomeSnapshotStore.updateInfoCards(context, cards)
    }

    override fun updateFocusCards(context: Context, raw: Map<*, *>) {
        HomeSnapshotStore.updateFocusCards(context, raw)
    }

    override fun captureTodoFence(context: Context, instanceId: String): HomeProjectionFence =
        HomeSnapshotStore.captureFence(true, instanceId)

    override fun invalidateTodos(context: Context, redact: Boolean) {
        HomeSnapshotStore.invalidateTodos(context, redact)
    }

    override fun publishTodoCandidate(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp, raw: Map<*, *>): Boolean =
        HomeSnapshotStore.publishCandidate(context, true, fence, source,
            HomeFocusSnapshotPolicy.fromWire(raw))

    override fun verifyTodoPublished(context: Context, fence: HomeProjectionFence,
        source: HomeProjectionStamp): Boolean =
        HomeSnapshotStore.verifyPublished(context, true, fence, source)
}
