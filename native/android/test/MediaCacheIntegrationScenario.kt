package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Executable by an Android instrumentation test OR a real Robolectric Context.
 * Uses actual production bounded-cache and HTTP adapters; no fake Cache or DataSource.
 * This validates the byte/cache plane, not Android foreground-service/process recovery.
 */
@OptIn(UnstableApi::class)
object MediaCacheIntegrationScenario {
    data class Report(
        val resourceBytes: Long,
        val servedBodyBytes: Long,
        val requestCount: Int,
        val largestRangeBytes: Long,
        val duplicateSaveAdditionalBytes: Long,
        val offlineAdditionalBytes: Long,
        val seekRequestedBeforeDownloadComplete: Boolean,
        val seekCompletedBeforeDownloadComplete: Boolean,
        val seekElapsedMs: Long,
        val downloadElapsedMs: Long,
        val ignoredRangeBodyBytesRead: Long,
        val changedVersionRejected: Boolean,
        val omittedValidatorRejected: Boolean,
        val truncatedRangeHeaderRejected: Boolean,
        val shortened416Rejected: Boolean,
        val closeFailureReleasedLock: Boolean,
        val rangeRequests: List<String>
    )

    fun run(context: Context): Report {
        val data = ByteArray((MediaBoundedCache.BLOCK_BYTES * 8).toInt()) { (it * 31 + it / 17).toByte() }
        val directory = File(context.cacheDir, "media-cache-test-" + UUID.randomUUID())
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
        val bounded = MediaBoundedCache(cache)
        val workers = Executors.newFixedThreadPool(4)
        RangeServer(data).use { server ->
            try {
                val url = server.url("/payload")
                val id = MediaResourceIdentity.id(url)
                val key = MediaResourceIdentity.key(id, url)
                cache.applyContentMetadataMutations(key,
                    ContentMetadataMutations().set("custom_media_range", 1L))
                val upstream = DataSource.Factory {
                    MediaValidatedDataSource(MediaHttpDataSources.factory(url).createDataSource(),
                        cache, id, url, emptyMap(), {}, {})
                }
                fun factory(offline: Boolean = false) = CacheDataSource.Factory()
                    .setCache(bounded).setCacheKeyFactory(CacheKeyFactory { spec ->
                        MediaResourceIdentity.key(id, spec.uri.toString())
                    }).setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
                    .setUpstreamDataSourceFactory(if (offline) null else upstream)

                val downloadStarted = System.nanoTime()
                val downloading = workers.submit {
                    CacheWriter(factory().createDataSourceForDownloading(),
                        DataSpec.Builder().setUri(url).setLength(data.size.toLong()).build(), null, null).cache()
                }
                check(server.firstRequest.await(5, TimeUnit.SECONDS)) { "download never requested first range" }
                val prefix = workers.submit<ByteArray> {
                    read(factory().createDataSource(), url, 0, 32 * 1024L)
                }
                val seekPosition = MediaBoundedCache.BLOCK_BYTES * 6
                val seekWhileDownloading = !downloading.isDone
                val seekStarted = System.nanoTime()
                val seek = workers.submit<ByteArray> {
                    read(factory().createDataSource(), url, seekPosition, 64 * 1024L)
                }
                check(seek.get(15, TimeUnit.SECONDS).contentEquals(
                    data.copyOfRange(seekPosition.toInt(), seekPosition.toInt() + 64 * 1024)))
                val seekElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - seekStarted)
                val seekFinishedBeforeDownload = !downloading.isDone
                check(seekWhileDownloading && seekFinishedBeforeDownload) {
                    "uncached seek waited for the full sequential download"
                }
                check(prefix.get(15, TimeUnit.SECONDS).contentEquals(data.copyOfRange(0, 32 * 1024)))
                downloading.get(30, TimeUnit.SECONDS)
                val downloadElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - downloadStarted)
                server.awaitIdle()
                check(cache.isCached(key, 0, data.size.toLong())) { "full resource not in cache" }
                val servedAfterDownload = server.servedBytes.get()
                val initialRequests = server.requests.toList()
                check(servedAfterDownload == data.size.toLong()) {
                    "duplicate/missing response bytes: $servedAfterDownload for ${data.size} resource"
                }
                check(initialRequests.all { it.length <= MediaBoundedCache.BLOCK_BYTES }) { "unbounded hole request" }
                check(initialRequests.any { it.start == seekPosition }) { "seek did not fetch target range" }

                // A repeated persistent cache fill must do zero extra HTTP body transfer.
                CacheWriter(factory().createDataSourceForDownloading(),
                    DataSpec.Builder().setUri(url).setLength(data.size.toLong()).build(), null, null).cache()
                server.awaitIdle()
                val duplicateExtra = server.servedBytes.get() - servedAfterDownload
                check(duplicateExtra == 0L)
                val offlineStart = server.servedBytes.get()
                check(read(factory(true).createDataSource(), url, 0, data.size.toLong()).contentEquals(data))
                val offlineExtra = server.servedBytes.get() - offlineStart
                check(offlineExtra == 0L)

                // HTTP 200 for a nonzero Range must be rejected before upstream prefix discard.
                val ignored = server.url("/ignored")
                val ignoredId = MediaResourceIdentity.id(ignored)
                val received = AtomicLong()
                val counter = object : androidx.media3.datasource.TransferListener {
                    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                        if (isNetwork) received.addAndGet(bytesTransferred.toLong())
                    }
                }
                val ignoredSource = MediaValidatedDataSource(
                    MediaHttpDataSources.factory(ignored, counter).createDataSource(), cache, ignoredId,
                    ignored, emptyMap(), {}, {})
                val ignoredError = runCatching {
                    ignoredSource.open(DataSpec.Builder().setUri(ignored).setPosition(data.size - 1024L).setLength(1024).build())
                }.exceptionOrNull()
                runCatching { ignoredSource.close() }
                check(ignoredError is MediaTransferException && ignoredError.reason == "RANGE_UNSUPPORTED")
                check(received.get() == 0L) { "HTTP adapter discarded an entire prefix before rejection" }

