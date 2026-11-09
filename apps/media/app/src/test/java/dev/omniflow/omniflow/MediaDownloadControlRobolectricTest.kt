package dev.omniflow.omniflow

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowStatFs
import java.net.InetAddress
import java.net.ServerSocket
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Exercises production preparation/control queues and the real Media3 index; no Service-start claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaDownloadControlRobolectricTest {
    @Test fun slowOriginDoesNotBlockControlAndLateGuardsCannotOverwriteUserPause() {
        val app: Context = RuntimeEnvironment.getApplication()
        ShadowStatFs.registerStats(app.noBackupFilesDir, 4_000_000, 3_000_000, 3_000_000)
        val origin = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = Executors.newSingleThreadExecutor()
        val error = AtomicReference<Throwable>()
        val serving = server.submit {
            try {
                origin.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (!input.readLine().isNullOrEmpty()) { }
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    socket.getOutputStream().use { output ->
                        // Preparation fails before any DownloadService submission. It must also
                        // release its persistent-protection pin and stored request context.
                        output.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        output.flush()
                    }
                }
            } catch (failure: Throwable) { error.set(failure) }
        }
        var manager: DownloadManager? = null
        try {
            var setting: Result<Unit>? = null
            MediaOfflineDownloads.setWifiOnlyAsync(app, false) {
                assertEquals(Looper.getMainLooper(), Looper.myLooper())
                setting = it
            }
            await("Wi-Fi setting persisted and applied") { setting != null }
            setting!!.getOrThrow()
            assertFalse(MediaOfflineDownloads.wifiOnly(app))
            manager = MediaOfflineDownloads.getManager(app)
            val active = manager
            await("manager initialized") { active.isInitialized }

            val url = "http://127.0.0.1:${origin.localPort}/delayed.mp4"
            val id = MediaOfflineDownloads.stableId(url)
            var preparation: Result<MediaOfflineDownloads.AddResult>? = null
            MediaOfflineDownloads.enqueuePrepared(app, url, "VIDEO") { preparation = it }
            await("origin received a metadata request") { entered.count == 0L }
            assertNull(preparation)

            var initializedAgain: Result<Unit>? = null
            var storage: Int? = null
            MediaOfflineDownloads.initialize(app) { initializedAgain = it }
            MediaOfflineDownloads.inspectStorageAsync(app) { storage = it }
            // The origin is deliberately still blocked. Previously both callbacks were
            // stranded behind this probe on the same MediaStore executor.
            await("control callbacks while network preparation is blocked", 1500) {
                initializedAgain != null && storage != null
            }
            initializedAgain!!.getOrThrow()
            assertEquals(0, storage)
            assertEquals(1L, release.count)

            release.countDown()
            await("failed preparation completes") { preparation != null }
            assertEquals("AUTH_REFRESH_REQUIRED", (preparation!!.exceptionOrNull() as MediaTransferException).reason)
            assertNull(active.downloadIndex.getDownload(id))
            assertFalse(app.getSharedPreferences("omniflow_media_storage_quota", Context.MODE_PRIVATE)
                .getStringSet("persistentResources", emptySet())!!.contains(id))
            assertFalse(app.getSharedPreferences("omniflow_offline_request_context", Context.MODE_PRIVATE).contains(id))
            serving.get(5, TimeUnit.SECONDS)
            error.get()?.let { throw it }

            val request = DownloadRequest.Builder("pause-precedence", Uri.parse("https://fixture.invalid/test.mp4")).build()
            // Global pause keeps this real task QUEUED without network. Deliberately do not
            // pump the Looper between the user's pause and the late condition callback.
            active.pauseDownloads()
            active.addDownload(request)
            await("queued record persisted") { active.currentDownloads.any { it.request.id == request.id } }
            MediaOfflineDownloads.pause(app, request.id)
            MediaOfflineDownloads.stopForCondition(request.id, MediaStoragePolicy.LOW_SPACE)
            await("explicit pause remains authoritative") {
                active.downloadIndex.getDownload(request.id)?.stopReason == MediaStoragePolicy.USER_PAUSE && active.isIdle
            }
            assertEquals(Download.STATE_STOPPED, active.downloadIndex.getDownload(request.id)!!.state)
            assertEquals(MediaStoragePolicy.USER_PAUSE, active.downloadIndex.getDownload(request.id)!!.stopReason)
            val report = JSONObject()
                .put("runtime", "Production MediaOfflineDownloads + real Media3 manager/index and local HTTP under Robolectric")
                .put("controlCallbacksWhileProbeBlocked", true)
                .put("failedPreparationPinReleased", true)
                .put("failedPreparationContextRemoved", true)
                .put("lateStorageConditionPreservedUserPause", true)
                .put("notVerified", JSONArray(listOf("Android Service lifecycle", "OS process death", "device storage performance")))
            val evidence = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
            File(evidence.parentFile, "download-control.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2) + "\n")
            }
            println("MEDIA_DOWNLOAD_CONTROL_EVIDENCE " + report.toString())
        } finally {
            release.countDown()
            origin.close()
            server.shutdownNow()
            manager?.release()
            // Release real native SQLite/cache objects owned by the application singleton.
            // Reflection is confined to teardown, not the behavior under test.
            val type = MediaOfflineDownloads::class.java
            val cache = type.getDeclaredField("cache").apply { isAccessible = true }.get(null) as? SimpleCache
            cache?.release()
            val database = type.getDeclaredField("database").apply { isAccessible = true }.get(null) as? StandaloneDatabaseProvider
            database?.close()
            val networkField = type.getDeclaredField("networkCallback").apply { isAccessible = true }
            (networkField.get(null) as? android.net.ConnectivityManager.NetworkCallback)?.let { callback ->
                runCatching { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                    .unregisterNetworkCallback(callback) }
            }
            for (name in listOf("manager", "cache", "boundedCache", "database", "networkCallback"))
                type.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
            (type.getDeclaredField("userPauseRequests").apply { isAccessible = true }.get(null) as MutableSet<*>).clear()
        }
    }

    private fun await(label: String, timeoutMs: Long = 5000, ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            Thread.sleep(5)
        }
        fail(label)
    }
}
