package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Actual DownloadManager/index; delayed initialize callbacks are not replaced by a fake engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(UnstableApi::class)
class MediaDownloadProjectionRobolectricTest {
    @Test fun rapidHideShowHasOnePollingLoopAndCloseDetachesIt() {
        val app: Context = RuntimeEnvironment.getApplication()
        var initialized = false
        MediaOfflineDownloads.initialize(app) { it.getOrThrow(); initialized = true }
        await("production cache and manager initialized") { initialized }
        val manager = MediaOfflineDownloads.getManager(app)
        val url = "https://fixture.invalid/projection.mp4"
        val id = MediaOfflineDownloads.stableId(url)
        val request = DownloadRequest.Builder(id, Uri.parse(url)).build()
        manager.addDownload(request, MediaStoragePolicy.USER_PAUSE)
        await("paused task persisted") {
            manager.isInitialized && manager.currentDownloads.any { it.request.id == id } && manager.isIdle
        }

        var deliveries = 0
        val projection = DownloadTaskProjection(app) { download, _, _ ->
            if (download?.request?.id == id) deliveries++
        }
        try {
            projection.watch(url)
            // Keep the main Looper paused until both initialization callbacks
            // are queued, reproducing stop/start during cold entry.
            projection.setVisible(true)
            projection.setVisible(false)
            projection.setVisible(true)
            var barrier = false
            MediaOfflineDownloads.initialize(app) { it.getOrThrow(); barrier = true }
            await("both visibility initialize callbacks completed") { barrier }
            assertEquals("one initial delivery, not one per stale callback", 1, deliveries)

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
            assertEquals("exactly one visible polling loop", 2, deliveries)
            projection.setVisible(false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(4500))
            assertEquals("hidden projection does not keep polling", 2, deliveries)

            projection.close()
            manager.setStopReason(id, MediaStoragePolicy.LOW_SPACE)
            await("manager processed change after close") { manager.isIdle && manager.currentDownloads.single { it.request.id == id }.stopReason == MediaStoragePolicy.LOW_SPACE }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3000))
            assertEquals("closed listener no longer emits", 2, deliveries)
            projection.setVisible(true)
            projection.watch("https://fixture.invalid/ignored.mp4")
            assertEquals(2, deliveries)
        } finally {
            projection.close()
            // Only test teardown releases the application-owned singleton. The
            // projection itself must never release shared engine state.
            manager.release()
            val type = MediaOfflineDownloads::class.java
            fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
            (field("cache").get(null) as? SimpleCache)?.release()
            (field("database").get(null) as? StandaloneDatabaseProvider)?.close()
            (field("networkCallback").get(null) as? android.net.ConnectivityManager.NetworkCallback)?.let { callback ->
                runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                    .unregisterNetworkCallback(callback) }
            }
            for (name in listOf("manager", "cache", "boundedCache", "database", "networkCallback"))
                field(name).set(null, null)
        }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }
}
