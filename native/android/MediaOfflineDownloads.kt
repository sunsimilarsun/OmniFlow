package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent Media owns the sole cache, DownloadManager and persistent DownloadIndex.
 * The same source identity, request context and bounded cache locks are used for all modes.
 * Completed/paused/active downloads are protected from explicit temporary-cache cleanup.
 */
@OptIn(UnstableApi::class)
object MediaOfflineDownloads {
    private const val DIRECTORY = "media_shared_cache_v2"
    private const val MAX_PARALLEL = 2
    private const val QUOTA_PREFS = "omniflow_media_storage_quota"
    private const val HEADER_PREFS = "omniflow_offline_request_context"
    @Volatile private var database: StandaloneDatabaseProvider? = null
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var boundedCache: MediaBoundedCache? = null
    @Volatile private var manager: DownloadManager? = null
    // Short index/control work must not wait behind a slow origin or a multi-GB SAF export.
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaStore").apply { isDaemon = true } }
    private val preparationIo = Executors.newFixedThreadPool(2) { r -> Thread(r, "MediaPrepare").apply { isDaemon = true } }
    private val exportIo = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaExport").apply { isDaemon = true } }
    private val maintenanceIo = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaCacheMaintenance").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val cacheInitialization = Any()
    // Only protectionLock may enclose references, never the other way around.
    // Disk/cache/index work must never run while references is held.
    private val protectionLock = Any()
    private val references = Any()
    private val readers = mutableMapOf<String, Int>()
    private val deleting = mutableSetOf<String>()
    private val temporaryDeletions = mutableSetOf<String>()
    private val preparingReferences = mutableSetOf<String>()
    private val removedCleanupContexts = mutableMapOf<String, Context>()
    private val removedCleanupScheduled = mutableSetOf<String>()
    // Explicit user intent wins while asynchronous Media3 state/requirement callbacks catch up.
    // DownloadIndex remains the durable authority; this set is cleared only by explicit resume/delete.
    private val userPauseRequests = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val verifiedRoots = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val rootValidationLocks = Array(16) { Any() }
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val preparing = mutableMapOf<String, MutableList<(Result<AddResult>) -> Unit>>()

    fun stableId(url: String, headers: Map<String, String> = emptyMap()): String =
        MediaResourceIdentity.id(url, headers)

    enum class ReuseMode { NONE, IN_PROGRESS, COMPLETED, PAUSED, FAILED, BUSY }
    enum class AddResult { STARTED, ALREADY_COMPLETE, ALREADY_DOWNLOADING, PAUSED, FAILED, BUSY, THROTTLED }

    fun reuseMode(context: Context, url: String, headers: Map<String, String> = emptyMap()): ReuseMode =
        reuseModeForState(status(context, url, headers)?.state)

    fun reuseModeForState(state: Int?): ReuseMode = when (state) {
        Download.STATE_COMPLETED -> ReuseMode.COMPLETED
        Download.STATE_DOWNLOADING, Download.STATE_QUEUED -> ReuseMode.IN_PROGRESS
        Download.STATE_STOPPED -> ReuseMode.PAUSED
        Download.STATE_FAILED -> ReuseMode.FAILED
        Download.STATE_REMOVING, Download.STATE_RESTARTING -> ReuseMode.BUSY
        else -> ReuseMode.NONE
    }

    private fun existingResult(download: Download?): AddResult? = when (reuseModeForState(download?.state)) {
        ReuseMode.NONE -> null
        ReuseMode.COMPLETED -> AddResult.ALREADY_COMPLETE
        ReuseMode.IN_PROGRESS -> AddResult.ALREADY_DOWNLOADING
        ReuseMode.PAUSED -> AddResult.PAUSED
        ReuseMode.FAILED -> AddResult.FAILED
        ReuseMode.BUSY -> AddResult.BUSY
    }

