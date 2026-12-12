package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.DownloadRequest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.Executor

/** Actual Media3 adaptive downloaders, selected stream keys, relative URIs and cache-only reads. */
@OptIn(UnstableApi::class)
object MediaAdaptiveCacheScenario {
    data class Report(val kind: String, val selectedTrackCount: Int, val offlineResourceCount: Int,
                      val cacheBytes: Long, val onlySelectedTracks: Boolean)

    fun run(context: Context, baseUrl: String): List<Report> {
        val directory = File(context.cacheDir, "media-adaptive-test-" + UUID.randomUUID())
        val database = StandaloneDatabaseProvider(context)
        val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
        try {
            return listOf("HLS", "DASH").map { kind ->
                val startingBytes = cache.cacheSpace
                val url = baseUrl.trimEnd('/') + if (kind == "HLS") "/hls/master.m3u8" else "/dash/manifest.mpd"
                val id = MediaResourceIdentity.id(url)
                val keys = if (kind == "HLS") listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 1))
                    else listOf(StreamKey(0, 0, 0), StreamKey(0, 1, 0))
                val request = DownloadRequest.Builder(id, Uri.parse(url))
                    .setMimeType(if (kind == "HLS") MimeTypes.APPLICATION_M3U8 else MimeTypes.APPLICATION_MPD)
                    .setStreamKeys(keys).build()
                fun factory(offline: Boolean): CacheDataSource.Factory = CacheDataSource.Factory()
                    .setCache(MediaBoundedCache(cache))
                    .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
                    .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
                    .setUpstreamDataSourceFactory(if (offline) null else DataSource.Factory {
                        MediaValidatedDataSource(MediaHttpDataSources.factory(url).createDataSource(),
                            cache, id, url, emptyMap(), {}, {})
                    })
                DefaultDownloaderFactory(factory(false), Executor { it.run() }).createDownloader(request)
                    .download { _, _, _ -> }
                val before = cache.cacheSpace
                val checked = linkedSetOf<String>()
                fun offlineBytes(target: String, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): ByteArray {
                    val source = factory(true).createDataSource()
                    val output = ByteArrayOutputStream()
                    try {
                        source.open(DataSpec.Builder().setUri(target).setPosition(position).setLength(length).build())
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = source.read(buffer, 0, buffer.size)
                            if (read == C.RESULT_END_OF_INPUT) break
                            output.write(buffer, 0, read)
                        }
                    } finally { source.close() }
                    checked.add(target)
                    check(output.size() > 0) { "empty offline resource" }
                    return output.toByteArray()
                }
                if (kind == "HLS") {
                    val master = HlsPlaylistParser().parse(Uri.parse(url), ByteArrayInputStream(offlineBytes(url)))
                        as HlsMultivariantPlaylist
                    val selected = master.copy(request.streamKeys)
                    check(selected.variants.size == 1 && selected.audios.size == 1)
                    check(selected.variants.single().url.toString().contains("/low/"))
                    check(selected.audios.single().url.toString().contains("/audio/zh/"))
                    (selected.variants.map { it.url } + selected.audios.mapNotNull { it.url }).forEach { playlistUri ->
                        val playlist = HlsPlaylistParser().parse(playlistUri,
                            ByteArrayInputStream(offlineBytes(playlistUri.toString()))) as HlsMediaPlaylist
                        check(playlist.hasEndTag) { "live playlist must not be a completed VOD" }
                        playlist.segments.forEach { segment ->
                            segment.initializationSegment?.let { init ->
                                offlineBytes(URI(playlist.baseUri).resolve(init.url).toString(), init.byteRangeOffset, init.byteRangeLength)
                            }
                            offlineBytes(URI(playlist.baseUri).resolve(segment.url).toString(), segment.byteRangeOffset, segment.byteRangeLength)
                        }
                    }
                    listOf("/hls/high/index.m3u8", "/hls/audio/en/index.m3u8").forEach { excluded ->
                        check(cache.getCachedBytes(MediaResourceIdentity.key(id, baseUrl.trimEnd('/') + excluded),
                            0, C.LENGTH_UNSET.toLong()) == 0L) { "unselected rendition downloaded" }
                    }
                } else {
                    val manifest = DashManifestParser().parse(Uri.parse(url), ByteArrayInputStream(offlineBytes(url)))
                        .copy(request.streamKeys)
                    check(manifest.periodCount == 1)
                    for (periodIndex in 0 until manifest.periodCount) {
                        val duration = manifest.getPeriodDurationUs(periodIndex)
                        val period = manifest.getPeriod(periodIndex)
                        check(period.adaptationSets.size == 2)
                        period.adaptationSets.forEach { adaptation ->
                            check(adaptation.representations.size == 1)
                            val representation = adaptation.representations.single()
                            val base = representation.baseUrls.first().url
                            representation.initializationUri?.let { init ->
                                offlineBytes(init.resolveUri(base).toString(), init.start, init.length)
                            }
                            val index = checkNotNull(representation.index)
                            val count = index.getSegmentCount(duration)
                            check(count in 1..1000) { "unbounded DASH timeline" }
                            val first = index.firstSegmentNum
                            for (segment in first until first + count) {
                                val uri = index.getSegmentUrl(segment)
                                offlineBytes(uri.resolveUri(base).toString(), uri.start, uri.length)
                            }
                        }
                    }
                }
                check(cache.cacheSpace == before) { "offline verification changed cache" }
                Report(kind, keys.size, checked.size, before - startingBytes, true)
            }
        } finally {
            try { cache.release() } finally {
                database.close()
                directory.deleteRecursively()
            }
        }
    }
}
