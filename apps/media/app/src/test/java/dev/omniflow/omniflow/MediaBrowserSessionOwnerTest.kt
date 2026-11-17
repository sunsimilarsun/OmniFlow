package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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

    @Test fun pauseWhilePreparationFailsPreventsFallbackAndDoesNotReleaseCapability() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val next = AtomicInteger()
        val first = candidate("pause") { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); throw IOException() }
        val second = candidate("must-not-run") { next.incrementAndGet(); throw IOException() }
        val session = session(first, second)
        val owner = PlaybackSessionOwner(app)
        try {
            owner.selectBrowser(session)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            owner.player.pause()
            release.countDown()
            await { owner.snapshot().error.isNotEmpty() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertEquals(0, next.get())
            assertEquals(0, session.currentIndex)
            assertFalse(owner.snapshot().wantsPlay)
            assertSame(session, MediaBrowserSessions.peek(session.token))
            owner.stopSelection()
            assertNull(MediaBrowserSessions.peek(session.token))
        } finally { release.countDown(); owner.close() }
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
