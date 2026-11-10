package dev.omniflow.omniflow

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DummyTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowStatFs
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Actual production manager/preflight/validated cache; no manually completed index or replacement downloader. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, instrumentedPackages = ["dev.omniflow.omniflow"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAes128DownloadTest {
    // Also runs if initialization fails before the test's guarded download/export section.
    // close is idempotent after its first call clears every released singleton reference.
    @After fun releaseStore() = MediaAesTestStoreIsolation.close(RuntimeEnvironment.getApplication())

    @Test fun productionManagerSavesAes128ThenPreparesAndExportsItsPrivateCacheWithoutHttp() {
        val configured = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Provide mediaFixtureBaseUrl with generated AES-128 fixtures", !configured.isNullOrBlank())
        val base = configured!!.trimEnd('/')
        val app: Context = RuntimeEnvironment.getApplication()
        // Model available storage and remove OS network scheduling from this HTTP/cache integration test.
        // Production requireSpace and MediaValidatedDataSource still run for every upstream resource.
        ShadowStatFs.registerStats(app.noBackupFilesDir, 2_000_000, 1_500_000, 1_500_000)
        var initialized: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { initialized = it }
        await("production cache and manager initialize") { initialized != null }
        initialized!!.getOrThrow()
        val manager = MediaOfflineDownloads.getManager(app)
        var lastException: Exception? = null
        val listener = object : DownloadManager.Listener {
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                if (finalException != null) lastException = finalException
            }
        }
        manager.addListener(listener)
        MediaOfflineDownloads.setWifiOnly(app, false)
        manager.setRequirements(Requirements(0))
        MediaNetworkStats.resetCounters()
        var testFailure: Throwable? = null
        try {
            await("production manager index initialized") { manager.isInitialized }
            var reference: Parsed? = null
            var longReference: Parsed? = null
            for (mode in listOf("implicit", "mixed", "long-clear", "long")) {
                val url = "$base/hls-aes/$mode/index.m3u8"
                val request = MediaOfflineDownloads.request(url, "HLS")
                MediaOfflineDownloads.rememberHeaders(app, url, emptyMap(), "HLS")
                val cache = field("cache") as SimpleCache
                val warm = if (mode == "long") warmLongPlaybackCache(app, cache, request.id, url) else null
                lastException = null
                manager.addDownload(request)
                manager.resumeDownloads()
                await("production AES download reaches a terminal state ($mode)") {
                    manager.downloadIndex.getDownload(request.id)?.state in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED)
                }
                val saved = checkNotNull(manager.downloadIndex.getDownload(request.id))
                assertEquals("production failure=${MediaOfflineDownloads.lastFailure(app, request.id)}; cause=$lastException",
                    Download.STATE_COMPLETED, saved.state)
                assertNull(lastException)
                assertTrue("manager persisted actual transferred bytes", saved.bytesDownloaded > 0)
                assertEquals(request.uri, saved.request.uri)
                assertEquals(MimeTypes.APPLICATION_M3U8, saved.request.mimeType)
                await("download workers finish ($mode)") { manager.isIdle }

                if (warm != null) {
                    assertTrue("saving fetches the remaining long-stream segments",
                        MediaNetworkStats.snapshot().downloadNetwork > warm.beforeSave.downloadNetwork)
                    assertEquals("download does not re-fetch byte ranges already fetched for temporary playback",
                        warm.beforeSave.suspectedOverlap, MediaNetworkStats.snapshot().suspectedOverlap)
                    assertTrue("every referenced long-stream segment is now complete in the same private cache",
                        warm.segmentUris.all { fullyCached(cache, request.id, it) })
                    println("MEDIA_AES_CACHE_TO_SAVE_EVIDENCE manifestBytes=${warm.manifestBytes}" +
                        " segments=${warm.segmentUris.size} previouslyCached=${warm.cachedSegments}" +
                        " completedSegments=${warm.segmentUris.size} repeatedPlayerDownloadBytes=0")
                }
                val rootMetadata = cache.getContentMetadata(MediaResourceIdentity.key(request.id, url))
                assertTrue("production MediaValidatedDataSource persisted the origin ETag",
                    rootMetadata.get("custom_media_etag", "").orEmpty().isNotBlank())
                val keys = if (mode == "long-clear") emptyList() else
                    listOf("first") + if (mode == "mixed") listOf("second") else emptyList()
                keys.forEach { name ->
                    val key = MediaResourceIdentity.key(request.id, "$base/hls-aes/keys/$name.bin")
                    assertEquals(16L, ContentMetadata.getContentLength(cache.getContentMetadata(key)))
                    assertTrue("full 16-byte key is present in the production private cache", cache.isCached(key, 0, 16))
                }
                val before = MediaNetworkStats.snapshot()
                assertTrue("production network observer saw HTTP download bodies", before.downloadNetwork > 0)

                val factory = onIo {
                    MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly = true, url = url, kind = "HLS")
                }
                val playbackItem = MediaOfflineDownloads.playbackItem(app, url, "HLS")
                val formats = prepare(factory.createMediaSource(playbackItem))
                assertTrue(formats.any { it.sampleMimeType == MimeTypes.VIDEO_H264 })
                assertTrue(formats.any { it.sampleMimeType == MimeTypes.AUDIO_AAC })
                assertTrue(formats.all { it.drmInitData == null })

                val export = MediaOfflineDownloads.adaptiveExportSource(app, request.id)
                val scratch = File(app.cacheDir, "aes-production-$mode-${UUID.randomUUID()}.mp4")
                try {
                    val result = onIo {
                        MediaAdaptiveExport.transmux(app, export.download.request.toMediaItem(), export.dataSourceFactory, scratch)
                    }
                    assertEquals(MimeTypes.VIDEO_H264, result.videoMimeType)
                    assertEquals(MimeTypes.AUDIO_AAC, result.audioMimeType)
                    val parsed = inspect(scratch)
                    assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), parsed.samples.keys)
                    assertTrue(parsed.samples.values.all { it > 100 })
                    assertTrue(parsed.durationUs in 23_900_000..24_200_000)
                    assertEquals(360, parsed.height)
                    if (mode == "long-clear") longReference = parsed else if (mode == "long") {
                        val clear = checkNotNull(longReference)
                        assertEquals("long AES preserves all samples of its own 25 fps clear reference", clear.samples, parsed.samples)
                        assertEquals(clear.durationUs, parsed.durationUs)
                    } else if (reference == null) reference = parsed else {
                        assertEquals(reference.samples, parsed.samples)
                        assertEquals(reference.durationUs, parsed.durationUs)
                    }
                    val evidence = File("build/reports/merge-export", "AES128-production-$mode.mp4")
                    checkNotNull(evidence.parentFile).mkdirs()
                    scratch.copyTo(evidence, overwrite = true)
                    println("MEDIA_AES_PRODUCTION_EVIDENCE mode=$mode state=COMPLETED bytes=${saved.bytesDownloaded}" +
                        " durationUs=${parsed.durationUs} samples=${parsed.samples} extraNetworkBytes=0")
                } finally {
                    export.reference.close()
                    scratch.delete()
                }
                val after = MediaNetworkStats.snapshot()
                assertEquals("offline preparation and export never reopen HTTP", before.downloadNetwork, after.downloadNetwork)
                assertEquals(before.playerNetwork, after.playerNetwork)
                assertEquals(before.trackedNetworkRequests, after.trackedNetworkRequests)
                assertTrue("production player/export factories consumed cached bytes", after.playerCacheRead > before.playerCacheRead)
            }
        } catch (failure: Throwable) {
            testFailure = failure
            throw failure
        } finally {
            runCatching { MediaAesTestStoreIsolation.close(app) }.exceptionOrNull()?.let { cleanupFailure ->
                val original = testFailure
                if (original == null) throw cleanupFailure else original.addSuppressed(cleanupFailure)
            }
        }
    }

    private data class WarmCache(val manifestBytes: Int, val segmentUris: Set<String>, val cachedSegments: Int,
                                 val beforeSave: MediaNetworkStats.Snapshot)

    private fun warmLongPlaybackCache(app: Context, cache: SimpleCache, id: String, url: String): WarmCache {
        assertNull("start as temporary playback without a saved download", MediaOfflineDownloads.getManager(app).downloadIndex.getDownload(id))
        val factory = onIo { MediaOfflineDownloads.mediaSourceFactory(app, cacheOnly = false, url = url, kind = "HLS") }
        val formats = prepare(factory.createMediaSource(MediaOfflineDownloads.playbackItem(app, url, "HLS")))
        assertTrue(formats.any { it.sampleMimeType == MimeTypes.VIDEO_H264 })
        assertTrue(formats.any { it.sampleMimeType == MimeTypes.AUDIO_AAC })
        // Read-only inspection of the actual playback cache; no fixture bytes or index rows are injected.
        val cacheOnly = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null)
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
        val bytes = DataSourceInputStream(cacheOnly.createDataSource(), DataSpec.Builder().setUri(url).build()).use { it.readBytes() }
        assertTrue("fixture exceeds the old 32 KiB manifest ceiling", bytes.size > 32768)
        val inspected = MediaHlsAes128Policy.inspect(url, bytes.toString(Charsets.UTF_8))
        val segmentUris = inspected.resolvedSegmentUris().toSet()
        assertTrue(inspected.encrypted)
        assertEquals(1, inspected.keyUris.size)
        assertTrue("fixture exceeds the old 256-segment ceiling and the user's 291-segment case", segmentUris.size >= 291)
        await("temporary playback commits at least one complete media segment") {
            segmentUris.any { fullyCached(cache, id, it) }
        }
        val cached = segmentUris.count { fullyCached(cache, id, it) }
        assertTrue("temporary playback leaves actual missing segments for save to fetch", cached < segmentUris.size)
        val beforeSave = MediaNetworkStats.snapshot()
        assertTrue("warmup used the production HTTP player source", beforeSave.playerNetwork > 0)
        return WarmCache(bytes.size, segmentUris, cached, beforeSave)
    }

    private fun fullyCached(cache: SimpleCache, id: String, url: String): Boolean {
        val key = MediaResourceIdentity.key(id, url)
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    /** Only renderer capability reporting is synthetic; the source, loaders, decryption and tracks are real. */
    private fun prepare(source: MediaSource): List<Format> {
        val renderers = RenderersFactory { _, _, _, _, _ ->
            arrayOf(CapabilityRenderer(C.TRACK_TYPE_VIDEO), CapabilityRenderer(C.TRACK_TYPE_AUDIO))
        }
        val helper = DownloadHelper.Factory().setRenderersFactory(renderers).create(source)
        var prepared: Result<List<Format>>? = null
        try {
            helper.prepare(object : DownloadHelper.Callback {
                override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                    prepared = runCatching {
                        check(tracksInfoAvailable)
                        assertEquals(1, helper.periodCount)
                        helper.getTracks(0).groups.flatMap { group -> (0 until group.length).map(group::getTrackFormat) }
                    }
                }
                override fun onPrepareError(helper: DownloadHelper, e: IOException) { prepared = Result.failure(e) }
            })
            await("production cache-only source prepares actual AES tracks") { prepared != null }
            return prepared!!.getOrThrow()
        } finally { helper.release() }
    }

    private class CapabilityRenderer(private val type: Int) : BaseRenderer(type) {
        override fun getName() = "ProductionAesFixtureCapabilities$type"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
        override fun isReady() = true
        override fun isEnded() = false
    }

    private fun field(name: String): Any? = MediaOfflineDownloads::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(MediaOfflineDownloads)

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            ShadowSystemClock.advanceBy(Duration.ofMillis(20))
            Thread.sleep(5)
        }
        assertTrue(label, condition())
    }

    private fun <T> onIo(block: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        val future = executor.submit<T> { block() }
        try {
            await("production IO operation completes") { future.isDone }
            return future.get(1, TimeUnit.SECONDS)
        } finally { executor.shutdownNow() }
    }

    private data class Parsed(val samples: MutableMap<Int, Int> = mutableMapOf(), var durationUs: Long = 0, var height: Int = 0)

    private fun inspect(file: File): Parsed {
        val result = Parsed()
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                result.samples[type] = 0
                return object : TrackOutput by DummyTrackOutput() {
                    override fun format(format: Format) {
                        assertNull(format.drmInitData)
                        if (type == C.TRACK_TYPE_VIDEO) result.height = format.height
                    }
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        assertNull(cryptoData)
                        result.samples[type] = result.samples.getValue(type) + 1
                    }
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { result.durationUs = seekMap.durationUs }
        })
        try {
            RandomAccessFile(file, "r").use { input ->
                val reader = DataReader { buffer, offset, length -> input.read(buffer, offset, length) }
                var source = DefaultExtractorInput(reader, 0, input.length())
                val position = PositionHolder()
                while (true) when (extractor.read(source, position)) {
                    Extractor.RESULT_END_OF_INPUT -> return result
                    Extractor.RESULT_SEEK -> { input.seek(position.position); source = DefaultExtractorInput(reader, position.position, input.length()) }
                }
            }
        } finally { extractor.release() }
    }
}

