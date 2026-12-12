package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadProgress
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaDownloadDailyTest {
    @Test fun filteringAndPagingReachAnOlderSavedItemBeyondTheOriginalHundred() {
        val all = (0..149).map { download("item-$it", if (it % 2 == 0) Download.STATE_COMPLETED else Download.STATE_STOPPED, it.toLong()) }
        val saved = MediaDownloadListPolicy.page(all, MediaDownloadListPolicy.Query(state = "saved", sort = "oldest", page = 2))
        assertEquals(75, saved.total); assertEquals(3, saved.pages); assertEquals(15, saved.items.size)
        val found = MediaDownloadListPolicy.page(all, MediaDownloadListPolicy.Query(text = "item-0/", state = "saved"))
        assertEquals("item-0", found.items.single().request.id)
        val outOfRange = MediaDownloadListPolicy.page(all, MediaDownloadListPolicy.Query(state = "failed", page = 99))
        assertEquals(0, outOfRange.index); assertTrue(outOfRange.items.isEmpty())
    }

    @Test fun completeIndexSnapshotHasNoUiTruncationAndLiveStateOverridesPersistedState() {
        val app: Context = RuntimeEnvironment.getApplication()
        val db = StandaloneDatabaseProvider(app)
        try {
            val index = DefaultDownloadIndex(db, "full_list_test")
            (0..149).forEach { index.putDownload(download("item-$it", Download.STATE_COMPLETED, it.toLong())) }
            val live = download("item-149", Download.STATE_STOPPED, 200)
            val result = MediaOfflineDownloads.scanAllDownloads(MediaOfflineDownloads.ListSource(index, listOf(live)))
            assertEquals(150, result.size)
            assertEquals(Download.STATE_STOPPED, result.first { it.request.id == live.request.id }.state)
        } finally { db.close() }
    }

    @Test fun selectionCancellationCannotCancelAlreadySubmittedTaskAndRequiresCompletePeriodChoices() {
        var submitted = 0
        val cancelled = MediaOfflineDownloads.SaveControl { submitted++ }
        cancelled.cancel()
        assertEquals("SELECTION_CANCELLED", (runCatching { cancelled.beginSubmission() }.exceptionOrNull() as MediaTransferException).reason)
        val active = MediaOfflineDownloads.SaveControl { submitted++ }
        active.beginSubmission(); active.cancel()
        assertEquals(1, submitted); assertFalse(active.cancelled); assertTrue(active.submitted)
        val video = MediaOfflineDownloads.AdaptiveTrackOption("v", 0, 0, 0, 0, C.TRACK_TYPE_VIDEO, "360p", true)
        val audio = MediaOfflineDownloads.AdaptiveTrackOption("a", 0, 1, 0, 0, C.TRACK_TYPE_AUDIO, "中文", true)
        val catalog = MediaOfflineDownloads.AdaptiveTrackCatalog(listOf(video, audio), 1)
        assertTrue(runCatching { MediaOfflineDownloads.validateAdaptiveSelection(catalog, setOf("v")) }.isFailure)
        assertEquals(2, MediaOfflineDownloads.validateAdaptiveSelection(catalog, setOf("v", "a")).size)
    }

    @Test fun failedInitializationReportsStorageErrorOnceWithoutReopeningTheBrokenCacheOnMain() {
        val attempts = AtomicInteger()
        val app: Context = RuntimeEnvironment.getApplication()
        val broken = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File {
                attempts.incrementAndGet()
                throw IllegalStateException("fixture storage unavailable")
            }
        }
        var outcome: Result<MediaOfflineDownloads.AddResult>? = null
        var callbacks = 0
        MediaOfflineDownloads.enqueuePrepared(broken, "https://fixture.invalid/movie.mp4", "VIDEO", requireConcurrent = true) {
            callbacks++; outcome = it
        }
        await("failed save receives a completion") { outcome != null }
        assertEquals("STORAGE_ERROR", (outcome!!.exceptionOrNull() as MediaTransferException).reason)
        assertEquals(1, callbacks)
        assertEquals("no second cache access from the completion callback", 1, attempts.get())
    }

    @Test fun blockedActualSafExportDoesNotBlockInitializationAndProtectsItsCacheReader() {
        val app: Context = RuntimeEnvironment.getApplication()
        var initialized: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { initialized = it }
        await("initial engine") { initialized != null }
        initialized!!.getOrThrow()
        val manager = MediaOfflineDownloads.getManager(app)
        val cache = MediaOfflineDownloads::class.java.getDeclaredField("cache").apply { isAccessible = true }
            .get(MediaOfflineDownloads) as SimpleCache
        val url = "https://fixture.invalid/export.mp4"
        val headers = mapOf("User-Agent" to "FixtureBrowser/1")
        val id = MediaOfflineDownloads.stableId(url, headers)
        MediaOfflineDownloads.rememberHeaders(app, url, headers)
        val key = MediaResourceIdentity.key(id, url)
        val body = ByteArray(128 * 1024) { (it % 251).toByte() }
        val source = CacheDataSource.Factory().setCache(cache).setCacheKeyFactory(CacheKeyFactory { key })
            .setUpstreamDataSourceFactory(DataSource.Factory { ByteArrayDataSource(body) }).createDataSource()
        CacheWriter(source, DataSpec.Builder().setUri(url).setLength(body.size.toLong()).build(), null, null).cache()
        cache.applyContentMetadataMutations(key, ContentMetadataMutations().apply {
            ContentMetadataMutations.setContentLength(this, body.size.toLong())
        })
        val request = DownloadRequest.Builder(id, Uri.parse(url)).setData("VIDEO".toByteArray()).build()
        (manager.downloadIndex as DefaultDownloadIndex).putDownload(Download(request, Download.STATE_COMPLETED,
            1, 1, body.size.toLong(), 0, Download.FAILURE_REASON_NONE))
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val output = object : ByteArrayOutputStream() {
            private val first = AtomicBoolean(true)
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (first.compareAndSet(true, false)) { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
                super.write(bytes, offset, length)
            }
        }
        val uri = Uri.parse("content://export.test/target")
        shadowOf(app.contentResolver).registerOutputStream(uri, output)
        var exported: Result<Long>? = null
        try {
            MediaOfflineDownloads.exportProgressive(app, id, uri) { exported = it }
            assertTrue("actual export reached its SAF output", entered.await(5, TimeUnit.SECONDS))
            var readyAgain = false
            MediaOfflineDownloads.initialize(app) { it.getOrThrow(); readyAgain = true }
            await("initialization remains responsive while export is blocked") { readyAgain }
            assertNull(exported)
            val blocked = runCatching { MediaOfflineDownloads.remove(app, id) }.exceptionOrNull() as MediaTransferException
            assertEquals("RESOURCE_IN_USE", blocked.reason)
            assertNotNull(manager.downloadIndex.getDownload(id))
            assertEquals(headers, MediaOfflineDownloads.requestHeaders(app, id))
        } finally {
            release.countDown()
            await("export finished") { exported != null }
        }
        assertEquals(body.size.toLong(), exported!!.getOrThrow())
        assertArrayEquals(body, output.toByteArray())
    }

    private fun download(id: String, state: Int, updated: Long): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("https://fixture.invalid/$id/movie.mp4")).setData("VIDEO".toByteArray()).build()
        return Download(request, state, 1, updated, 1024,
            if (state == Download.STATE_STOPPED) MediaStoragePolicy.USER_PAUSE else 0,
            if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE,
            DownloadProgress().apply { bytesDownloaded = updated; percentDownloaded = 1f })
    }
    private fun await(label: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        assertTrue(label, condition())
    }
}
