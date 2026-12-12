package dev.omniflow.omniflow

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.common.DataReader
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Real download/cache/Transformer/muxer/extractor; it does not claim hardware decoding or SAF coverage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAdaptiveExportTest {
    @Test fun savedHlsAndDashBecomeCompleteMp4WithoutNetworkOrCodecs() {
        withCache { base, cache, database ->
            for (kind in listOf("HLS", "DASH")) {
                val url = base + if (kind == "HLS") "/hls/master.m3u8" else "/dash/manifest.mpd"
                val id = MediaResourceIdentity.id(url)
                val request = DownloadRequest.Builder(id, Uri.parse(url))
                    .setMimeType(if (kind == "HLS") MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD)
                    .setStreamKeys(if (kind == "HLS") listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 1))
                        else listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 0))).build()
                val networkBytes = AtomicLong()
                val counter = object : TransferListener {
                    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                        if (isNetwork) networkBytes.addAndGet(bytesTransferred.toLong())
                    }
                }
                fun sources(offline: Boolean): CacheDataSource.Factory = CacheDataSource.Factory().setCache(cache)
                    .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
                    .setUpstreamDataSourceFactory(if (offline) null else MediaHttpDataSources.factory(url, counter))
                DefaultDownloaderFactory(sources(false), Executor { it.run() }).createDownloader(request).download { _, _, _ -> }
                val before = networkBytes.get(); assertTrue(before > 0)
                val output = File(RuntimeEnvironment.getApplication().cacheDir, "$kind-merged-${UUID.randomUUID()}.mp4")
                try {
                    val result = pumpClock { MediaAdaptiveExport.transmux(RuntimeEnvironment.getApplication(), request.toMediaItem(), sources(true), output) }
                    assertEquals(MimeTypes.VIDEO_H264, result.videoMimeType)
                    assertEquals(MimeTypes.AUDIO_AAC, result.audioMimeType)
                    assertEquals("cache-only export made no HTTP reads", before, networkBytes.get())
                    val parsed = inspect(output)
                    assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), parsed.types.toSet())
                    assertTrue("complete fixture duration", parsed.durationUs in 23_900_000..24_200_000)
                    assertTrue("both tracks have samples", parsed.samples.values.all { it > 100 })
                    assertEquals(if (kind == "HLS") 180 else 360, parsed.height)
                    val evidence = File("build/reports/merge-export", "$kind.mp4").apply { requireNotNull(parentFile).mkdirs() }
                    output.copyTo(evidence, overwrite = true)
                    println("MEDIA_MERGE_EVIDENCE kind=$kind bytes=${output.length()} durationUs=${parsed.durationUs} tracks=${parsed.types} samples=${parsed.samples} extraNetworkBytes=${networkBytes.get() - before}")
                    // A completed index record cannot hide a missing media segment.
                    val segmentUrl = base + if (kind == "HLS") "/hls/low/seg_003.m4s" else "/dash/chunk-stream0-00004.m4s"
                    val segmentKey = MediaResourceIdentity.key(id, segmentUrl)
                    assertTrue("known segment was actually cached", cache.keys.contains(segmentKey))
                    cache.removeResource(segmentKey)
                    val broken = File(output.parentFile, "broken-$kind.mp4")
                    try {
                        assertTrue(runCatching { pumpClock { MediaAdaptiveExport.transmux(RuntimeEnvironment.getApplication(), request.toMediaItem(), sources(true), broken) } }.isFailure)
                        assertEquals(before, networkBytes.get())
                    } finally { broken.delete() }
                } finally { output.delete() }
            }
        }
    }

    @Test fun liveUnsupportedEncryptionAndGapHlsAreRejectedBeforeSamplePipeline() {
        val prefix = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n"
        fun rejected(manifest: String, expected: String) {
            val item = MediaItem.Builder().setUri("https://media.example/vod.m3u8").setMimeType(MimeTypes.APPLICATION_M3U8).build()
            val error = runCatching { MediaAdaptiveExport.validateManifest(item, DataSource.Factory { ByteArrayDataSource(manifest.toByteArray()) }) }.exceptionOrNull()
            assertNotNull(error)
            assertEquals(expected, MediaAdaptiveExport.errorCode(error!!, false))
        }
        rejected(prefix + "#EXTINF:5,\nsegment.ts\n", "NOT_VOD")
        rejected(prefix + "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"secret.key\"\n#EXTINF:5,\nsegment.ts\n#EXT-X-ENDLIST\n", "ENCRYPTION_UNSUPPORTED")
        rejected(prefix + "#EXT-X-GAP\n#EXTINF:5,\nsegment.ts\n#EXT-X-ENDLIST\n", "OFFLINE_INCOMPLETE")
    }

    @Test fun discontinuousHlsAndCancelledJobsDoNotWriteOutput() {
        val item = MediaItem.Builder().setUri("https://media.example/vod.m3u8").setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\none.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:5,\ntwo.ts\n#EXT-X-ENDLIST\n"
        val factory = DataSource.Factory { ByteArrayDataSource(manifest.toByteArray()) }
        val error = runCatching { MediaAdaptiveExport.validateManifest(item, factory) }.exceptionOrNull()!!
        assertEquals("EXPORT_TIMELINE_UNSUPPORTED", MediaAdaptiveExport.errorCode(error, false))
        val cancelled = AtomicBoolean(true)
        val output = File(RuntimeEnvironment.getApplication().cacheDir, "cancelled.mp4")
        val cancelledError = runCatching { MediaAdaptiveExport.transmux(RuntimeEnvironment.getApplication(), item, factory, output, cancelled) }.exceptionOrNull()!!
        assertEquals("EXPORT_CANCELLED", MediaAdaptiveExport.errorCode(cancelledError, false))
        assertFalse(output.exists())
    }

    @Test fun codecFallbackIsExplicitlyForbiddenAndErrorsNeverEchoUrls() {
        val error = runCatching { MediaAdaptiveExport.NoCodecs.createForAudioEncoding(Format.Builder().setSampleMimeType("audio/unknown").build(), null) }.exceptionOrNull()!!
        assertEquals("EXPORT_CODEC_UNSUPPORTED", MediaAdaptiveExport.errorCode(error, false))
        assertEquals("EXPORT_FAILED", MediaAdaptiveExport.errorCode(IllegalStateException("https://example.com/?secret=123"), false))
        assertFalse(MediaUiErrors.describe(MediaTransferException("EXPORT_FAILED")).contains("secret"))
    }

    @Test fun cancellationClosesBlockedDestinationAndCannotReportSuccess() {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "copy-cancel.bin").apply { writeBytes(ByteArray(128 * 1024) { 7 }) }
        val entered = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val control = MediaAdaptiveExport.CopyControl()
        val stream = object : java.io.OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                entered.countDown()
                assertTrue("cancellation closed the blocked provider", closed.await(5, TimeUnit.SECONDS))
                throw java.io.IOException("provider closed")
            }
            override fun close() { closed.countDown() }
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<Result<Long>> { runCatching { MediaAdaptiveExport.copyFile(file, control, { stream }) } }
            assertTrue(entered.await(5, TimeUnit.SECONDS)); control.cancel()
            val result = future.get(5, TimeUnit.SECONDS)
            assertTrue(result.isFailure)
            assertNull(control.output)
            assertEquals("EXPORT_CANCELLED", MediaAdaptiveExport.errorCode(result.exceptionOrNull()!!, control.cancelled.get()))
        } finally { executor.shutdownNow(); file.delete() }
    }

    @Test fun completeCopyAndFailureCloseOutputWithoutChangingSource() {
        val bytes = ByteArray(8192) { (it % 251).toByte() }
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "copy-source.bin").apply { writeBytes(bytes) }
        try {
            val output = java.io.ByteArrayOutputStream()
            assertEquals(bytes.size.toLong(), MediaAdaptiveExport.copyFile(file, MediaAdaptiveExport.CopyControl(), { output }))
            assertArrayEquals(bytes, output.toByteArray())
            var closed = false
            val failed = runCatching { MediaAdaptiveExport.copyFile(file, MediaAdaptiveExport.CopyControl(), { object : java.io.OutputStream() {
                override fun write(value: Int) { throw java.io.IOException("full") }
                override fun close() { closed = true }
            } }) }
            assertTrue(failed.isFailure); assertTrue(closed); assertArrayEquals(bytes, file.readBytes())
        } finally { file.delete() }
    }

    @Test fun savedNamesAreBoundedAndSuggestedFilenamesCannotContainPaths() {
        val app = RuntimeEnvironment.getApplication()
        MediaOfflineDownloads.rememberTitle(app, "test-id", "视频标题\n测试")
        assertEquals("视频标题 测试", MediaOfflineDownloads.savedTitle(app, "test-id"))
        assertEquals("课程_片段_01.mp4", MediaDownloadListPolicy.exportFilename("课程/片段:01", "abcd", "mp4"))
        assertEquals("OmniFlow_abcdefgh.mp4", MediaDownloadListPolicy.exportFilename(" . ", "abcdefghijk", "mp4"))
        assertTrue(MediaDownloadListPolicy.exportFilename("长".repeat(300), "id", "mp4").toByteArray().size < 255)
        assertEquals("OmniFlow_CON.mp4", MediaDownloadListPolicy.exportFilename("CON", "id", "mp4"))
    }

    @Test fun cancelledProgressAndLateCancelCannotOverwriteTerminalState() {
        val cancelled = MediaAdaptiveExport.Job("cancelled")
        cancelled.progress("合并中", 20)
        cancelled.cancel()
        cancelled.progress("迟到进度", 95)
        assertTrue(cancelled.snapshot.cancelling)
        assertFalse(cancelled.finishSuccess(20))
        val completed = MediaAdaptiveExport.Job("completed")
        assertTrue(completed.finishSuccess(100))
        val terminal = completed.snapshot
        completed.cancel(); completed.progress("迟到进度", 10)
        assertEquals(terminal, completed.snapshot)
        assertFalse(completed.cancelled.get())
    }

    private fun withCache(block: (String, SimpleCache, StandaloneDatabaseProvider) -> Unit) {
        val base = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Provide mediaFixtureBaseUrl for real adaptive MP4 export", !base.isNullOrBlank())
        val app = RuntimeEnvironment.getApplication()
        val folder = File(app.cacheDir, "export-fixture-${UUID.randomUUID()}")
        val database = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(folder, NoOpCacheEvictor(), database)
        try { block(base!!.trimEnd('/'), cache, database) }
        finally { cache.release(); database.close(); folder.deleteRecursively() }
    }

    /** PAUSED-mode clocks do not advance on wall-clock sleep; tick scheduled ExoPlayer work explicitly. */
    private fun <T> pumpClock(block: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        val future = executor.submit<T> { block() }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        try {
            while (!future.isDone && System.nanoTime() < until) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(20))
                Thread.sleep(5)
            }
            return future.get(1, TimeUnit.SECONDS)
        } finally { executor.shutdownNow() }
    }

    private data class Parsed(val types: MutableList<Int> = mutableListOf(), val samples: MutableMap<Int, Int> = mutableMapOf(),
                              var durationUs: Long = 0, var height: Int = 0)
    private fun inspect(file: File): Parsed {
        val parsed = Parsed()
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                parsed.types.add(type); parsed.samples[id] = 0
                val delegate = DummyTrackOutput()
                return object : TrackOutput by delegate {
                    override fun format(format: Format) { if (type == C.TRACK_TYPE_VIDEO) parsed.height = format.height }
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        parsed.samples[id] = parsed.samples.getValue(id) + 1
                    }
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { parsed.durationUs = seekMap.durationUs }
        })
        try { RandomAccessFile(file, "r").use { input ->
            val reader = DataReader { buffer, offset, length -> input.read(buffer, offset, length) }
            var source = DefaultExtractorInput(reader, 0, input.length())
            val position = PositionHolder()
            while (true) when (extractor.read(source, position)) {
                Extractor.RESULT_END_OF_INPUT -> return parsed
                Extractor.RESULT_SEEK -> { input.seek(position.position); source = DefaultExtractorInput(reader, position.position, input.length()) }
            }
        } } finally { extractor.release() }
    }
}