/** Tear down the real AES test backend completely when Robolectric reuses its sandbox. */
internal object MediaAesTestStoreIsolation {
    fun close(app: Context) {
        val failures = mutableListOf<Throwable>()
        fun cleanup(block: () -> Unit) {
            try { block() } catch (failure: Throwable) { failures.add(failure) }
        }
        cleanup {
            (field("networkCallback") as? ConnectivityManager.NetworkCallback)?.let {
                (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            }
        }
        cleanup { (field("main") as Handler).removeCallbacksAndMessages(null) }
        cleanup { (field("manager") as? DownloadManager)?.release() }
        // DownloadManager.release joins its own worker; initialization/removal has a separate IO
        // executor. Drain that executor before closing its cache and remove any UI callbacks it posted.
        cleanup { (field("io") as ExecutorService).submit { }.get(10, TimeUnit.SECONDS) }
        cleanup { (field("main") as Handler).removeCallbacksAndMessages(null) }
        cleanup { (field("cache") as? SimpleCache)?.release() }
        cleanup { (field("database") as? StandaloneDatabaseProvider)?.close() }
        // Always clear every fast-path reference, even if one resource release failed above.
        listOf("manager", "cache", "boundedCache", "database", "networkCallback").forEach { name ->
            cleanup { setField(name, null) }
        }
        cleanup {
            synchronized(checkNotNull(field("references"))) {
                (field("readers") as MutableMap<*, *>).clear()
                (field("deleting") as MutableSet<*>).clear()
            }
        }
        cleanup {
            synchronized(checkNotNull(field("rootValidationLock"))) {
                (field("verifiedRoots") as MutableSet<*>).clear()
            }
        }
        cleanup { (field("preparing") as MutableMap<*, *>).clear() }
        cleanup {
            val validated = MediaValidatedDataSource::class.java.getDeclaredField("validatedInProcess")
                .apply { isAccessible = true }.get(null) as MutableSet<*>
            validated.clear()
        }
        cleanup { MediaNetworkStats.resetCounters() }
        cleanup { ShadowStatFs.unregisterStats(app.noBackupFilesDir) }
        // These AES tests never start DownloadService, so they do not create a Media3 service helper.
        // Keep the shared executors alive: the next test can construct a fresh backend on them.
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private fun field(name: String): Any? = MediaOfflineDownloads::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.get(MediaOfflineDownloads)

    private fun setField(name: String, value: Any?) = MediaOfflineDownloads::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.set(MediaOfflineDownloads, value)
}
