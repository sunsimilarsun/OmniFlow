package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, instrumentedPackages = ["dev.omniflow.omniflow"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAes128ReuseTest {
    @After fun releaseStore() = MediaAesTestStoreIsolation.close(RuntimeEnvironment.getApplication())
    @Test fun legacyFailedAndChangedTasksRequireExplicitRefreshWithoutReplacement() {
        val app = initialize()
        val index = MediaOfflineDownloads.getManager(app).downloadIndex as DefaultDownloadIndex
        for ((state, stop) in listOf(Download.STATE_FAILED to 0,
            Download.STATE_STOPPED to MediaStoragePolicy.CONTENT_CHANGED,
            Download.STATE_STOPPED to MediaStoragePolicy.AUTH_REFRESH_REQUIRED,
            Download.STATE_STOPPED to MediaStoragePolicy.RANGE_UNSUPPORTED)) {
            val url = "https://fixture.invalid/legacy-$state-$stop.m3u8"
            val old = saved(url, state, stop)
            index.putDownload(old)
            val before = cache().cacheSpace
            val result = enqueue(app, url)
            assertEquals("REFRESH_REQUIRED", (result.exceptionOrNull() as MediaTransferException).reason)
            assertEquals(old.request.id, index.getDownload(old.request.id)!!.request.id)
            assertEquals(state, index.getDownload(old.request.id)!!.state)
            assertEquals(stop, index.getDownload(old.request.id)!!.stopReason)
            assertEquals("Old bytes remain untouched; no retry silently starts", before, cache().cacheSpace)
        }
    }

    @Test fun completedAesTaskMissingItsKeyCannotBeReusedAsPlayable() {
        val app = initialize()
        val url = "https://fixture.invalid/legacy/index.m3u8"
        val keyUrl = "https://fixture.invalid/legacy/key.bin"
        val old = saved(url, Download.STATE_COMPLETED, 0)
        val index = MediaOfflineDownloads.getManager(app).downloadIndex as DefaultDownloadIndex
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:2,\nsegment.bin\n#EXT-X-ENDLIST\n"
        put(old.request.id, url, manifest.toByteArray())
        put(old.request.id, keyUrl, ByteArray(16) { it.toByte() })
        put(old.request.id, "https://fixture.invalid/legacy/segment.bin", ByteArray(32) { 1 })
        index.putDownload(old)
        assertEquals(MediaOfflineDownloads.AddResult.ALREADY_COMPLETE, enqueue(app, url).getOrThrow())
        cache().removeResource(MediaResourceIdentity.key(old.request.id, keyUrl))
        val before = cache().cacheSpace
        assertEquals("REFRESH_REQUIRED", (enqueue(app, url).exceptionOrNull() as MediaTransferException).reason)
        assertEquals(Download.STATE_COMPLETED, index.getDownload(old.request.id)!!.state)
        assertEquals(before, cache().cacheSpace)
        assertTrue(cache().keys.contains(MediaResourceIdentity.key(old.request.id, url)))
        assertFalse(cache().keys.contains(MediaResourceIdentity.key(old.request.id, keyUrl)))
        put(old.request.id, keyUrl, ByteArray(16) { it.toByte() })
        cache().removeResource(MediaResourceIdentity.key(old.request.id, "https://fixture.invalid/legacy/segment.bin"))
        assertEquals("REFRESH_REQUIRED", (enqueue(app, url).exceptionOrNull() as MediaTransferException).reason)
    }

    @Test fun legacyCompletedUnsupportedEncryptionIsNotSilentlyPromoted() {
        val app = initialize()
        val url = "https://fixture.invalid/legacy/unsupported.m3u8"
        val old = saved(url, Download.STATE_COMPLETED, 0)
        put(old.request.id, url, "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"key.bin\"\n#EXTINF:2,\nseg.bin\n#EXT-X-ENDLIST\n".toByteArray())
        val index = MediaOfflineDownloads.getManager(app).downloadIndex as DefaultDownloadIndex
        index.putDownload(old)
        assertEquals("REFRESH_REQUIRED", (enqueue(app, url).exceptionOrNull() as MediaTransferException).reason)
        assertNotNull(index.getDownload(old.request.id))
    }

    private fun initialize(): Context {
        val app: Context = RuntimeEnvironment.getApplication()
        var result: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { result = it }
        await { result != null }
        result!!.getOrThrow()
        return app
    }
    private fun saved(url: String, state: Int, stop: Int): Download {
        val request = DownloadRequest.Builder(MediaOfflineDownloads.stableId(url), Uri.parse(url))
            .setMimeType(MimeTypes.APPLICATION_M3U8).setData("HLS".toByteArray()).build()
        return Download(request, state, 1, 1, -1, stop,
            if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE)
    }
    private fun enqueue(app: Context, url: String): Result<MediaOfflineDownloads.AddResult> {
        var result: Result<MediaOfflineDownloads.AddResult>? = null
        MediaOfflineDownloads.enqueuePrepared(app, url, "HLS", requireConcurrent = true) { result = it }
        await { result != null }
        return result!!
    }
    private fun cache() = MediaOfflineDownloads::class.java.getDeclaredField("cache").apply { isAccessible = true }
        .get(MediaOfflineDownloads) as SimpleCache
    private fun put(id: String, url: String, bytes: ByteArray) {
        val source = CacheDataSource.Factory().setCache(cache())
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
            .setUpstreamDataSourceFactory(DataSource.Factory { ByteArrayDataSource(bytes) }).createDataSource()
        CacheWriter(source, DataSpec.Builder().setUri(url).build(), null, null).cache()
    }
    private fun await(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < until) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertTrue("production completion callback", condition())
    }
}
