package dev.omniflow.omniflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import dev.omniflow.media.MediaTrialCacheDataSource
import dev.omniflow.media.MediaTrialPlaybackContract
import dev.omniflow.media.MediaTrialPlaybackState
import dev.omniflow.media.MediaTrialPlayerOwner
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowStatFs
import java.net.InetAddress
import java.net.ServerSocket
import java.io.IOException
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [MediaAutoCacheTest.AtomicReplaceShadow::class], instrumentedPackages = ["dev.omniflow.omniflow", "dev.omniflow.media"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaAutoCacheTest {
    /** Match Android/POSIX atomic replacement; Windows File.renameTo cannot replace an existing base. */
    @org.robolectric.annotation.Implements(android.util.AtomicFile::class, minSdk = 29)
    class AtomicReplaceShadow {
        companion object {
            @JvmStatic @org.robolectric.annotation.Implementation
            fun rename(source: java.io.File, target: java.io.File) {
                java.nio.file.Files.move(source.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val worker = Executors.newSingleThreadExecutor()
    @Before fun setup() {
        ShadowStatFs.registerStats(app.noBackupFilesDir, 2_000_000, 1_500_000, 1_500_000)
        MediaPrivateRequestContext.testCodec = object : MediaPrivateRequestContext.Codec {
            private val key = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
            override fun seal(bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, key); iv + doFinal(bytes)
            }
            override fun open(bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                doFinal(bytes.copyOfRange(12, bytes.size))
            }
        }
        MediaPrivateRequestContext.testFactory = { value, listener ->
            OkHttpDataSource.Factory(MediaPrivateRequestContext.scopedClient(value, OkHttpClient(), false))
                .apply { if (listener != null) setTransferListener(listener) }
        }
        var ready: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { ready = it }
        await { ready != null }; ready!!.getOrThrow()
        MediaOfflineDownloads.setWifiOnly(app, false)
        MediaOfflineDownloads.getManager(app).setRequirements(Requirements(0))
        MediaNetworkStats.resetCounters()
    }
    @After fun cleanup() {
        val io = field(MediaAutoCache, "io") as ExecutorService
        io.submit {}.get(10, TimeUnit.SECONDS)
        (field(MediaAutoCache, "main") as Handler).removeCallbacksAndMessages(null)
        for (name in listOf("preparing", "failures", "playbackFailures")) {
            val value = field(MediaAutoCache, name)
            if (value is MutableCollection<*>) value.clear() else if (value is MutableMap<*, *>) value.clear()
        }
        MediaAutoCache.javaClass.getDeclaredField("recovering").apply { isAccessible = true }.setBoolean(MediaAutoCache, false)
        MediaAesTestStoreIsolation.close(app)
        MediaPrivateRequestContext.testCodec = null; MediaPrivateRequestContext.testFactory = null
        worker.shutdownNow()
    }
    @Test fun realSharedCacheContinuesAfterPlayerPauseAndDuplicatePlayDoesNotRedownload() {
        Server().use { fixture ->
            val url = fixture.url; val id = MediaAutoCache.identity(url, emptyMap())
            val source = onIo { MediaOfflineDownloads.immediatePlaybackSource(app, url, emptyMap(), id) }
            onIo {
                source.open(DataSpec.Builder().setUri(url).build())
                val first = ByteArray(MediaBoundedCache.BLOCK_BYTES.toInt())
                var offset = 0
                while (offset < first.size) offset += source.read(first, offset, first.size - offset)
                assertArrayEquals(fixture.bytes.copyOf(first.size), first)
            }
            val candidate = MediaTrialPlaybackContract.Candidate(url)
            val owner = MediaTrialPlayerOwner(app, MediaTrialPlaybackContract.prepare("https://page.example/", listOf(candidate)), {},
                MediaTrialPlayerOwner.EngineFactory { _, _, events -> object : MediaTrialPlayerOwner.Engine {
                    override val player: androidx.media3.common.Player? = null
                    override val position = 1000L
                    override fun prepare(position: Long) { events.playing() }
                    override fun close() { onIo { source.close() } }
                } })
            try {
                owner.begin()
                assertEquals(id, MediaAutoCache.start(app, url, "VIDEO", emptyMap(), "Synthetic video"))
                await { MediaOfflineDownloads.task(app, id) != null }
                owner.pause()
                assertEquals(MediaTrialPlaybackState.Phase.PAUSED, owner.state.phase)
                await { MediaOfflineDownloads.task(app, id)?.state in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED) }
                val download = MediaOfflineDownloads.task(app, id)!!
                assertEquals(MediaOfflineDownloads.lastFailure(app, id), Download.STATE_COMPLETED, download.state)
                assertEquals(0, download.stopReason)
                assertEquals(0L, MediaNetworkStats.snapshot().suspectedOverlap)
                val network = MediaNetworkStats.snapshot().downloadNetwork
                MediaAutoCache.start(app, url, "VIDEO", emptyMap(), "Same resource")
                await { MediaAutoCache.snapshot(app, id).state == "COMPLETE" }
                val export = MediaOfflineDownloads.completeExportSource(app, id)
                try { onIo {
                    val cached = export.dataSourceFactory.createDataSource()
                    try {
                        cached.open(DataSpec.Builder().setUri(url).build())
                        val actual = java.io.ByteArrayOutputStream(); val buffer = ByteArray(32768)
                        while (true) { val count = cached.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; actual.write(buffer, 0, count) }
                        assertArrayEquals(fixture.bytes, actual.toByteArray())
                    } finally { cached.close() }
                } } finally { export.reference.close() }
                assertEquals(network, MediaNetworkStats.snapshot().downloadNetwork)
                assertEquals(id, MediaOfflineDownloads.playbackItem(app, url, "VIDEO", resourceId = id).mediaId)
            } finally { owner.close() }
        }
    }
    @Test fun waitingNetworkAndExplicitPauseRemainSeparateFromPlayback() {
        MediaOfflineDownloads.setWifiOnly(app, true)
        val id = MediaAutoCache.start(app, "https://media.example/movie.mp4", "VIDEO", emptyMap(), "Waiting")
        await { MediaAutoCache.snapshot(app, id).state == "WAITING" }
        assertNull(MediaOfflineDownloads.task(app, id))
        assertTrue(MediaAutoCache.snapshot(app, id).message.contains("Wi-Fi"))
        MediaAutoCache.pause(app, id)
        MediaAutoCache.recover(app)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("PAUSED", MediaAutoCache.snapshot(app, id).state)
        assertNull(MediaOfflineDownloads.task(app, id))
    }
    @Test fun partiallyPlayedHlsSegmentWithoutRangeResumesOnlyWithUnchangedStrongValidator() {
        for (mode in listOf("same", "changed", "missing")) {
        MediaNetworkStats.resetCounters()
        Server(allowRanges = false, hls = true).use { fixture ->
            if (mode == "missing") fixture.etag = null
            val id = MediaAutoCache.identity(fixture.url, emptyMap())
            onIo {
                val source = MediaOfflineDownloads.immediatePlaybackSource(app, fixture.url, emptyMap(), id, adaptive = true)
                try {
                    source.open(DataSpec.Builder().setUri(fixture.url.substringBeforeLast('/') + "/segment.bin").build())
                    val buffer = ByteArray(100 * 1024); var count = 0
                    while (count < buffer.size) { val read = source.read(buffer, count, buffer.size-count); assertTrue(read > 0); count += read }
                    assertEquals(100 * 1024, count)
                } finally { source.close() }
            }
            if (mode == "changed") fixture.etag = "\"changed-version\""
            val manager = MediaOfflineDownloads.getManager(app)
            manager.addDownload(MediaOfflineDownloads.request(fixture.url, "HLS", resourceId = id)); manager.resumeDownloads()
            await { MediaOfflineDownloads.task(app, id)?.state in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED, Download.STATE_STOPPED) }
            if (mode == "same") {
                assertEquals(MediaOfflineDownloads.lastFailure(app, id), Download.STATE_COMPLETED, MediaOfflineDownloads.task(app, id)!!.state)
                assertTrue("a non-Range server requires re-reading the verified 100KiB prefix", MediaNetworkStats.snapshot().downloadNetwork >= fixture.bytes.size)
                assertTrue(MediaNetworkStats.snapshot().downloadNetwork < fixture.bytes.size + 4096)
                val source = MediaOfflineDownloads.completeExportSource(app, id)
                try { onIo {
                    val segment = source.dataSourceFactory.createDataSource()
                    try {
                        segment.open(DataSpec.Builder().setUri(fixture.url.substringBeforeLast('/') + "/segment.bin").build())
                        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(32768)
                        while (true) { val count = segment.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; out.write(buffer, 0, count) }
                        assertArrayEquals("verified prefix and resumed tail are the original whole segment", fixture.bytes, out.toByteArray())
                    } finally { segment.close() }
                } } finally { source.reference.close() }
            } else {
                assertTrue(MediaOfflineDownloads.task(app, id)!!.state in setOf(Download.STATE_FAILED, Download.STATE_STOPPED))
                assertTrue(MediaOfflineDownloads.lastFailure(app, id) in setOf("CONTENT_ETAG_CHANGED", "RANGE_UNSUPPORTED"))
            }
        }
        }
    }
    @Test fun lowSpaceDoesNotPreventImmediateCompatibleStreaming() {
        ShadowStatFs.registerStats(app.noBackupFilesDir, 1000, 1, 1)
        Server().use { fixture ->
            val source = MediaTrialCacheDataSource(app, MediaTrialPlaybackContract.Candidate(fixture.url), DefaultHttpDataSource.Factory())
            try { onIo {
                source.open(DataSpec.Builder().setUri(fixture.url).build())
                val first = ByteArray(100); var offset = 0
                while (offset < first.size) offset += source.read(first, offset, first.size - offset)
                assertArrayEquals(fixture.bytes.copyOf(100), first)
            } } finally { onIo { source.close() } }
            val id = MediaAutoCache.start(app, fixture.url, "VIDEO", emptyMap(), "Low space")
            await { MediaAutoCache.snapshot(app, id).state == "FAILED" }
            assertNull(MediaOfflineDownloads.task(app, id))
        }
    }
    @Test fun retentionRemovesOnlyOwnedCompletedTasksAndRespectsSaveAndPlaybackLeases() {
        val manager = MediaOfflineDownloads.getManager(app)
        val owned = MediaOfflineDownloads.request("https://media.example/automatic.mp4", "VIDEO")
        val manual = MediaOfflineDownloads.request("https://media.example/manual.mp4", "VIDEO")
        for (request in listOf(owned, manual)) (manager.downloadIndex as androidx.media3.exoplayer.offline.DefaultDownloadIndex)
            .putDownload(Download(request, Download.STATE_COMPLETED, 1, 1, 1024, 0, Download.FAILURE_REASON_NONE))
        val journal = org.json.JSONObject()
            .put(owned.id, org.json.JSONObject().put("state", "ADDED").put("owned", true).put("completedAt", 1L))
            .put(manual.id, org.json.JSONObject().put("state", "ADDED").put("owned", false).put("completedAt", 1L))
        java.io.File(app.noBackupFilesDir, "media_auto_cache.json").writeText(journal.toString())
        val later = TimeUnit.DAYS.toMillis(10)
        fun removalCommands(): List<String> = buildList {
            var command = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            while (command != null) {
                if (command.action?.endsWith("REMOVE_DOWNLOAD") == true) add(command.getStringExtra("content_id").orEmpty())
                command = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            }
        }
        MediaAutoSave.request(app, owned.id, "Protected save")
        removalCommands()
        MediaAutoCache.cleanupExpired(app, later)
        assertTrue(removalCommands().isEmpty())
        MediaAutoSave.cancel(app, owned.id)
        val lease = MediaOfflineDownloads.acquirePlaybackReference(owned.id)
        try { MediaAutoCache.cleanupExpired(app, later); assertTrue(removalCommands().isEmpty()) }
        finally { lease.close() }
        MediaAutoCache.setRetentionDays(app, 0)
        MediaAutoCache.cleanupExpired(app, later)
        assertTrue(removalCommands().isEmpty())
        MediaAutoCache.setRetentionDays(app, 7)
        MediaAutoCache.cleanupExpired(app, later)
        assertEquals(listOf(owned.id), removalCommands())
        assertNotNull(manager.downloadIndex.getDownload(manual.id))
    }
    private fun <T> onIo(action: () -> T): T = worker.submit<T> { action() }.get(20, TimeUnit.SECONDS)
    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            // Robolectric records Android service intents; dispatch those commands to the real manager.
            var intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            while (intent != null) {
                if (intent.action?.endsWith("ADD_DOWNLOAD") == true) {
                    @Suppress("DEPRECATION") val request = intent.getParcelableExtra<DownloadRequest>("download_request")
                    if (request != null) MediaOfflineDownloads.getManager(app).apply { addDownload(request); resumeDownloads() }
                }
                intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            }
            if (condition()) return
            Thread.sleep(5)
        }
        val journalFile = java.io.File(app.noBackupFilesDir, "media_auto_cache.json")
        val journal = if (journalFile.isFile) org.json.JSONObject(journalFile.readText()) else org.json.JSONObject()
        val states = journal.keys().asSequence().map { id -> val record = journal.getJSONObject(id)
            "${record.optString("state")}/${record.optString("error")}/${MediaAutoCache.failureReason(app, id)}"
        }.toList()
        fail("Timed out waiting for actual cache/download state; recovering=${field(MediaAutoCache, "recovering")}; preparing=${(field(MediaAutoCache, "preparing") as Set<*>).size}; states=$states")
    }
    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private class Server(private val allowRanges: Boolean = true, hls: Boolean = false) : AutoCloseable {
        val bytes = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        @Volatile var etag: String? = "\"synthetic-v1\""
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/" + if (hls) "index.m3u8" else "movie.mp4"
        private val clients = Executors.newCachedThreadPool()
        private val accept = Thread {
            while (!server.isClosed) try {
                val socket = server.accept()
                clients.execute { socket.use { peer -> try {
                    peer.soTimeout = 5000; val reader = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val path = reader.readLine().substringAfter(' ').substringBefore(' ')
                    val body = if (path.endsWith("index.m3u8")) "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\nsegment.bin\n#EXT-X-ENDLIST\n".toByteArray() else bytes
                    var range: String? = null
                    while (true) { val line = reader.readLine() ?: break; if (line.isEmpty()) break
                        if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim() }
                    if (!allowRanges) range = null
                    val start = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                    val finish = minOf(range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex, body.lastIndex)
                    val count = finish - start + 1
                    val response = "HTTP/1.1 ${if (range == null) "200 OK" else "206 Partial Content"}\r\nContent-Length: $count\r\n" +
                        (if (range != null) "Content-Range: bytes $start-$finish/${body.size}\r\n" else "") +
                        (etag?.let { "ETag: $it\r\n" } ?: "") + "Connection: close\r\n\r\n"
                    val output = peer.getOutputStream(); output.write(response.toByteArray(Charsets.US_ASCII)); output.flush()
                    var position = start
                    while (position <= finish) { val size = minOf(8192, finish-position+1); output.write(body, position, size); output.flush(); position += size; Thread.sleep(1) }
                } catch (_: IOException) {} } }
            } catch (_: IOException) {}
        }.apply { isDaemon = true; start() }
        override fun close() { server.close(); clients.shutdownNow(); clients.awaitTermination(3, TimeUnit.SECONDS); accept.join(1000) }
    }
}
