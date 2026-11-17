package dev.omniflow.media

import android.content.Context
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.ui.PlayerView
import dev.omniflow.omniflow.*
import okhttp3.OkHttpClient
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
import org.robolectric.shadows.ShadowStatFs
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The real full Activity must keep browser capabilities out of Android saved state on both API ranges. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaUnifiedPlaybackTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @After fun clearSessions() {
        MediaBrowserSessions.clearForTests()
        MediaPlaybackRuntime.currentState()?.let { MediaPlaybackRuntime.clear(it.sessionId) }
    }

    private fun candidate(): MediaBrowserSessions.Candidate = MediaBrowserHandoffAdapter.candidate(
        MediaTrialPlaybackContract.Candidate("https://cdn.example/movie.mp4?signature=private-fixture", "Fixture video",
            requestContext = MediaTrialPlaybackContract.RequestContext("https://cdn.example/", mapOf(
                "Cookie" to "sid=private-fixture", "Origin" to "https://page.example",
                "Referer" to "https://page.example/watch?session=private-fixture", "User-Agent" to "Fixture/1"))),
    )

    private fun intent(token: String) = Intent(app, MediaPlayerActivity::class.java)
        .putExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION, token)

    @Test fun browserPlaylistShowsTheWholePageSnapshotIncludingIndependentAudioWithoutPreparingAnything() {
        val prepares = AtomicInteger()
        val video = candidate().copy(prepare = { prepares.incrementAndGet(); error("No playback requested") })
        val audio = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://audio.example/song.mp3", "Fixture audio", "audio/mpeg",
            MediaTrialPlaybackContract.RequestContext("https://audio.example/", mapOf("Cookie" to "audio-private"))))
            .copy(prepare = { prepares.incrementAndGet(); error("No playback requested") })
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(video),
            pageResources = listOf(MediaBrowserSessions.PageResource("video", listOf(video)),
                MediaBrowserSessions.PageResource("audio", listOf(audio))), selectedResourceId = "video")))
        val controller = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token)).create()
        try {
            val activity = controller.get()
            MediaPlayerActivity::class.java.getDeclaredMethod("showPlaylist").apply { isAccessible = true }.invoke(activity)
            val dialog = MediaPlayerActivity::class.java.getDeclaredField("sheet").apply { isAccessible = true }
                .get(activity) as android.app.Dialog
            val labels = descendants(dialog.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(labels.any { it == "本页资源（2）" })
            assertTrue(labels.any { it.contains("1. Fixture video") && it.contains("视频") })
            assertTrue(labels.any { it.contains("2. Fixture audio") && it.contains("音频") })
            assertTrue(labels.any { it.contains("打开播放器时的资源快照") })
            assertEquals(0, prepares.get())
            assertFalse(labels.joinToString().contains("audio-private"))
            val saved = Bundle(); controller.saveInstanceState(saved)
            assertFalse(bundleText(saved).contains("audio-private"))
            assertFalse(bundleText(saved).contains("song.mp3"))
        } finally { controller.destroy() }
    }

    @Test fun fullActivityRecreationKeepsOnlyOpaqueBrowserTokenAndShowsReturnToWeb() {
        val prepares = AtomicInteger()
        val source = candidate().copy(prepare = { prepares.incrementAndGet(); error("No playback was requested by this lifecycle test") })
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(source))))
        val first = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token)).create()
        val state = Bundle()
        val retained = first.get().onRetainNonConfigurationInstance()
        first.saveInstanceState(state)
        try {
            assertFalse(first.get().isFinishing)
            assertEquals(token, state.getString(MediaPlayerActivity.EXTRA_BROWSER_SESSION))
            assertFalse(state.containsKey(MediaPlayerActivity.EXTRA_URL))
            assertFalse(state.containsKey(MediaPlayerActivity.EXTRA_REFERER))
            assertFalse(state.containsKey(MediaPlayerActivity.EXTRA_USER_AGENT))
            assertFalse(bundleText(state).contains("private-fixture"))
            assertFalse(bundleText(state).contains("Cookie"))
            assertEquals(1, descendants(first.get().window.decorView).filterIsInstance<PlayerView>().size)
            assertTrue("Browser entry retains an explicit return-to-page control", descendants(first.get().window.decorView).any {
                it.contentDescription?.toString() == "返回网页" || (it as? TextView)?.text?.toString() == "返回网页"
            })
        } finally { first.destroy() }

        val second = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token))
        shadowOf(second.get()).setLastNonConfigurationInstance(retained)
        second.create(state)
        try {
            assertFalse(second.get().isFinishing)
            assertNotNull(MediaBrowserSessions.peek(token))
            assertEquals("Recreating a pending UI must not prepare or claim the source twice", 0, prepares.get())
            assertEquals(1, descendants(second.get().window.decorView).filterIsInstance<PlayerView>().size)
        } finally { second.destroy() }
    }

    @Test fun lostBrowserTokenNeverFallsBackToUrlOrStartsAnotherActivity() {
        val source = candidate()
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(source))))
        MediaBrowserSessions.clearForTests() // Process-local context has disappeared.
        val incoming = intent(token).putExtra(MediaPlayerActivity.EXTRA_URL, source.item.url)
            .putExtra(MediaPlayerActivity.EXTRA_KIND, "VIDEO")
        val activity = Robolectric.buildActivity(MediaPlayerActivity::class.java, incoming).create()
        try {
            assertTrue(activity.get().isFinishing)
            assertNull(shadowOf(activity.get()).nextStartedActivity)
            assertTrue(ShadowToast.getTextOfLatestToast().contains("返回网页"))
            assertNull(MediaPlaybackRuntime.currentItem())
        } finally { activity.destroy() }
    }

    @Test fun copyAndReturnToWebWorkBeforeThePlaybackServiceConnects() {
        val source = candidate()
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(source))))
        val controller = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token)).create()
        try {
            val views = descendants(controller.get().window.decorView)
            views.filterIsInstance<TextView>().first { it.text.toString() == "复制链接" }.performClick()
            val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            assertEquals(source.item.url, clip?.getItemAt(0)?.text?.toString())
            assertTrue(clip!!.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            views.filterIsInstance<TextView>().first { it.text.toString() == "返回网页" }.performClick()
            assertTrue(controller.get().isFinishing)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.destroy() }
    }

    @Test fun coldSavedBrowserTokenDoesNotRestoreSanitizedNetworkSource() {
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate()))))
        val original = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token)).create()
        val state = Bundle()
        original.saveInstanceState(state)
        original.destroy()
        MediaBrowserSessions.clearForTests()
        val restored = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent(token)).create(state)
        try {
            assertTrue(restored.get().isFinishing)
            assertNull(shadowOf(restored.get()).nextStartedActivity)
            assertTrue(ShadowToast.getTextOfLatestToast().contains("网页播放会话已结束"))
        } finally { restored.destroy() }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun bundleText(bundle: Bundle): String = bundle.keySet().joinToString { key ->
        @Suppress("DEPRECATION") val value = bundle.get(key)
        "$key=" + if (value is Bundle) bundleText(value) else value.toString()
    }
}

