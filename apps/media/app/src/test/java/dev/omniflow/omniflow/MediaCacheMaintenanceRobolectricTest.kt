package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowStatFs
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real production singleton, cache/index/files and callbacks; gates delay real operations, not fake task states. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(UnstableApi::class)
class MediaCacheMaintenanceRobolectricTest {
    @Test fun initializationFailurePreservesOlderProtectionAndRequestContext() {
        val app: Context = RuntimeEnvironment.getApplication()
        val url = "https://fixture.invalid/older-saved.mp4"
        val headers = mapOf("User-Agent" to "Older authorized context")
        val id = MediaOfflineDownloads.stableId(url, headers)
        val preferences = app.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)
        preferences.edit().putStringSet("persistentResources", setOf(id)).commit()
        MediaOfflineDownloads.rememberHeaders(app, url, headers)
        val contextStore = app.getSharedPreferences(HEADER_PREFS, Context.MODE_PRIVATE)
        val originalContext = contextStore.getString(id, null)
        val unavailableDirectory = File(app.cacheDir, "cache-parent-is-a-file").apply { writeText("not a directory") }
        val broken = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = unavailableDirectory
        }
        try {
            var failed: Result<MediaOfflineDownloads.AddResult>? = null
            MediaOfflineDownloads.enqueuePrepared(broken, url, "VIDEO", headers) { failed = it }
            await("real cache initialization failure") { failed != null }
            assertEquals("STORAGE_ERROR", (failed!!.exceptionOrNull() as MediaTransferException).reason)
            assertNull(MediaOfflineDownloads::class.java.getDeclaredField("manager").apply { isAccessible = true }.get(null))
            assertTrue(preferences.getStringSet("persistentResources", emptySet())!!.contains(id))
            assertEquals(originalContext, contextStore.getString(id, null))
            Fixture().use { fixture ->
                val key = fixture.seed(url, id)
                assertEquals(0L, MediaOfflineDownloads.clearTemporaryCache(fixture.app))
                assertTrue(fixture.cache.isCached(key, 0, FIXTURE_BYTES.toLong()))
            }
            evidence("initialization", JSONObject().put("realDirectoryInitializationFailed", true)
                .put("managerWasUnavailable", true).put("olderProtectionPreserved", true)
                .put("olderContextPreserved", true).put("savedCacheStillProtectedAfterRecovery", true))
        } finally { unavailableDirectory.delete() }
    }

    @Test fun readersAndPendingSaveSurviveCleanupAndDeletionDoesNotBlockUnrelatedReferences() {
        Fixture().use { fixture ->
            FailingOrigin().use { origin ->
                val heldUrl = "https://fixture.invalid/held.mp4"
                val pendingUrl = origin.url
                val temporaryUrl = "https://fixture.invalid/temporary.mp4"
                val heldId = MediaOfflineDownloads.stableId(heldUrl)
                val pendingId = MediaOfflineDownloads.stableId(pendingUrl)
                val heldKey = fixture.seed(heldUrl)
                val pendingKey = fixture.seed(pendingUrl)
                val temporaryKey = fixture.seed(temporaryUrl)
                val held = MediaOfflineDownloads.acquirePlaybackReference(heldId)
                try {
                    var preparation: Result<MediaOfflineDownloads.AddResult>? = null
                    MediaOfflineDownloads.enqueuePrepared(fixture.app, pendingUrl, "VIDEO") { preparation = it }
                    // Do not pump the application Looper yet: initialization has been queued,
                    // but neither persistent protection nor the HTTP probe has started.
                    assertFalse(fixture.protectedIds().contains(pendingId))
                    val cleared = fixture.workers.submit<Long> { MediaOfflineDownloads.clearTemporaryCache(fixture.app) }
                        .get(3, TimeUnit.SECONDS)
                    assertEquals(FIXTURE_BYTES.toLong(), cleared)
                    assertTrue(fixture.cache.isCached(heldKey, 0, FIXTURE_BYTES.toLong()))
                    assertTrue(fixture.cache.isCached(pendingKey, 0, FIXTURE_BYTES.toLong()))
                    assertFalse(fixture.cache.isCached(temporaryKey, 0, 1))

                    val deletingUrl = "https://fixture.invalid/deleting.mp4"
                    val deletingKey = fixture.seed(deletingUrl)
                    RemovalGate(fixture.cache, deletingKey).use { gate ->
                        val cleaning = fixture.workers.submit<Long> { MediaOfflineDownloads.clearTemporaryCache(fixture.app) }
                        assertTrue("real cache deletion did not reach its listener", gate.entered.await(3, TimeUnit.SECONDS))
                        // The listener holds SimpleCache's own monitor during an actual delete.
                        // It must not hold the application's references monitor as well.
                        val unrelated = fixture.workers.submit<Closeable> {
                            MediaOfflineDownloads.acquirePlaybackReference(heldId)
                        }.get(1, TimeUnit.SECONDS)
                        unrelated.close()
                        assertSame(fixture.manager, MediaOfflineDownloads.getManager(fixture.app))
                        assertReason("RESOURCE_IN_USE") { MediaOfflineDownloads.remove(fixture.app, heldId) }
                        var rejected: Result<MediaOfflineDownloads.AddResult>? = null
                        MediaOfflineDownloads.enqueuePrepared(fixture.app, deletingUrl, "VIDEO") { rejected = it }
                        assertEquals("RESOURCE_REMOVING", (rejected!!.exceptionOrNull() as MediaTransferException).reason)
                        gate.release.countDown()
                        assertEquals(FIXTURE_BYTES.toLong(), cleaning.get(3, TimeUnit.SECONDS))
                    }
                    assertTrue(fixture.cache.isCached(pendingKey, 0, FIXTURE_BYTES.toLong()))
                    await("pending save reached the real origin") { origin.entered.count == 0L }
                    assertNull(preparation)
                    origin.release.countDown()
                    await("failed save released preparation/context pins") { preparation != null }
                    assertEquals("AUTH_REFRESH_REQUIRED", (preparation!!.exceptionOrNull() as MediaTransferException).reason)
                    assertFalse(fixture.protectedIds().contains(pendingId))
                    held.close()
                    held.close() // Session reference release is idempotent.
                    val afterFailure = fixture.workers.submit<Long> { MediaOfflineDownloads.clearTemporaryCache(fixture.app) }
                        .get(3, TimeUnit.SECONDS)
                    assertEquals(FIXTURE_BYTES * 2L, afterFailure)
                    assertFalse(fixture.cache.isCached(heldKey, 0, 1))
                    assertFalse(fixture.cache.isCached(pendingKey, 0, 1))
                    evidence("claims", JSONObject().put("heldReaderSurvived", true)
                        .put("pendingSaveProtectedBeforePreferences", true).put("saveRejectedDuringDelete", true)
                        .put("unrelatedReferenceAcquiredWhileCacheDeleteBlocked", true)
                        .put("failedPreparationReleasedPin", true).put("bytesRemovedAfterFailureAndClose", afterFailure))
                } finally { held.close(); origin.release.countDown() }
            }
        }
    }

    @Test fun removedIndexRowKeepsTombstoneUntilDeferredFragmentCleanupCompletes() {
        Fixture().use { fixture ->
            val url = "https://fixture.invalid/saved.mp4"
            val request = MediaOfflineDownloads.request(url, "VIDEO")
            fixture.manager.pauseDownloads()
            fixture.manager.addDownload(request, MediaStoragePolicy.USER_PAUSE)
            await("saved row is persisted") { fixture.manager.downloadIndex.getDownload(request.id)?.state == Download.STATE_STOPPED }
            fixture.seed(url)
            // An extra owned fragment is deliberately outside ProgressiveDownloader.remove's
            // root key. The app's onDownloadRemoved maintenance must remove it too.
            val childKey = fixture.seed(url + "?unused-child=1", request.id)
            fixture.app.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet("persistentResources", setOf(request.id)).commit()
            MediaOfflineDownloads.rememberHeaders(fixture.app, url, emptyMap())
            val held = MediaOfflineDownloads.acquirePlaybackReference(request.id)
            try {
                assertReason("RESOURCE_IN_USE") { MediaOfflineDownloads.remove(fixture.app, request.id) }
                var removed = false
                fixture.manager.addListener(object : DownloadManager.Listener {
                    override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                        if (download.request.id == request.id) removed = true
                    }
                })
                RemovalGate(fixture.cache, childKey).use { gate ->
                    // Direct Media3 removal models a restored REMOVING row whose existing
                    // reference predates delivery of onDownloadRemoved to the application.
                    fixture.manager.removeDownload(request.id)
                    await("Media3 removed the durable row") { removed }
                    assertNull(fixture.manager.downloadIndex.getDownload(request.id))
                    assertEquals(1L, gate.entered.count)
                    assertTrue(fixture.cache.isCached(childKey, 0, FIXTURE_BYTES.toLong()))
                    assertReason("RESOURCE_REMOVING") { MediaOfflineDownloads.acquirePlaybackReference(request.id) }
                    held.close()
                    assertTrue("last reference did not schedule maintenance", gate.entered.await(3, TimeUnit.SECONDS))
                    var initialized: Result<Unit>? = null
                    MediaOfflineDownloads.initialize(fixture.app) { initialized = it }
                    await("control queue while fragment deletion is blocked", 1500) { initialized != null }
                    initialized!!.getOrThrow()
                    val unrelated = MediaOfflineDownloads.request("https://fixture.invalid/control.mp4", "VIDEO")
                    fixture.manager.addDownload(unrelated, MediaStoragePolicy.USER_PAUSE)
                    await("DownloadIndex write while maintenance is blocked", 1500) {
                        fixture.manager.downloadIndex.getDownload(unrelated.id) != null
                    }
                    assertReason("RESOURCE_REMOVING") { MediaOfflineDownloads.acquirePlaybackReference(request.id) }
                    var rejected: Result<MediaOfflineDownloads.AddResult>? = null
                    MediaOfflineDownloads.enqueuePrepared(fixture.app, url, "VIDEO") { rejected = it }
                    assertEquals("RESOURCE_REMOVING", (rejected!!.exceptionOrNull() as MediaTransferException).reason)
                    gate.release.countDown()
                    await("tombstone cleared only after maintenance") {
                        runCatching { MediaOfflineDownloads.acquirePlaybackReference(request.id).close() }.isSuccess
                    }
                    assertFalse(fixture.cache.isCached(childKey, 0, 1))
                    assertFalse(fixture.protectedIds().contains(request.id))
                    assertFalse(fixture.app.getSharedPreferences(HEADER_PREFS, Context.MODE_PRIVATE).contains(request.id))
                    evidence("removed", JSONObject().put("realDownloadIndexRowRemoved", true)
                        .put("cleanupDeferredUntilLastReferenceClosed", true).put("tombstoneHeldThroughCacheDelete", true)
                        .put("controlAndIndexWorkContinuedDuringMaintenance", true)
                        .put("allOwnedFragmentsAndContextRemoved", true))
                }
            } finally { held.close() }
        }
    }

    @Test fun leaseOpenAndCloseFailuresReleaseResourceForRealCacheCleanup() {
        Fixture().use { fixture ->
            val url = "https://fixture.invalid/lease.mp4"
            val id = MediaOfflineDownloads.stableId(url)
            val key = fixture.seed(url)
            fun cachedSource() = CacheDataSource.Factory().setCache(fixture.cache)
                .setCacheKeyFactory(CacheKeyFactory { MediaResourceIdentity.key(id, it.uri.toString()) })
                .setUpstreamDataSourceFactory(null).createDataSource()
            val missing = lease(id, cachedSource())
            assertTrue(runCatching {
                missing.open(DataSpec.Builder().setUri(url + "?missing=1").setLength(1).build())
            }.isFailure)
            assertEquals(FIXTURE_BYTES.toLong(), MediaOfflineDownloads.clearTemporaryCache(fixture.app))
            assertFalse(fixture.cache.isCached(key, 0, 1))

            fixture.seed(url)
            val actual = cachedSource()
            val throwingClose = object : DataSource by actual {
                override fun close() { actual.close(); throw IOException("injected close failure") }
            }
            val source = lease(id, throwingClose)
            source.open(DataSpec.Builder().setUri(url).setLength(FIXTURE_BYTES.toLong()).build())
            assertEquals(1, source.read(ByteArray(1), 0, 1))
            assertTrue(runCatching { source.close() }.exceptionOrNull() is IOException)
            runCatching { source.close() }
            assertEquals(FIXTURE_BYTES.toLong(), MediaOfflineDownloads.clearTemporaryCache(fixture.app))
            assertFalse(fixture.cache.isCached(key, 0, 1))
            evidence("leases", JSONObject().put("cacheMissOpenFailureReleasedReference", true)
                .put("closeFailureReleasedReference", true).put("realCacheDeletedAfterBothFailures", true))
        }
    }

    @Test fun contextPreferenceCommitDoesNotBlockHotManagerOrPlaybackReferences() {
        Fixture().use { fixture ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val context = object : ContextWrapper(fixture.app) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                    val preferences = super.getSharedPreferences(name, mode)
                    if (name != HEADER_PREFS) return preferences
                    return object : SharedPreferences by preferences {
                        override fun edit(): SharedPreferences.Editor {
                            val actual = preferences.edit()
                            return object : SharedPreferences.Editor by actual {
                                override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                                    actual.putString(key, value)
                                    return this
                                }
                                override fun commit(): Boolean {
                                    entered.countDown()
                                    check(release.await(5, TimeUnit.SECONDS))
                                    return actual.commit()
                                }
                            }
                        }
                    }
                }
            }
            val saving = fixture.workers.submit {
                MediaOfflineDownloads.rememberHeaders(context, "https://fixture.invalid/context.mp4", mapOf("User-Agent" to "Fixture"))
            }
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                assertSame(fixture.manager, fixture.workers.submit<DownloadManager> {
                    MediaOfflineDownloads.getManager(fixture.app)
                }.get(1, TimeUnit.SECONDS))
                fixture.workers.submit<Closeable> { MediaOfflineDownloads.acquirePlaybackReference("unrelated-context") }
                    .get(1, TimeUnit.SECONDS).close()
                assertEquals(1L, release.count)
            } finally { release.countDown(); saving.get(3, TimeUnit.SECONDS) }
            evidence("context", JSONObject().put("realPreferenceCommitWasHeld", true)
                .put("hotManagerReturnedBeforeCommit", true).put("referenceAcquiredBeforeCommit", true))
        }
    }

    /** Access the private wrapper to exercise its real DataSource lifecycle, never its counters. */
    private fun lease(id: String, source: DataSource): DataSource = MediaOfflineDownloads::class.java.declaredClasses
        .single { it.simpleName == "LeaseDataSource" }
        .getDeclaredConstructor(String::class.java, DataSource::class.java).apply { isAccessible = true }
        .newInstance(id, source) as DataSource

    private class RemovalGate(private val cache: Cache, private val key: String) : Closeable {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val listener = object : Cache.Listener {
            override fun onSpanAdded(cache: Cache, span: CacheSpan) = Unit
            override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
            override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "cache deletion gate timed out" }
            }
        }
        init { cache.addListener(key, listener) }
        override fun close() { release.countDown(); cache.removeListener(key, listener) }
    }

    private class FailingOrigin : Closeable {
        private val socket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val url = "http://127.0.0.1:${socket.localPort}/pending.mp4"
        private val serving = worker.submit {
            socket.accept().use { client ->
                client.soTimeout = 5000
                val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                while (!input.readLine().isNullOrEmpty()) { }
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                client.getOutputStream().apply {
                    write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    flush()
                }
            }
        }
        override fun close() { release.countDown(); socket.close(); worker.shutdownNow(); runCatching { serving.get(3, TimeUnit.SECONDS) } }
    }

    private class Fixture : Closeable {
        val app: Context = RuntimeEnvironment.getApplication()
        val workers = Executors.newFixedThreadPool(3)
        val manager: DownloadManager
        val cache: SimpleCache
        init {
            ShadowStatFs.registerStats(app.noBackupFilesDir, 4_000_000, 3_000_000, 3_000_000)
            var setting: Result<Unit>? = null
            MediaOfflineDownloads.setWifiOnlyAsync(app, false) { setting = it }
            await("initialize cache/manager") { setting != null }
            setting!!.getOrThrow()
            manager = MediaOfflineDownloads.getManager(app)
            await("initialize real DownloadIndex") { manager.isInitialized }
            cache = field("cache").get(null) as SimpleCache
        }
        fun protectedIds(): Set<String> = app.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)
            .getStringSet("persistentResources", emptySet())!!.toSet()
        fun seed(url: String, id: String = MediaOfflineDownloads.stableId(url)): String {
            val key = MediaResourceIdentity.key(id, url)
            val data = ByteArray(FIXTURE_BYTES) { (it * 7).toByte() }
            val source = CacheDataSource.Factory().setCache(cache).setCacheKeyFactory(CacheKeyFactory { key })
                .setUpstreamDataSourceFactory(DataSource.Factory { ByteArrayDataSource(data) }).createDataSourceForDownloading()
            CacheWriter(source, DataSpec.Builder().setUri(url).setLength(data.size.toLong()).build(), null, null).cache()
            return key
        }
        override fun close() {
            workers.shutdownNow()
            for (name in listOf("io", "maintenanceIo", "preparationIo", "exportIo")) {
                val executor = field(name).get(null) as ExecutorService
                runCatching { executor.submit { }.get(5, TimeUnit.SECONDS) }
            }
            manager.release()
            cache.release()
            (field("database").get(null) as? StandaloneDatabaseProvider)?.close()
            (field("networkCallback").get(null) as? android.net.ConnectivityManager.NetworkCallback)?.let { callback ->
                runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                    .unregisterNetworkCallback(callback) }
            }
            for (name in listOf("manager", "cache", "boundedCache", "database", "networkCallback")) field(name).set(null, null)
            for (name in listOf("readers", "preparing", "removedCleanupContexts")) (field(name).get(null) as MutableMap<*, *>).clear()
            for (name in listOf("deleting", "preparingReferences", "temporaryDeletions", "removedCleanupScheduled", "verifiedRoots", "userPauseRequests"))
                (field(name).get(null) as MutableSet<*>).clear()
        }
        private fun field(name: String) = MediaOfflineDownloads::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    companion object {
        private const val FIXTURE_BYTES = 32 * 1024
        private const val QUOTA_PREFS = "omniflow_media_storage_quota"
        private const val HEADER_PREFS = "omniflow_offline_request_context"
        private fun await(label: String, timeoutMs: Long = 5000, ready: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (ready()) return
                Thread.sleep(5)
            }
            fail(label)
        }
        private fun assertReason(reason: String, action: () -> Any?) {
            assertEquals(reason, (runCatching(action).exceptionOrNull() as? MediaTransferException)?.reason)
        }
        private fun evidence(name: String, result: JSONObject) {
            result.put("runtime", "Production MediaOfflineDownloads, actual Media3 SimpleCache/DownloadIndex and real files under Robolectric")
                .put("notVerified", JSONArray(listOf("device disk latency", "Android foreground services", "OS process recovery")))
            val base = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
            File(base.parentFile, "cache-maintenance-$name.json").apply {
                parentFile?.mkdirs(); writeText(result.toString(2) + "\n")
            }
            println("MEDIA_CACHE_MAINTENANCE_EVIDENCE " + result.toString())
        }
    }
}
