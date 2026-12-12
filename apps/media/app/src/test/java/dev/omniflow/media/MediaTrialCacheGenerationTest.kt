package dev.omniflow.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.omniflow.omniflow.*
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Real Browser adapter factory and real loopback HTTP; no user resources or device codecs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [MediaAutoCacheTest.AtomicReplaceShadow::class],
    instrumentedPackages = ["dev.omniflow.omniflow", "dev.omniflow.media"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaTrialCacheGenerationTest {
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
    }

    @After fun cleanup() {
        (field(MediaAutoCache, "io") as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
        (field(MediaAutoCache, "main") as Handler).removeCallbacksAndMessages(null)
        for (name in listOf("preparing", "failures", "playbackFailures", "restarting")) {
            val value = field(MediaAutoCache, name)
            if (value is MutableCollection<*>) value.clear() else if (value is MutableMap<*, *>) value.clear()
        }
        MediaAutoCache.javaClass.getDeclaredField("recovering").apply { isAccessible = true }.setBoolean(MediaAutoCache, false)
        MediaAesTestStoreIsolation.close(app)
        MediaPrivateRequestContext.testCodec = null
        MediaPrivateRequestContext.testFactory = null
        worker.shutdownNow()
    }

    @Test fun preparedBrowserFactoryPinsAllFutureLoadersAndOldFailuresDoNotStopTheFreshDownload() {
        Server().use { fixture ->
            val wire = MediaTrialPlaybackContract.Candidate(fixture.url, "Synthetic cache generation", "video/mp4")
            val candidate = MediaBrowserHandoffAdapter.candidate(wire)
            val id = candidate.item.id
            val prepared = onIo { candidate.prepare(app) }
            // No PlaybackSessionOwner is attached yet: Prepared alone must retain its bytes.
            // Inspect the actual factory installed by the production adapter, not a substitute helper.
            val factories = DefaultMediaSourceFactory::class.java.getDeclaredField("dataSourceFactory")
                .apply { isAccessible = true }.get(prepared.factory) as DataSource.Factory
            val originalPrefix = fixture.bytes.copyOfRange(0, 100 * 1024)
            val oldKey = MediaOfflineDownloads.cacheKey(app, id, fixture.url)
            try {
                onIo {
                    val source = factories.createDataSource()
                    try { source.open(DataSpec.Builder().setUri(fixture.url).build()); assertArrayEquals(originalPrefix, readExactly(source, originalPrefix.size)) }
                    finally { source.close() }
                }
                val cache = field(MediaOfflineDownloads, "cache") as SimpleCache
                assertTrue(cache.getCachedBytes(oldKey, 0, C.LENGTH_UNSET.toLong()) > 0)
                fixture.bytes = ByteArray(fixture.bytes.size) { ((it + 83) % 251).toByte() }
                fixture.holdLongResponses = true
                MediaAutoCache.start(app, fixture.url, "VIDEO", emptyMap(), "Fresh synthetic representation")
                await { MediaOfflineDownloads.task(app, id)?.state == Download.STATE_DOWNLOADING && fixture.tailStarted.count == 0L }
                val freshKey = MediaOfflineDownloads.cacheKey(app, id, fixture.url)
                assertNotEquals(oldKey, freshKey)
                // Both new loader objects and a reused loader belong to the old prepared player.
                onIo {
                    repeat(2) {
                        val source = factories.createDataSource()
                        try {
                            repeat(2) {
                                source.open(DataSpec.Builder().setUri(fixture.url).setLength(64).build())
                                assertArrayEquals(originalPrefix.copyOf(64), readExactly(source, 64))
                                source.close()
                            }
                        } finally { source.close() }
                    }
                    val oldTail = factories.createDataSource()
                    try {
                        oldTail.open(DataSpec.Builder().setUri(fixture.url).setPosition(originalPrefix.size.toLong()).build())
                        fail("Old unvalidated cache cannot be joined to a new HTTP response")
                    } catch (_: IOException) {
                        // The direct fallback rejects loopback by production policy. The new
                        // background task still must not receive the old namespace's failure.
                    } finally { oldTail.close() }
                }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(Download.STATE_DOWNLOADING, MediaOfflineDownloads.task(app, id)?.state)
                assertEquals(0, MediaOfflineDownloads.task(app, id)?.stopReason)
                assertNull(MediaOfflineDownloads.lastFailure(app, id))
                fixture.releaseTail.countDown()
                await { MediaOfflineDownloads.task(app, id)?.state in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED, Download.STATE_STOPPED) }
                assertEquals(MediaOfflineDownloads.lastFailure(app, id), Download.STATE_COMPLETED, MediaOfflineDownloads.task(app, id)?.state)
                val export = MediaOfflineDownloads.completeExportSource(app, id)
                try {
                    val bytes = onIo {
                        val source = export.dataSourceFactory.createDataSource()
                        try { source.open(DataSpec.Builder().setUri(fixture.url).build()); readAll(source) }
                        finally { source.close() }
                    }
                    assertArrayEquals("Export contains only the complete fresh representation", fixture.bytes, bytes)
                } finally { export.reference.close() }
                assertEquals(freshKey, MediaOfflineDownloads.cacheKey(app, id, fixture.url))
                prepared.close()
                await { cache.getCachedBytes(oldKey, 0, C.LENGTH_UNSET.toLong()) == 0L }
                assertTrue(cache.isCached(freshKey, 0, fixture.bytes.size.toLong()))
            } finally { fixture.releaseTail.countDown(); prepared.close() }
        }
    }

    private fun <T> onIo(action: () -> T): T = worker.submit<T> { action() }.get(30, TimeUnit.SECONDS)
    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
    private fun readExactly(source: DataSource, count: Int): ByteArray {
        val bytes = ByteArray(count); var offset = 0
        while (offset < count) { val read = source.read(bytes, offset, count - offset); assertTrue(read > 0); offset += read }
        return bytes
    }
    private fun readAll(source: DataSource): ByteArray {
        val output = ByteArrayOutputStream(); val buffer = ByteArray(32768)
        while (true) { val count = source.read(buffer, 0, buffer.size); if (count == C.RESULT_END_OF_INPUT) break; output.write(buffer, 0, count) }
        return output.toByteArray()
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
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
        fail("Timed out waiting for the synthetic cache/download transition")
    }

    private class Server : AutoCloseable {
        @Volatile var bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
        @Volatile var holdLongResponses = false
        val tailStarted = CountDownLatch(1)
        val releaseTail = CountDownLatch(1)
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/movie.mp4"
        private val clients = Executors.newCachedThreadPool()
        private val accept = Thread {
            while (!server.isClosed) try {
                val socket = server.accept()
                clients.execute { socket.use { peer -> try {
                    peer.soTimeout = 5000
                    val reader = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
                    reader.readLine()
                    var range: String? = null
                    while (true) { val line = reader.readLine() ?: break; if (line.isEmpty()) break
                        if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim() }
                    val body = bytes
                    val hold = holdLongResponses
                    val start = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                    val finish = minOf(range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex, body.lastIndex)
                    val count = finish - start + 1
                    val response = "HTTP/1.1 ${if (range == null) "200 OK" else "206 Partial Content"}\r\nContent-Length: $count\r\n" +
                        (if (range != null) "Content-Range: bytes $start-$finish/${body.size}\r\n" else "") + "Connection: close\r\n\r\n"
                    val output = peer.getOutputStream(); output.write(response.toByteArray(Charsets.US_ASCII)); output.flush()
                    var position = start
                    while (position <= finish) {
                        if (hold && count > 128 * 1024 && position - start >= 128 * 1024) {
                            tailStarted.countDown()
                            if (!releaseTail.await(20, TimeUnit.SECONDS)) break
                        }
                        val countNow = minOf(8192, finish - position + 1)
                        output.write(body, position, countNow); output.flush(); position += countNow
                    }
                } catch (_: IOException) {} catch (_: InterruptedException) { Thread.currentThread().interrupt() } } }
            } catch (_: IOException) {}
        }.apply { isDaemon = true; start() }
        override fun close() { releaseTail.countDown(); server.close(); clients.shutdownNow(); clients.awaitTermination(3, TimeUnit.SECONDS); accept.join(1000) }
    }
}
