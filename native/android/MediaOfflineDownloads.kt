package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.util.concurrent.Executor

/**
 * B4.0b: private, non-evicting download cache and persistent Media3 download index.
 * Never called by RouterEntry; lazily created after explicit media user action.
 * The singleton guarantees only one SimpleCache writer for its own directory.
 */
@OptIn(UnstableApi::class)
object MediaOfflineDownloads {
    private const val DIRECTORY = "media_downloads_v1"
    private const val PAUSE_REASON = 1
    private const val MAX_PARALLEL = 2
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var manager: DownloadManager? = null

    fun stableId(url: String): String = MediaPlaybackCache.anonymousKey(url)

    @Synchronized
    private fun getCache(context: Context): SimpleCache {
        cache?.let { return it }
        val app = context.applicationContext
        val directory = File(app.filesDir, DIRECTORY).also {
            check(it.isDirectory || it.mkdirs()) { "Cannot create offline download directory" }
        }
        return SimpleCache(directory, NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
            .also { cache = it }
    }

    /** Access only from main Looper. DownloadService calls this from onCreate. */
    @Synchronized
    fun getManager(context: Context): DownloadManager {
        manager?.let { return it }
        val app = context.applicationContext
        val provider = StandaloneDatabaseProvider(app)
        val built = DownloadManager(
            app, provider, getCache(app),
            DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false),
            Executor { runnable -> runnable.run() }
        ).apply { maxParallelDownloads = MAX_PARALLEL }
        manager = built
        return built
    }

    /** May initialize/cache scan on the caller thread: invoke from player worker. */
    fun mediaSourceFactory(context: Context): DefaultMediaSourceFactory {
        val upstream = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
        val cacheSource = CacheDataSource.Factory()
            .setCache(getCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        // Default cache keys are essential: DownloadManager must share media segments.
        return DefaultMediaSourceFactory(context.applicationContext)
            .setDataSourceFactory(cacheSource)
    }

    fun request(url: String, kind: String): DownloadRequest {
        val safe = MediaSniffer.safeHttpUrl(url)
            ?: throw IllegalArgumentException("Only public HTTP(S) media URLs can be saved")
        val builder = DownloadRequest.Builder(stableId(safe), Uri.parse(safe))
        when (kind) {
            "HLS" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "DASH" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        return builder.build()
    }

    /** Only invoke after foreground user confirmation and notification permission. */
    fun enqueue(context: Context, url: String, kind: String) {
        DownloadService.sendAddDownload(
            context, MediaDownloadService::class.java, request(url, kind), false
        )
    }

    fun pause(context: Context, id: String) {
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, PAUSE_REASON, false)
    }

    fun resume(context: Context, id: String) {
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, Download.STOP_REASON_NONE, false)
    }

    fun remove(context: Context, id: String) {
        DownloadService.sendRemoveDownload(
            context, MediaDownloadService::class.java, id, false)
    }

    fun all(context: Context): List<Download> {
        val cursor = getManager(context).downloadIndex.getDownloads()
        return cursor.use {
            val found = ArrayList<Download>()
            while (it.moveToNext() && found.size < 100) found.add(it.download)
            found.sortedByDescending { download -> download.updateTimeMs }
        }
    }
}
