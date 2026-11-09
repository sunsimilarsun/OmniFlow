package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DummyTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Actual Media3 MP4 extraction over the production cache/HTTP adapters.
 * Both generated fixtures contain real MP4 samples; neither is loaded into a
 * mock byte array. DummyTrackOutput consumes samples but never decodes them.
 * This proves extraction, seek metadata and cache reads, not a rendered frame.
 */
@OptIn(UnstableApi::class)
object MediaMp4ExtractorScenario {
    data class Report(
        val fixture: String,
        val resourceBytes: Long,
        val durationUs: Long,
        val seekable: Boolean,
        val trackCount: Int,
        val sampleMimeTypes: List<String>,
        val extractedSamples: Long,
        val extractorSeekCount: Int,
        val nonzeroOpenedOffsets: List<Long>,
        val extractorReadCalls: Int,
        val extractionElapsedMs: Long,
        val cachedResourceBytes: Long,
        val networkRequests: Int,
        val networkBytesRead: Long,
        val serverBodyBytes: Long,
        val serverOverlapBytes: Long,
        val serverRequests: Int,
        val requestedRanges: List<String>,
        val offlineSeekOffset: Long,
        val offlineSamples: Long,
        val offlineAdditionalNetworkBytes: Long,
        val offlineAdditionalServerBytes: Long,
    )

    fun run(context: Context, baseUrl: String): List<Report> {
        val directory = File(context.cacheDir, "media-mp4-extractor-" + UUID.randomUUID())
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
        try {
            return listOf("head.mp4", "tail.mp4").map { fixture ->
                extract(cache, baseUrl.trimEnd('/') + "/media/" + fixture, fixture)
            }
        } finally {
            cache.release()
            database.close()
            directory.deleteRecursively()
        }
    }

