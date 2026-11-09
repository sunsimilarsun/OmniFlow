package dev.omniflow.omniflow

import android.app.ForegroundServiceStartNotAllowedException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowStatFs
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Actual Media3 manager/index and MediaDownloadService.onStartCommand. Only the
 * system's startForegroundService delivery/denial boundary is controlled. This
 * is not proof of Android's foreground-service permission, budget or scheduler behavior.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(UnstableApi::class)
class MediaDownloadCommandOrderingRobolectricTest {
    @Test fun actualMedia3ForegroundEntryContainsOnlyInit() {
        val context = ControlledStartContext(RuntimeEnvironment.getApplication())
        DownloadService.startForeground(context, MediaDownloadService::class.java)
        assertInit(checkNotNull(context.starts.singleOrNull()))
    }

    @Test fun resumeAndRetryCannotOverrideNewerPauseWhenTheirServiceInitArrivesLate() {
        val backend = backend()
        val results = JSONArray()
        try {
            val context = backend.context
            val manager = backend.manager
            for ((index, operation) in listOf("resume", "retry").withIndex()) {
                val request = MediaOfflineDownloads.request("https://fixture.invalid/$operation.mp4", "VIDEO")
                manager.pauseDownloads()
                manager.addDownload(request, MediaStoragePolicy.USER_PAUSE)
                await("initial user-paused task persisted") {
                    manager.isIdle && manager.downloadIndex.getDownload(request.id)?.stopReason == MediaStoragePolicy.USER_PAUSE
                }
                MediaOfflineDownloads.pause(context, request.id)
                await("initial pause intent persisted") { manager.isIdle }
                assertTrue(manager.downloadsPaused)
                context.starts.clear()

                if (operation == "resume") MediaOfflineDownloads.resume(context, request.id)
                else MediaOfflineDownloads.retry(context, request)
                val delayedInit = context.starts.single()
                assertInit(delayedInit)
                assertFalse("explicit $operation must release global pause", manager.downloadsPaused)
                // Do not deliver the earlier Service intent or drain the main
                // Looper before this newer user command reaches the real manager.
                MediaOfflineDownloads.pause(context, request.id)
                await("newer pause persisted before delayed service delivery") {
                    manager.isIdle && manager.downloadIndex.getDownload(request.id)?.stopReason == MediaStoragePolicy.USER_PAUSE
                }

                backend.deliver(delayedInit, index + 1)
                await("real service processed late INIT") { manager.isIdle }
                val persisted = checkNotNull(manager.downloadIndex.getDownload(request.id))
                assertEquals("late $operation INIT must preserve user stop reason", MediaStoragePolicy.USER_PAUSE, persisted.stopReason)
                assertEquals(Download.STATE_STOPPED, persisted.state)
                assertEquals(MediaStoragePolicy.USER_PAUSE,
                    manager.currentDownloads.single { it.request.id == request.id }.stopReason)
                results.put(JSONObject().put("operation", operation)
                    .put("delayedAction", delayedInit.action)
                    .put("globalPauseReleased", true)
                    .put("finalState", "STOPPED").put("finalStopReason", "USER_PAUSE"))
            }
            writeEvidence("download-command-ordering.json", JSONObject()
                .put("runtime", "Real MediaDownloadService and Media3 1.9.4 manager/index under Robolectric")
                .put("controlledBoundary", "System Service start intents retained until after the newer pause")
                .put("cases", results)
                .put("notVerified", JSONArray(listOf("Device foreground-service admission", "OS process death", "network transfer", "notification visibility"))))
        } finally { backend.close() }
    }

    @Test fun rejectedForegroundStartAddsNoTaskAndReleasesOnlyThisPreparationsPinAndContext() {
        val backend = backend()
        val origin = OneByteOrigin()
        try {
            val context = backend.context
            val manager = backend.manager
            val url = "http://127.0.0.1:${origin.port}/new.mp4"
            val headers = mapOf("User-Agent" to "OmniFlow-command-ordering-fixture")
            val id = MediaOfflineDownloads.stableId(url, headers)
            context.rejectStart = true
            var result: Result<MediaOfflineDownloads.AddResult>? = null
            MediaOfflineDownloads.enqueuePrepared(context, url, "VIDEO", headers) { result = it }
            await("new preparation reports rejected lifecycle start") { result != null }
            origin.awaitHandled()
            assertEquals("BACKGROUND_START_RESTRICTED", (result!!.exceptionOrNull() as? MediaTransferException)?.reason)
            val delayedInit = context.starts.single()
            assertInit(delayedInit)
            assertNull(manager.downloadIndex.getDownload(id))
            assertFalse(manager.currentDownloads.any { it.request.id == id })
            assertFalse(context.getSharedPreferences("omniflow_media_storage_quota", Context.MODE_PRIVATE)
                .getStringSet("persistentResources", emptySet())!!.contains(id))
            assertFalse(context.getSharedPreferences("omniflow_offline_request_context", Context.MODE_PRIVATE).contains(id))

            // Even an ambiguous system reply followed by late delivery can now
            // deliver only INIT. It cannot create a task after its context rollback.
            backend.deliver(delayedInit, 1)
            await("late lifecycle-only command handled") { manager.isIdle }
            assertNull(manager.downloadIndex.getDownload(id))
            assertFalse(manager.currentDownloads.any { it.request.id == id })
            assertEquals(1, origin.requests.get())
            writeEvidence("download-start-rejection.json", JSONObject()
                .put("runtime", "Production preparation plus real Media3 Service/manager/index under Robolectric")
                .put("controlledBoundary", "ContextWrapper records startForegroundService and throws; captured INIT is then delivered late")
                .put("preparationHttpRequests", origin.requests.get())
                .put("delayedAction", delayedInit.action)
                .put("noTaskBeforeAndAfterLateInit", true)
                .put("newProtectionReleased", true).put("newRequestContextReleased", true)
                .put("notVerified", JSONArray(listOf("Actual Android foreground-service denial", "device notification behavior", "downloaded media rendering"))))
        } finally {
            origin.close()
            backend.close()
        }
    }

