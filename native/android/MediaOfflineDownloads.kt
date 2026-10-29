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
import androidx.media3.datasource.cache.ContentMetadata
import java.util.Locale
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import android.os.StatFs
import android.os.SystemClock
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
    private const val QUOTA_PREFS = "omniflow_media_storage_quota"
    private const val HEADER_PREFS = "omniflow_offline_request_context"
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var manager: DownloadManager? = null
    @Volatile private var hlsHeaderIndex: MediaHlsHeaderIndex? = null
    private val pendingSaves = MediaPendingSaveGuard()

    fun stableId(url: String): String = MediaPlaybackCache.anonymousKey(url)

    /** Reopen an exact, already saved media URL without creating another task.
     * Never infer identity from a filename/title or strip signed URL parameters.
     */
    enum class ReuseMode { NONE, IN_PROGRESS, COMPLETED, PAUSED, FAILED, BUSY }

    fun reuseMode(context: Context, url: String): ReuseMode =
        reuseModeForState(status(context, url)?.state)

    /** Pure state mapping, deliberately independent from Activity and I/O. */
    fun reuseModeForState(state: Int?): ReuseMode {
        return when (state) {
            Download.STATE_COMPLETED -> ReuseMode.COMPLETED
            Download.STATE_DOWNLOADING, Download.STATE_QUEUED -> ReuseMode.IN_PROGRESS
            Download.STATE_STOPPED -> ReuseMode.PAUSED
            Download.STATE_FAILED -> ReuseMode.FAILED
            Download.STATE_REMOVING, Download.STATE_RESTARTING -> ReuseMode.BUSY
            else -> ReuseMode.NONE
        }
    }

    enum class AddResult { STARTED, ALREADY_COMPLETE, ALREADY_DOWNLOADING, PAUSED, FAILED, BUSY, THROTTLED }

    /**
     * Lightweight integrity check for a completed *direct* resource. Media3
     * owns every byte; this never reads, rewrites or invalidates raw cache files.
     * Missing length or adaptive playlists are UNKNOWN, not VERIFIED.
     */
    internal fun completedCacheEvidence(
        context: Context, completed: Download
    ): MediaCompletedCachePolicy.Evidence {
        if (completed.state != Download.STATE_COMPLETED)
            return MediaCompletedCachePolicy.Evidence.UNKNOWN
        val url = completed.request.uri.toString()
        val kind = completed.request.data.toString(Charsets.UTF_8)
            .ifBlank { MediaSourcePolicy.detectKind(url).orEmpty() }
        if (kind.uppercase(Locale.ROOT) !in setOf(
                "VIDEO", "AUDIO", "MP4", "M4V", "WEBM",
                "MP3", "M4A", "AAC", "OGG", "OGA", "WAV", "OPUS", "FLAC"
            )) return MediaCompletedCachePolicy.Evidence.UNKNOWN
        val source = getCache(context)
        val metadataBytes = ContentMetadata.getContentLength(source.getContentMetadata(url))
        // DownloadIndex may know the exact length even when cache metadata
        // cannot provide it. Never infer completeness from an index row alone.
        val length = if (metadataBytes > 0L) metadataBytes else completed.contentLength
        return MediaCompletedCachePolicy.classify(
            kind, length, length > 0L && source.isCached(url, 0L, length)
        )
    }

    /**
     * Persist only already-sanitized UA and HTTPS Origin Referer for an explicit
     * user download. Header preferences omit Cookie/Authorization; Media3's\n     * DownloadIndex still necessarily stores the original signed media URL.
     */
    private fun sanitizedHeaders(url: String, supplied: Map<String, String>): Map<String, String> =
        MediaSourcePolicy.safeHeaders(url, supplied)

    private fun headerPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(HEADER_PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun rememberHeaders(context: Context, url: String,
                        headers: Map<String, String>, kind: String = "") {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: error("Invalid media URL")
        val clean = sanitizedHeaders(safe, headers)
        val objectData = JSONObject()
        for ((key, value) in clean) objectData.put(key, value)
        if (kind == "HLS" && safe.startsWith("https://", ignoreCase = true)) {
            MediaHlsScope.scopeForManifest(safe)?.let {
                objectData.put("HlsOrigin", it.origin)
                objectData.put("HlsDirectory", it.directory)
            }
        }
        check(headerPrefs(context).edit()
            .putString(stableId(safe), objectData.toString()).commit()) {
            "Unable to store media request context"
        }
        // A newly saved manifest may introduce a more specific HLS scope.
        hlsHeaderIndex = null
    }

    private fun decodeHeaders(url: String, obj: JSONObject): Map<String, String> =
        sanitizedHeaders(url, mapOf(
            "Referer" to obj.optString("Referer"),
            "User-Agent" to obj.optString("User-Agent")
        ))

    /**
     * Rebuild HLS directory scopes only after an explicit metadata change.
     * HLS playlists can request thousands of segments; the prior implementation
     * scanned every saved record and parsed every JSON blob for each segment.
     * No HLS index is initialized from Router startup.
     */
    private fun hlsScopeIndex(context: Context): MediaHlsHeaderIndex {
        hlsHeaderIndex?.let { return it }
        return synchronized(this) {
            hlsHeaderIndex ?: run {
                val entries = headerPrefs(context).all.values.asSequence()
                    .filterIsInstance<String>()
                    .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                    .mapNotNull { obj ->
                        val scope = MediaHlsScope.Scope(
                            obj.optString("HlsOrigin"), obj.optString("HlsDirectory")
                        )
                        if (scope.origin.isBlank() || scope.directory.isBlank()) null
                        else {
                            val probeUrl = scope.origin.removeSuffix("/") +
                                scope.directory + "__scope_check__.ts"
                            MediaHlsHeaderIndex.Entry(scope, decodeHeaders(probeUrl, obj))
                        }
                    }.toList()
                MediaHlsHeaderIndex(entries).also { hlsHeaderIndex = it }
            }
        }
    }

    private fun headersFor(context: Context, url: String): Map<String, String> {
        val prefs = headerPrefs(context)
        prefs.getString(stableId(url), null)?.let { raw ->
            // Exact request context wins over inherited HLS directory context.
            return try { decodeHeaders(url, JSONObject(raw)) } catch (_: Exception) { emptyMap() }
        }
        return hlsScopeIndex(context).headersFor(url)
    }

    /** The same per-resource resolver is used by downloads and offline playback.
     * Child HLS segments do not silently inherit a different site's Referer.
     * Sites requiring separate segment headers need future scoped adapters. */
    private fun networkFactory(context: Context,
                               role: MediaNetworkStats.Role): ResolvingDataSource.Factory {
        val upstream = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(false)
            .setTransferListener(MediaNetworkStats.listener(role))
        val app = context.applicationContext
        val resolver = object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val safe = MediaSourcePolicy.safeHttpUrl(dataSpec.uri.toString())
                    ?: return dataSpec
                val inherited = headersFor(app, safe)
                return if (inherited.isEmpty()) dataSpec else
                    dataSpec.withRequestHeaders(dataSpec.httpRequestHeaders + inherited)
            }
        }
        return ResolvingDataSource.Factory(upstream, resolver)
    }

    private fun quotaPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)

    fun maxLibraryBytes(context: Context): Long {
        val saved = quotaPrefs(context).getLong("maxLibraryBytes", MediaStoragePolicy.DEFAULT_MAX_BYTES)
        return saved.takeIf { MediaStoragePolicy.validLimit(it) }
            ?: MediaStoragePolicy.DEFAULT_MAX_BYTES
    }

    fun setMaxLibraryBytes(context: Context, bytes: Long) {
        require(MediaStoragePolicy.validLimit(bytes)) { "不支持的容量上限" }
        check(quotaPrefs(context).edit().putLong("maxLibraryBytes", bytes).commit()) {
            "无法保存容量配置"
        }
    }

    fun libraryBytes(context: Context): Long = getCache(context).cacheSpace

    fun freeBytes(context: Context): Long =
        StatFs(context.applicationContext.filesDir.absolutePath).availableBytes

    fun storageStopReason(context: Context): Int =
        MediaStoragePolicy.stopReason(
            freeBytes(context), libraryBytes(context), maxLibraryBytes(context)
        )

    fun hasEnoughSpace(context: Context): Boolean = storageStopReason(context) == 0

    private fun requireSpace(context: Context) {
        when (storageStopReason(context)) {
            MediaStoragePolicy.LOW_SPACE -> error("设备剩余空间不足 512 MiB，任务未启动")
            MediaStoragePolicy.LIBRARY_LIMIT -> error("媒体下载已达到设置的容量上限")
        }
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
            networkFactory(app, MediaNetworkStats.Role.DOWNLOAD),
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
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    MediaNetworkStats.cachedRead(cachedBytesRead)
                }
                override fun onCacheIgnored(reason: Int) = Unit
            })
            // Playback never writes to a span owned by the downloader.
            .setCacheWriteDataSinkFactory(null)
        if (cacheOnly) {
            // A completed download must never silently fall back to internet.
            // A missing cache span is an error, not a hidden redownload.
            cacheSource.setUpstreamDataSourceFactory(null)
        } else {
            cacheSource.setUpstreamDataSourceFactory(
                networkFactory(context, MediaNetworkStats.Role.PLAYER))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        // Default cache keys are essential: DownloadManager must share media segments.
        return DefaultMediaSourceFactory(context.applicationContext)
            .setDataSourceFactory(cacheSource)
    }

    fun request(url: String, kind: String): DownloadRequest {
        val safe = MediaSourcePolicy.safeHttpUrl(url)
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
    @Synchronized
    fun enqueue(context: Context, url: String, kind: String,
                safeHeaders: Map<String, String> = emptyMap()): AddResult {
        // Media3's AddDownload on an existing completed request can cause a
        // new download or state reset. Never submit it again for the same URL.
        when (reuseMode(context, url)) {
            ReuseMode.COMPLETED -> {
                val completed = status(context, url)
                if (completed?.state != Download.STATE_COMPLETED)
                    error("媒体保存任务正在变化，未重复提交下载；请重新核对原任务")
                when (completedCacheEvidence(context, completed)) {
                    MediaCompletedCachePolicy.Evidence.MISSING ->
                        error("已完成任务的本地缓存不完整，未重新下载或删除原任务；请在媒体库核对")
                    MediaCompletedCachePolicy.Evidence.UNKNOWN,
                    MediaCompletedCachePolicy.Evidence.VERIFIED -> Unit
                }
                return AddResult.ALREADY_COMPLETE
            }
            ReuseMode.IN_PROGRESS -> return AddResult.ALREADY_DOWNLOADING
            ReuseMode.PAUSED -> return AddResult.PAUSED
            ReuseMode.FAILED -> return AddResult.FAILED
            ReuseMode.BUSY -> return AddResult.BUSY
            ReuseMode.NONE -> Unit
        }
        val id = request(url, kind).id
        // A rapid double-tap may precede DownloadManager/index updates. Do not
        // send duplicate intents for the same request in this short window.
        when (pendingSaves.admit(id, SystemClock.elapsedRealtime())) {
            MediaPendingSaveGuard.Admission.ACCEPTED -> Unit
            MediaPendingSaveGuard.Admission.DUPLICATE -> return AddResult.ALREADY_DOWNLOADING
            MediaPendingSaveGuard.Admission.SATURATED -> return AddResult.THROTTLED
        }
        try {
            requireSpace(context)
            rememberHeaders(context, url, safeHeaders, kind)
            DownloadService.sendAddDownload(
                context, MediaDownloadService::class.java, request(url, kind), true
            )
        } catch (error: Exception) {
            pendingSaves.release(id)
            throw error
        }
        return AddResult.STARTED
    }

    /** Failed-task retry keeps the request's original persisted UA/Referer. */
    fun retry(context: Context, original: DownloadRequest) {
        requireSpace(context)
        DownloadService.sendAddDownload(
            context, MediaDownloadService::class.java, original, true
        )
    }

    fun pause(context: Context, id: String) {
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, PAUSE_REASON, false)
    }

    fun resume(context: Context, id: String) {
        requireSpace(context)
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java,
            id, Download.STOP_REASON_NONE, true)
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        DownloadService.sendRemoveDownload(
            context, MediaDownloadService::class.java, id, false)
        headerPrefs(context).edit().remove(id).apply()
        // Removed scoped credentials must not be inherited by later requests.
        hlsHeaderIndex = null
    }

    /**
     * Live task state: active jobs from DownloadManager first, persisted index
     * for paused/completed jobs. Read only while a download UI is visible;
     * never from Router cold startup.
     */
    fun status(context: Context, url: String): Download? {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: return null
        val id = stableId(safe)
        val active = getManager(context)
        return active.currentDownloads.firstOrNull { it.request.id == id }
            ?: active.downloadIndex.getDownload(id)
    }

    /**
     * Suggest completed saved requests whose public URL origin/path matches
     * while query differs. Matches are NOT proof of content identity and must
     * never trigger automatic cache reuse, DownloadRequest aliasing or transfer.
     */
    fun suggestCompletedByLocation(
        context: Context, url: String, kind: String
    ): List<Download> =
        suggestCompletedByLocation(getManager(context).downloadIndex, url, kind)

    /** May scan the complete persisted index; invoke this overload on an IO worker. */
    fun suggestCompletedByLocation(
        index: DownloadIndex, url: String, kind: String
    ): List<Download> {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: return emptyList()
        // Do not use all(): that is a bounded *display* list. An older
        // completed download may be the correct candidate even after the
        // download library grows past the first 100 index entries.
        val recent = MediaRecentItems<Download>(
            6, { it.updateTimeMs }, { it.request.id }
        )
        val cursor = index.getDownloads(Download.STATE_COMPLETED)
        cursor.use {
            while (it.moveToNext()) {
                val saved = it.download
                val existingUrl = saved.request.uri.toString()
                if (!MediaSavedCandidateMatch.sameLocationDifferentQuery(safe, existingUrl)) continue
                val savedKind = saved.request.data.toString(Charsets.UTF_8)
                    .ifBlank { MediaSourcePolicy.detectKind(existingUrl).orEmpty() }
                if (savedKind.equals(kind, ignoreCase = true)) recent.offer(saved)
            }
        }
        return recent.newestFirst()
    }

    data class ListSource(val index: DownloadIndex, val activeDownloads: List<Download>)

    /** Called on DownloadManager's Looper to copy its live task state. */
    fun listSource(context: Context): ListSource {
        val manager = getManager(context)
        return ListSource(manager.downloadIndex, manager.currentDownloads.toList())
    }

    /** Call from an IO worker: DownloadIndex may scan many SQLite rows. */
    fun scanList(source: ListSource): List<Download> {
        val active = source.activeDownloads.associateBy { it.request.id }
        val recent = MediaRecentItems<Download>(
            (100 - active.size).coerceAtLeast(0),
            { it.updateTimeMs }, { it.request.id }
        )
        val cursor = source.index.getDownloads()
        cursor.use {
            while (it.moveToNext()) {
                val item = it.download
                if (item.request.id !in active) recent.offer(item)
            }
        }
        // Limit the UI result, not the database cursor. getDownloads() does
        // not promise the newest records first.
        return (active.values + recent.newestFirst())
            .sortedWith(compareByDescending<Download> { it.updateTimeMs }
                .thenByDescending { it.request.id })
            .take(100)
    }

    /** Compatibility for existing explicit non-UI callers. */
    fun all(context: Context): List<Download> = scanList(listSource(context))
}