                // A changed or vanished validator cannot append new-version bytes to old cache.
                server.etag = "\"v2\""
                val changedSource = upstream.createDataSource()
                val changed = runCatching {
                    changedSource.open(DataSpec.Builder().setUri(url).setPosition(1024).setLength(1024).build())
                }.exceptionOrNull()
                runCatching { changedSource.close() }
                check(changed is MediaTransferException && changed.reason == "CONTENT_CHANGED")
                server.etag = ""
                val missingSource = upstream.createDataSource()
                val missing = runCatching {
                    missingSource.open(DataSpec.Builder().setUri(url).setPosition(1024).setLength(1024).build())
                }.exceptionOrNull()
                runCatching { missingSource.close() }
                check(missing is MediaTransferException && missing.reason == "UNVERIFIABLE_RESUME")
                server.etag = "\"v1\""
                server.forcedMode = "bad-length"
                val badLengthSource = upstream.createDataSource()
                val badLength = runCatching {
                    badLengthSource.open(DataSpec.Builder().setUri(url).setPosition(1024).setLength(1024).build())
                }.exceptionOrNull()
                runCatching { badLengthSource.close() }
                check(badLength is MediaTransferException && badLength.reason == "INVALID_CONTENT_RANGE")
                server.forcedMode = "short-416"
                val shortSource = upstream.createDataSource()
                val short = runCatching {
                    shortSource.open(DataSpec.Builder().setUri(url).setPosition(1024).setLength(1024).build())
                }.exceptionOrNull()
                runCatching { shortSource.close() }
                check(short is MediaTransferException && short.reason == "CONTENT_CHANGED")

