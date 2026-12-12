package dev.omniflow.omniflow

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadataMutations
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
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Real AES HLS downloader, private cache, Media3 decryption, Transformer and MP4 extraction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAes128ExportTest {
    @Test fun savedAes128DefaultIvAndRotationBecomeCompleteMp4WithoutNetworkOrCodecs() {
        withCache { base, cache ->
            var reference: Parsed? = null
            for (mode in listOf("clear", "implicit", "mixed", "redirect")) {
                val url = if (mode == "redirect")
                    "$base/hls/master.m3u8?mode=redirect&target=/hls-aes/implicit/index.m3u8"
                    else "$base/hls-aes/$mode/index.m3u8"
                val request = request(url)
                val network = AtomicLong()
                val online = sources(cache, request.id, url, network, false)
                val offline = sources(cache, request.id, url, network, true)
                DefaultDownloaderFactory(online, Executor { it.run() }).createDownloader(request).download { _, _, _ -> }
                val before = network.get()
                assertTrue(before > 0)
                if (mode == "redirect") {
                    val cached = offline.createDataSource()
                    try {
                        cached.open(DataSpec.Builder().setUri(url).build())
                        assertEquals("Offline manifest restores the actual HTTP 302 target from cache metadata",
                            "$base/hls-aes/implicit/index.m3u8", cached.uri.toString())
                    } finally { cached.close() }
                    assertFalse("No key was downloaded under the obsolete pre-redirect directory",
                        cache.keys.contains(MediaResourceIdentity.key(request.id, "$base/keys/first.bin")))
                }
                if (mode != "clear") {
                    assertEquals(16, read(offline, "$base/hls-aes/keys/first.bin").size)
                    if (mode == "mixed") assertEquals(16, read(offline, "$base/hls-aes/keys/second.bin").size)
                }
                val output = temporary("$mode-aes")
                try {
                    val result = pumpClock { MediaAdaptiveExport.transmux(RuntimeEnvironment.getApplication(), request.toMediaItem(), offline, output) }
                    assertEquals(MimeTypes.VIDEO_H264, result.videoMimeType)
                    assertEquals(MimeTypes.AUDIO_AAC, result.audioMimeType)
                    val parsed = inspect(output)
                    assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), parsed.samples.keys)
                    assertTrue(parsed.samples.values.all { it > 100 })
                    assertTrue(parsed.durationUs in 23_900_000..24_200_000)
                    assertEquals(360, parsed.height)
                    if (reference == null) reference = parsed else {
                        assertEquals("AES preserves every clear-reference sample", reference.samples, parsed.samples)
                        assertEquals(reference.durationUs, parsed.durationUs)
                        assertEquals(reference.codecs, parsed.codecs)
                    }
                    assertEquals("cache-only export cannot fetch keys or segments", before, network.get())
                    val evidence = File("build/reports/merge-export", "AES128-$mode.mp4").apply { requireNotNull(parentFile).mkdirs() }
                    output.copyTo(evidence, overwrite = true)
                    println("MEDIA_AES_MERGE_EVIDENCE mode=$mode bytes=${output.length()} durationUs=${parsed.durationUs} samples=${parsed.samples} extraNetworkBytes=0")
                } finally { output.delete() }
            }
        }
    }

    @Test fun missingInvalidKeysAndMissingEncryptedSegmentsNeverCompleteOfflineExport() {
        withCache { base, cache ->
            val url = "$base/hls-aes/implicit/index.m3u8"
            val request = request(url)
            val network = AtomicLong()
            val online = sources(cache, request.id, url, network, false)
            val offline = sources(cache, request.id, url, network, true)
            DefaultDownloaderFactory(online, Executor { it.run() }).createDownloader(request).download { _, _, _ -> }
            val before = network.get()
            val keyUrl = "$base/hls-aes/keys/first.bin"
            val savedKey = read(offline, keyUrl)
            assertEquals(16, savedKey.size)
            try {
                for (length in listOf(15, 17, 24, 32)) {
                    replaceCached(cache, request.id, keyUrl, ByteArray(length) { 7 })
                    assertFailure("AES128_KEY_INVALID") { MediaAdaptiveExport.validateManifest(request.toMediaItem(), offline) }
                }
                cache.removeResource(MediaResourceIdentity.key(request.id, keyUrl))
                assertFailure("OFFLINE_INCOMPLETE") { MediaAdaptiveExport.validateManifest(request.toMediaItem(), offline) }
                replaceCached(cache, request.id, keyUrl, ByteArray(16) { 0x55 })
                assertTransmuxFails(request.toMediaItem(), offline)
                replaceCached(cache, request.id, keyUrl, savedKey)
                assertTrue(MediaAdaptiveExport.validateManifest(request.toMediaItem(), offline) > 0)
                val segmentKey = MediaResourceIdentity.key(request.id, "$base/hls-aes/implicit/seg_044.bin")
                assertTrue(cache.keys.contains(segmentKey))
                cache.removeResource(segmentKey)
                assertTransmuxFails(request.toMediaItem(), offline)
                assertEquals("failures do not silently re-fetch missing content", before, network.get())
            } finally { savedKey.fill(0) }
        }
    }

    @Test fun keyPreflightIsBoundedToSeventeenBytesAndDoesNotRequireRangeRequests() {
        val url = "https://media.example/vod.m3u8"
        val keyUrl = "https://media.example/secret.bin"
        val keyBytesRead = AtomicLong()
        val manifest = mediaManifest("#EXT-X-KEY:METHOD=AES-128,URI=\"secret.bin\"")
        val factory = routed(mapOf(url to manifest.toByteArray(), keyUrl to ByteArray(1024 * 1024) { 7 })) { spec, count ->
            if (spec.uri.toString() == keyUrl) {
                assertEquals(0L, spec.position)
                assertEquals(C.LENGTH_UNSET.toLong(), spec.length)
                keyBytesRead.addAndGet(count.toLong())
            }
        }
        assertFailure("AES128_KEY_INVALID") { MediaAdaptiveExport.validateManifest(item(url), factory) }
        assertEquals(17L, keyBytesRead.get())
    }

    @Test fun unsupportedEncryptionCannotDisappearFromTheParsedManifestOrThroughNone() {
        val url = "https://media.example/vod.m3u8"
        for (tag in listOf("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"secret.bin\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"secret.bin\",KEYFORMAT=\"vendor.example\"",
            "#EXT-X-KEY:METHOD=UNKNOWN,URI=\"secret.bin\"",
            "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"secret.bin\"")) {
            val manifest = mediaManifest("$tag\n#EXT-X-KEY:METHOD=NONE")
            assertFailure("ENCRYPTION_UNSUPPORTED") {
                MediaAdaptiveExport.validateManifest(item(url), routed(mapOf(url to manifest.toByteArray())))
            }
        }
    }

    @Test fun encryptedMasterMapByteRangeAndMalformedIvRemainUnsupported() {
        val root = "https://media.example/master.m3u8"
        val child = "https://media.example/media.m3u8"
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS=\"avc1.42c00d,mp4a.40.2\"\nmedia.m3u8\n"
        val key = "#EXT-X-KEY:METHOD=AES-128,URI=\"secret.bin\""
        assertFailure("AES128_LAYOUT_UNSUPPORTED") {
            MediaAdaptiveExport.validateManifest(item(root).buildUpon().setStreamKeys(listOf(StreamKey(0, 0, 0))).build(),
                routed(mapOf(root to master.toByteArray(), child to mediaManifest(key).toByteArray())))
        }
        for (layout in listOf("#EXT-X-MAP:URI=\"init.bin\"", "#EXT-X-BYTERANGE:188@0")) {
            assertFailure("AES128_LAYOUT_UNSUPPORTED") {
                MediaAdaptiveExport.validateManifest(item(child), routed(mapOf(child to mediaManifest("$key\n$layout").toByteArray())))
            }
        }
        for (iv in listOf("-1", "0xNOTHEX", "0x" + "1".repeat(33))) {
            assertFailure("AES128_MANIFEST_INVALID") {
                MediaAdaptiveExport.validateManifest(item(child), routed(mapOf(child to mediaManifest("$key,IV=$iv").toByteArray())))
            }
        }
    }

    private fun mediaManifest(key: String) = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:41\n$key\n#EXTINF:2,\nsegment.bin\n#EXT-X-ENDLIST\n"
    private fun item(url: String) = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
    private fun request(url: String) = DownloadRequest.Builder(MediaResourceIdentity.id(url), Uri.parse(url))
        .setMimeType(MimeTypes.APPLICATION_M3U8).build()
    private fun temporary(label: String) = File(RuntimeEnvironment.getApplication().cacheDir, "$label-${UUID.randomUUID()}.mp4")

    private fun assertFailure(code: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertNotNull("Expected fixed error $code", error)
        assertEquals(code, MediaAdaptiveExport.errorCode(error!!, false))
    }

    private fun assertTransmuxFails(item: MediaItem, factory: DataSource.Factory) {
        val scratch = temporary("invalid-aes")
        try {
            val result = runCatching { pumpClock { MediaAdaptiveExport.transmux(RuntimeEnvironment.getApplication(), item, factory, scratch) } }
            assertTrue("Incomplete or invalid encrypted media must not publish a successful export", result.isFailure)
        } finally { scratch.delete() }
    }

    private fun sources(cache: SimpleCache, id: String, root: String, network: AtomicLong, offline: Boolean): CacheDataSource.Factory {
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) network.addAndGet(bytesTransferred.toLong())
            }
        }
        return CacheDataSource.Factory().setCache(cache)
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
            .setUpstreamDataSourceFactory(if (offline) null else MediaHttpDataSources.factory(root, listener))
    }

    private fun read(factory: DataSource.Factory, uri: String): ByteArray =
        DataSourceInputStream(factory.createDataSource(), DataSpec.Builder().setUri(uri).build()).use { it.readBytes() }

    private fun replaceCached(cache: SimpleCache, id: String, url: String, bytes: ByteArray) {
        val key = MediaResourceIdentity.key(id, url)
        cache.removeResource(key)
        val mutation = ContentMetadataMutations()
        ContentMetadataMutations.setContentLength(mutation, C.LENGTH_UNSET.toLong())
        cache.applyContentMetadataMutations(key, mutation)
        val source = CacheDataSource.Factory().setCache(cache)
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
            .setUpstreamDataSourceFactory(DataSource.Factory { ByteArrayDataSource(bytes) }).createDataSource()
        CacheWriter(source, DataSpec.Builder().setUri(url).build(), null, null).cache()
    }

    private fun routed(resources: Map<String, ByteArray>, onRead: (DataSpec, Int) -> Unit = { _, _ -> }): DataSource.Factory =
        DataSource.Factory { object : DataSource {
            private var delegate: ByteArrayDataSource? = null
            private var spec: DataSpec? = null
            override fun addTransferListener(listener: TransferListener) = Unit
            override fun getUri(): Uri? = spec?.uri
            override fun open(dataSpec: DataSpec): Long {
                spec = dataSpec
                val bytes = resources[dataSpec.uri.toString()] ?: throw IOException("Synthetic cached resource is missing")
                return ByteArrayDataSource(bytes).also { delegate = it }.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(delegate).read(buffer, offset, length).also {
                if (it > 0) onRead(checkNotNull(spec), it)
            }
            override fun close() { delegate?.close(); delegate = null }
        } }

    private fun withCache(block: (String, SimpleCache) -> Unit) {
        val base = System.getProperty("omniflow.media.fixtureUrl")
        assumeTrue("Provide mediaFixtureBaseUrl with generated AES-128 fixtures", !base.isNullOrBlank())
        val app = RuntimeEnvironment.getApplication()
        val folder = File(app.cacheDir, "aes-export-${UUID.randomUUID()}")
        val database = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(folder, NoOpCacheEvictor(), database)
        try { block(base!!.trimEnd('/'), cache) }
        finally { cache.release(); database.close(); folder.deleteRecursively() }
    }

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

    private data class Parsed(val samples: MutableMap<Int, Int> = mutableMapOf(), val codecs: MutableMap<Int, String?> = mutableMapOf(),
        var durationUs: Long = 0, var height: Int = 0)
    private fun inspect(file: File): Parsed {
        val parsed = Parsed()
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                parsed.samples[type] = 0
                return object : TrackOutput by DummyTrackOutput() {
                    override fun format(format: Format) {
                        assertNull("Merged samples carry no DRM metadata", format.drmInitData)
                        parsed.codecs[type] = format.sampleMimeType
                        if (type == C.TRACK_TYPE_VIDEO) parsed.height = format.height
                    }
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        assertNull("Export contains clear container samples", cryptoData)
                        parsed.samples[type] = parsed.samples.getValue(type) + 1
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