    private fun extract(cache: SimpleCache, url: String, fixture: String): Report {
        val statsUrl = url.substringBefore("/media/") + "/__stats"
        val eventStart = serverEvents(statsUrl).length()
        val networkBytes = AtomicLong()
        val networkRequests = AtomicInteger()
        val counter = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                if (isNetwork) networkRequests.incrementAndGet()
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                if (isNetwork) networkBytes.addAndGet(bytesTransferred.toLong())
            }
        }
        // A normal metadata request gives DefaultExtractorInput its absolute
        // resource length. No media body is read here or preloaded in memory.
        val head = MediaHttpDataSources.factory(url, counter).createDataSource()
        val resourceBytes: Long
        try {
            head.open(DataSpec.Builder().setUri(url).setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build())
            fun header(name: String) = head.responseHeaders.entries.firstOrNull {
                it.key.equals(name, true)
            }?.value?.firstOrNull()
            resourceBytes = checkNotNull(header("Content-Length")?.toLongOrNull()) {
                "$fixture fixture did not provide Content-Length"
            }
            check(resourceBytes > 0 && header("Accept-Ranges") == "bytes") {
                "$fixture fixture did not advertise a nonempty ranged MP4"
            }
        } finally { head.close() }

        val id = MediaResourceIdentity.id(url)
        val key = MediaResourceIdentity.key(id, url)
        val mutations = ContentMetadataMutations().set("custom_media_range", 1L)
        ContentMetadataMutations.setContentLength(mutations, resourceBytes)
        cache.applyContentMetadataMutations(key, mutations)
        val bounded = MediaBoundedCache(cache)
        fun factory(offline: Boolean) = CacheDataSource.Factory()
            .setCache(bounded)
            .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .setUpstreamDataSourceFactory(if (offline) null else DataSource.Factory {
                MediaValidatedDataSource(MediaHttpDataSources.factory(url, counter).createDataSource(),
                    cache, id, url, emptyMap(), {}, {})
            })

        val output = CapturingOutput()
        val extractor = Mp4Extractor()
        val positionHolder = PositionHolder()
        val openedOffsets = ArrayList<Long>()
        var openedSource: DataSource? = null
        var input: DefaultExtractorInput? = null
        var readCalls = 0
        var extractorSeeks = 0
        var offline = false
        val started = System.nanoTime()
        val deadline = started + TimeUnit.SECONDS.toNanos(60)
        fun openAt(position: Long) {
            check(position in 0..resourceBytes) { "$fixture extractor requested an out-of-file offset" }
            openedSource?.close()
            val source = factory(offline).createDataSource()
            openedSource = source
            if (position == resourceBytes) {
                // MP4 extraction should normally return EOF without reopening
                // the exact end; a real 416 response must not be silently faked.
                source.open(DataSpec.Builder().setUri(url).setPosition(position).build())
            } else {
                source.open(DataSpec.Builder().setUri(url).setPosition(position)
                    .setLength(resourceBytes - position).build())
            }
            openedOffsets.add(position)
            input = DefaultExtractorInput(source, position, resourceBytes)
        }
        fun readToEnd() {
            while (true) {
                check(++readCalls <= 100_000) { "$fixture extractor exceeded bounded read calls" }
                check(System.nanoTime() < deadline) { "$fixture extractor exceeded 60 seconds" }
                when (extractor.read(checkNotNull(input), positionHolder)) {
                    Extractor.RESULT_CONTINUE -> Unit
                    Extractor.RESULT_SEEK -> { extractorSeeks++; openAt(positionHolder.position) }
                    Extractor.RESULT_END_OF_INPUT -> return
                    else -> error("$fixture extractor returned an unknown result")
                }
            }
        }
        try {
            openAt(0)
            check(extractor.sniff(checkNotNull(input))) { "$fixture did not sniff as MP4" }
            checkNotNull(input).resetPeekPosition()
            extractor.init(output)
            readToEnd()
            val extractionElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            val seekMap = checkNotNull(output.map) { "$fixture did not expose a SeekMap" }
            check(output.tracksEnded && output.trackTypes.isNotEmpty()) { "$fixture did not expose complete tracks" }
            check(seekMap.isSeekable && seekMap.durationUs > 0) { "$fixture was not seekable with a known duration" }
            check(output.samples > 0) { "$fixture did not extract sample metadata" }
            val firstPassSamples = output.samples
            val firstPassSeeks = extractorSeeks
            if (fixture == "tail.mp4") check(firstPassSeeks > 0) {
                "tail.mp4 did not exercise an extractor-requested offset reopen"
            }
            val firstPassReadCalls = readCalls
            val firstPassOffsets = openedOffsets.filter { it > 0 }.distinct()
            val bytesBeforeOffline = networkBytes.get()
            val requestsBeforeOffline = networkRequests.get()
            val sentBeforeOffline = serverEvidence(statsUrl, fixture, eventStart, requestsBeforeOffline)
            check(sentBeforeOffline.requests == requestsBeforeOffline) { "$fixture server/client request counts differ" }
            check(sentBeforeOffline.bodyBytes >= bytesBeforeOffline) { "$fixture server accounting missed response bytes" }
            check(sentBeforeOffline.uniqueBytes == resourceBytes) { "$fixture server did not cover the full resource" }
            // A transfer listener counts consumed bytes, not everything sent by
            // an origin before an extractor cancels an open response. Assert the
            // real server's overlap and retain both numbers in the evidence.
            check(sentBeforeOffline.overlapBytes <= MediaBoundedCache.INITIAL_BYTES) {
                "$fixture sent ${sentBeforeOffline.overlapBytes} repeated bytes; the initial range was not bounded"
            }
            check(sentBeforeOffline.requestedRanges.firstOrNull() == "bytes=0-${MediaBoundedCache.INITIAL_BYTES - 1}") {
                "$fixture did not use a small initial header range"
            }
            val point = seekMap.getSeekPoints(seekMap.durationUs / 2).first
            check(point.position in 1 until resourceBytes) { "$fixture midpoint did not map to a real byte offset" }

            // Re-open a nonzero extractor-derived offset using cache ONLY.
            // No HTTP factory exists on this path; missing bytes fail the test.
            offline = true
            extractor.seek(point.position, point.timeUs)
            openAt(point.position)
            readToEnd()
            val offlineSamples = output.samples - firstPassSamples
            check(offlineSamples > 0) { "$fixture cache-only seek extracted no samples" }
            check(networkBytes.get() == bytesBeforeOffline && networkRequests.get() == requestsBeforeOffline) {
                "$fixture cache-only extraction unexpectedly performed network I/O"
            }
            val sentAfterOffline = serverEvidence(statsUrl, fixture, eventStart, requestsBeforeOffline)
            check(sentAfterOffline.bodyBytes == sentBeforeOffline.bodyBytes &&
                sentAfterOffline.requests == sentBeforeOffline.requests) {
                "$fixture cache-only extraction caused a server response"
            }
            return Report(fixture, resourceBytes, seekMap.durationUs, true,
                output.trackTypes.size, output.mimeTypes.sorted(), firstPassSamples,
                firstPassSeeks, firstPassOffsets, firstPassReadCalls, extractionElapsedMs,
                cache.getCachedBytes(key, 0, resourceBytes), requestsBeforeOffline, bytesBeforeOffline,
                sentBeforeOffline.bodyBytes, sentBeforeOffline.overlapBytes, sentBeforeOffline.requests,
                sentBeforeOffline.requestedRanges, point.position, offlineSamples,
                networkBytes.get() - bytesBeforeOffline, sentAfterOffline.bodyBytes - sentBeforeOffline.bodyBytes)
        } finally {
            runCatching { openedSource?.close() }
            extractor.release()
        }
    }

    private data class ServerEvidence(
        val requests: Int,
        val bodyBytes: Long,
        val uniqueBytes: Long,
        val requestedRanges: List<String>
    ) { val overlapBytes: Long get() = bodyBytes - uniqueBytes }

    /** Fixture control traffic has no media payload and is excluded by its server. */
    private fun serverEvents(url: String): JSONArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        return try {
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()).getJSONArray("events") }
        } finally { connection.disconnect() }
    }

    private fun serverEvidence(url: String, fixture: String, eventStart: Int, expectedRequests: Int): ServerEvidence {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (true) {
            val events = serverEvents(url)
            val rows = (eventStart until events.length()).map { events.getJSONObject(it) }
                .filter { it.getString("path") == "/media/$fixture" }
            if (rows.size >= expectedRequests) {
                var unique = 0L
                var coveredUntil = 0L
                rows.filter { it.getLong("bytes") > 0 && it.getInt("status") in setOf(200, 206) }
                    .map { it.getLong("offset") to it.getLong("offset") + it.getLong("bytes") }
                    .sortedBy { it.first }.forEach { (start, end) ->
                        unique += maxOf(0, end - maxOf(start, coveredUntil))
                        coveredUntil = maxOf(coveredUntil, end)
                    }
                return ServerEvidence(rows.size, rows.sumOf { it.getLong("bytes") }, unique,
                    rows.filter { it.getString("method") == "GET" }.map { it.optString("range") })
            }
            check(System.nanoTime() < deadline) { "$fixture server responses did not settle" }
            Thread.sleep(10)
        }
    }

    private class CapturingOutput : ExtractorOutput {
        val trackTypes = linkedMapOf<Int, Int>()
        val mimeTypes = linkedSetOf<String>()
        var tracksEnded = false
        var map: SeekMap? = null
        var samples = 0L
        override fun track(id: Int, type: Int): TrackOutput {
            trackTypes[id] = type
            val sink = DummyTrackOutput()
            return object : TrackOutput by sink {
                override fun format(format: Format) {
                    format.sampleMimeType?.let { mimeTypes.add(it) }
                    sink.format(format)
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    samples++
                    sink.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                }
            }
        }
        override fun endTracks() { tracksEnded = true }
        override fun seekMap(seekMap: SeekMap) { map = seekMap }
    }
}
