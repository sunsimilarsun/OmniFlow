package dev.omniflow.omniflow

import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Actual Main Activity lifecycle/navigation; does not start a renderer or fake a download. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaMainNavigationRobolectricTest {
    @Test fun newerDownloadDestinationReplacesPendingPlayerAndIsConsumedOnce() {
        val controller = createMain()
        val activity = controller.get()
        try {
            controller.pause().stop()
            completePlayerNavigation(activity)
            completeDownloadNavigation(activity)
            assertNull("background completion must not launch an Activity", shadowOf(activity).nextStartedActivity)

            controller.restart().start().resume()
            assertEquals(MediaDownloadsActivity::class.java.name, shadowOf(activity).nextStartedActivity?.component?.className)
            assertNull(shadowOf(activity).nextStartedActivity)
            controller.pause().stop().restart().start().resume()
            assertNull("returning to Main must not open the superseded player", shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun newerPlayerDestinationReplacesPendingDownloadsAndIsConsumedOnce() {
        val controller = createMain()
        val activity = controller.get()
        try {
            controller.pause().stop()
            completeDownloadNavigation(activity)
            completePlayerNavigation(activity)
            assertNull(shadowOf(activity).nextStartedActivity)

            controller.restart().start().resume()
            val launched = shadowOf(activity).nextStartedActivity
            assertEquals(MediaPlayerActivity::class.java.name, launched?.component?.className)
            assertEquals("https://fixture.invalid/pending.mp4", launched?.getStringExtra(MediaPlayerActivity.EXTRA_URL))
            assertNull(shadowOf(activity).nextStartedActivity)
            controller.pause().stop().restart().start().resume()
            assertNull("returning to Main must not open stale downloads", shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun destroyingMainDoesNotReplayPendingNavigationFromSavedState() {
        val controller = createMain()
        val old = controller.get()
        controller.pause().stop()
        completePlayerNavigation(old)
        val state = Bundle()
        controller.saveInstanceState(state).destroy()
        assertNull(shadowOf(old).nextStartedActivity)

        val recreated = Robolectric.buildActivity(MediaMainActivity::class.java).create(state).start().resume()
        try {
            assertNull("restoration is not authorization to start playback", shadowOf(recreated.get()).nextStartedActivity)
        } finally { recreated.pause().stop().destroy() }
    }

    private fun createMain(): ActivityController<MediaMainActivity> =
        Robolectric.buildActivity(MediaMainActivity::class.java).create().start().resume()

    // Invoke the actual private completion destinations, as enqueuePrepared and
    // SAF callbacks do. Only their completion order is controlled; Activity and
    // onPause/onResume/onDestroy implementations are unchanged production code.
    private fun completePlayerNavigation(activity: MediaMainActivity) {
        val item = checkNotNull(MediaPlaylistStore.item("https://fixture.invalid/pending.mp4", "VIDEO", "Pending", emptyMap()))
        MediaMainActivity::class.java.getDeclaredMethod("launchPlayer", MediaPlaylistStore.Item::class.java,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(activity, item, false, false)
    }

    private fun completeDownloadNavigation(activity: MediaMainActivity) {
        MediaMainActivity::class.java.getDeclaredMethod("openDownloads").apply { isAccessible = true }.invoke(activity)
    }
}
