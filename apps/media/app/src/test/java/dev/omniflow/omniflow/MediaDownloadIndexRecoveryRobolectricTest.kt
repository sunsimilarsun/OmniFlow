package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** Actual manager/index/database reconstruction; no Android service or OS restart claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaDownloadIndexRecoveryRobolectricTest {
    @Test fun managerWritesAndRestoresFrozenTracksAndUserPause() {
        val app: Context = RuntimeEnvironment.getApplication()
        val cacheDirectory = File(app.cacheDir, "download-index-recovery")
        val networkInitializations = AtomicInteger()
        val request = DownloadRequest.Builder("recovery-hls", Uri.parse("https://fixture.invalid/master.m3u8?token=fixture"))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setStreamKeys(listOf(StreamKey(0, 0, 1), StreamKey(0, 1, 0)))
            .setData("HLS".toByteArray(Charsets.UTF_8))
            .build()
        var first: Backend? = null
        var restored: Backend? = null
        try {
            first = backend(app, cacheDirectory, networkInitializations)
            val initial = first
            await("initial DownloadManager initialization") { initial.manager.isInitialized }
            var persistedAtCallback: Download? = null
            initial.manager.addListener(object : DownloadManager.Listener {
                override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                    if (download.request.id == request.id) {
                        // Read the real index at the manager callback boundary used for durable acceptance.
                        persistedAtCallback = initial.index.getDownload(request.id)
                    }
                }
            })
            initial.manager.resumeDownloads()
            initial.manager.addDownload(request, MediaStoragePolicy.USER_PAUSE)
            await("manager addDownload persisted and notified") { persistedAtCallback != null && initial.manager.isIdle }
            assertSaved(request, checkNotNull(persistedAtCallback))
            assertEquals(0, networkInitializations.get())

            initial.close()
            first = null
            restored = backend(app, cacheDirectory, networkInitializations)
            val reopened = restored
            await("reconstructed DownloadManager loaded its database") { reopened.manager.isInitialized }
            assertSaved(request, checkNotNull(reopened.index.getDownload(request.id)))
            assertEquals(1, reopened.manager.currentDownloads.size)
            assertSaved(request, reopened.manager.currentDownloads.single())

            // A global resume is not permission to undo an individual user's persisted pause.
            reopened.manager.resumeDownloads()
            await("global resume processed without resuming the user-paused download") { reopened.manager.isIdle }
            assertSaved(request, checkNotNull(reopened.index.getDownload(request.id)))
            assertSaved(request, reopened.manager.currentDownloads.single())
            assertEquals(0, networkInitializations.get())

            val report = JSONObject()
                .put("runtime", "Robolectric 4.14.1 / Android 15 shadows / actual Media3 1.9.4 DownloadManager and SQLite index")
                .put("writePath", "DownloadManager.addDownload(request, USER_PAUSE); no manual index writes")
                .put("persistedAtManagerCallback", true)
                .put("providerAndManagerReconstructed", true)
                .put("restoredState", "STOPPED")
                .put("restoredStopReason", "USER_PAUSE")
                .put("restoredStreamKeys", JSONArray(request.streamKeys.map { it.toString() }))
                .put("globalResumePreservedUserPause", true)
                .put("networkTransferInitializations", networkInitializations.get())
                .put("notVerified", JSONArray(listOf("OS process death", "DownloadService lifecycle", "force stop", "device reboot", "Wi-Fi scheduler wake")))
            val cacheReport = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
            val output = File(cacheReport.parentFile, "download-index-recovery.json")
            output.parentFile?.mkdirs()
            output.writeText(report.toString(2) + "\n")
            println("MEDIA_DOWNLOAD_INDEX_RECOVERY_EVIDENCE " + report.toString())
        } finally {
            restored?.close()
            first?.close()
        }
    }

    private fun assertSaved(expected: DownloadRequest, actual: Download) {
        assertEquals(expected.id, actual.request.id)
        assertEquals(expected.uri, actual.request.uri)
        assertEquals(expected.mimeType, actual.request.mimeType)
        assertEquals(expected.streamKeys, actual.request.streamKeys)
        assertArrayEquals(expected.data, actual.request.data)
        assertEquals(Download.STATE_STOPPED, actual.state)
        assertEquals(MediaStoragePolicy.USER_PAUSE, actual.stopReason)
    }

    private fun backend(app: Context, directory: File, networkInitializations: AtomicInteger): Backend {
        val provider = StandaloneDatabaseProvider(app)
        val index = DefaultDownloadIndex(provider, "media_recovery_test")
        val cache = SimpleCache(directory, NoOpCacheEvictor(), provider)
        val http = DefaultHttpDataSource.Factory().setTransferListener(object : TransferListener {
            override fun onTransferInitializing(source: DataSource, spec: DataSpec, isNetwork: Boolean) {
                if (isNetwork) networkInitializations.incrementAndGet()
            }
            override fun onTransferStart(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, spec: DataSpec, isNetwork: Boolean, bytes: Int) = Unit
            override fun onTransferEnd(source: DataSource, spec: DataSpec, isNetwork: Boolean) = Unit
        })
        val factory = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(http)
        val manager = DownloadManager(app, index, DefaultDownloaderFactory(factory, Executor { it.run() }))
        // Remove network requirements so they cannot accidentally hide a lost user pause.
        manager.setRequirements(Requirements(0))
        return Backend(provider, index, cache, manager)
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }

    private data class Backend(
        val provider: StandaloneDatabaseProvider,
        val index: DefaultDownloadIndex,
        val cache: SimpleCache,
        val manager: DownloadManager
    ) : Closeable {
        override fun close() {
            manager.release()
            cache.release()
            provider.close()
        }
    }
}
