package dev.omniflow.omniflow

import android.content.Context
import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real owner/ExoPlayer lifetime with deterministic source construction; no decoder/network claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaBrowserSessionOwnerTest {
    class CachePauseTestApplication : Application()
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @After fun clear() { MediaBrowserSessions.clearForTests() }

    @Test fun saveOnlyDoesNotPrepareAndActivityReattachmentDoesNotStartPlayback() {
        val attempts = AtomicInteger()
        val candidate = candidate("save") { attempts.incrementAndGet(); throw IOException("private") }
        val session = session(candidate, saveOnly = true)
        val owner = PlaybackSessionOwner(app, wantsPlay = false)
        try {
            owner.selectBrowser(session, wantsPlay = false)
            owner.selectBrowser(session, wantsPlay = true) // Idempotent attachment, not a play command.
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, attempts.get())
            assertEquals(candidate.item.id, owner.selection?.id)
            assertFalse(owner.snapshot().wantsPlay)
            assertEquals(0, owner.player.mediaItemCount)
            owner.player.play()
            await { attempts.get() == 1 && owner.snapshot().error.isNotEmpty() }
            assertFalse(owner.snapshot().error.contains("private"))
        } finally { owner.close() }
    }

    @Test fun failureBeforePlaybackTriesEachCandidateWithItsOwnContextOnlyOnce() {
        val attempts = mutableListOf<String>()
        val first = candidate("one", "one-secret") { synchronized(attempts) { attempts.add("one") }; throw IOException("one-secret") }
        val second = candidate("two", "two-secret") { synchronized(attempts) { attempts.add("two") }; throw IOException("two-secret") }
        val session = session(first, second)
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session)
            await { session.currentIndex == 1 && owner.snapshot().error.isNotEmpty() && !owner.snapshot().preparing }
            assertEquals(listOf("one", "two"), synchronized(attempts) { attempts.toList() })
            assertEquals(second.item.id, owner.selection?.id)
            assertFalse(owner.snapshot().error.contains("secret"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13))
            assertEquals(2, attempts.size)
        } finally { owner.close() }
    }

    @Test fun pageGroupsKeepAutomaticFallbackInsideTheSelectedResourceAndManualSelectionRetainsContext() {
        val attempts = mutableListOf<String>()
        fun source(name: String) = candidate(name, "$name-private") {
            synchronized(attempts) { attempts.add(name) }; throw IOException("synthetic")
        }
        val a = source("a"); val backup = source("a-backup"); val b = source("b")
        val resources = listOf(MediaBrowserSessions.PageResource("video-a", listOf(a, backup)),
            MediaBrowserSessions.PageResource("video-b", listOf(b)))
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(a, backup),
            pageResources = resources, selectedResourceId = "video-a")))
        val session = checkNotNull(MediaBrowserSessions.claim(token))
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session)
            await { session.currentIndex == 1 && owner.snapshot().error.isNotEmpty() && !owner.snapshot().preparing }
            assertEquals(listOf("a", "a-backup"), synchronized(attempts) { attempts.toList() })
            assertEquals("video-a", session.resource.id)
            assertFalse(owner.selectBrowserResource("unknown"))
            assertEquals(backup.item.id, owner.selection?.id)
            assertTrue(owner.selectBrowserResource("video-b"))
            await { session.resource.id == "video-b" && owner.snapshot().error.isNotEmpty() && !owner.snapshot().preparing }
            assertEquals(listOf("a", "a-backup", "b"), synchronized(attempts) { attempts.toList() })
            assertEquals("b-private", session.candidate.headers["Cookie"])
            assertEquals(MediaAutoCache.identity(b.item.url, b.headers), owner.selection?.id)
            assertTrue(owner.selectBrowserResource("video-b"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13))
            assertEquals(3, attempts.size)
            assertSame(session, MediaBrowserSessions.peek(token))
        } finally { owner.close() }
    }

    @Test fun saveOnlyDirectoryDoesNotPrepareOtherGroupsAndReattachmentRetainsManualSelection() {
        val attempts = AtomicInteger()
        val a = candidate("save-a") { attempts.incrementAndGet(); throw IOException() }
        val b = candidate("save-b") { attempts.incrementAndGet(); throw IOException() }
        val resources = listOf(MediaBrowserSessions.PageResource("a", listOf(a)), MediaBrowserSessions.PageResource("b", listOf(b)))
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(a), saveOnly = true,
            pageResources = resources, selectedResourceId = "a")))
        val session = checkNotNull(MediaBrowserSessions.claim(token))
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session, wantsPlay = false)
            assertTrue(owner.selectBrowserResource("b", wantsPlay = false))
            owner.selectBrowser(session, wantsPlay = true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(b.item.id, owner.selection?.id)
            assertEquals("b", session.resource.id)
            assertFalse(owner.snapshot().wantsPlay)
            assertEquals(0, attempts.get())
        } finally { owner.close() }
    }

    @Test fun originalSaveIntentIsOneShotAndCannotMoveToAnotherPageResourceOnReentry() {
        val a = candidate("intent-a") { throw IOException() }
        val b = candidate("intent-b") { throw IOException() }
        val request = MediaBrowserSessions.Request(listOf(a), saveOnly = true,
            pageResources = listOf(MediaBrowserSessions.PageResource("a", listOf(a)), MediaBrowserSessions.PageResource("b", listOf(b))),
            selectedResourceId = "a")
        val firstToken = checkNotNull(MediaBrowserSessions.offer(request))
        val first = checkNotNull(MediaBrowserSessions.claim(firstToken))
        assertTrue(first.consumeInitialSaveRequest())
        assertFalse(first.consumeInitialSaveRequest())
        first.resourceIndex = 1
        assertFalse(first.consumeInitialSaveRequest())
        MediaBrowserSessions.release(firstToken)
        val second = checkNotNull(MediaBrowserSessions.claim(checkNotNull(MediaBrowserSessions.offer(request))))
        second.resourceIndex = 1
        assertFalse(second.consumeInitialSaveRequest())
        second.resourceIndex = 0
        assertFalse(second.consumeInitialSaveRequest())
    }

    @Test fun pauseCancelsLatePreparationAndResumeKeepsCandidateSpeedAndTrackPreference() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstAttempts = AtomicInteger()
        val selectedAttempts = AtomicInteger()
        val closed = AtomicInteger()
        val next = AtomicInteger()
        val first = candidate("unavailable") { firstAttempts.incrementAndGet(); throw IOException() }
        val second = candidate("selected") {
            if (selectedAttempts.incrementAndGet() == 1) {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
                MediaBrowserSessions.Prepared(DefaultMediaSourceFactory(app), MediaItem.fromUri("https://example.com/selected.mp4")) { closed.incrementAndGet() }
            } else throw IOException()
        }
        val third = candidate("must-not-run") { next.incrementAndGet(); throw IOException() }
        val session = session(first, second, third)
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session)
            await { entered.count == 0L }
            owner.setSpeed(1.5f)
            owner.player.trackSelectionParameters = owner.player.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage("fr").build()
            val tracks = owner.player.trackSelectionParameters
            // Past-started state is injected only to check fallback policy. The
            // actual playback/partial-hole pause/resume test lives in the HTTP fixture suite.
            PlaybackSessionOwner::class.java.getDeclaredField("browserHasPlayed").apply { isAccessible = true }.setBoolean(owner, true)
            owner.player.pause()
            release.countDown()
            await { closed.get() == 1 }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(0, next.get())
            assertEquals(1, session.currentIndex)
            assertEquals("已暂停", owner.snapshot().message)
            assertEquals("", owner.snapshot().error)
            assertEquals(0, owner.player.mediaItemCount)
            assertFalse(owner.snapshot().wantsPlay)
            assertSame(session, MediaBrowserSessions.peek(session.token))
            assertEquals(1.5f, owner.snapshot().speed, .001f)
            assertEquals(tracks, owner.player.trackSelectionParameters)
            owner.player.play()
            await { owner.snapshot().error.isNotEmpty() }
            assertEquals(1, firstAttempts.get())
            assertEquals(2, selectedAttempts.get())
            assertEquals(0, next.get())
            assertEquals(1, session.currentIndex)
            assertTrue(owner.snapshot().error.contains("已开始播放"))
            assertEquals(1.5f, owner.snapshot().speed, .001f)
            assertEquals(tracks, owner.player.trackSelectionParameters)
            owner.stopSelection()
            assertNull(MediaBrowserSessions.peek(session.token))
        } finally { release.countDown(); owner.close() }
    }

    @Test
    @Config(sdk = [35], manifest = Config.NONE, application = CachePauseTestApplication::class,
        instrumentedPackages = ["dev.omniflow.omniflow"])
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    fun normalPauseYieldsOnlyToPendingSaveAndResumesTheSameTimeline() {
        var initialized: Result<Unit>? = null
        MediaOfflineDownloads.initialize(app) { initialized = it }
        await { initialized != null && MediaOfflineDownloads.getManager(app).isInitialized }
        initialized!!.getOrThrow()
        val owner = PlaybackSessionOwner(app, wantsPlay = false)
        val engine = PlaybackSessionOwner::class.java.getDeclaredField("engine").apply { isAccessible = true }.get(owner) as ExoPlayer
        val index = MediaOfflineDownloads.getManager(app).downloadIndex as DefaultDownloadIndex
        fun installSilence(item: MediaPlaylistStore.Item) {
            owner.stopSelection()
            PlaybackSessionOwner::class.java.getDeclaredField("selection").apply { isAccessible = true }.set(owner, item)
            // The real engine/timeline is exercised without networking or decoding
            // the index fixture: it supplies only the unfinished-save condition.
            val source = SilenceMediaSource(60_000_000L).apply {
                updateMediaItem(MediaItem.Builder().setUri(item.url).setMediaId(item.id).build())
            }
            engine.setMediaSource(source)
            engine.prepare()
            await { engine.playbackState == Player.STATE_READY }
        }
        fun unfinished(item: MediaPlaylistStore.Item) {
            val request = DownloadRequest.Builder(item.id, Uri.parse(item.url)).setData(item.kind.toByteArray()).build()
            index.putDownload(Download(request, Download.STATE_STOPPED, 1, 1, 1024,
                MediaStoragePolicy.USER_PAUSE, Download.FAILURE_REASON_NONE))
        }
        try {
            val remote = checkNotNull(MediaPlaylistStore.item("https://example.com/normal.wav", "AUDIO", "Normal", emptyMap()))
            installSilence(remote)
            owner.player.pause()
            assertEquals("Ordinary audio without a save retains its previous paused engine behavior", Player.STATE_READY, engine.playbackState)
            owner.setSpeed(1.5f)
            val tracks = owner.player.trackSelectionParameters.buildUpon().setPreferredTextLanguage("fr").build()
            owner.player.trackSelectionParameters = tracks
            unfinished(remote) // The user starts a complete save after already pausing.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
            await { engine.playbackState == Player.STATE_IDLE }
            assertEquals(remote.id, engine.currentMediaItem?.mediaId)
            assertEquals(60_000L, engine.duration)
            assertTrue(engine.isCurrentMediaItemSeekable)
            assertEquals("已暂停", owner.snapshot().message)
            owner.player.seekTo(4_000)
            assertEquals(4_000L, owner.snapshot().positionMs)
            owner.player.play()
            await { engine.playbackState == Player.STATE_READY }
            assertEquals(1.5f, owner.snapshot().speed, .001f)
            assertEquals(tracks, owner.player.trackSelectionParameters)
            assertTrue(owner.snapshot().positionMs >= 4_000L)
            owner.player.pause()
            assertEquals(Player.STATE_IDLE, engine.playbackState)

            val local = checkNotNull(MediaPlaylistStore.item("content://fixture/local.wav", "AUDIO", "Local", emptyMap()))
            unfinished(local)
            installSilence(local)
            owner.player.pause()
            assertEquals("Local files never yield a network cache writer", Player.STATE_READY, engine.playbackState)
        } finally { owner.close(); MediaAesTestStoreIsolation.close(app) }
    }

    @Test fun timedOutPreparationClosesItsLateTransportAndDoesNotReplaceNewCandidate() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicInteger()
        val next = AtomicInteger()
        val first = candidate("slow") {
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            MediaBrowserSessions.Prepared(DefaultMediaSourceFactory(app), MediaItem.fromUri("https://example.com/slow.mp4")) { closed.incrementAndGet() }
        }
        val second = candidate("fallback") { next.incrementAndGet(); throw IOException() }
        val session = session(first, second)
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PlaybackSessionOwner.BROWSER_PREPARE_TIMEOUT_MS))
            assertEquals(1, session.currentIndex)
            release.countDown()
            await { closed.get() == 1 && next.get() == 1 && owner.snapshot().error.isNotEmpty() }
            assertEquals(second.item.id, owner.selection?.id)
            assertEquals(0, owner.player.mediaItemCount)
        } finally { release.countDown(); owner.close() }
    }

    @Test fun sourceFailureAfterPlaybackStartedNeverChangesVideo() {
        val secondAttempts = AtomicInteger()
        val first = candidate("already-started") { throw IOException() }
        val second = candidate("other-video") { secondAttempts.incrementAndGet(); throw IOException() }
        val session = session(first, second)
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session, wantsPlay = false)
            // Inject the past-started state only: this is a fallback policy test,
            // not a claim that Robolectric decoded a frame or finished a download.
            PlaybackSessionOwner::class.java.getDeclaredField("browserHasPlayed").apply { isAccessible = true }.setBoolean(owner, true)
            owner.retryBrowser()
            await { owner.snapshot().error.isNotEmpty() }
            assertEquals(0, session.currentIndex)
            assertEquals(0, secondAttempts.get())
            assertTrue(owner.snapshot().error.contains("已开始播放"))
        } finally { owner.close() }
    }

    @Test fun registryBoundsClaimsAndExpiresOnlyWaitingCapabilities() {
        val candidate = candidate("registry") { throw IOException() }
        val first = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate), requestId = "request-a"), now = 0L))
        assertNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate), requestId = "request-a"), now = 0L))
        val active = checkNotNull(MediaBrowserSessions.claim(first, now = 0L))
        assertNull(MediaBrowserSessions.claim(first, now = 0L))
        val second = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate)), now = 0L))
        assertNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate)), now = 0L))
        assertSame(active, MediaBrowserSessions.peek(first, now = 120_000L))
        assertNull(MediaBrowserSessions.peek(second, now = 120_000L))
        MediaBrowserSessions.release(first)
        assertNull(MediaBrowserSessions.peek(first, now = 120_000L))
    }

    @Test fun realServiceClaimsOpaqueTokenRejectsStaleTokenAndPublishesNoCredentials() {
        val attempts = AtomicInteger()
        val candidate = candidate("service", "cookie-private-value") { attempts.incrementAndGet(); throw IOException() }
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(candidate), saveOnly = true)))
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val service = serviceController.get()
        val session = MediaPlaybackService::class.java.getDeclaredField("mediaSession")
            .apply { isAccessible = true }.get(service) as MediaSession
        val future = MediaController.Builder(app, session.token).buildAsync()
        var client: PlaybackSessionClient? = null
        try {
            await { future.isDone }
            val connected = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
                .apply { isAccessible = true }.newInstance(future.get())
            client = connected
            val select = connected.selectBrowser(token, wantsPlay = true)
            await { select.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, select.get().resultCode)
            assertEquals(token, connected.browserSessionToken)
            assertEquals(candidate.item.id, connected.selection?.id)
            assertEquals(0, attempts.get()) // save-only suppresses even a caller's initial true flag.
            assertFalse(connected.snapshot().wantsPlay)
            val wire = MediaPlaybackRuntime.currentWire().toString()
            assertFalse(wire.contains("cookie-private-value"))
            assertFalse(wire.contains(candidate.item.url))
            assertFalse(wire.contains(token))
            val stale = connected.selectBrowser("expired-token")
            await { stale.isDone }
            assertNotEquals(SessionResult.RESULT_SUCCESS, stale.get().resultCode)
            assertEquals(token, connected.browserSessionToken)
            val stop = connected.stopSession()
            await { stop.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, stop.get().resultCode)
            assertNull(MediaBrowserSessions.peek(token))
            assertNull(connected.browserSessionToken)
        } finally {
            client?.close()
            if (client == null) MediaController.releaseFuture(future)
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun realServiceSelectsPageResourceOnlyWithItsCurrentOpaqueSessionToken() {
        val attempts = AtomicInteger()
        val a = candidate("page-a", "a-private") { attempts.incrementAndGet(); throw IOException() }
        val b = candidate("page-b", "b-private") { attempts.incrementAndGet(); throw IOException() }
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(listOf(a), saveOnly = true,
            pageResources = listOf(MediaBrowserSessions.PageResource("a", listOf(a)), MediaBrowserSessions.PageResource("b", listOf(b))),
            selectedResourceId = "a")))
        val serviceController = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val session = MediaPlaybackService::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
            .get(serviceController.get()) as MediaSession
        val future = MediaController.Builder(app, session.token).buildAsync()
        var client: PlaybackSessionClient? = null
        try {
            await { future.isDone }
            val connected = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
                .apply { isAccessible = true }.newInstance(future.get())
            client = connected
            val initial = connected.selectBrowser(token, false); await { initial.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, initial.get().resultCode)
            val stale = connected.selectBrowserResource("expired", "b"); await { stale.isDone }
            val unknown = connected.selectBrowserResource(token, "missing"); await { unknown.isDone }
            assertNotEquals(SessionResult.RESULT_SUCCESS, stale.get().resultCode)
            assertNotEquals(SessionResult.RESULT_SUCCESS, unknown.get().resultCode)
            assertEquals(a.item.id, connected.selection?.id)
            assertEquals(0, attempts.get())
            val selection = connected.selectBrowserResource(token, "b"); await { selection.isDone }
            assertEquals(SessionResult.RESULT_SUCCESS, selection.get().resultCode)
            await { connected.selection?.id == b.item.id && attempts.get() == 1 }
            assertEquals("b-private", MediaBrowserSessions.peek(token)!!.candidate.headers["Cookie"])
            assertFalse(MediaPlaybackRuntime.currentWire().toString().contains("b-private"))
            for (automatic in listOf(false, true)) {
                val next = connected.stepQueue(1, automatic); await { next.isDone }
                assertNotEquals(SessionResult.RESULT_SUCCESS, next.get().resultCode)
            }
            assertEquals(token, connected.browserSessionToken)
            assertEquals(b.item.id, connected.selection?.id)
            assertEquals("b-private", MediaBrowserSessions.peek(token)!!.candidate.headers["Cookie"])
        } finally {
            client?.close()
            if (client == null) MediaController.releaseFuture(future)
            serviceController.destroy(); shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun candidate(name: String, cookie: String = "secret", prepare: (Context) -> MediaBrowserSessions.Prepared): MediaBrowserSessions.Candidate {
        val url = "https://example.com/$name.mp4"
        val headers = mapOf("Cookie" to cookie, "Origin" to "https://example.com")
        val item = checkNotNull(MediaPlaylistStore.item(url, "VIDEO", name, emptyMap()))
            .copy(id = MediaAutoCache.identity(url, headers))
        return MediaBrowserSessions.Candidate(item, headers, prepare)
    }

    private fun session(vararg candidates: MediaBrowserSessions.Candidate, saveOnly: Boolean = false): MediaBrowserSessions.Session {
        val token = checkNotNull(MediaBrowserSessions.offer(MediaBrowserSessions.Request(candidates.toList(), saveOnly)))
        return checkNotNull(MediaBrowserSessions.claim(token))
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("Owner state did not settle", predicate())
    }
}
