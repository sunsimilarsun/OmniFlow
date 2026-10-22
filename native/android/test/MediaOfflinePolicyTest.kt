package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download

@OptIn(UnstableApi::class)
class MediaOfflinePolicyTest {
    @Test fun cacheOnlyRequiresCompletedIndexState() {
        assertTrue(MediaOfflinePolicy.canPlayCacheOnly(Download.STATE_COMPLETED))
        for (state in listOf(
            Download.STATE_QUEUED, Download.STATE_STOPPED,
            Download.STATE_DOWNLOADING, Download.STATE_FAILED,
            Download.STATE_REMOVING, Download.STATE_RESTARTING
        )) {
            assertFalse("State $state must not be labeled offline", MediaOfflinePolicy.canPlayCacheOnly(state))
        }
    }
}