    private fun headerPrefs(context: Context) = context.applicationContext
        .getSharedPreferences(HEADER_PREFS, Context.MODE_PRIVATE)
    private fun quotaPrefs(context: Context) = context.applicationContext
        .getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)

    fun rememberHeaders(context: Context, url: String, headers: Map<String, String>, kind: String = "") {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: throw MediaTransferException("UNSUPPORTED_URI")
        val obj = JSONObject()
        MediaSourcePolicy.safeHeaders(safe, headers).forEach { (k, v) -> obj.put(k, v) }
        check(headerPrefs(context).edit().putString(stableId(safe, headers), obj.toString()).commit()) {
            "CONTEXT_PERSIST_FAILED"
        }
    }

    /** UA/HTTPS-origin Referer only; Cookie and Authorization never enter this store. */
    fun requestHeaders(context: Context, id: String): Map<String, String> = try {
        val obj = JSONObject(headerPrefs(context).getString(id, "{}") ?: "{}")
        buildMap {
            obj.optString("User-Agent").takeIf { it.isNotEmpty() }?.let { put("User-Agent", it) }
            obj.optString("Referer").takeIf { it.isNotEmpty() }?.let { put("Referer", it) }
        }
    } catch (_: Exception) { emptyMap() }

    fun wifiOnly(context: Context): Boolean = quotaPrefs(context).getBoolean("wifiOnly", true)
    fun setWifiOnly(context: Context, enabled: Boolean) {
        check(quotaPrefs(context).edit().putBoolean("wifiOnly", enabled).commit())
        getManager(context).setRequirements(requirements(context))
        reconcileWifi(context)
    }
    /** Persist off the UI thread, then apply Media3 requirements only on its application Looper. */
    fun setWifiOnlyAsync(context: Context, enabled: Boolean, callback: (Result<Unit>) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val saved = runCatching {
                if (!quotaPrefs(app).edit().putBoolean("wifiOnly", enabled).commit())
                    throw MediaTransferException("STORAGE_ERROR")
            }
            main.post {
                if (saved.isFailure) callback(Result.failure(MediaTransferException("STORAGE_ERROR")))
                else initialize(app) { initialized ->
                    callback(initialized.mapCatching {
                        getManager(app).setRequirements(requirements(app))
                        reconcileWifi(app)
                    })
                }
            }
        }
    }
    private fun requireDownloadNetwork(context: Context) {
        if (!MediaNetworkPolicy.allows(context, wifiOnly(context))) throw MediaTransferException("WAITING_WIFI")
    }
    private fun reconcileWifi(context: Context) {
        val active = manager ?: return
        val allowed = MediaNetworkPolicy.allows(context, wifiOnly(context))
        val needsExtraGate = wifiOnly(context) && MediaNetworkPolicy.needsExtraWifiGate(context)
        active.currentDownloads.forEach { download ->
            if (download.request.id in userPauseRequests) return@forEach
            // Keep ordinary disconnected/metered work QUEUED under Media3 Requirements, so its
            // PlatformScheduler job survives process loss. Only unmetered non-Wi-Fi needs this stop.
            if ((allowed || !needsExtraGate) && download.stopReason == MediaStoragePolicy.WAITING_WIFI)
                active.setStopReason(download.request.id, Download.STOP_REASON_NONE)
            else if (needsExtraGate && download.stopReason == Download.STOP_REASON_NONE &&
                download.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED))
                active.setStopReason(download.request.id, MediaStoragePolicy.WAITING_WIFI)
        }
    }
    private fun watchNetwork(context: Context) {
        if (networkCallback != null) return
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                main.post { reconcileWifi(context) }
            }
            override fun onLost(network: android.net.Network) { main.post { reconcileWifi(context) } }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }
    private fun requirements(context: Context) = Requirements(
        Requirements.NETWORK or if (wifiOnly(context)) Requirements.NETWORK_UNMETERED else 0)

    fun maxLibraryBytes(context: Context): Long = quotaPrefs(context)
        .getLong("maxLibraryBytes", MediaStoragePolicy.DEFAULT_MAX_BYTES)
        .takeIf(MediaStoragePolicy::validLimit) ?: MediaStoragePolicy.DEFAULT_MAX_BYTES
    fun setMaxLibraryBytes(context: Context, bytes: Long) {
        require(MediaStoragePolicy.validLimit(bytes))
        check(quotaPrefs(context).edit().putLong("maxLibraryBytes", bytes).commit())
    }
    fun libraryBytes(context: Context): Long = getCache(context).cacheSpace
    fun freeBytes(context: Context): Long = StatFs(context.applicationContext.noBackupFilesDir.absolutePath).availableBytes
    fun storageStopReason(context: Context): Int = MediaStoragePolicy.stopReason(
        freeBytes(context), libraryBytes(context), maxLibraryBytes(context))
    /** Cache initialization and StatFs can block; service checks never run them on the main thread. */
    fun inspectStorageAsync(context: Context, callback: (Int) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val reason = runCatching { storageStopReason(app) }.getOrDefault(MediaStoragePolicy.STORAGE_CHECK_FAILED)
            main.post { callback(reason) }
        }
    }
    fun hasEnoughSpace(context: Context): Boolean = storageStopReason(context) == 0
    private fun requireSpace(context: Context) {
        if (!hasEnoughSpace(context)) throw MediaTransferException("LOW_SPACE")
    }

    private fun database(context: Context): StandaloneDatabaseProvider {
        database?.let { return it }
        return synchronized(cacheInitialization) {
            database ?: StandaloneDatabaseProvider(context.applicationContext).also { database = it }
        }
    }

    private fun getCache(context: Context): SimpleCache {
        cache?.let { return it }
        return synchronized(cacheInitialization) {
            cache?.let { return@synchronized it }
            val app = context.applicationContext
            val directory = File(app.noBackupFilesDir, DIRECTORY).also {
                check(it.isDirectory || it.mkdirs()) { "CACHE_DIRECTORY_FAILED" }
            }
            SimpleCache(directory, NoOpCacheEvictor(), database(app)).also {
                // Publish the wrapper before the volatile cache fast path becomes visible.
                boundedCache = MediaBoundedCache(it)
                cache = it
            }
        }
    }
    private fun sharedCache(context: Context): Cache {
        getCache(context)
        return checkNotNull(boundedCache)
    }

    /** Cache/index startup on IO before a visible UI queries live task state. */
    fun initialize(context: Context, callback: (Result<Unit>) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val result = runCatching { getCache(app); Unit }
            main.post { callback(result.mapCatching { getManager(app); Unit }) }
        }
    }

    fun getManager(context: Context): DownloadManager {
        manager?.let { return it }
        // Creation is confined to the application Looper; hot callers never wait
        // on cache initialization or a request-context SharedPreferences fsync.
        check(Looper.myLooper() == Looper.getMainLooper()) { "DownloadManager requires main Looper" }
        val app = context.applicationContext
        val index = DefaultDownloadIndex(database(app))
        val downloaders = DownloaderFactory { request ->
            val headers = requestHeaders(app, request.id)
            DefaultDownloaderFactory(cacheFactory(app, request.uri.toString(), headers,
                request.id, false, MediaNetworkStats.Role.DOWNLOAD), Executor { it.run() })
                .createDownloader(request)
        }
        return DownloadManager(app, index, downloaders).apply {
            maxParallelDownloads = MAX_PARALLEL
            minRetryCount = 2
            setRequirements(requirements(app))
            addListener(object : DownloadManager.Listener {
                override fun onInitialized(downloadManager: DownloadManager) {
                    reconcileWifi(app)
                    val removingIds = downloadManager.currentDownloads.filter { it.state == Download.STATE_REMOVING }
                        .map { it.request.id }
                    synchronized(references) {
                        deleting.addAll(removingIds)
                    }
                }
                override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                    val id = download.request.id
                    userPauseRequests.remove(id)
                    synchronized(references) {
                        deleting.add(id)
                        removedCleanupContexts[id] = app
                    }
                    scheduleRemovedCleanup(id)
                }
            })
            manager = this
            watchNetwork(app)
        }
    }

    private fun networkFactory(context: Context, rootUrl: String, headers: Map<String, String>,
                               id: String, role: MediaNetworkStats.Role): DataSource.Factory = DataSource.Factory {
        val http = MediaHttpDataSources.factory(rootUrl, MediaNetworkStats.listener(role)).createDataSource()
        MediaValidatedDataSource(http, getCache(context), id, rootUrl, headers, {
            requireSpace(context)
            if (role == MediaNetworkStats.Role.DOWNLOAD) requireDownloadNetwork(context)
            verifyRootForNetwork(context, rootUrl, headers, id)
        }) { reason ->
            val stop = when (reason) {
                "LOW_SPACE" -> storageStopReason(context).takeIf { it != 0 } ?: MediaStoragePolicy.LOW_SPACE
                "WAITING_WIFI" -> if (MediaNetworkPolicy.needsExtraWifiGate(context)) MediaStoragePolicy.WAITING_WIFI else 0
                "AUTH_REFRESH_REQUIRED" -> MediaStoragePolicy.AUTH_REFRESH_REQUIRED
                "CONTENT_CHANGED", "UNVERIFIABLE_RESUME" -> MediaStoragePolicy.CONTENT_CHANGED
                "RANGE_UNSUPPORTED", "INVALID_CONTENT_RANGE", "RANGE_NOT_SATISFIABLE" -> MediaStoragePolicy.RANGE_UNSUPPORTED
                else -> 0
            }
            if (stop != 0) main.post { stopForCondition(id, stop) }
        }
    }

    /** Before a resumed adaptive task fetches any missing child, verify its frozen root version. */
    private fun verifyRootForNetwork(context: Context, url: String, headers: Map<String, String>, id: String) {
        if (id in verifiedRoots) return
        synchronized(rootValidationLocks[(id.hashCode() and Int.MAX_VALUE) % rootValidationLocks.size]) {
            if (id in verifiedRoots) return
            val source = getCache(context)
            val hasOldContent = source.keys.any {
                MediaResourceIdentity.owner(it) == id && source.getCachedBytes(it, 0, C.LENGTH_UNSET.toLong()) > 0
            }
            if (hasOldContent) probeProgressive(context, url, headers, id, false, true)
            verifiedRoots.add(id)
        }
    }

    private fun cacheFactory(context: Context, url: String, headers: Map<String, String>, id: String,
                             cacheOnly: Boolean, role: MediaNetworkStats.Role): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(sharedCache(context))
            .setCacheKeyFactory(CacheKeyFactory { spec -> MediaResourceIdentity.key(id, spec.uri.toString()) })
            // Cache errors fail closed. Ignoring the cache can hide missing offline data or duplicate bytes.
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .setUpstreamDataSourceFactory(if (cacheOnly) null else networkFactory(context, url, headers, id, role))
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    if (role == MediaNetworkStats.Role.PLAYER) MediaNetworkStats.cachedRead(cachedBytesRead)
                }
                override fun onCacheIgnored(reason: Int) = Unit
            })

    /** Off-main preparation; root URL scopes child resources and cache identity. */
    fun mediaSourceFactory(context: Context, cacheOnly: Boolean = false, url: String = "",
                           headers: Map<String, String> = emptyMap(), kind: String = ""): DefaultMediaSourceFactory {
        require(url.isNotBlank()) { "Root media URL is required" }
        val id = stableId(url, headers)
        val saved = manager?.downloadIndex?.getDownload(id)
        val strictOffline = cacheOnly || saved?.state == Download.STATE_COMPLETED
        if (saved?.state == Download.STATE_COMPLETED && completedCacheEvidence(context, saved) == MediaCompletedCachePolicy.Evidence.MISSING)
            throw MediaTransferException("OFFLINE_INCOMPLETE")
        val key = MediaResourceIdentity.key(id, url)
        val progressive = kind.ifBlank { MediaSourcePolicy.detectKind(url).orEmpty() }.uppercase(Locale.ROOT) !in setOf("HLS", "DASH")
        if (!strictOffline && progressive) probeProgressive(context, url, headers, id, false)
        if (!strictOffline && progressive && getCache(context).getContentMetadata(key).get("custom_media_no_range", 0L) == 1L &&
            protectedIds(context).contains(id)) throw MediaTransferException("RANGE_UNSUPPORTED")
        val factory = cacheFactory(context, url, headers, id, strictOffline, MediaNetworkStats.Role.PLAYER)
        val leased = DataSource.Factory { LeaseDataSource(id, factory.createDataSource()) }
        return DefaultMediaSourceFactory(context.applicationContext).setDataSourceFactory(leased)
    }

    /** Whole playback-session reference; survives buffering closing its current DataSource. */
    fun acquirePlaybackReference(id: String): java.io.Closeable {
        // SQLite can wait on an unrelated index write. A deletion requested after
        // this query is still caught by its atomic in-memory tombstone below.
        val persistedRemoving = manager?.downloadIndex?.getDownload(id)?.state == Download.STATE_REMOVING
        synchronized(references) {
            if (id in deleting || persistedRemoving)
                throw MediaTransferException("RESOURCE_REMOVING")
            readers[id] = (readers[id] ?: 0) + 1
        }
        val released = AtomicBoolean()
        return java.io.Closeable {
            if (released.compareAndSet(false, true)) {
                synchronized(references) {
                    val remaining = (readers[id] ?: 1) - 1
                    if (remaining <= 0) readers.remove(id) else readers[id] = remaining
                }
                scheduleRemovedCleanup(id)
            }
        }
    }

    private class LeaseDataSource(val id: String, val delegate: DataSource) : DataSource by delegate {
        private var reference: java.io.Closeable? = null
        override fun open(dataSpec: DataSpec): Long {
            check(reference == null) { "DataSource is already open" }
            reference = acquirePlaybackReference(id)
            return try { delegate.open(dataSpec) } catch (error: Exception) {
                runCatching { close() }
                throw error
            }
        }
        override fun close() {
            try { delegate.close() } finally {
                reference?.close()
                reference = null
            }
        }
    }

    /** DownloadRequest.toMediaItem preserves exactly the downloaded HLS/DASH stream keys. */
    fun playbackItem(context: Context, url: String, kind: String,
                     headers: Map<String, String> = emptyMap()): MediaItem {
        val id = stableId(url, headers)
        val existing = manager?.downloadIndex?.getDownload(id)
        return existing?.request?.toMediaItem() ?: request(url, kind, headers).toMediaItem()
    }

    fun request(url: String, kind: String, headers: Map<String, String> = emptyMap()): DownloadRequest {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: throw MediaTransferException("UNSUPPORTED_URI")
        val builder = DownloadRequest.Builder(stableId(safe, headers), Uri.parse(safe))
            .setData(kind.take(20).uppercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
        when (kind.uppercase(Locale.ROOT)) {
            "HLS" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "DASH" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        return builder.build()
    }

    internal fun completedCacheEvidence(context: Context, completed: Download): MediaCompletedCachePolicy.Evidence {
        if (completed.state != Download.STATE_COMPLETED) return MediaCompletedCachePolicy.Evidence.UNKNOWN
        val url = completed.request.uri.toString()
        val kind = completed.request.data.toString(Charsets.UTF_8).ifBlank { MediaSourcePolicy.detectKind(url).orEmpty() }
        val source = getCache(context)
        val key = MediaResourceIdentity.key(completed.request.id, url)
        val cachedLength = ContentMetadata.getContentLength(source.getContentMetadata(key))
        val length = if (cachedLength > 0) cachedLength else completed.contentLength
        return MediaCompletedCachePolicy.classify(kind, length,
            length > 0 && source.isCached(key, 0, length), completed.contentLength)
    }

    private fun protectedIds(context: Context): Set<String> = synchronized(protectionLock) {
        quotaPrefs(context).getStringSet("persistentResources", emptySet())?.toSet().orEmpty()
    }
    private fun protect(context: Context, id: String, value: Boolean) {
        synchronized(protectionLock) {
            if (value) synchronized(references) {
                if (id in deleting) throw MediaTransferException("RESOURCE_REMOVING")
            }
            val ids = protectedIds(context).toMutableSet()
            if (value) ids.add(id) else ids.remove(id)
            check(quotaPrefs(context).edit().putStringSet("persistentResources", ids).commit())
        }
    }

    /** Tombstones outlive index removal until all owned fragments/context are safely cleaned. */
    private fun scheduleRemovedCleanup(id: String) {
        val app = synchronized(references) {
            val context = removedCleanupContexts[id] ?: return
            if ((readers[id] ?: 0) > 0 || id in preparingReferences || id in temporaryDeletions ||
                !removedCleanupScheduled.add(id)) return
            context
        }
        maintenanceIo.execute {
            val cleaned = runCatching {
                val source = getCache(app)
                source.keys.filter { MediaResourceIdentity.owner(it) == id }.forEach(source::removeResource)
                check(headerPrefs(app).edit().remove(id).commit())
                protect(app, id, false)
                verifiedRoots.remove(id)
            }.isSuccess
            synchronized(references) {
                removedCleanupScheduled.remove(id)
                if (cleaned) {
                    removedCleanupContexts.remove(id)
                    deleting.remove(id)
                }
                // On failure keep the tombstone and durable protection. An explicit
                // remove may retry maintenance; new readers/saves must not race it.
            }
        }
    }

    /** Runs on IO. A saved resource, pending save or resource with an open reader is never cleared. */
    fun clearTemporaryCache(context: Context): Long {
        val source = getCache(context)
        val resources = source.keys.mapNotNull { key -> MediaResourceIdentity.owner(key)?.let { it to key } }
            .groupBy({ it.first }, { it.second })
        var removedBytes = 0L
        resources.forEach { (id, keys) ->
            val claimed = synchronized(protectionLock) {
                if (id in protectedIds(context)) false
                else synchronized(references) {
                    if (id in deleting || id in preparingReferences || (readers[id] ?: 0) > 0) false
                    else { deleting.add(id); temporaryDeletions.add(id); true }
                }
            }
            if (!claimed) return@forEach
            try {
                keys.forEach { key ->
                    val before = source.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())
                    source.removeResource(key)
                    removedBytes += (before - source.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())).coerceAtLeast(0)
                }
            } finally {
                synchronized(references) {
                    temporaryDeletions.remove(id)
                    if (id !in removedCleanupContexts) deleting.remove(id)
                }
                scheduleRemovedCleanup(id)
            }
        }
        return removedBytes
    }

    /** Durable acceptance: selected tracks and task must exist in DownloadIndex before callback. */
    fun enqueuePrepared(context: Context, url: String, kind: String,
                        safeHeaders: Map<String, String> = emptyMap(),
                        requireConcurrent: Boolean = false,
                        callback: (Result<AddResult>) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { enqueuePrepared(context, url, kind, safeHeaders, requireConcurrent, callback) }; return
        }
        val app = context.applicationContext
        val safe = MediaSourcePolicy.safeHttpUrl(url)
        if (safe == null) { callback(Result.failure(MediaTransferException("UNSUPPORTED_URI"))); return }
        val id = stableId(safe, safeHeaders)
        val checkedCallback: (Result<AddResult>) -> Unit = { result ->
            if (result.isFailure || !requireConcurrent || kind.uppercase(Locale.ROOT) in setOf("HLS", "DASH")) {
                callback(result)
            } else io.execute {
                val checked = runCatching {
                    val task = manager?.downloadIndex?.getDownload(id)
                    val noRange = getCache(app).getContentMetadata(MediaResourceIdentity.key(id, safe))
                        .get("custom_media_no_range", 0L) == 1L
                    if (noRange && task?.state != Download.STATE_COMPLETED)
                        throw MediaTransferException("RANGE_UNSUPPORTED")
                    result.getOrThrow()
                }.recoverCatching { throw publicError(it) }
                main.post { callback(checked) }
            }
        }
        if (synchronized(references) { id in deleting }) {
            callback(Result.failure(MediaTransferException("RESOURCE_REMOVING"))); return
        }
        preparing[id]?.let { it.add(checkedCallback); return }
        if (preparing.size >= 8) { callback(Result.success(AddResult.THROTTLED)); return }
        val claimed = synchronized(references) {
            if (id in deleting) false else { preparingReferences.add(id); true }
        }
        if (!claimed) { callback(Result.failure(MediaTransferException("RESOURCE_REMOVING"))); return }
        preparing[id] = mutableListOf(checkedCallback)
        val finished = AtomicBoolean()
        var submitted = false
        var createdContext = false
        var createdProtection = false
        fun finish(result: Result<AddResult>) {
            if (!finished.compareAndSet(false, true)) return
            fun deliver() {
                val callbacks = preparing.remove(id).orEmpty()
                synchronized(references) { preparingReferences.remove(id) }
                scheduleRemovedCleanup(id)
                // One abandoned UI callback must not strand another coalesced request.
                callbacks.forEach { callback -> runCatching { callback(result) } }
            }
            val definitelyNotSubmitted = !submitted ||
                (result.exceptionOrNull() as? MediaTransferException)?.reason == "BACKGROUND_START_RESTRICTED"
            if (result.isFailure && definitelyNotSubmitted && (createdContext || createdProtection)) {
                io.execute {
                    // Keep uncertain/submitted jobs protected. A known preparation failure must
                    // not leave a new invisible pin. Initialization failure is not evidence that
                    // an older durable task is absent, and old context/protection is never ours to roll back.
                    runCatching {
                        val index = manager?.downloadIndex
                        if (index != null && index.getDownload(id) == null) {
                            if (createdProtection) protect(app, id, false)
                            if (createdContext) check(headerPrefs(app).edit().remove(id).commit())
                        }
                    }
                    main.post { deliver() }
                }
            } else deliver()
        }
        initialize(app) { initialized ->
            if (initialized.isFailure) { finish(Result.failure(MediaTransferException("STORAGE_ERROR"))); return@initialize }
            val index = getManager(app).downloadIndex
            io.execute {
                val reuse = runCatching {
                    val existing = index.getDownload(id)
                    if (existing?.state == Download.STATE_COMPLETED &&
                        completedCacheEvidence(app, existing) == MediaCompletedCachePolicy.Evidence.MISSING)
                        throw MediaTransferException("OFFLINE_INCOMPLETE")
                    existingResult(existing)
                }
                main.post {
                    if (reuse.isFailure) { finish(Result.failure(publicError(reuse.exceptionOrNull()))); return@post }
                    reuse.getOrNull()?.let { finish(Result.success(it)); return@post }
                    preparationIo.execute {
                        val prepare = runCatching {
                            requireSpace(app)
                            requireDownloadNetwork(app)
                            // Record ownership before commit: a failed commit may still have
                            // changed SharedPreferences' in-memory value and needs rollback.
                            createdContext = !headerPrefs(app).contains(id)
                            rememberHeaders(app, safe, safeHeaders, kind)
                            createdProtection = id !in protectedIds(app)
                            protect(app, id, true)
                            if (kind.uppercase(Locale.ROOT) !in setOf("HLS", "DASH"))
                                probeProgressive(app, safe, safeHeaders, id, requireConcurrent)
                            else {
                                verifiedRoots.remove(id)
                                verifyRootForNetwork(app, safe, safeHeaders, id)
                            }
                        }
                        main.post {
                            if (prepare.isFailure) finish(Result.failure(publicError(prepare.exceptionOrNull())))
                            else if (kind.uppercase(Locale.ROOT) in setOf("HLS", "DASH")) {
                                prepareAdaptive(app, safe, kind, safeHeaders, id) { prepared ->
                                    if (prepared.isFailure) finish(Result.failure(publicError(prepared.exceptionOrNull())))
                                    else { submitted = true; submitDurably(app, prepared.getOrThrow(), ::finish) }
                                }
                            } else { submitted = true; submitDurably(app, request(safe, kind, safeHeaders), ::finish) }
                        }
                    }
                }
            }
        }
    }

    private fun publicError(error: Throwable?): Throwable =
        if (error is MediaTransferException) error else MediaTransferException("PREPARE_FAILED")

    /** One-byte Range probe establishes length, validators and explicit sequential-only fallback. */
    private fun probeProgressive(context: Context, url: String, headers: Map<String, String>, id: String,
                                 requireConcurrent: Boolean, hasCachedChildren: Boolean = false) {
        val source = MediaHttpDataSources.factory(url).createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url).setPosition(0).setLength(1)
                .setHttpRequestHeaders(MediaSourcePolicy.safeHeaders(url, headers)).build())
            val response = source.responseHeaders
            fun value(name: String) = response.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
            val status = source.responseCode
            if (status == 206 && (!MediaRepresentationPolicy.validRange(value("Content-Range"), 0, 1) ||
                    value("Content-Length")?.let { it.toLongOrNull() != 1L } == true))
                throw MediaTransferException("INVALID_CONTENT_RANGE")
            val current = MediaRepresentationPolicy.Version(value("ETag").orEmpty().takeIf { it.length <= 512 }.orEmpty(),
                value("Last-Modified").orEmpty().takeIf { it.length <= 128 }.orEmpty(),
                MediaRepresentationPolicy.totalLength(status, value("Content-Range"), value("Content-Length")))
            if (current.length == 0L) throw MediaTransferException("EMPTY_RESOURCE")
            val key = MediaResourceIdentity.key(id, url)
            val metadata = getCache(context).getContentMetadata(key)
            val previous = MediaRepresentationPolicy.Version(metadata.get("custom_media_etag", "").orEmpty(),
                metadata.get("custom_media_modified", "").orEmpty(), ContentMetadata.getContentLength(metadata))
            val hasPreviousBytes = hasCachedChildren || getCache(context).getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()) > 0
            if (hasPreviousBytes) {
                MediaRepresentationPolicy.reuseFailure(previous, current)?.let { throw MediaTransferException(it) }
                val priorTarget = ContentMetadata.getRedirectedUri(metadata)?.toString() ?: url
                if (source.uri?.toString()?.let { it != priorTarget } == true)
                    throw MediaTransferException("CONTENT_CHANGED")
            }
            if (status != 206 && requireConcurrent) throw MediaTransferException("RANGE_UNSUPPORTED")
            val mutation = ContentMetadataMutations()
                .set("custom_media_no_range", if (status == 206) 0L else 1L)
                .set("custom_media_range", if (status == 206) 1L else 0L)
            if (current.etag.isNotBlank()) mutation.set("custom_media_etag", current.etag)
            if (current.modified.isNotBlank()) mutation.set("custom_media_modified", current.modified)
            if (current.length >= 0) ContentMetadataMutations.setContentLength(mutation, current.length)
            getCache(context).applyContentMetadataMutations(key, mutation)
        } catch (error: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            throw MediaTransferException(when (error.responseCode) {
                401, 403, 404, 410 -> "AUTH_REFRESH_REQUIRED"
                416 -> "RANGE_NOT_SATISFIABLE"
                else -> "HTTP_ERROR"
            })
        } finally { runCatching { source.close() } }
    }

    private fun prepareAdaptive(context: Context, url: String, kind: String, headers: Map<String, String>,
                                id: String, callback: (Result<DownloadRequest>) -> Unit) {
        val sourceFactory = cacheFactory(context, url, headers, id, false, MediaNetworkStats.Role.DOWNLOAD)
        val helper = try {
            DownloadHelper.Factory().setRenderersFactory(DefaultRenderersFactory(context))
                .setDataSourceFactory(DataSource.Factory { LeaseDataSource(id, sourceFactory.createDataSource()) })
                .create(request(url, kind, headers).toMediaItem())
        } catch (error: Exception) { callback(Result.failure(publicError(error))); return }
        val finished = AtomicBoolean()
        var deadline: Runnable? = null
        fun complete(result: Result<DownloadRequest>) {
            if (!finished.compareAndSet(false, true)) return
            deadline?.let(main::removeCallbacks)
            runCatching { helper.release() }
            callback(result)
        }
        deadline = Runnable { complete(Result.failure(MediaTransferException("PREPARE_TIMEOUT"))) }
        main.postDelayed(deadline, 30_000)
        try { helper.prepare(object : DownloadHelper.Callback {
            override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                complete(runCatching {
                    if (!tracksInfoAvailable) throw MediaTransferException("TRACKS_UNAVAILABLE")
                    for (period in 0 until helper.periodCount) {
                        val groups = helper.getTracks(period).groups
                        if (groups.any { group -> (0 until group.length).any { group.getTrackFormat(it).drmInitData != null } })
                            throw MediaTransferException("DRM_UNSUPPORTED")
                    }
                    helper.getDownloadRequest(id, kind.toByteArray(Charsets.UTF_8)).also {
                        // Empty means all tracks in Media3; don't silently broaden a failed selection.
                        if (it.streamKeys.isEmpty()) throw MediaTransferException("TRACKS_UNAVAILABLE")
                    }
                })
            }
            override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                complete(Result.failure(if (e is DownloadHelper.LiveContentUnsupportedException)
                    MediaTransferException("NOT_VOD") else publicError(e)))
            }
        }) } catch (error: Exception) { complete(Result.failure(publicError(error))) }
    }

    private fun submitDurably(context: Context, request: DownloadRequest, callback: (Result<AddResult>) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val active = getManager(context)
        val finished = AtomicBoolean()
        var deadline: Runnable? = null
        var checkingIndex = false
        lateinit var listener: DownloadManager.Listener
        fun finish(result: Result<AddResult>) {
            if (!finished.compareAndSet(false, true)) return
            active.removeListener(listener)
            deadline?.let(main::removeCallbacks)
            callback(result)
        }
        listener = object : DownloadManager.Listener {
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                if (download.request.id != request.id || finished.get() || checkingIndex) return
                checkingIndex = true
                io.execute {
                    val persisted = runCatching { downloadManager.downloadIndex.getDownload(request.id) }
                    main.post {
                        checkingIndex = false
                        if (persisted.getOrNull() != null) finish(Result.success(AddResult.STARTED))
                        else if (persisted.isFailure) finish(Result.failure(MediaTransferException("PERSISTENCE_FAILED")))
                    }
                }
            }
        }
        active.addListener(listener)
        deadline = Runnable { finish(Result.failure(MediaTransferException("PERSISTENCE_PENDING"))) }
        main.postDelayed(deadline, 15_000)
        try {
            startDownloadLifecycle(context)
        } catch (error: MediaTransferException) {
            // ACTION_INIT carries no resource command, so this failure proves that
            // this attempt has not queued an ADD and its new preparation pins may roll back.
            finish(Result.failure(error))
            return
        }
        try {
            // Every resource command shares the main Looper with pause(). A delayed
            // Service intent can initialize lifecycle, but cannot undo a later user pause.
            val stopReason = if (request.id in userPauseRequests) MediaStoragePolicy.USER_PAUSE else Download.STOP_REASON_NONE
            active.addDownload(request, stopReason)
            active.resumeDownloads()
        } catch (_: Exception) {
            // The manager command may already be queued; retain protection until the
            // DownloadIndex can establish the result instead of reporting an unsent ADD.
            finish(Result.failure(MediaTransferException("PERSISTENCE_PENDING")))
        }
    }

    /** Media3 1.9.4 ACTION_INIT has no per-resource command or stop-reason mutation. */
    private fun startDownloadLifecycle(context: Context) {
        try { DownloadService.startForeground(context, MediaDownloadService::class.java) }
        catch (_: Exception) { throw MediaTransferException("BACKGROUND_START_RESTRICTED") }
    }

    /** Legacy adapter only. New visible receivers/UI MUST use enqueuePrepared's durable callback. */
    @Deprecated("Use enqueuePrepared for durable acceptance and adaptive track selection")
    fun enqueue(context: Context, url: String, kind: String, safeHeaders: Map<String, String> = emptyMap()): AddResult {
        existingResult(status(context, url, safeHeaders))?.let { return it }
        enqueuePrepared(context, url, kind, safeHeaders) { }
        return AddResult.STARTED
    }

    /** Explicit foreground action; preserves every per-task user/authorization/storage stop reason. */
    fun resumePending(context: Context) {
        check(Looper.myLooper() == Looper.getMainLooper())
        requireDownloadNetwork(context)
        val active = getManager(context)
        startDownloadLifecycle(context)
        reconcileWifi(context)
        active.resumeDownloads()
    }

    fun retry(context: Context, original: DownloadRequest) {
        check(Looper.myLooper() == Looper.getMainLooper())
        requireSpace(context)
        requireDownloadNetwork(context)
        val active = getManager(context)
        val id = original.id
        synchronized(references) {
            if (id in deleting) throw MediaTransferException("RESOURCE_REMOVING")
            if (!preparingReferences.add(id)) throw MediaTransferException("RESOURCE_IN_USE")
        }
        try {
            startDownloadLifecycle(context)
            try {
                active.addDownload(original)
                userPauseRequests.remove(id)
                active.resumeDownloads()
            } catch (_: Exception) { throw MediaTransferException("PERSISTENCE_PENDING") }
        } finally {
            synchronized(references) { preparingReferences.remove(id) }
            scheduleRemovedCleanup(id)
        }
    }
    fun pause(context: Context, id: String) {
        check(Looper.myLooper() == Looper.getMainLooper())
        userPauseRequests.add(id)
        // Pausing an existing job needs no new foreground/background Service start.
        getManager(context).setStopReason(id, MediaStoragePolicy.USER_PAUSE)
    }
    internal fun stopForCondition(id: String, reason: Int) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (id in userPauseRequests) return
        val active = manager ?: return
        val task = active.currentDownloads.firstOrNull { it.request.id == id } ?: return
        if (task.stopReason == Download.STOP_REASON_NONE &&
            task.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED))
            active.setStopReason(id, reason)
    }
    fun resume(context: Context, id: String) {
        check(Looper.myLooper() == Looper.getMainLooper())
        requireSpace(context)
        requireDownloadNetwork(context)
        val active = getManager(context)
        val task = active.downloadIndex.getDownload(id)
        if (task?.stopReason in setOf(MediaStoragePolicy.CONTENT_CHANGED, MediaStoragePolicy.AUTH_REFRESH_REQUIRED,
                MediaStoragePolicy.RANGE_UNSUPPORTED)) throw MediaTransferException("REFRESH_REQUIRED")
        synchronized(references) { if (id in deleting) throw MediaTransferException("RESOURCE_REMOVING") }
        startDownloadLifecycle(context)
        try {
            active.setStopReason(id, Download.STOP_REASON_NONE)
            userPauseRequests.remove(id)
            active.resumeDownloads()
        } catch (_: Exception) { throw MediaTransferException("PERSISTENCE_PENDING") }
    }
    fun remove(context: Context, id: String) {
        val alreadyDeleting = synchronized(references) {
            if (id in deleting) true
            else {
                if ((readers[id] ?: 0) > 0 || id in preparingReferences) throw MediaTransferException("RESOURCE_IN_USE")
                deleting.add(id)
                false
            }
        }
        if (alreadyDeleting) {
            scheduleRemovedCleanup(id)
            throw MediaTransferException("RESOURCE_REMOVING")
        }
        try { DownloadService.sendRemoveDownload(context, MediaDownloadService::class.java, id, false) }
        catch (error: Exception) {
            synchronized(references) { deleting.remove(id) }
            throw error
        }
    }
    fun status(context: Context, url: String, headers: Map<String, String> = emptyMap()): Download? {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: return null
        val id = stableId(safe, headers)
        val active = getManager(context)
        return active.currentDownloads.firstOrNull { it.request.id == id } ?: active.downloadIndex.getDownload(id)
    }

    /** Reconstruct a progressive file through cache-only reads; cache fragment files are never shared. */
    fun exportProgressive(context: Context, id: String, destinationUri: Uri, callback: (Result<Long>) -> Unit) {
        val app = context.applicationContext
        val index = getManager(app).downloadIndex
        exportIo.execute {
            val result = runCatching {
                require(destinationUri.scheme == "content")
                val download = index.getDownload(id) ?: throw MediaTransferException("NOT_FOUND")
                if (download.state != Download.STATE_COMPLETED) throw MediaTransferException("NOT_COMPLETE")
                if (download.request.mimeType in setOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD))
                    throw MediaTransferException("UNSUPPORTED_EXPORT")
                if (completedCacheEvidence(app, download) != MediaCompletedCachePolicy.Evidence.VERIFIED)
                    throw MediaTransferException("OFFLINE_INCOMPLETE")
                val url = download.request.uri.toString()
                val source = LeaseDataSource(id, cacheFactory(app, url, requestHeaders(app, id), id,
                    true, MediaNetworkStats.Role.PLAYER).createDataSource())
                var written = 0L
                var outputOpened = false
                try {
                    source.open(DataSpec.Builder().setUri(url).build())
                    val output = app.contentResolver.openOutputStream(destinationUri, "wt")
                        ?: throw MediaTransferException("EXPORT_PERMISSION_DENIED")
                    outputOpened = true
                    output.use {
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = source.read(buffer, 0, buffer.size)
                            if (count == C.RESULT_END_OF_INPUT) break
                            it.write(buffer, 0, count); written += count
                        }
                        it.flush()
                    }
                    written
                } catch (_: Exception) {
                    if (outputOpened) runCatching { app.contentResolver.openOutputStream(destinationUri, "wt")?.close() }
                    throw MediaTransferException("EXPORT_FAILED")
                } finally { source.close() }
            }
            main.post { callback(result) }
        }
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