                // CacheDataSource must release the writable hole even when its
                // HTTP adapter throws while closing an extractor-canceled read.
                server.forcedMode = ""
                val closeUrl = server.url("/close-failure")
                val closeId = MediaResourceIdentity.id(closeUrl)
                val closeKey = MediaResourceIdentity.key(closeId, closeUrl)
                cache.applyContentMetadataMutations(closeKey,
                    ContentMetadataMutations().set("custom_media_range", 1L))
                val throwingFactory = DataSource.Factory {
                    val actualHttp = MediaHttpDataSources.factory(closeUrl).createDataSource()
                    val throwingHttp = object : HttpDataSource by actualHttp {
                        override fun close() {
                            actualHttp.close()
                            throw java.io.IOException("injected close failure")
                        }
                    }
                    MediaValidatedDataSource(throwingHttp, cache, closeId, closeUrl, emptyMap(), {}, {})
                }
                val closingSource = CacheDataSource.Factory().setCache(bounded)
                    .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(closeId, it.uri.toString()) })
                    .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
                    .setUpstreamDataSourceFactory(throwingFactory).createDataSource()
                closingSource.open(DataSpec.Builder().setUri(closeUrl).setLength(data.size.toLong()).build())
                check(closingSource.read(ByteArray(48), 0, 48) == 48)
                val closeError = runCatching { closingSource.close() }.exceptionOrNull()
                check(closeError is MediaTransferException && closeError.reason == "NETWORK_ERROR")
                check(cache.isCached(closeKey, 0, 48)) { "canceled prefix was not committed" }
                val nextHole = checkNotNull(bounded.startReadWriteNonBlocking(closeKey, 48, 64)) {
                    "HTTP close failure stranded a writable cache lock"
                }
                bounded.releaseHoleSpan(nextHole)

                return Report(data.size.toLong(), servedAfterDownload, initialRequests.size,
                    initialRequests.maxOf { it.length }, duplicateExtra, offlineExtra,
                    seekWhileDownloading, seekFinishedBeforeDownload, seekElapsedMs, downloadElapsedMs,
                    received.get(), true, true, true, true, true,
                    initialRequests.map { "bytes=${it.start}-${it.start + it.length - 1}" })
            } finally {
                workers.shutdownNow()
                try { cache.release() } finally {
                    database.close()
                    directory.deleteRecursively()
                }
            }
        }
    }

    private fun read(source: DataSource, url: String, position: Long, length: Long): ByteArray {
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(url).setPosition(position).setLength(length).build())
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, count)
            }
        } finally { source.close() }
        return output.toByteArray()
    }

    private class RangeServer(private val data: ByteArray) : Closeable {
        data class Request(val start: Long, val length: Long)
        private val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        private val handlers = Executors.newCachedThreadPool()
        private val active = AtomicInteger()
        val servedBytes = AtomicLong()
        val firstRequest = CountDownLatch(1)
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        @Volatile var etag = "\"v1\""
        @Volatile var forcedMode = ""
        @Volatile private var closed = false
        private val acceptor = Thread({
            while (!closed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                active.incrementAndGet()
                handlers.execute {
                    try { handle(client) } catch (_: java.io.IOException) { /* client canceled */ }
                    finally { runCatching { client.close() }; active.decrementAndGet() }
                }
            }
        }, "MediaFixtureHTTP").apply { isDaemon = true; start() }

        fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"

        private fun handle(client: Socket) {
            val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = input.readLine() ?: break
                if (line.isEmpty()) break
                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
            }
            val range = if (path == "/ignored") null else headers["range"]
            val start = range?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0
            val requestedEnd = range?.substringAfter('-')?.toLongOrNull() ?: data.lastIndex.toLong()
            val end = minOf(requestedEnd, data.lastIndex.toLong())
            val output = client.getOutputStream()
            if (forcedMode == "short-416") {
                output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$start\r\nContent-Length: 0\r\nETag: $etag\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush(); return
            }
            if (start >= data.size) {
                output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */${data.size}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush(); return
            }
            val size = end - start + 1
            val response = buildString {
                append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                if (range != null) append("Content-Range: bytes $start-$end/${data.size}\r\n")
                append("Content-Length: ${if (forcedMode == "bad-length") 1 else size}\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\n")
                if (etag.isNotEmpty()) append("ETag: $etag\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(response.toByteArray(Charsets.US_ASCII)); output.flush()
            requests.add(Request(start, size)); firstRequest.countDown()
            var sent = 0L
            val bodySize = if (forcedMode == "bad-length") 1 else size
            while (sent < bodySize) {
                val count = minOf(4096L, bodySize - sent).toInt()
                output.write(data, (start + sent).toInt(), count)
                output.flush()
                sent += count
                servedBytes.addAndGet(count.toLong())
                if (path == "/payload") Thread.sleep(1)
            }
        }

        fun awaitIdle() {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (active.get() > 0 && System.nanoTime() < deadline) Thread.sleep(5)
            check(active.get() == 0) { "HTTP response still in flight" }
        }

        override fun close() {
            closed = true
            socket.close()
            handlers.shutdownNow()
            acceptor.join(1000)
        }
    }
}