    private fun assertInit(intent: Intent) {
        assertEquals(DownloadService.ACTION_INIT, intent.action)
        assertEquals(MediaDownloadService::class.java.name, intent.component?.className)
        assertTrue(intent.getBooleanExtra(DownloadService.KEY_FOREGROUND, false))
        assertFalse(intent.hasExtra(DownloadService.KEY_DOWNLOAD_REQUEST))
        assertFalse(intent.hasExtra(DownloadService.KEY_STOP_REASON))
        assertFalse(intent.hasExtra(DownloadService.KEY_CONTENT_ID))
    }

    private fun backend(): Backend {
        val context = ControlledStartContext(RuntimeEnvironment.getApplication())
        ShadowStatFs.registerStats(context.noBackupFilesDir, 4_000_000, 3_000_000, 3_000_000)
        var ready: Result<Unit>? = null
        MediaOfflineDownloads.setWifiOnlyAsync(context, false) { ready = it }
        await("real cache/index and settings initialized") { ready != null }
        ready!!.getOrThrow()
        val manager = MediaOfflineDownloads.getManager(context)
        await("manager index initialized") { manager.isInitialized }
        assertFalse((context.getSystemService(Context.POWER_SERVICE) as PowerManager).isDeviceIdleMode)
        // Keep the real downloader from reaching fixture.invalid while testing
        // command order. Every assertion checks the durable USER_PAUSE reason,
        // so an unmet requirement cannot hide a lost per-task pause.
        manager.setRequirements(Requirements(Requirements.DEVICE_IDLE))
        await("test's idle requirement is unmet") { manager.notMetRequirements and Requirements.DEVICE_IDLE != 0 }
        return Backend(context, manager)
    }

    private class ControlledStartContext(base: Context) : ContextWrapper(base) {
        val starts = mutableListOf<Intent>()
        var rejectStart = false
        override fun getApplicationContext(): Context = this
        override fun startForegroundService(service: Intent): ComponentName? {
            check(Looper.myLooper() == Looper.getMainLooper())
            starts.add(Intent(service))
            if (rejectStart) throw ForegroundServiceStartNotAllowedException("controlled test rejection")
            return service.component
        }
    }

    private class Backend(val context: ControlledStartContext, val manager: DownloadManager) : Closeable {
        private var service: ServiceController<MediaDownloadService>? = null
        fun deliver(intent: Intent, startId: Int) {
            val controller = service ?: Robolectric.buildService(MediaDownloadService::class.java)
                .create().also { service = it }
            controller.get().onStartCommand(intent, 0, startId)
        }
        override fun close() {
            service?.destroy()
            DownloadService.clearDownloadManagerHelpers()
            manager.release()
            // Reflection is confined to releasing production singleton resources
            // after the test; it does not substitute task or Service behavior.
            val type = MediaOfflineDownloads::class.java
            fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
            (field("cache").get(null) as? SimpleCache)?.release()
            (field("database").get(null) as? StandaloneDatabaseProvider)?.close()
            (field("networkCallback").get(null) as? android.net.ConnectivityManager.NetworkCallback)?.let { callback ->
                runCatching { (context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                    .unregisterNetworkCallback(callback) }
            }
            for (name in listOf("manager", "cache", "boundedCache", "database", "networkCallback"))
                field(name).set(null, null)
            (field("userPauseRequests").get(null) as MutableSet<*>).clear()
        }
    }

    private class OneByteOrigin : Closeable {
        private val socket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newSingleThreadExecutor()
        val requests = AtomicInteger()
        val port get() = socket.localPort
        private val served = executor.submit {
            socket.soTimeout = 5000
            socket.accept().use { client ->
                client.soTimeout = 5000
                val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                check(input.readLine().startsWith("GET "))
                while (!input.readLine().isNullOrEmpty()) { }
                requests.incrementAndGet()
                client.getOutputStream().use { output ->
                    output.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: 1\r\n" +
                        "Content-Range: bytes 0-0/1024\r\nAccept-Ranges: bytes\r\n" +
                        "ETag: \"ordering-v1\"\r\nConnection: close\r\n\r\nX").toByteArray(Charsets.US_ASCII))
                    output.flush()
                }
            }
        }
        fun awaitHandled() { served.get(5, TimeUnit.SECONDS) }
        override fun close() { socket.close(); executor.shutdownNow() }
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }

    private fun writeEvidence(name: String, report: JSONObject) {
        val base = File(System.getProperty("omniflow.media.evidence") ?: "build/reports/cache-byte-plane.json")
        File(base.parentFile, name).apply {
            parentFile?.mkdirs()
            writeText(report.toString(2) + "\n")
        }
        println("MEDIA_DOWNLOAD_COMMAND_EVIDENCE " + report.toString())
    }
}
