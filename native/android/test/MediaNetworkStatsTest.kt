package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
class MediaNetworkStatsTest {
    @Test fun resetKeepsCountersIndependentOfDownloadTasks() {
        MediaNetworkStats.record(MediaNetworkStats.Role.DOWNLOAD, 123, true)
        MediaNetworkStats.cachedRead(55)
        MediaNetworkStats.resetCounters()
        val actual = MediaNetworkStats.snapshot()
        assertEquals(0L, actual.playerNetwork)
        assertEquals(0L, actual.downloadNetwork)
        assertEquals(0L, actual.playerCacheRead)
        assertEquals(0L, actual.suspectedOverlap)
        assertEquals(0L, actual.trackedNetworkRequests)
    }

    @Test fun onlyNetworkBytesAreCountedAndCacheReadsSeparate() {
        val before = MediaNetworkStats.snapshot()
        MediaNetworkStats.record(MediaNetworkStats.Role.PLAYER, 1024, true)
        MediaNetworkStats.record(MediaNetworkStats.Role.DOWNLOAD, 2048, true)
        MediaNetworkStats.record(MediaNetworkStats.Role.PLAYER, 900, false)
        MediaNetworkStats.record(MediaNetworkStats.Role.DOWNLOAD, -1, true)
        MediaNetworkStats.cachedRead(512)
        val after = MediaNetworkStats.snapshot()
        assertEquals(1024L, after.playerNetwork - before.playerNetwork)
        assertEquals(2048L, after.downloadNetwork - before.downloadNetwork)
        assertEquals(512L, after.playerCacheRead - before.playerCacheRead)
    }
}
