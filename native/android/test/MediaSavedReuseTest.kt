package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.*
import org.junit.Test

/** Reopening an identical saved URL must not requeue completed/active tasks. */
@OptIn(UnstableApi::class)
class MediaSavedReuseTest {
    @Test fun completedDownloadRequiresStrictOfflineAndNeverNewDownload() {
        assertEquals(MediaOfflineDownloads.ReuseMode.COMPLETED,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_COMPLETED))
    }

    @Test fun progressAndPausedDownloadCanReusePersistentCache() {
        assertEquals(MediaOfflineDownloads.ReuseMode.IN_PROGRESS,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_DOWNLOADING))
        assertEquals(MediaOfflineDownloads.ReuseMode.IN_PROGRESS,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_QUEUED))
        assertEquals(MediaOfflineDownloads.ReuseMode.PAUSED,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_STOPPED))
        assertEquals(MediaOfflineDownloads.ReuseMode.FAILED,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_FAILED))
    }

    @Test fun deletingAndRestartingMustNotStartAnotherTask() {
        assertEquals(MediaOfflineDownloads.ReuseMode.BUSY,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_REMOVING))
        assertEquals(MediaOfflineDownloads.ReuseMode.BUSY,
            MediaOfflineDownloads.reuseModeForState(Download.STATE_RESTARTING))
    }

    @Test fun missingTaskCanUseTemporaryStreamingCache() {
        assertEquals(MediaOfflineDownloads.ReuseMode.NONE,
            MediaOfflineDownloads.reuseModeForState(null))
    }
}
