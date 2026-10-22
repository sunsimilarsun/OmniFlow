package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import org.json.JSONObject
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import android.os.StatFs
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
    private const val MIN_FREE_BYTES = 512L * 1024 * 1024
    private const val HEADER_PREFS = "omniflow_offline_request_context"
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var manager: DownloadManager? = null

    fun stableId(url: String): String = MediaPlaybackCache.anonymousKey(url)

    /**
     * Persist only already-sanitized UA and HTTPS Origin Referer for an explicit
     * user download. Header preferences omit Cookie/Authorization; Media3's\n     * DownloadIndex still necessarily stores the original signed media URL.
     */
    private fun sanitizedHeaders(url: String, supplied: Map<String, String>): Map<String, String> {
        val origin = supplied["Referer"].orEmpty()
        return MediaRequestContext.forCandidate(
            origin, url, mapOf("Referer" to origin), supplied["User-Agent"].orEmpty()
        )
    }

    private fun headerPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(HEADER_PREFS, Context.MODE_PRIVATE)

    fun rememberHeaders(context: Context, url: String, headers: Map<String, String>) {
        val safe = MediaSniffer.safeHttpUrl(url) ?: error("Invalid media URL")
        val clean = sanitizedHeaders(safe, headers)
        val objectData = JSONObject()
        for ((key, value) in clean) objectData.put(key, value)
        check(headerPrefs(context).edit()
            .putString(stableId(safe), objectData.toString()).commit()) {
            "Unable to store media request context"
        }
    }

    private fun headersFor(context: Context, url: String): Map<String, String> {
        val raw = headerPrefs(context).getString(stableId(url), null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            sanitizedHeaders(url, mapOf(
                "Referer" to obj.optString("Referer"),
                "User-Agent" to obj.optString("User-Agent")
            ))
        } catch (_: Exception) { emptyMap() }
    }

    /** The same per-resource resolver is used by downloads and offline playback.
     * Child HLS segments do not silently inherit a different site's Referer.
     * Sites requiring separate segment headers need future scoped adapters. */
    private fun networkFactory(context: Context): ResolvingDataSource.Factory {
        val upstream = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
        val app = context.applicationContext
        val resolver = object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val safe = MediaSniffer.safeHttpUrl(dataSpec.uri.toString())
                    ?: return dataSpec
                val inherited = headersFor(app, safe)
                return if (inherited.isEmpty()) dataSpec else
                    dataSpec.withRequestHeaders(dataSpec.httpRequestHeaders + inherited)
            }
        }
        return ResolvingDataSource.Factory(upstream, resolver)
    }

    fun hasEnoughSpace(context: Context): Boolean {
        val stats = StatFs(context.applicationContext.filesDir.absolutePath)
        return stats.availableBytes >= MIN_FREE_BYTES
    }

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
            networkFactory(app),
            Executor { runnable -> runnable.run() }
        ).apply { maxParallelDownloads = MAX_PARALLEL }
        manager = built
        return built
    }

    /** May initialize/cache scan on the caller thread: invoke from player worker. */
    fun mediaSourceFactory(
        context: Context, cacheOnly: Boolean = false
    ): DefaultMediaSourceFactory {
        val cacheSource = CacheDataSource.Factory()
            .setCache(getCache(context))
            // Playback never writes to a span owned by the downloader.
            .setCacheWriteDataSinkFactory(null)
        if (cacheOnly) {
            // A completed download must never silently fall back to internet.
            // A missing cache span is an error, not a hidden redownload.
            cacheSource.setUpstreamDataSourceFactory(null)
        } else {
            cacheSource.setUpstreamDataSourceFactory(networkFactory(context))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        // Default cache keys are essential: DownloadManager must share media segments.
        return DefaultMediaSourceFactory(context.applicationContext)
            .setDataSourceFactory(cacheSource)
    }

    fun request(url: String, kind: String): DownloadRequest {
        val safe = MediaSniffer.safeHttpUrl(url)
            ?: throw IllegalArgumentException("Only public HTTP(S) media URLs can be saved")
        val builder = DownloadRequest.Builder(stableId(safe), Uri.parse(safe))
            .setData(kind.take(20).toByteArray(Charsets.UTF_8))
        when (kind) {
            "HLS" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "DASH" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        return builder.build()
    }

    /** Only invoke after foreground user confirmation and notification permission. */
    fun enqueue(context: Context, url: String, kind: String,
                safeHeaders: Map<String, String> = emptyMap()) {
        require(hasEnoughSpace(context)) { "剩余空间不足 512 MiB，下载未开始" }
        rememberHeaders(context, url, safeHeaders)
        DownloadService.sendAddDownload(
            context, MediaDownloadService::class.java, request(url, kind), true
        )
    }

    /** Failed-task retry keeps the request's original persisted UA/Referer. */
    fun retry(context: Context, original: DownloadRequest) {
        require(hasEnoughSpace(context)) { "剩余空间不足 512 MiB，下载未开始" }
        DownloadService.sendAddDownload(
            context, MediaDownloadService::class.java, original, true
        )
    }

    fun pause(context: Context, id: String) {
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, PAUSE_REASON, false)
    }

    fun resume(context: Context, id: String) {
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, Download.STOP_REASON_NONE, true)
    }

    fun remove(context: Context, id: String) {
        DownloadService.sendRemoveDownload(
            context, MediaDownloadService::class.java, id, false)
        headerPrefs(context).edit().remove(id).apply()
    }

    /**
     * Live task state: active jobs from DownloadManager first, persisted index
     * for paused/completed jobs. Read only while a download UI is visible;
     * never from Router cold startup.
     */
    fun status(context: Context, url: String): Download? {
        val safe = MediaSniffer.safeHttpUrl(url) ?: return null
        val id = stableId(safe)
        val active = getManager(context)
        return active.currentDownloads.firstOrNull { it.request.id == id }
            ?: active.downloadIndex.getDownload(id)
    }

    fun all(context: Context): List<Download> {
        val currentManager = getManager(context)
        val inProgress = currentManager.currentDownloads.associateBy { it.request.id }
        val merged = LinkedHashMap<String, Download>()
        val cursor = currentManager.downloadIndex.getDownloads()
        cursor.use {
            while (it.moveToNext() && merged.size < 100) {
                val indexed = it.download
                merged[indexed.request.id] = inProgress[indexed.request.id] ?: indexed
            }
        }
        // Newly enqueued active tasks may not yet be present in the index.
        for ((id, item) in inProgress) {
            if (merged.size >= 100) break
            merged.putIfAbsent(id, item)
        }
        return merged.values.sortedByDescending { it.updateTimeMs }
    }
}
