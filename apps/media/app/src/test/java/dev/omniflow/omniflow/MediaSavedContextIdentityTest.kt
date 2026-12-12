package dev.omniflow.omniflow

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.util.concurrent.TimeUnit

/** Real DownloadIndex and service commands; identity checks do not claim cache bytes or decoding. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE,
    application = MediaSavedContextIdentityTest.IsolatedStoreApplication::class,
    instrumentedPackages = ["dev.omniflow.omniflow"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaSavedContextIdentityTest {
    // A distinct sandbox prevents unrelated Activity tests from handing this
    // real-store test a singleton manager whose receiver registry was reset.
    class IsolatedStoreApplication : Application()

    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val url = "https://saved-context.example/video.mp4"
    private val headers = mapOf("Cookie" to "sid=private-test", "Origin" to "https://page.example")
    private val resourceId get() = MediaAutoCache.identity(url, headers)
    private lateinit var saved: Download

    @Before fun createActualIndex() {
        var result: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { result = it }
        await { result != null }
        result!!.getOrThrow()
        await { MediaOfflineDownloads.getManager(app).isInitialized }
        val request = DownloadRequest.Builder(resourceId, Uri.parse(url)).setData("VIDEO".toByteArray()).build()
        saved = Download(request, Download.STATE_COMPLETED, 1, 1, 1024, 0, Download.FAILURE_REASON_NONE)
        (MediaOfflineDownloads.getManager(app).downloadIndex as DefaultDownloadIndex).putDownload(saved)
        assertNotEquals(MediaOfflineDownloads.stableId(url), resourceId)
    }

    @After fun closeIndex() {
        MediaPlaybackRuntime.currentState()?.let { MediaPlaybackRuntime.clear(it.sessionId) }
        MediaAesTestStoreIsolation.close(app)
    }

    @Test fun actualLibraryRowAndDownloadLaunchPreservePrivateResourceIdentity() {
        val activityController = Robolectric.buildActivity(Activity::class.java).create()
        var clicked: MediaPlaylistStore.Item? = null
        var offline = false
        var strict = false
        val panel = MediaLibraryPanel(activityController.get(), MediaLibraryState().apply { tab = "saved" },
            { item, useOffline, cacheOnly -> clicked = item; offline = useOffline; strict = cacheOnly }, {})
        try {
            await { descendants(panel).filterIsInstance<TextView>().any { it.isClickable && it.text.toString() == "saved-context.example" } }
            descendants(panel).filterIsInstance<TextView>().first { it.isClickable && it.text.toString() == "saved-context.example" }.performClick()
            assertEquals(resourceId, clicked?.id)
            assertEquals(url, clicked?.url)
            assertTrue(offline)
            assertTrue(strict)
            assertFalse(clicked!!.headers().containsKey("Cookie"))
        } finally { panel.close(); activityController.destroy() }

        val downloads = Robolectric.buildActivity(MediaDownloadsActivity::class.java).create()
        try {
            MediaDownloadsActivity::class.java.getDeclaredMethod("playDownload", Download::class.java, String::class.java)
                .apply { isAccessible = true }.invoke(downloads.get(), saved, url)
            val intent = checkNotNull(shadowOf(downloads.get()).nextStartedActivity)
            assertEquals(resourceId, intent.getStringExtra(MediaPlayerActivity.EXTRA_RESOURCE_ID))
            assertTrue(intent.getBooleanExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, false))
            assertFalse(intent.extras.toString().contains("private-test"))
        } finally { downloads.destroy() }
    }

    @Test fun realControllerUsesSavedIdAndProjectionWatchesTheSameIndexRecord() = withSession { client, _ ->
        val item = checkNotNull(MediaPlaylistStore.item(url, "VIDEO", "Saved", emptyMap())).copy(id = resourceId)
        val receipt = client.select(item, offline = true, cacheOnly = true, wantsPlay = false)
        await { receipt.isDone }
        assertEquals(SessionResult.RESULT_SUCCESS, receipt.get().resultCode)
        assertEquals(resourceId, client.selection?.id)
        assertTrue(client.strictOffline)
        assertEquals(resourceId, MediaPlaybackRuntime.currentItem()?.id)
        var projected: Download? = null
        val projection = DownloadTaskProjection(app) { download, _, _ -> projected = download }
        try {
            projection.watch(url, item.headers(), item.id)
            projection.setVisible(true)
            await { projected != null }
            assertEquals(resourceId, projected!!.request.id)
            assertEquals(Download.STATE_COMPLETED, projected!!.state)
        } finally { projection.close() }
    }

    @Test fun savedIdentityCannotAliasAnotherUriOrInventAMissingRecordOrForceOnlineMode() = withSession { client, controller ->
        fun select(id: String, mediaUrl: String, offline: Boolean, strict: Boolean) = controller.sendCustomCommand(
            SessionCommand(MediaPlaybackService.ACTION_SELECT, Bundle.EMPTY), Bundle().apply {
                putString(MediaPlaybackService.ARG_RESOURCE_ID, id)
                putString(MediaPlaybackService.ARG_URL, mediaUrl)
                putString(MediaPlaybackService.ARG_KIND, "VIDEO")
                putBoolean(MediaPlaybackService.ARG_OFFLINE, offline)
                putBoolean(MediaPlaybackService.ARG_STRICT, strict)
                putBoolean(MediaPlaybackService.ARG_WANTS_PLAY, false)
            })
        val wrongUrl = select(resourceId, "https://other.example/other.mp4", offline = true, strict = true)
        await { wrongUrl.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, wrongUrl.get().resultCode)
        val missing = select("f".repeat(64), url, offline = true, strict = true)
        await { missing.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, missing.get().resultCode)
        val online = select(resourceId, url, offline = false, strict = false)
        await { online.isDone }
        assertNotEquals(SessionResult.RESULT_SUCCESS, online.get().resultCode)
        assertNull(client.selection)
        assertEquals(saved.request.id, MediaOfflineDownloads.task(app, resourceId)?.request?.id)
    }

    private fun withSession(check: (PlaybackSessionClient, MediaController) -> Unit) {
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val session = MediaPlaybackService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
            .get(serviceController.get()) as MediaSession
        val future = MediaController.Builder(app, session.token).buildAsync()
        var client: PlaybackSessionClient? = null
        try {
            await { future.isDone }
            val controller = future.get()
            val connected = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
                .apply { isAccessible = true }.newInstance(controller)
            client = connected
            check(connected, controller)
        } finally {
            client?.close()
            if (client == null) MediaController.releaseFuture(future)
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        assertTrue("Expected asynchronous index/session state", condition())
    }
}