/** Actual ExoPlayer + HTTP + shared cache + DownloadManager. This does not claim device codec coverage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [MediaAutoCacheTest.AtomicReplaceShadow::class],
    instrumentedPackages = ["dev.omniflow.omniflow", "dev.omniflow.media"])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaUnifiedPlaybackCacheTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val io = Executors.newSingleThreadExecutor()
    private var deferDownloadStarts = false
    private val pendingDownloadStarts = linkedMapOf<String, DownloadRequest>()

    @Before fun prepareStore() {
        ShadowStatFs.registerStats(app.noBackupFilesDir, 2_000_000, 1_500_000, 1_500_000)
        MediaPrivateRequestContext.testCodec = object : MediaPrivateRequestContext.Codec {
            private val key = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
            override fun seal(bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, key); iv + doFinal(bytes)
            }
            override fun open(bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                doFinal(bytes.copyOfRange(12, bytes.size))
            }
        }
        MediaPrivateRequestContext.testFactory = { value, listener ->
            OkHttpDataSource.Factory(MediaPrivateRequestContext.scopedClient(value, OkHttpClient(), false))
                .apply { if (listener != null) setTransferListener(listener) }
        }
        var initialized: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { initialized = it }
        await("download store initialized") { initialized != null }
        initialized!!.getOrThrow()
        MediaOfflineDownloads.setWifiOnly(app, false)
        MediaOfflineDownloads.getManager(app).setRequirements(Requirements(0))
        MediaNetworkStats.resetCounters()
    }

    @After fun closeStore() {
        (field(MediaAutoCache, "io") as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
        (field(MediaAutoCache, "main") as Handler).removeCallbacksAndMessages(null)
        for (name in listOf("preparing", "failures", "playbackFailures")) {
            val value = field(MediaAutoCache, name)
            if (value is MutableCollection<*>) value.clear() else if (value is MutableMap<*, *>) value.clear()
        }
        MediaAutoCache.javaClass.getDeclaredField("recovering").apply { isAccessible = true }.setBoolean(MediaAutoCache, false)
        MediaAesTestStoreIsolation.close(app)
        MediaPrivateRequestContext.testCodec = null
        MediaPrivateRequestContext.testFactory = null
        MediaBrowserSessions.clearForTests()
        io.shutdownNow()
    }

    @Test fun saveOnlySelectionDoesNotPrepareOrStartTheCanonicalPlayer() {
        val prepares = AtomicInteger()
        val base = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/silent.wav", "Save only", "audio/wav"))
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(base.copy(
            prepare = { prepares.incrementAndGet(); error("Save-only must not prepare a player") })), saveOnly = true)))
        val session = checkNotNull(MediaBrowserSessions.claim(token))
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session, wantsPlay = false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(0, prepares.get())
            assertFalse(owner.snapshot().wantsPlay)
            assertFalse(owner.snapshot().preparing)
            assertEquals(0, owner.player.mediaItemCount)
            assertEquals(base.item.id, owner.selection?.id)
        } finally { owner.close() }
    }

    @Test fun saveOnlyFullActivityQueuesDurableExportThroughTheRealSessionWithoutPlayback() {
        MediaOfflineDownloads.setWifiOnly(app, true)
        val prepares = AtomicInteger()
        val candidate = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/save-only.wav", "Save without sound", "audio/wav")).copy(
            prepare = { prepares.incrementAndGet(); error("Save-only must not prepare a playback source") })
        val unselected = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/not-selected.wav", "Other page audio", "audio/wav")).copy(
            prepare = { prepares.incrementAndGet(); error("A different page resource must not start") })
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate), saveOnly = true,
            pageResources = listOf(MediaBrowserSessions.PageResource("selected", listOf(candidate)),
                MediaBrowserSessions.PageResource("other", listOf(unselected))), selectedResourceId = "selected")))
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val service = serviceController.get()
        bindPlaybackService(service)
        val activityController = Robolectric.buildActivity(MediaPlayerActivity::class.java,
            Intent(app, MediaPlayerActivity::class.java).putExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION, token))
            .create().start().resume()
        try {
            await("save-only Activity persisted export intent") {
                MediaAutoSave.snapshot(app, candidate.item.id)?.pending == true
            }
            val record = checkNotNull(MediaAutoSaveStore(app).get(candidate.item.id))
            assertEquals(MediaAutoSaveStore.State.WAITING, record.state)
            assertEquals(0, prepares.get())
            assertFalse((field(service, "owner") as PlaybackSessionOwner).snapshot().wantsPlay)
            assertNull(MediaAutoSave.snapshot(app, unselected.item.id))
            assertNull(MediaOfflineDownloads.task(app, unselected.item.id))
            activityController.pause().stop().destroy()
            assertEquals("Closing the full player keeps the exact queued save", record.token,
                MediaAutoSaveStore(app).get(candidate.item.id)?.token)
            assertTrue(MediaAutoSave.snapshot(app, candidate.item.id)!!.pending)
            MediaAutoSave.cancel(app, candidate.item.id)
        } finally {
            if (!activityController.get().isDestroyed) activityController.pause().stop().destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun connectionBeforeOnStartPreservesTheFirstVisiblePlayIntent() {
        val prepares = AtomicInteger()
        val candidate = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/initial.mp4", "First visible selection", "video/mp4")).copy(
            prepare = { prepares.incrementAndGet(); error("Synthetic source stops after observing selection") })
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate))))
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val service = serviceController.get()
        bindPlaybackService(service)
        val activity = Robolectric.buildActivity(MediaPlayerActivity::class.java,
            Intent(app, MediaPlayerActivity::class.java).putExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION, token)).create()
        var started = false
        try {
            await("Activity connected its controller before onStart") { field(activity.get(), "owner") != null }
            assertEquals(0, prepares.get())
            assertNull("Connection alone must not consume the not-yet-visible request", MediaPlaybackRuntime.currentItem())
            activity.start().resume()
            started = true
            await("onStart dispatched the original play request") {
                prepares.get() == 1 && MediaPlaybackRuntime.currentState()?.browserSessionToken == token
            }
            assertTrue((field(service, "owner") as PlaybackSessionOwner).snapshot().wantsPlay)
            activity.pause().stop()
            started = false
            await("stopping the visible video cancels foreground playback intent") {
                !(field(service, "owner") as PlaybackSessionOwner).snapshot().wantsPlay
            }
        } finally {
            if (started) activity.pause().stop()
            activity.destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun stoppingAnOldBrowserActivityDoesNotPauseTheNewServiceSelection() {
        val first = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/old.mp4", "Old browser page", "video/mp4")).copy(
            prepare = { error("Synthetic old source") })
        val firstToken = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(first))))
        val releaseNext = CountDownLatch(1)
        val nextEntered = CountDownLatch(1)
        val next = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
            "https://media.example/new.mp4", "New browser page", "video/mp4")).copy(prepare = {
            nextEntered.countDown()
            check(releaseNext.await(10, TimeUnit.SECONDS))
            error("Synthetic replacement source stops after ownership check")
        })
        val nextToken = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(next))))
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val service = serviceController.get()
        bindPlaybackService(service)
        val activity = Robolectric.buildActivity(MediaPlayerActivity::class.java,
            Intent(app, MediaPlayerActivity::class.java).putExtra(MediaPlayerActivity.EXTRA_BROWSER_SESSION, firstToken))
            .create().start().resume()
        var stopped = false
        try {
            await("old browser source selected through the Activity") {
                field(activity.get(), "owner") != null && MediaPlaybackRuntime.currentState()?.browserSessionToken == firstToken
            }
            val client = field(activity.get(), "owner") as PlaybackSessionClient
            val receipt = client.selectBrowser(nextToken)
            await("new browser request accepted by the actual service") {
                receipt.isDone && client.browserSessionToken == nextToken && nextEntered.count == 0L
            }
            assertEquals(androidx.media3.session.SessionResult.RESULT_SUCCESS, receipt.get().resultCode)
            val owner = field(service, "owner") as PlaybackSessionOwner
            assertTrue(owner.snapshot().wantsPlay)
            activity.pause().stop()
            stopped = true
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(nextToken, owner.browserSessionToken)
            assertEquals(next.item.id, owner.selection?.id)
            assertTrue("Old UI visibility must not cancel the newer playback request", owner.snapshot().wantsPlay)
        } finally {
            releaseNext.countDown()
            if (!stopped) activity.pause().stop()
            activity.destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun actualPlayingStartsCompleteCacheAndControllerPauseStillReachesCompletion() {
        WavServer().use { fixture ->
            val candidate = MediaBrowserHandoffAdapter.candidate(MediaTrialPlaybackContract.Candidate(
                fixture.url, "Synthetic PCM fixture", "audio/wav",
                MediaTrialPlaybackContract.RequestContext(fixture.origin, mapOf("User-Agent" to "UnifiedFixture/1"))))
            val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate))))
            val owner = PlaybackSessionOwner(app)
            val mediaSession = MediaSession.Builder(app, owner.player).build()
            val future = MediaController.Builder(app, mediaSession.token).buildAsync()
            var controller: MediaController? = null
            try {
                // Model a slow Android service start. Playback must release its
                // partially filled cache hole when paused before the downloader runs.
                deferDownloadStarts = true
                owner.selectBrowser(checkNotNull(MediaBrowserSessions.claim(token)))
                await("canonical ExoPlayer actually started", { playbackDiagnostics(owner, candidate.item.id, fixture) }) {
                    owner.player.isPlaying && future.isDone
                }
                controller = future.get()
                await("playing callback automatically requested the complete-cache service") {
                    pendingDownloadStarts.containsKey(candidate.item.id)
                }
                assertNull("The actual download service has not started yet", MediaOfflineDownloads.task(app, candidate.item.id))
                await("foreground streaming owns an unfinished cache hole", { playbackDiagnostics(owner, candidate.item.id, fixture) }) {
                    cacheLocks(candidate.item.id).isNotEmpty()
                }
                controller.setPlaybackSpeed(1.5f)
                await("selected playback speed reached the owner") { owner.snapshot().speed == 1.5f }
                val beforePause = owner.snapshot()
                assertTrue(beforePause.durationMs > 60_000L)
                assertTrue(beforePause.seekable)
                controller.pause()
                await("real MediaController pause reached owner") { !owner.snapshot().wantsPlay }
                val paused = owner.snapshot()
                assertEquals("Pause retains the known duration", beforePause.durationMs, paused.durationMs)
                assertTrue("Pause retains the seekable timeline", paused.seekable)
                assertEquals(1.5f, paused.speed, 0f)
                fixture.releaseTail.countDown()
                deferDownloadStarts = false
                pendingDownloadStarts.values.toList().forEach(::startRecordedDownload)
                pendingDownloadStarts.clear()
                await("complete cache continued after playback pause", { playbackDiagnostics(owner, candidate.item.id, fixture) }) {
                    MediaOfflineDownloads.task(app, candidate.item.id)?.state in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED)
                }
                val download = checkNotNull(MediaOfflineDownloads.task(app, candidate.item.id))
                assertEquals(MediaOfflineDownloads.lastFailure(app, candidate.item.id), Download.STATE_COMPLETED, download.state)
                assertEquals(0, download.stopReason)
                assertFalse(owner.snapshot().wantsPlay)
                assertTrue("Every same-origin media request carries the captured user agent", fixture.userAgents.isNotEmpty())
                assertTrue(fixture.userAgents.all { it == "UnifiedFixture/1" })
                val networkAtCompletion = MediaNetworkStats.snapshot().downloadNetwork
                val playerNetworkAtCompletion = MediaNetworkStats.snapshot().playerNetwork
                val export = MediaOfflineDownloads.completeExportSource(app, candidate.item.id)
                try {
                    val bytes = io.submit<ByteArray> {
                        val source = export.dataSourceFactory.createDataSource()
                        try {
                            source.open(DataSpec.Builder().setUri(fixture.url).build())
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(32768)
                            while (true) {
                                val count = source.read(buffer, 0, buffer.size)
                                if (count == C.RESULT_END_OF_INPUT) break
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        } finally { source.close() }
                    }.get(15, TimeUnit.SECONDS)
                    assertArrayEquals(fixture.bytes, bytes)
                } finally { export.reference.close() }
                assertEquals("Reading the complete export source is cache-only", networkAtCompletion, MediaNetworkStats.snapshot().downloadNetwork)
                // Seek only after completion: a seek could otherwise release a
                // stale foreground hole and accidentally hide the pause regression.
                controller.seekTo(4_000L)
                await("seeking a paused player retains the selected position") { owner.snapshot().positionMs == 4_000L }
                assertFalse(owner.snapshot().wantsPlay)
                assertFalse(owner.player.isPlaying)
                // Sample the first real playing event. A later await() return can advance the
                // simulated clock and turn an otherwise correct seek into a timing-only failure.
                var resumedAt: Long? = null
                var resumedMediaId: String? = null
                val resumeListener = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying && resumedAt == null) {
                            resumedAt = owner.player.currentPosition
                            resumedMediaId = owner.player.currentMediaItem?.mediaId
                        }
                    }
                }
                owner.player.addListener(resumeListener)
                try {
                    controller.play()
                    await("same canonical player resumes from the paused seek", { playbackDiagnostics(owner, candidate.item.id, fixture) }) {
                        owner.player.isPlaying && resumedAt != null
                    }
                } finally { owner.player.removeListener(resumeListener) }
                assertEquals("Resume must keep the selected media", candidate.item.id, resumedMediaId)
                assertTrue("Resume keeps the paused seek rather than restarting: firstPlaying=$resumedAt," +
                    " afterAwait=${owner.snapshot().positionMs}, mediaId=$resumedMediaId", checkNotNull(resumedAt) in 4_000L..4_999L)
                assertEquals(1.5f, owner.snapshot().speed, 0f)
                assertEquals(playerNetworkAtCompletion, MediaNetworkStats.snapshot().playerNetwork)
                assertEquals(networkAtCompletion, MediaNetworkStats.snapshot().downloadNetwork)
            } finally {
                deferDownloadStarts = false
                pendingDownloadStarts.clear()
                fixture.releaseTail.countDown()
                controller?.release()
                if (controller == null) MediaController.releaseFuture(future)
                mediaSession.release()
                owner.close()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    private fun await(label: String, diagnostics: () -> String = { "" }, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            // Robolectric records DownloadService intents; deliver them to the actual manager.
            var intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            while (intent != null) {
                if (intent.action?.endsWith("ADD_DOWNLOAD") == true) {
                    @Suppress("DEPRECATION") val request = intent.getParcelableExtra<DownloadRequest>("download_request")
                    if (request != null) {
                        if (deferDownloadStarts) pendingDownloadStarts[request.id] = request else startRecordedDownload(request)
                    }
                }
                intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
            }
            if (condition()) return
            Thread.sleep(5)
        }
        fail(label + diagnostics().let { if (it.isEmpty()) "" else "\n$it" })
    }

    private fun startRecordedDownload(request: DownloadRequest) {
        MediaOfflineDownloads.getManager(app).apply { addDownload(request); resumeDownloads() }
    }

    private fun cacheLocks(id: String): List<Pair<Long, Long>> {
        val cache = field(MediaOfflineDownloads, "cache") as androidx.media3.datasource.cache.Cache
        return synchronized(cache) {
            val index = checkNotNull(field(cache, "contentIndex"))
            val contents = field(index, "keyToContent") as Map<*, *>
            cache.keys.filter { MediaResourceIdentity.owner(it) == id }.flatMap { key ->
                (field(checkNotNull(contents[key]), "lockedRanges") as List<*>).filterNotNull().map { range ->
                    (field(range, "position") as Long) to (field(range, "length") as Long)
                }
            }
        }
    }

    private fun playbackDiagnostics(owner: PlaybackSessionOwner, id: String, fixture: WavServer): String {
        val task = MediaOfflineDownloads.task(app, id)
        val manager = MediaOfflineDownloads.getManager(app)
        val cache = field(MediaOfflineDownloads, "cache") as androidx.media3.datasource.cache.Cache
        val spans = synchronized(cache) {
            val index = checkNotNull(field(cache, "contentIndex"))
            val contents = field(index, "keyToContent") as Map<*, *>
            cache.keys.filter { MediaResourceIdentity.owner(it) == id }.joinToString { key ->
                val content = checkNotNull(contents[key])
                val locks = (field(content, "lockedRanges") as List<*>).filterNotNull().joinToString { range ->
                    "${field(range, "position")}+${field(range, "length")}"
                }
                "cached=" + cache.getCachedSpans(key).joinToString { "${it.position}+${it.length}" } + " locked=[$locks]"
            }
        }
        val threads = Thread.getAllStackTraces().filter { (_, trace) ->
            trace.any { it.className.startsWith("androidx.media3") } && trace.any {
                it.className.contains("Loader") || it.className.contains("Downloader") || it.className.contains("cache.")
            }
        }.entries.joinToString("\n") { (thread, trace) ->
            "${thread.name} ${thread.state}\n" + trace.joinToString("\n") { "  $it" }
        }
        return "player=${owner.snapshot()}\ndownload=${task?.state}/${task?.stopReason}/${task?.bytesDownloaded}" +
            " paused=${manager.downloadsPaused} notMet=${manager.notMetRequirements}" +
            "\ncache=${MediaAutoCache.snapshot(app, id)}\n$spans" +
            "\nfixtureTail=${fixture.releaseTail.count} sent=${fixture.sent.get()} ranges=${fixture.ranges}" + "\n$threads"
    }

    private fun field(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun bindPlaybackService(service: MediaPlaybackService) {
        // Supply Android's binding identity and the real service binder. Without
        // registration Robolectric's default binding callback contains nulls.
        val component = ComponentName(app, MediaPlaybackService::class.java)
        val binding = Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(component)
        shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(
            component, checkNotNull(service.onBind(binding)))
    }

    private class WavServer : AutoCloseable {
        val bytes: ByteArray
        val userAgents = Collections.synchronizedList(mutableListOf<String>())
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val sent = AtomicLong()
        val releaseTail = CountDownLatch(1)
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${socket.localPort}/"
        val url = origin + "audio.wav"
        private val clients = Executors.newCachedThreadPool()
        private val accept: Thread

        init {
            val samples = ByteArray(2 * 1024 * 1024)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + samples.size).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(samples.size).array()
            bytes = header + samples
            accept = Thread {
                while (!socket.isClosed) try {
                    val accepted = socket.accept()
                    clients.execute {
                        accepted.use { peer -> try {
                            peer.soTimeout = 5000
                            val reader = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
                            reader.readLine() ?: return@use
                            var range: String? = null
                            var userAgent = ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
                                if (line.startsWith("User-Agent:", true)) userAgent = line.substringAfter(':').trim()
                            }
                            userAgents.add(userAgent)
                            ranges.add(range ?: "full")
                            val start = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                            val finish = minOf(range?.substringAfter('-')?.toIntOrNull() ?: bytes.lastIndex, bytes.lastIndex)
                            val count = finish - start + 1
                            val response = "HTTP/1.1 ${if (range == null) "200 OK" else "206 Partial Content"}\r\n" +
                                "Content-Type: audio/wav\r\nContent-Length: $count\r\nETag: \"unified-wav-v1\"\r\n" +
                                (if (range != null) "Content-Range: bytes $start-$finish/${bytes.size}\r\n" else "") +
                                "Connection: close\r\n\r\n"
                            val output = peer.getOutputStream()
                            output.write(response.toByteArray(Charsets.US_ASCII)); output.flush()
                            var position = start
                            while (position <= finish) {
                                if (position >= 512 * 1024) check(releaseTail.await(15, TimeUnit.SECONDS)) {
                                    "Test must pause playback before releasing the remaining resource"
                                }
                                val size = minOf(8192, finish - position + 1)
                                output.write(bytes, position, size); output.flush(); position += size
                                sent.addAndGet(size.toLong())
                                Thread.sleep(2)
                            }
                        } catch (_: IOException) { } catch (_: InterruptedException) { Thread.currentThread().interrupt() } }
                    }
                } catch (_: IOException) { }
            }.apply { isDaemon = true; start() }
        }

        override fun close() {
            releaseTail.countDown()
            socket.close()
            clients.shutdownNow()
            clients.awaitTermination(3, TimeUnit.SECONDS)
            accept.join(1000)
        }
    }
}
