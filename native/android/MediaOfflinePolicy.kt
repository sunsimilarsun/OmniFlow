package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download

/**
 * Only a completed Media3 download can be offered as cache-only playback.
 * The existence of a cache directory or partial bytes is not proof of offline readiness.
 */
@OptIn(UnstableApi::class)
object MediaOfflinePolicy {
    fun canPlayCacheOnly(state: Int): Boolean = state == Download.STATE_COMPLETED
}
