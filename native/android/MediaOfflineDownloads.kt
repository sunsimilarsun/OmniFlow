package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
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
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.Downloader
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
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaStore").apply { isDaemon = true } }
    private val exportIo = Executors.newSingleThreadExecutor { r -> Thread(r, "MediaExport").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val references = Any()
    private val readers = mutableMapOf<String, Int>()
    private val deleting = mutableSetOf<String>()
    private val verifiedRoots = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val rootValidationLock = Any()
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val preparing = mutableMapOf<String, MutableList<(Result<AddResult>) -> Unit>>()
    private val activeDownloadNamespaces = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var cacheContext: java.lang.ref.WeakReference<Context>? = null

    private val freshStartReasons = setOf("VALIDATOR_ABSENT", "VALIDATOR_WEAK_DATE", "VALIDATOR_MISSING", "VALIDATOR_ADDED")

    /** Resource identity remains stable; only uncertain stored bytes move to another generation. */
    private fun cacheNamespace(context: Context, id: String): String =
        headerPrefs(context).getString("generation:$id", null)?.takeIf { it.matches(Regex("[a-f0-9]{32}")) }
            ?.let { "$id:g$it" } ?: id

    internal fun playbackCacheNamespace(context: Context, id: String): String = cacheNamespace(context, id)

    internal fun cacheKey(context: Context, id: String, url: String): String =
        MediaResourceIdentity.key(cacheNamespace(context, id), url)

    private fun namespaceKeys(context: Context, namespace: String): Set<String> =
        getCache(context).keys.filterTo(mutableSetOf()) { it.substringBeforeLast(':') == namespace }

    private fun version(metadata: ContentMetadata) = MediaRepresentationPolicy.Version(
        metadata.get("custom_media_etag", "").orEmpty(), metadata.get("custom_media_modified", "").orEmpty(),
        ContentMetadata.getContentLength(metadata), metadata.get("custom_media_response_date", "").orEmpty())

    private fun needsFreshGeneration(context: Context, id: String): Boolean {
        val source = getCache(context)
        return namespaceKeys(context, cacheNamespace(context, id)).any { key ->
            (source.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()) > 0 ||
                ContentMetadata.getContentLength(source.getContentMetadata(key)) >= 0) &&
                version(source.getContentMetadata(key)).validator == null
        }
    }

    internal fun canRestartWithoutReuse(context: Context, id: String): Boolean {
        val task = task(context, id) ?: return false
        return (task.state == Download.STATE_FAILED || task.state == Download.STATE_STOPPED &&
            task.stopReason == MediaStoragePolicy.CONTENT_CHANGED) &&
            (lastFailure(context, id) in freshStartReasons || headerPrefs(context).getBoolean("fresh_pending:$id", false) ||
                task.state == Download.STATE_FAILED && getCache(context).getContentMetadata(
                    cacheKey(context, id, task.request.uri.toString())).get("custom_media_single_response", 0L) == 1L)
    }

    internal fun hasPendingFreshStart(context: Context, id: String): Boolean =
        headerPrefs(context).getBoolean("fresh_pending:$id", false)

    private fun startFreshGeneration(context: Context, id: String) = synchronized(references) {
        if (id in deleting || task(context, id)?.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED,
                Download.STATE_COMPLETED, Download.STATE_REMOVING, Download.STATE_RESTARTING))
            throw MediaTransferException("RESOURCE_IN_USE")
        requireSpace(context)
        val generation = java.util.UUID.randomUUID().toString().replace("-", "")
        if (!headerPrefs(context).edit().putString("generation:$id", generation)
                .putBoolean("fresh_pending:$id", true).remove("failure:$id").commit())
            throw MediaTransferException("PERSISTENCE_FAILED")
        // Existing factories captured their old namespace. Keep those bytes until every reader exits.
        cleanupRetiredGenerations(context, id)
        android.util.Log.i("OmniFlowMediaNetwork", "cache_fresh_generation reason=UNVERIFIABLE_REUSE")
    }

    private fun cleanupRetiredGenerations(context: Context, id: String) = synchronized(references) {
        if ((readers[id] ?: 0) != 0 || id in deleting) return@synchronized
        val current = cacheNamespace(context, id)
        val source = getCache(context)
        source.keys.filter { MediaResourceIdentity.owner(it) == id && it.substringBeforeLast(':') != current &&
            it.substringBeforeLast(':') !in activeDownloadNamespaces }
            .forEach(source::removeResource)
        verifiedRoots.removeIf { it != current && it !in activeDownloadNamespaces && (it == id || it.startsWith("$id:g")) }
    }

    private fun readerReleased(id: String) {
        val app = cacheContext?.get() ?: return
        if (cacheNamespace(app, id) == id) return
        io.execute { runCatching { cleanupRetiredGenerations(app, id) } }
    }

    private fun recordFailure(context: Context, id: String, namespace: String, reason: String?): Boolean =
        synchronized(references) {
            if (namespace != cacheNamespace(context, id)) return@synchronized false
            val editor = headerPrefs(context).edit()
            if (reason == null) editor.remove("failure:$id") else editor.putString("failure:$id", reason)
            editor.apply()
            true
        }

    fun stableId(url: String, headers: Map<String, String> = emptyMap()): String =
        MediaResourceIdentity.id(url, headers)

    enum class ReuseMode { NONE, IN_PROGRESS, COMPLETED, PAUSED, FAILED, BUSY }
    enum class AddResult { STARTED, ALREADY_COMPLETE, ALREADY_DOWNLOADING, PAUSED, FAILED, BUSY, THROTTLED }

    class SaveControl(private val onSubmitted: () -> Unit = {}) {
        var cancelled = false; private set
        var submitted = false; private set
        internal var onCancel: (() -> Unit)? = null
        fun cancel() {
            if (submitted || cancelled) return
            cancelled = true
            onCancel?.invoke(); onCancel = null
        }
        internal fun beginSubmission() {
            if (cancelled) throw MediaTransferException("SELECTION_CANCELLED")
            submitted = true; onCancel = null; onSubmitted()
        }
    }
    data class AdaptiveTrackOption(val id: String, val period: Int, val renderer: Int,
        val group: Int, val track: Int, val type: Int, val label: String, val selected: Boolean)
    data class AdaptiveTrackCatalog(val options: List<AdaptiveTrackOption>, val periods: Int)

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

    @Synchronized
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

    fun lastFailure(context: Context, id: String): String? = headerPrefs(context).getString("failure:$id", null)

    fun savedTitle(context: Context, id: String): String = headerPrefs(context).getString("title:$id", "").orEmpty()
    fun rememberTitle(context: Context, id: String, title: String) {
        val safe = title.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(180)
        if (safe.isNotBlank()) headerPrefs(context).edit().putString("title:$id", safe).apply()
    }

    fun wifiOnly(context: Context): Boolean = quotaPrefs(context).getBoolean("wifiOnly", true)
    fun setWifiOnly(context: Context, enabled: Boolean) {
        check(quotaPrefs(context).edit().putBoolean("wifiOnly", enabled).commit())
        getManager(context).setRequirements(requirements(context))
        reconcileWifi(context)
    }
    private fun requireDownloadNetwork(context: Context) {
        if (!MediaNetworkPolicy.allows(context, wifiOnly(context))) throw MediaTransferException("WAITING_WIFI")
    }
    private fun reconcileWifi(context: Context) {
        val active = manager ?: return
        val allowed = MediaNetworkPolicy.allows(context, wifiOnly(context))
        val needsExtraGate = wifiOnly(context) && MediaNetworkPolicy.needsExtraWifiGate(context)
        active.currentDownloads.forEach { download ->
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
    fun hasEnoughSpace(context: Context): Boolean = storageStopReason(context) == 0
    private fun requireSpace(context: Context) {
        if (!hasEnoughSpace(context)) throw MediaTransferException("LOW_SPACE")
    }

    @Synchronized
    private fun database(context: Context): StandaloneDatabaseProvider = database
        ?: StandaloneDatabaseProvider(context.applicationContext).also { database = it }

    @Synchronized
    private fun getCache(context: Context): SimpleCache {
        cache?.let { return it }
        val app = context.applicationContext
        cacheContext = java.lang.ref.WeakReference(app)
        val directory = File(app.noBackupFilesDir, DIRECTORY).also {
            check(it.isDirectory || it.mkdirs()) { "CACHE_DIRECTORY_FAILED" }
        }
        return SimpleCache(directory, NoOpCacheEvictor(), database(app)).also {
            cache = it
            boundedCache = MediaBoundedCache(it)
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
            val result = runCatching {
                getCache(app)
                // A process death releases all old leases without invoking their close callbacks.
                headerPrefs(app).all.keys.filter { it.startsWith("generation:") }.forEach { key ->
                    runCatching { cleanupRetiredGenerations(app, key.removePrefix("generation:")) }
                        .onFailure { android.util.Log.w("OmniFlowMediaNetwork", "cache_retired_cleanup reason=STORAGE_ERROR") }
                }
                Unit
            }
            main.post { callback(result.mapCatching { getManager(app); Unit }) }
        }
    }

    @Synchronized
    fun getManager(context: Context): DownloadManager {
        manager?.let { return it }
        check(Looper.myLooper() == Looper.getMainLooper()) { "DownloadManager requires main Looper" }
        val app = context.applicationContext
        val index = DefaultDownloadIndex(database(app))
        val downloaders = DownloaderFactory { request ->
            val headers = requestHeaders(app, request.id)
            val namespace = cacheNamespace(app, request.id)
            val sources = cacheFactory(app, request.uri.toString(), headers, request.id, false, MediaNetworkStats.Role.DOWNLOAD,
                request.mimeType in setOf(MimeTypes.APPLICATION_M3U8, MimeTypes.APPLICATION_MPD), namespace)
            val delegate = DefaultDownloaderFactory(sources, Executor { it.run() }).createDownloader(request)
            object : Downloader {
                private val cancelled = AtomicBoolean()
                override fun download(progressListener: Downloader.ProgressListener?) {
                    activeDownloadNamespaces.add(namespace)
                    try {
                        if (request.mimeType == MimeTypes.APPLICATION_M3U8)
                            MediaHlsAes128Preflight.validate(request.uri.toString(), sources, cancelled = cancelled::get)
                        delegate.download(progressListener)
                    } catch (error: MediaTransferException) {
                        recordFailure(app, request.id, namespace, error.detail)
                        throw error
                    } finally {
                        activeDownloadNamespaces.remove(namespace)
                        readerReleased(request.id)
                    }
                }
                override fun cancel() { cancelled.set(true); delegate.cancel() }
                override fun remove() = delegate.remove()
            }
        }
        return DownloadManager(app, index, downloaders).apply {
            maxParallelDownloads = MAX_PARALLEL
            minRetryCount = 2
            setRequirements(requirements(app))
            addListener(object : DownloadManager.Listener {
                override fun onInitialized(downloadManager: DownloadManager) {
                    MediaAutoSave.recover(app)
                    MediaAutoCache.recover(app)
                    reconcileWifi(app)
                    synchronized(references) {
                        downloadManager.currentDownloads.filter { it.state == Download.STATE_REMOVING }
                            .forEach { deleting.add(it.request.id) }
                    }
                }
                override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                    MediaAutoCache.onDownloadChanged(app, download)
                    MediaAutoSave.onDownloadChanged(app)
                }
                override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                    MediaAutoSave.cancel(app, download.request.id)
                    io.execute {
                        synchronized(references) {
                            if ((readers[download.request.id] ?: 0) == 0) {
                                getCache(app).keys.filter { MediaResourceIdentity.owner(it) == download.request.id }
                                    .forEach { getCache(app).removeResource(it) }
                                headerPrefs(app).edit().remove(download.request.id).remove("failure:${download.request.id}")
                                    .remove("title:${download.request.id}").remove("generation:${download.request.id}")
                                    .remove("fresh_pending:${download.request.id}").commit()
                                protect(app, download.request.id, false)
                                deleting.remove(download.request.id)
                                verifiedRoots.removeIf { it == download.request.id || it.startsWith("${download.request.id}:g") }
                                MediaPrivateRequestContext.remove(app, download.request.id)
                                MediaAutoCache.forget(app, download.request.id)
                            }
                        }
                    }
                }
            })
            manager = this
            watchNetwork(app)
        }
    }

    private fun networkFactory(context: Context, rootUrl: String, headers: Map<String, String>,
                               id: String, role: MediaNetworkStats.Role, adaptive: Boolean = false,
                               namespace: String = cacheNamespace(context, id)): DataSource.Factory = DataSource.Factory {
        val http = httpFactory(context, id, rootUrl, MediaNetworkStats.listener(role)).createDataSource()
        MediaValidatedDataSource(http, getCache(context), namespace, rootUrl, headers, {
            requireSpace(context)
            if (role == MediaNetworkStats.Role.DOWNLOAD) requireDownloadNetwork(context)
            verifyRootForNetwork(context, rootUrl, headers, id, namespace)
        }) { reason ->
            // A retired player may still fail independently. It must not stop the new download.
            if (recordFailure(context, id, namespace, reason)) {
                val stop = when (reason) {
                "LOW_SPACE" -> storageStopReason(context).takeIf { it != 0 } ?: MediaStoragePolicy.LOW_SPACE
                "WAITING_WIFI" -> if (MediaNetworkPolicy.needsExtraWifiGate(context)) MediaStoragePolicy.WAITING_WIFI else 0
                "AUTH_REFRESH_REQUIRED" -> MediaStoragePolicy.AUTH_REFRESH_REQUIRED
                "CONTENT_CHANGED", "UNVERIFIABLE_RESUME", "CONTENT_LENGTH_CHANGED", "CONTENT_ETAG_CHANGED", "CONTENT_DATE_CHANGED",
                "VALIDATOR_MISSING", "VALIDATOR_ABSENT", "VALIDATOR_WEAK_DATE", "VALIDATOR_ADDED", "REDIRECT_CHANGED" -> MediaStoragePolicy.CONTENT_CHANGED
                "RANGE_UNSUPPORTED", "INVALID_CONTENT_RANGE", "RANGE_NOT_SATISFIABLE" -> MediaStoragePolicy.RANGE_UNSUPPORTED
                else -> 0
            }
                if (stop != 0) main.post {
                    if (namespace == cacheNamespace(context, id)) manager?.setStopReason(id, stop)
                }
            }
        }.apply { allowSequentialResume = adaptive }
    }

    private fun httpFactory(context: Context, id: String, url: String,
                            listener: TransferListener? = null): androidx.media3.datasource.HttpDataSource.Factory {
        val privateContext = MediaPrivateRequestContext.load(context, id)
        if (privateContext != null) {
            if (privateContext.url != url) throw MediaTransferException("AUTH_REFRESH_REQUIRED")
            return MediaPrivateRequestContext.factory(privateContext, listener)
        }
        return MediaHttpDataSources.factory(url, listener)
    }

    /** Called lazily on the player's loader, never on the UI thread. No manifest preflight here. */
    internal fun immediatePlaybackSource(context: Context, url: String, headers: Map<String, String>, id: String,
                                         adaptive: Boolean = false, namespace: String = cacheNamespace(context, id)): DataSource {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (MediaPrivateRequestContext.save(context, url, headers) != id) throw MediaTransferException("AUTH_REFRESH_REQUIRED")
        val shared = sharedCache(context)
        if ((shared.getContentMetadata(MediaResourceIdentity.key(namespace, url))
                .get("custom_media_single_response", 0L) == 1L || hasPendingFreshStart(context, id)) &&
            namespace == cacheNamespace(context, id) && protectedIds(context).contains(id) &&
            task(context, id)?.state != Download.STATE_COMPLETED)
            throw MediaTransferException("RANGE_UNSUPPORTED")
        // Bound even the first, not-yet-probed request: a downloader must not own an entire file hole.
        val bounded = object : Cache by shared {
            private fun boundedLength(value: Long) = if (value < 0) MediaBoundedCache.BLOCK_BYTES else minOf(value, MediaBoundedCache.BLOCK_BYTES)
            override fun startReadWrite(key: String, position: Long, length: Long) = shared.startReadWrite(key, position, boundedLength(length))
            override fun startReadWriteNonBlocking(key: String, position: Long, length: Long) = shared.startReadWriteNonBlocking(key, position, boundedLength(length))
        }
        return LeaseDataSource(id, cacheFactory(context, url, headers, id, false, MediaNetworkStats.Role.PLAYER, adaptive, namespace)
            .setCache(if (adaptive) shared else bounded).createDataSource())
    }

    internal fun task(context: Context, id: String): Download? {
        val active = manager ?: return null
        return active.currentDownloads.firstOrNull { it.request.id == id } ?: active.downloadIndex.getDownload(id)
    }

    /** Before a resumed adaptive task fetches any missing child, verify its frozen root version. */
    private fun verifyRootForNetwork(context: Context, url: String, headers: Map<String, String>, id: String,
                                     namespace: String = cacheNamespace(context, id)) {
        if (namespace in verifiedRoots) return
        synchronized(rootValidationLock) {
            if (namespace in verifiedRoots) return
            val source = getCache(context)
            val hasOldContent = namespaceKeys(context, namespace).any {
                source.getCachedBytes(it, 0, C.LENGTH_UNSET.toLong()) > 0
            }
            if (hasOldContent) probeProgressive(context, url, headers, id, false, true, namespace)
            verifiedRoots.add(namespace)
        }
    }

    private fun cacheFactory(context: Context, url: String, headers: Map<String, String>, id: String,
                             cacheOnly: Boolean, role: MediaNetworkStats.Role, adaptive: Boolean = false,
                             namespace: String = cacheNamespace(context, id)): CacheDataSource.Factory {
        return CacheDataSource.Factory().setCache(sharedCache(context))
            .setCacheKeyFactory(CacheKeyFactory { spec -> MediaResourceIdentity.key(namespace, spec.uri.toString()) })
            // Cache errors fail closed. Ignoring the cache can hide missing offline data or duplicate bytes.
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .setUpstreamDataSourceFactory(if (cacheOnly) null else networkFactory(context, url, headers, id, role, adaptive, namespace))
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    if (role == MediaNetworkStats.Role.PLAYER) MediaNetworkStats.cachedRead(cachedBytesRead)
                }
                override fun onCacheIgnored(reason: Int) = Unit
            })
    }

    /** Off-main preparation; root URL scopes child resources and cache identity. */
    fun mediaSourceFactory(context: Context, cacheOnly: Boolean = false, url: String = "",
                           headers: Map<String, String> = emptyMap(), kind: String = "",
                           resourceId: String = stableId(url, headers)): DefaultMediaSourceFactory {
        require(url.isNotBlank()) { "Root media URL is required" }
        val id = resourceId
        val namespace = cacheNamespace(context, id)
        val saved = manager?.downloadIndex?.getDownload(id)
        val strictOffline = cacheOnly || saved?.state == Download.STATE_COMPLETED
        if (saved?.state == Download.STATE_COMPLETED && completedCacheEvidence(context, saved) == MediaCompletedCachePolicy.Evidence.MISSING)
            throw MediaTransferException("OFFLINE_INCOMPLETE")
        val key = MediaResourceIdentity.key(namespace, url)
        if (!strictOffline && namespace == cacheNamespace(context, id) && protectedIds(context).contains(id) &&
            (hasPendingFreshStart(context, id) || getCache(context).getContentMetadata(key)
                .get("custom_media_single_response", 0L) == 1L)) throw MediaTransferException("RANGE_UNSUPPORTED")
        val progressive = kind.ifBlank { MediaSourcePolicy.detectKind(url).orEmpty() }.uppercase(Locale.ROOT) !in setOf("HLS", "DASH")
        if (!strictOffline && progressive) probeProgressive(context, url, headers, id, false, namespace = namespace)
        if (!strictOffline && progressive && getCache(context).getContentMetadata(key).get("custom_media_no_range", 0L) == 1L &&
            protectedIds(context).contains(id)) throw MediaTransferException("RANGE_UNSUPPORTED")
        val factory = cacheFactory(context, url, headers, id, strictOffline, MediaNetworkStats.Role.PLAYER,
            kind.uppercase(Locale.ROOT) in setOf("HLS", "DASH"), namespace)
        if (kind.equals("HLS", true) && saved != null)
            MediaHlsAes128Preflight.validate(url, factory)
        val leased = DataSource.Factory { LeaseDataSource(id, factory.createDataSource()) }
        return DefaultMediaSourceFactory(context.applicationContext).setDataSourceFactory(leased)
    }

    /** Whole playback-session reference; survives buffering closing its current DataSource. */
    fun acquirePlaybackReference(id: String): java.io.Closeable {
        synchronized(references) {
            if (id in deleting || manager?.downloadIndex?.getDownload(id)?.state == Download.STATE_REMOVING)
                throw MediaTransferException("RESOURCE_REMOVING")
            readers[id] = (readers[id] ?: 0) + 1
        }
        val released = AtomicBoolean()
        return java.io.Closeable {
            if (released.compareAndSet(false, true)) synchronized(references) {
                val remaining = (readers[id] ?: 1) - 1
                if (remaining <= 0) readers.remove(id) else readers[id] = remaining
                if (remaining <= 0) readerReleased(id)
            }
        }
    }

    private class LeaseDataSource(val id: String, val delegate: DataSource) : DataSource by delegate {
        private var acquired = false
        override fun open(dataSpec: DataSpec): Long {
            synchronized(references) {
                if (id in deleting || manager?.downloadIndex?.getDownload(id)?.state == Download.STATE_REMOVING)
                    throw MediaTransferException("RESOURCE_REMOVING")
                readers[id] = (readers[id] ?: 0) + 1; acquired = true
            }
            return try { delegate.open(dataSpec) } catch (error: Exception) { close(); throw error }
        }
        override fun close() {
            try { delegate.close() } finally {
                synchronized(references) {
                    if (acquired) {
                        val remaining = (readers[id] ?: 1) - 1
                        if (remaining == 0) readers.remove(id) else readers[id] = remaining
                        if (remaining == 0) readerReleased(id)
                        acquired = false
                    }
                }
            }
        }
    }

    /** DownloadRequest.toMediaItem preserves exactly the downloaded HLS/DASH stream keys. */
    fun playbackItem(context: Context, url: String, kind: String,
                     headers: Map<String, String> = emptyMap(), resourceId: String = stableId(url, headers)): MediaItem {
        val id = resourceId
        val existing = manager?.downloadIndex?.getDownload(id)
        return existing?.request?.toMediaItem() ?: request(url, kind, headers, resourceId).toMediaItem()
    }

    fun request(url: String, kind: String, headers: Map<String, String> = emptyMap(),
                resourceId: String = stableId(url, headers)): DownloadRequest {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: throw MediaTransferException("UNSUPPORTED_URI")
        val builder = DownloadRequest.Builder(resourceId, Uri.parse(safe))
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
        val key = cacheKey(context, completed.request.id, url)
        val cachedLength = ContentMetadata.getContentLength(source.getContentMetadata(key))
        val length = if (cachedLength > 0) cachedLength else completed.contentLength
        return MediaCompletedCachePolicy.classify(kind, length,
            length > 0 && source.isCached(key, 0, length), completed.contentLength)
    }

    private fun protectedIds(context: Context): Set<String> =
        quotaPrefs(context).getStringSet("persistentResources", emptySet())?.toSet().orEmpty()
    private fun protect(context: Context, id: String, value: Boolean) {
        synchronized(references) {
            val ids = protectedIds(context).toMutableSet()
            if (value) ids.add(id) else ids.remove(id)
            check(quotaPrefs(context).edit().putStringSet("persistentResources", ids).commit())
        }
    }

    /** Runs on IO. A saved resource, pending save or resource with an open reader is never cleared. */
    fun clearTemporaryCache(context: Context): Long = synchronized(references) {
        val source = getCache(context)
        val protected = protectedIds(context)
        val before = source.cacheSpace
        source.keys.filter { key ->
            val owner = MediaResourceIdentity.owner(key)
            owner != null && owner !in protected && !MediaAutoSave.protects(context, owner) && (readers[owner] ?: 0) == 0
        }.forEach(source::removeResource)
        (before - source.cacheSpace).coerceAtLeast(0)
    }

    /** Durable acceptance: selected tracks and task must exist in DownloadIndex before callback. */
    fun enqueuePrepared(context: Context, url: String, kind: String,
                        safeHeaders: Map<String, String> = emptyMap(),
                        requireConcurrent: Boolean = false,
                        control: SaveControl? = null,
                        trackSelector: ((AdaptiveTrackCatalog, (Set<String>?) -> Unit) -> Unit)? = null,
                        callback: (Result<AddResult>) -> Unit) = enqueuePreparedForResource(context, url, kind,
        safeHeaders, requireConcurrent, control, trackSelector, stableId(url, safeHeaders), callback)

    internal fun enqueuePreparedForResource(context: Context, url: String, kind: String,
                        safeHeaders: Map<String, String> = emptyMap(),
                        requireConcurrent: Boolean = false,
                        control: SaveControl? = null,
                        trackSelector: ((AdaptiveTrackCatalog, (Set<String>?) -> Unit) -> Unit)? = null,
                        resourceId: String = stableId(url, safeHeaders),
                        callback: (Result<AddResult>) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { enqueuePreparedForResource(context, url, kind, safeHeaders, requireConcurrent, control, trackSelector, resourceId, callback) }; return
        }
        val app = context.applicationContext
        val safe = MediaSourcePolicy.safeHttpUrl(url)
        if (safe == null) { callback(Result.failure(MediaTransferException("UNSUPPORTED_URI"))); return }
        val id = resourceId
        val checkedCallback: (Result<AddResult>) -> Unit = { result ->
            if (control?.cancelled == true) {
                callback(Result.failure(MediaTransferException("SELECTION_CANCELLED")))
            } else if (result.isFailure || !requireConcurrent || kind.uppercase(Locale.ROOT) in setOf("HLS", "DASH")) {
                // In particular, failed initialization must not reopen the same broken cache
                // on the main thread and lose the completion callback.
                callback(result)
            } else {
                callback(runCatching {
                    val task = manager?.downloadIndex?.getDownload(id)
                    val noRange = getCache(app).getContentMetadata(cacheKey(app, id, safe))
                        .get("custom_media_no_range", 0L) == 1L
                    if (noRange && task?.state != Download.STATE_COMPLETED && cacheNamespace(app, id) == id)
                        throw MediaTransferException("RANGE_UNSUPPORTED")
                    result.getOrThrow()
                })
            }
        }
        preparing[id]?.let {
            if (control != null) callback(Result.success(AddResult.BUSY)) else it.add(checkedCallback)
            return
        }
        if (preparing.size >= 8) { callback(Result.success(AddResult.THROTTLED)); return }
        preparing[id] = mutableListOf(checkedCallback)
        fun finish(result: Result<AddResult>) {
            val callbacks = preparing.remove(id).orEmpty()
            callbacks.forEach { it(result) }
        }
        initialize(app) { initialized ->
            if (control?.cancelled == true) { finish(Result.failure(MediaTransferException("SELECTION_CANCELLED"))); return@initialize }
            if (initialized.isFailure) { finish(Result.failure(MediaTransferException("STORAGE_ERROR"))); return@initialize }
            val existing = getManager(app).downloadIndex.getDownload(id)
            val restartUnverified = canRestartWithoutReuse(app, id)
            val reused = if (restartUnverified) null else existingResult(existing)
            if (reused != null) {
                io.execute {
                    val checked = runCatching {
                        checkReusable(app, checkNotNull(existing), kind, safeHeaders)
                        reused
                    }
                    main.post { finish(checked) }
                }
                return@initialize
            }
            io.execute {
                val prepare = runCatching {
                    requireSpace(app)
                    requireDownloadNetwork(app)
                    if (id == stableId(safe, safeHeaders)) rememberHeaders(app, safe, safeHeaders, kind)
                    protect(app, id, true)
                    var isolated = false
                    if (restartUnverified || needsFreshGeneration(app, id)) { startFreshGeneration(app, id); isolated = true }
                    if (kind.uppercase(Locale.ROOT) !in setOf("HLS", "DASH")) {
                        try { probeProgressive(app, safe, safeHeaders, id, requireConcurrent && !isolated) }
                        catch (error: MediaTransferException) {
                            if (!requireConcurrent || isolated || error.reason != "RANGE_UNSUPPORTED") throw error
                            startFreshGeneration(app, id)
                            probeProgressive(app, safe, safeHeaders, id, false)
                        }
                    }
                    else {
                        verifyRootForNetwork(app, safe, safeHeaders, id)
                        if (kind.equals("HLS", true)) MediaHlsAes128Preflight.validate(safe,
                            cacheFactory(app, safe, safeHeaders, id, false, MediaNetworkStats.Role.DOWNLOAD, true)) {
                                control?.cancelled == true
                            }
                    }
                }
                main.post {
                    if (control?.cancelled == true) {
                        protect(app, id, false)
                        finish(Result.failure(MediaTransferException("SELECTION_CANCELLED")))
                    } else if (prepare.isFailure) {
                        protect(app, id, false)
                        finish(Result.failure(publicError(prepare.exceptionOrNull())))
                    } else if (kind.uppercase(Locale.ROOT) in setOf("HLS", "DASH")) {
                        prepareAdaptive(app, safe, kind, safeHeaders, id, control, trackSelector) { prepared ->
                            if (prepared.isFailure) {
                                protect(app, id, false)
                                finish(Result.failure(publicError(prepared.exceptionOrNull())))
                            } else submitDurably(app, prepared.getOrThrow(), control, ::finish)
                        }
                    } else submitDurably(app, request(safe, kind, safeHeaders, id), control, ::finish)
                }
            }
        }
    }

    /** Existing index entries are not evidence that legacy encrypted caches are playable. */
    internal fun checkReusable(context: Context, existing: Download, kind: String, headers: Map<String, String>) {
        if (existing.stopReason in setOf(MediaStoragePolicy.CONTENT_CHANGED, MediaStoragePolicy.AUTH_REFRESH_REQUIRED,
                MediaStoragePolicy.RANGE_UNSUPPORTED) || existing.state == Download.STATE_FAILED)
            throw MediaTransferException("REFRESH_REQUIRED")
        if (existing.state != Download.STATE_COMPLETED) return
        if (completedCacheEvidence(context, existing) == MediaCompletedCachePolicy.Evidence.MISSING)
            throw MediaTransferException("REFRESH_REQUIRED")
        if (kind.equals("HLS", true)) {
            val id = existing.request.id
            acquirePlaybackReference(id).use {
                try {
                    MediaHlsAes128Preflight.validate(existing.request.uri.toString(),
                        cacheFactory(context, existing.request.uri.toString(), headers, id, true, MediaNetworkStats.Role.PLAYER),
                        completeResource = { uri ->
                            val source = getCache(context)
                            val key = cacheKey(context, id, uri)
                            val length = ContentMetadata.getContentLength(source.getContentMetadata(key))
                            length > 0 && source.isCached(key, 0, length)
                        })
                } catch (_: IOException) { throw MediaTransferException("REFRESH_REQUIRED") }
            }
        }
    }

    private fun publicError(error: Throwable?): Throwable =
        if (error is MediaTransferException) error
        else MediaTransferException(MediaPlaybackAddressPolicy.reason(error)?.code ?: "PREPARE_FAILED")

    /** One-byte Range probe establishes length, validators and explicit sequential-only fallback. */
    private fun probeProgressive(context: Context, url: String, headers: Map<String, String>, id: String,
                                 requireConcurrent: Boolean, hasCachedChildren: Boolean = false,
                                 namespace: String = cacheNamespace(context, id)) {
        val source = httpFactory(context, id, url).createDataSource()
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
                MediaRepresentationPolicy.totalLength(status, value("Content-Range"), value("Content-Length")), value("Date").orEmpty().take(128))
            if (current.length == 0L) throw MediaTransferException("EMPTY_RESOURCE")
            val key = MediaResourceIdentity.key(namespace, url)
            val metadata = getCache(context).getContentMetadata(key)
            val previous = MediaRepresentationPolicy.Version(metadata.get("custom_media_etag", "").orEmpty(),
                metadata.get("custom_media_modified", "").orEmpty(), ContentMetadata.getContentLength(metadata), metadata.get("custom_media_response_date", "").orEmpty())
            val hasPreviousBytes = hasCachedChildren || getCache(context).getCachedBytes(key, 0, C.LENGTH_UNSET.toLong()) > 0
            if (hasPreviousBytes) {
                MediaRepresentationPolicy.reuseIssue(previous, current)?.let { issue ->
                    recordFailure(context, id, namespace, issue)
                    throw MediaTransferException(MediaRepresentationPolicy.failureReason(issue), issue)
                }
                val priorTarget = ContentMetadata.getRedirectedUri(metadata)?.toString() ?: url
                if (source.uri?.toString()?.let { it != priorTarget } == true) {
                    recordFailure(context, id, namespace, "REDIRECT_CHANGED")
                    throw MediaTransferException("UNVERIFIABLE_RESUME", "REDIRECT_CHANGED")
                }
            }
            if (status != 206 && requireConcurrent) throw MediaTransferException("RANGE_UNSUPPORTED")
            val mutation = ContentMetadataMutations()
                .set("custom_media_no_range", if (status == 206) 0L else 1L)
                .set("custom_media_single_response", if (status != 206 || current.validator == null) 1L else 0L)
                // Without a validator, cache the fresh response sequentially; do not split it
                // into independent Range responses that cannot prove their shared version.
                .set("custom_media_range", if (status == 206 && current.validator != null) 1L else 0L)
            if (current.etag.isNotBlank()) mutation.set("custom_media_etag", current.etag)
            if (current.modified.isNotBlank()) mutation.set("custom_media_modified", current.modified)
            if (current.responseDate.isNotBlank()) mutation.set("custom_media_response_date", current.responseDate)
            if (current.length >= 0) ContentMetadataMutations.setContentLength(mutation, current.length)
            ContentMetadataMutations.setRedirectedUri(mutation, source.uri?.takeIf { it.toString() != url })
            getCache(context).applyContentMetadataMutations(key, mutation)
            recordFailure(context, id, namespace, null)
        } catch (error: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            throw MediaTransferException(when (error.responseCode) {
                401, 403, 404, 410 -> "AUTH_REFRESH_REQUIRED"
                416 -> "RANGE_NOT_SATISFIABLE"
                else -> "HTTP_ERROR"
            })
        } finally { runCatching { source.close() } }
    }

    private fun prepareAdaptive(context: Context, url: String, kind: String, headers: Map<String, String>,
                                id: String, control: SaveControl?,
                                selector: ((AdaptiveTrackCatalog, (Set<String>?) -> Unit) -> Unit)?,
                                callback: (Result<DownloadRequest>) -> Unit) {
        val sourceFactory = cacheFactory(context, url, headers, id, false, MediaNetworkStats.Role.DOWNLOAD, true)
        // Track preparation commonly closes a segment before EOF. Without validators those
        // partial bytes cannot later be joined to another response, so keep this probe read-only.
        if (headerPrefs(context).getBoolean("fresh_pending:$id", false) ||
            getCache(context).getContentMetadata(cacheKey(context, id, url)).get("custom_media_single_response", 0L) == 1L)
            sourceFactory.setCacheWriteDataSinkFactory(null)
        val helper = DownloadHelper.Factory().setRenderersFactory(adaptiveDownloadRenderers())
            .setDataSourceFactory(DataSource.Factory { LeaseDataSource(id, sourceFactory.createDataSource()) })
            .create(request(url, kind, headers, id).toMediaItem())
        val finished = AtomicBoolean()
        var timeout: Runnable? = null
        fun complete(result: Result<DownloadRequest>) {
            if (!finished.compareAndSet(false, true)) return
            timeout?.let(main::removeCallbacks)
            control?.onCancel = null
            helper.release()
            callback(result)
        }
        control?.onCancel = { complete(Result.failure(MediaTransferException("SELECTION_CANCELLED"))) }
        timeout = Runnable { complete(Result.failure(MediaTransferException("PREPARE_TIMEOUT"))) }
        main.postDelayed(checkNotNull(timeout), 30_000)
        helper.prepare(object : DownloadHelper.Callback {
            override fun onPrepared(helper: DownloadHelper, tracksInfoAvailable: Boolean) {
                if (finished.get()) return
                timeout?.let(main::removeCallbacks)
                val checked = runCatching {
                    if (!tracksInfoAvailable) throw MediaTransferException("TRACKS_UNAVAILABLE")
                    for (period in 0 until helper.periodCount) {
                        val groups = helper.getTracks(period).groups
                        if (groups.any { group -> (0 until group.length).any { group.getTrackFormat(it).drmInitData != null } })
                            throw MediaTransferException("DRM_UNSUPPORTED")
                    }
                    adaptiveCatalog(helper)
                }
                if (checked.isFailure) { complete(Result.failure(publicError(checked.exceptionOrNull()))); return }
                fun selected(ids: Set<String>?) {
                    if (finished.get()) return
                    complete(runCatching {
                        if (ids == null || control?.cancelled == true) throw MediaTransferException("SELECTION_CANCELLED")
                        applyAdaptiveSelection(context, helper, checked.getOrThrow(), ids)
                        helper.getDownloadRequest(id, kind.toByteArray(Charsets.UTF_8)).also {
                            if (it.streamKeys.isEmpty()) throw MediaTransferException("TRACKS_UNAVAILABLE")
                        }
                    })
                }
                if (selector != null) {
                    runCatching { selector(checked.getOrThrow(), ::selected) }
                        .onFailure { complete(Result.failure(publicError(it))) }
                } else selected(checked.getOrThrow().options.filter { it.selected }.mapTo(HashSet()) { it.id })
            }
            override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                complete(Result.failure(if (e is DownloadHelper.LiveContentUnsupportedException)
                    MediaTransferException("NOT_VOD") else publicError(e)))
            }
        })
    }

    /** Downloading copies encoded tracks and must not depend on the device's installed decoders. */
    internal fun adaptiveDownloadRenderers(): RenderersFactory = RenderersFactory { _, _, _, _, _ -> arrayOf(
        DownloadTrackRenderer(C.TRACK_TYPE_VIDEO), DownloadTrackRenderer(C.TRACK_TYPE_AUDIO),
        DownloadTrackRenderer(C.TRACK_TYPE_TEXT)) }

    private class DownloadTrackRenderer(private val type: Int) : BaseRenderer(type) {
        override fun getName() = "DownloadTracks$type"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
            if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
        override fun isReady() = true
        override fun isEnded() = false
    }

    internal fun adaptiveCatalog(helper: DownloadHelper): AdaptiveTrackCatalog {
        val options = ArrayList<AdaptiveTrackOption>()
        for (period in 0 until helper.periodCount) {
            val mapped = helper.getMappedTrackInfo(period)
            for (renderer in 0 until mapped.rendererCount) {
                val type = mapped.getRendererType(renderer)
                if (type !in setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) continue
                val groups = mapped.getTrackGroups(renderer)
                val selected = helper.getTrackSelections(period, renderer)
                for (groupIndex in 0 until groups.length) {
                    val group = groups[groupIndex]
                    for (track in 0 until group.length) {
                        if (mapped.getTrackSupport(renderer, groupIndex, track) < C.FORMAT_EXCEEDS_CAPABILITIES) continue
                        val format = group.getFormat(track)
                        val typeLabel = when (type) { C.TRACK_TYPE_VIDEO -> "视频"; C.TRACK_TYPE_AUDIO -> "音频"; else -> "字幕" }
                        val details = listOfNotNull(
                            format.height.takeIf { it > 0 }?.let { "${it}p" },
                            format.language?.takeIf { it.isNotBlank() && it != "und" },
                            format.channelCount.takeIf { it > 0 }?.let { "$it 声道" },
                            format.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps" },
                            format.label?.takeIf { it.isNotBlank() }?.take(50)
                        ).joinToString(" · ")
                        val isSelected = selected.any { selection -> selection.trackGroup == group &&
                            (0 until selection.length()).any { selection.getIndexInTrackGroup(it) == track } }
                        options.add(AdaptiveTrackOption("$period:$renderer:$groupIndex:$track", period, renderer,
                            groupIndex, track, type, "第 ${period + 1} 段 · $typeLabel · ${details.ifBlank { "轨道 ${track + 1}" }}", isSelected))
                    }
                }
            }
        }
        if (options.isEmpty()) throw MediaTransferException("TRACKS_UNAVAILABLE")
        return AdaptiveTrackCatalog(options, helper.periodCount)
    }

    internal fun validateAdaptiveSelection(catalog: AdaptiveTrackCatalog, ids: Set<String>): List<AdaptiveTrackOption> {
        val chosen = catalog.options.filter { it.id in ids }
        if (chosen.size != ids.size || (0 until catalog.periods).any { period ->
                chosen.none { it.period == period && it.type in setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO) }
            }) throw MediaTransferException("TRACK_SELECTION_EMPTY")
        // If this period exposes audio and video independently, keep at least one of each.
        for (period in 0 until catalog.periods) for (type in listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)) {
            if (catalog.options.any { it.period == period && it.type == type } &&
                chosen.none { it.period == period && it.type == type }) throw MediaTransferException("TRACK_SELECTION_EMPTY")
        }
        return chosen
    }

    internal fun applyAdaptiveSelection(context: Context, helper: DownloadHelper, catalog: AdaptiveTrackCatalog, ids: Set<String>) {
        val chosen = validateAdaptiveSelection(catalog, ids)
        for (period in 0 until helper.periodCount) helper.clearTrackSelections(period)
        val parameters = DownloadHelper.getDefaultTrackSelectorParameters(context)
        chosen.groupBy { it.period to it.renderer }.forEach { (target, tracks) ->
            val overrides = tracks.groupBy { it.group }.map { (group, grouped) ->
                androidx.media3.exoplayer.trackselection.DefaultTrackSelector.SelectionOverride(group, *grouped.map { it.track }.toIntArray())
            }
            helper.addTrackSelectionForSingleRenderer(target.first, target.second, parameters, overrides)
        }
    }

    private fun submitDurably(context: Context, request: DownloadRequest, control: SaveControl?, callback: (Result<AddResult>) -> Unit) {
        val active = getManager(context)
        val submittedNamespace = cacheNamespace(context, request.id)
        val finished = AtomicBoolean()
        lateinit var listener: DownloadManager.Listener
        fun finish(result: Result<AddResult>) {
            if (!finished.compareAndSet(false, true)) return
            active.removeListener(listener)
            callback(result)
        }
        listener = object : DownloadManager.Listener {
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                if (download.request.id != request.id) return
                if (download.state !in setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_COMPLETED)) return
                io.execute {
                    val persisted = runCatching { downloadManager.downloadIndex.getDownload(request.id) }
                    main.post {
                        if (persisted.getOrNull() != null) {
                            val committed = synchronized(references) {
                                submittedNamespace == cacheNamespace(context, request.id) &&
                                    headerPrefs(context).edit().remove("fresh_pending:${request.id}").commit()
                            }
                            if (!committed)
                                finish(Result.failure(MediaTransferException("PERSISTENCE_FAILED")))
                            else finish(Result.success(AddResult.STARTED))
                        }
                        else if (persisted.isFailure) finish(Result.failure(MediaTransferException("PERSISTENCE_FAILED")))
                    }
                }
            }
        }
        active.addListener(listener)
        main.postDelayed({ finish(Result.failure(MediaTransferException("PERSISTENCE_PENDING"))) }, 15_000)
        try {
            // DownloadService owns foreground lifecycle; DownloadIndex is the sole task state machine.
            control?.beginSubmission()
            DownloadService.sendAddDownload(context, MediaDownloadService::class.java, request, true)
        } catch (error: Exception) {
            finish(Result.failure(if (error is MediaTransferException) error else MediaTransferException("BACKGROUND_START_RESTRICTED")))
        }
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
        requireDownloadNetwork(context)
        reconcileWifi(context)
        DownloadService.sendResumeDownloads(context, MediaDownloadService::class.java, true)
    }

    fun retry(context: Context, original: DownloadRequest) {
        requireSpace(context)
        requireDownloadNetwork(context)
        DownloadService.sendAddDownload(context, MediaDownloadService::class.java, original, true)
    }
    fun pause(context: Context, id: String) = DownloadService.sendSetStopReason(context,
        MediaDownloadService::class.java, id, MediaStoragePolicy.USER_PAUSE, false)
    fun resume(context: Context, id: String) {
        requireSpace(context)
        requireDownloadNetwork(context)
        val task = getManager(context).downloadIndex.getDownload(id)
        if (task?.stopReason in setOf(MediaStoragePolicy.CONTENT_CHANGED, MediaStoragePolicy.AUTH_REFRESH_REQUIRED,
                MediaStoragePolicy.RANGE_UNSUPPORTED)) throw MediaTransferException("REFRESH_REQUIRED")
        DownloadService.sendSetStopReason(context, MediaDownloadService::class.java, id, Download.STOP_REASON_NONE, true)
    }
    fun remove(context: Context, id: String) {
        synchronized(references) {
            if ((readers[id] ?: 0) > 0) throw MediaTransferException("RESOURCE_IN_USE")
            if (id in deleting) return
            deleting.add(id)
            try { DownloadService.sendRemoveDownload(context, MediaDownloadService::class.java, id, false) }
            catch (error: Exception) { deleting.remove(id); throw error }
        }
    }
    /** Only after an explicit destructive confirmation. Completion includes cache/context cleanup. */
    fun removeAndWait(context: Context, id: String, callback: (Result<Unit>) -> Unit) {
        val app = context.applicationContext
        val active = getManager(app)
        val done = AtomicBoolean()
        lateinit var listener: DownloadManager.Listener
        lateinit var timeout: Runnable
        fun finish(result: Result<Unit>) {
            if (!done.compareAndSet(false, true)) return
            active.removeListener(listener); main.removeCallbacks(timeout); callback(result)
        }
        listener = object : DownloadManager.Listener {
            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                if (download.request.id != id) return
                io.execute {
                    val result = runCatching {
                        synchronized(references) {
                            if (id in deleting || active.downloadIndex.getDownload(id) != null)
                                throw MediaTransferException("PERSISTENCE_PENDING")
                        }
                    }
                    main.post { finish(result) }
                }
            }
        }
        timeout = Runnable { finish(Result.failure(MediaTransferException("PERSISTENCE_PENDING"))) }
        active.addListener(listener); main.postDelayed(timeout, 30_000)
        runCatching { remove(app, id) }.onFailure { finish(Result.failure(it)) }
    }
    fun status(context: Context, url: String, headers: Map<String, String> = emptyMap()): Download? {
        val safe = MediaSourcePolicy.safeHttpUrl(url) ?: return null
        val id = stableId(safe, headers)
        val active = getManager(context)
        return active.currentDownloads.firstOrNull { it.request.id == id } ?: active.downloadIndex.getDownload(id)
    }

    /** Reconstruct a progressive file through cache-only reads; cache fragment files are never shared. */
    internal data class AdaptiveExportSource(val download: Download, val dataSourceFactory: DataSource.Factory,
                                            val reference: java.io.Closeable)

    /** The complete export holds a resource lease; no source on this path has an HTTP upstream. */
    internal fun adaptiveExportSource(context: Context, id: String): AdaptiveExportSource {
        val source = completeExportSource(context, id)
        if (!MediaAdaptiveExport.isAdaptive(source.download)) {
            source.reference.close()
            throw MediaTransferException("UNSUPPORTED_EXPORT")
        }
        return source
    }

    internal fun completeExportSource(context: Context, id: String): AdaptiveExportSource {
        val download = getManager(context).downloadIndex.getDownload(id) ?: throw MediaTransferException("NOT_FOUND")
        if (download.state != Download.STATE_COMPLETED) throw MediaTransferException("NOT_COMPLETE")
        if (!MediaAdaptiveExport.isAdaptive(download) && completedCacheEvidence(context, download) != MediaCompletedCachePolicy.Evidence.VERIFIED)
            throw MediaTransferException("OFFLINE_INCOMPLETE")
        val reference = acquirePlaybackReference(id)
        return try {
            val url = download.request.uri.toString()
            val factory = cacheFactory(context, url, requestHeaders(context, id), id, true, MediaNetworkStats.Role.PLAYER)
            AdaptiveExportSource(download, DataSource.Factory { LeaseDataSource(id, factory.createDataSource()) }, reference)
        } catch (error: Exception) { reference.close(); throw error }
    }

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

    /** Complete persistent snapshot for explicit search/filter/page UIs. Call on an IO worker. */
    fun scanAllDownloads(source: ListSource): List<Download> {
        val items = LinkedHashMap<String, Download>()
        source.index.getDownloads().use { cursor ->
            while (cursor.moveToNext()) items[cursor.download.request.id] = cursor.download
        }
        source.activeDownloads.forEach { items[it.request.id] = it }
        return items.values.sortedWith(compareByDescending<Download> { it.updateTimeMs }.thenBy { it.request.id })
    }

    /** Compatibility for existing explicit non-UI callers. */
    fun all(context: Context): List<Download> = scanList(listSource(context))
}
