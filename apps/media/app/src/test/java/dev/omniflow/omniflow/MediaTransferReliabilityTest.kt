package dev.omniflow.omniflow

import android.content.Context
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.Closeable
import java.io.File
import java.net.ServerSocket
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaTransferReliabilityTest {
    @Test fun pausingConsumptionForTwentySecondsDoesNotBecomeANetworkTimeout() = withCache { cache, server ->
        val source = validated(cache, server.url)
        try {
            source.open(DataSpec.Builder().setUri(server.url).setLength(1024).build())
            val first = ByteArray(16)
            assertEquals(16, source.read(first, 0, first.size))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
            val rest = ByteArray(1008)
            var count = 0
            while (count < rest.size) count += source.read(rest, count, rest.size - count)
            assertArrayEquals(server.body, first + rest)
        } finally { source.close() }
    }

    @Test fun sameStrongEtagAllowsChangedLastModifiedAcrossRealPartialCacheReads() = withCache { cache, server ->
        val id = MediaResourceIdentity.id(server.url)
        fun source() = CacheDataSource.Factory().setCache(cache)
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, server.url) })
            .setUpstreamDataSourceFactory(DataSource.Factory { validated(cache, server.url) }).createDataSource()
        fun read(position: Long): ByteArray {
            val source = source()
            try {
                source.open(DataSpec.Builder().setUri(server.url).setPosition(position).setLength(32).build())
                val data = ByteArray(32); var count = 0
                while (count < 32) count += source.read(data, count, 32 - count)
                return data
            } finally { source.close() }
        }
        assertArrayEquals(server.body.copyOfRange(0, 32), read(0))
        server.modified = "Tue, 10 Nov 2026 00:00:00 GMT"
        assertArrayEquals(server.body.copyOfRange(32, 64), read(32))
        server.etag = "\"changed\""
        val error = runCatching { read(64) }.exceptionOrNull() as MediaTransferException
        assertEquals("CONTENT_ETAG_CHANGED", error.detail)
        assertEquals(0L, cache.getCachedBytes(MediaResourceIdentity.key(id, server.url), 64, 32))
    }

    @Test fun coldReopenWithoutValidatorIsDistinctFromActualContentChange() = withCache { cache, server ->
        val id = MediaResourceIdentity.id(server.url)
        val key = MediaResourceIdentity.key(id, server.url)
        val span = cache.startReadWrite(key, 0, 16)
        val file = cache.startFile(key, 0, 16)
        file.writeBytes(server.body.copyOfRange(0, 16)); cache.commitFile(file, 16); cache.releaseHoleSpan(span)
        server.etag = ""; server.modified = ""
        val source = validated(cache, server.url)
        val error = runCatching { source.open(DataSpec.Builder().setUri(server.url).setPosition(16).setLength(16).build()) }.exceptionOrNull()
        source.close()
        assertEquals("VALIDATOR_ABSENT", (error as MediaTransferException).detail)
        assertEquals("UNVERIFIABLE_RESUME", error.reason)
        assertEquals(16L, cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()))
    }

    @Test fun sameProcessWithoutValidatorNeverAppendsASecondChangedResponse() = withCache { cache, server ->
        server.etag = ""; server.modified = ""
        val id = MediaResourceIdentity.id(server.url)
        val key = MediaResourceIdentity.key(id, server.url)
        fun source() = CacheDataSource.Factory().setCache(cache)
            .setCacheKeyFactory(CacheKeyFactory { key })
            .setUpstreamDataSourceFactory(DataSource.Factory { validated(cache, server.url) }).createDataSource()
        val first = source()
        try {
            first.open(DataSpec.Builder().setUri(server.url).setLength(16).build())
            val buffer = ByteArray(16); var offset = 0
            while (offset < buffer.size) offset += first.read(buffer, offset, buffer.size - offset)
        } finally { first.close() }
        server.body.fill(83)
        val next = source()
        try {
            val error = runCatching { next.open(DataSpec.Builder().setUri(server.url).setPosition(16).setLength(16).build()) }.exceptionOrNull()
            assertEquals("VALIDATOR_ABSENT", (error as MediaTransferException).detail)
            assertEquals(0L, cache.getCachedBytes(key, 16, 16))
            assertEquals(16L, cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()))
        } finally { next.close() }
    }

    @Test fun oneByteProbeStoresFinalRedirectTargetBeforeAnyContentIsCached() {
        val app: Context = RuntimeEnvironment.getApplication()
        Fixture().use { server ->
            val url = server.url + "/redirect"
            val id = MediaResourceIdentity.id(url)
            val probe = MediaOfflineDownloads::class.java.getDeclaredMethod("probeProgressive", Context::class.java,
                String::class.java, Map::class.java, String::class.java, Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType, String::class.java)
                .apply { isAccessible = true }
            probe.invoke(MediaOfflineDownloads, app, url, emptyMap<String, String>(), id, false, false, id)
            val cache = MediaOfflineDownloads::class.java.getDeclaredField("cache").apply { isAccessible = true }
                .get(MediaOfflineDownloads) as SimpleCache
            try {
                val key = MediaResourceIdentity.key(id, url)
                assertEquals(server.url, ContentMetadata.getRedirectedUri(cache.getContentMetadata(key)).toString())
                val span = cache.startReadWrite(key, 0, 16)
                val file = cache.startFile(key, 0, 16)
                file.writeBytes(server.body.copyOfRange(0, 16)); cache.commitFile(file, 16); cache.releaseHoleSpan(span)
                // Same redirect is valid on another probe with old bytes; no false base-URL mismatch.
                probe.invoke(MediaOfflineDownloads, app, url, emptyMap<String, String>(), id, false, false, id)
                assertEquals(16L, cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()))
            } finally { cache.release() }
        }
    }

    private fun validated(cache: SimpleCache, url: String) = MediaValidatedDataSource(
        MediaHttpDataSources.factory(url).createDataSource(), cache, MediaResourceIdentity.id(url), url, emptyMap(), {}, {})

    private fun withCache(block: (SimpleCache, Fixture) -> Unit) {
        val app: Context = RuntimeEnvironment.getApplication()
        val provider = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(File(app.cacheDir, UUID.randomUUID().toString()), NoOpCacheEvictor(), provider)
        Fixture().use { server -> try { block(cache, server) } finally { cache.release(); provider.close() } }
    }
    private class Fixture : Closeable {
        val body = ByteArray(1024) { (it % 251).toByte() }
        @Volatile var etag = "\"stable\""
        @Volatile var modified = "Mon, 09 Nov 2026 00:00:00 GMT"
        private val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/payload"
        private val worker = Executors.newSingleThreadExecutor()
        init { worker.execute {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val input = it.getInputStream().bufferedReader()
                    val target = input.readLine().orEmpty().split(' ').getOrNull(1).orEmpty()
                    val headers = HashMap<String, String>()
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                    }
                    val output = it.getOutputStream()
                    if (target.endsWith("/redirect")) {
                        output.write("HTTP/1.1 302 Found\r\nLocation: $url\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    } else {
                        val range = headers["range"].orEmpty().removePrefix("bytes=")
                        val start = range.substringBefore('-').toIntOrNull() ?: 0
                        val end = (range.substringAfter('-', "").toIntOrNull() ?: body.lastIndex).coerceAtMost(body.lastIndex)
                        val response = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-$end/${body.size}\r\nContent-Length: ${end-start+1}\r\n" +
                            (if (etag.isNotEmpty()) "ETag: $etag\r\n" else "") +
                            (if (modified.isNotEmpty()) "Last-Modified: $modified\r\n" else "") +
                            "Date: Wed, 11 Nov 2026 00:00:00 GMT\r\nConnection: close\r\n\r\n"
                        output.write(response.toByteArray()); output.write(body, start, end-start+1)
                    }
                    output.flush()
                }
            }
        } }
        override fun close() { socket.close(); worker.shutdownNow() }
    }
}
