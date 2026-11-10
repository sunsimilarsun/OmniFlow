package dev.omniflow.omniflow

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Runs the real deferred Activity selection through a real MediaSession. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaPlayerVisibilityRobolectricTest {
    @Test fun videoSelectionCompletedAfterOnStopDoesNotRequestBackgroundPlayback() {
        assertFalse(delayedSelectionWantsPlay("VIDEO", stopBeforeCompletion = true))
    }

    @Test fun audioSelectionCompletedAfterOnStopKeepsAuthorizedBackgroundPlayback() {
        assertTrue(delayedSelectionWantsPlay("AUDIO", stopBeforeCompletion = true))
    }

    @Test fun visibleVideoSelectionStillStartsWhenDeferredReadCompletes() {
        assertTrue(delayedSelectionWantsPlay("VIDEO", stopBeforeCompletion = false))
    }

    private fun delayedSelectionWantsPlay(kind: String, stopBeforeCompletion: Boolean): Boolean {
        val app: Context = RuntimeEnvironment.getApplication()
        val received = AtomicReference<Bundle?>()
        val owner = PlaybackSessionOwner(app, wantsPlay = false)
        val session = MediaSession.Builder(app, owner.player).setCallback(object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(MediaPlaybackService.ACTION_SELECT, Bundle.EMPTY)).build()).build()

            override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                         customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                if (customCommand.customAction == MediaPlaybackService.ACTION_SELECT) received.set(Bundle(args))
                // Keep the receipt pending: this test verifies selection dispatch at
                // the service boundary, without constructing unrelated player views.
                return SettableFuture.create()
            }
        }).build()
        val future = MediaController.Builder(app, session.token).buildAsync()
        val activityController = Robolectric.buildActivity(MediaPlayerActivity::class.java)
        val activity = activityController.get()
        val historyLocked = CountDownLatch(1)
        val releaseHistory = CountDownLatch(1)
        val blocker = Thread {
            synchronized(MediaPlaybackHistoryStore) {
                historyLocked.countDown()
                check(releaseHistory.await(15, TimeUnit.SECONDS))
            }
        }.apply { isDaemon = true; start() }
        var client: PlaybackSessionClient? = null
        try {
            assertTrue(historyLocked.await(5, TimeUnit.SECONDS))
            await("controller connected") { future.isDone }
            val constructor = PlaybackSessionClient::class.java.getDeclaredConstructor(MediaController::class.java)
            constructor.isAccessible = true
            client = constructor.newInstance(future.get())
            setField(activity, "owner", client)
            setField(activity, "downloads", DownloadTaskProjection(app) { _, _, _ -> })
            setField(activity, "started", true)
            val item = checkNotNull(MediaPlaylistStore.item("content://media.test/clip", kind, "Fixture", emptyMap()))
            setField(activity, "current", item)
            val select = MediaPlayerActivity::class.java.getDeclaredMethod("select", MediaPlaylistStore.Item::class.java,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Long::class.javaPrimitiveType,
                Float::class.javaPrimitiveType, Boolean::class.javaObjectType, Boolean::class.javaPrimitiveType)
            select.isAccessible = true
            select.invoke(activity, item, false, false, -1L, 1f, true, false)
            if (stopBeforeCompletion) activityController.stop()
            releaseHistory.countDown()
            await("selection delivered after history read") { received.get() != null }
            return checkNotNull(received.get()).getBoolean(MediaPlaybackService.ARG_WANTS_PLAY)
        } finally {
            releaseHistory.countDown()
            blocker.join(5_000)
            activityController.destroy()
            client?.close()
            if (client == null) MediaController.releaseFuture(future)
            session.release()
            owner.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun setField(activity: MediaPlayerActivity, name: String, value: Any) {
        MediaPlayerActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue(label, predicate())
    }
}
