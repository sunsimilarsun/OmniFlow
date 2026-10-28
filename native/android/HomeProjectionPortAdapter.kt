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
}
