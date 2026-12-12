package dev.omniflow.omniflow

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Activity lifecycle wiring, with no service connection or network operation executed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaPlayerSaveLifecycleRobolectricTest {
    private val item get() = checkNotNull(MediaPlaylistStore.item("https://fixture.invalid/audio.mp3?token=original",
        "AUDIO", "Fixture", mapOf("User-Agent" to "Fixture/1")))
    private fun intent() = Intent().putExtra(MediaPlayerActivity.EXTRA_URL, item.url)
        .putExtra(MediaPlayerActivity.EXTRA_KIND, item.kind).putExtra(MediaPlayerActivity.EXTRA_TITLE, item.title)
        .putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, item.userAgent)
    private fun state(activity: MediaPlayerActivity) = MediaPlayerActivity::class.java.getDeclaredField("saveOperation")
        .apply { isAccessible = true }.get(activity) as MediaEntryState
    private fun retain(activity: MediaPlayerActivity) = activity.onRetainNonConfigurationInstance()

    @Test fun permissionResultAfterRotationUsesOriginalRequestAndCannotStartItTwice() {
        val first = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent()).create()
        val original = first.get()
        MediaPlayerActivity::class.java.getDeclaredMethod("requestSave", MediaPlaylistStore.Item::class.java)
            .apply { isAccessible = true }.invoke(original, item)
        val pending = checkNotNull(state(original).pending)
        assertEquals(MediaEntryState.Phase.PERMISSION, pending.phase)
        assertNotNull(shadowOf(original).lastRequestedPermission)
        val saved = Bundle(); first.saveInstanceState(saved)
        val retained = retain(original)
        first.destroy()
        val second = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent())
        shadowOf(second.get()).setLastNonConfigurationInstance(retained)
        second.create(saved)
        try {
            val restored = second.get()
            assertSame(state(original), state(restored))
            assertEquals(pending.item, state(restored).pending?.item)
            // A host that finishes as permission returns must cancel before the
            // selector submits. The pending request remains available for explicit retry.
            restored.finish()
            restored.onRequestPermissionsResult(5301, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                intArrayOf(PackageManager.PERMISSION_DENIED))
            assertEquals(MediaEntryState.Phase.READY, state(restored).pending?.phase)
            restored.onRequestPermissionsResult(5301, emptyArray(), intArrayOf(PackageManager.PERMISSION_DENIED))
            assertEquals(pending.token, state(restored).pending?.token)
            assertEquals(MediaEntryState.Phase.READY, state(restored).pending?.phase)
        } finally { second.destroy() }
    }

    @Test fun submittedCompletionSurvivesOldActivityAndIsConsumedOnlyWhenNewHostResumes() {
        val first = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent()).create()
        val retainedState = state(first.get())
        val pending = checkNotNull(retainedState.request(item, false, false))
        retainedState.begin(pending.token); retainedState.submitted(pending.token)
        val saved = Bundle(); first.saveInstanceState(saved)
        val retained = retain(first.get())
        first.destroy()
        val second = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent())
        shadowOf(second.get()).setLastNonConfigurationInstance(retained)
        second.create(saved)
        try {
            assertSame(retainedState, state(second.get()))
            assertNull(retainedState.request(item, false, false))
            // Same state object captured by the old selector callback.
            retainedState.complete(pending.token, Result.success(MediaOfflineDownloads.AddResult.ALREADY_COMPLETE))
            assertEquals(MediaEntryState.Phase.COMPLETE, state(second.get()).pending?.phase)
            second.resume()
            assertNull(state(second.get()).pending)
            assertNull(retainedState.takeCompletion())
            retainedState.complete(pending.token, Result.success(MediaOfflineDownloads.AddResult.STARTED))
            assertNull(state(second.get()).pending)
        } finally { second.pause().destroy() }

        val cold = Robolectric.buildActivity(MediaPlayerActivity::class.java, intent()).create(saved)
        try {
            assertEquals(MediaEntryState.Phase.REVIEW, state(cold.get()).pending?.phase)
            assertEquals(pending.item, state(cold.get()).pending?.item)
            assertNull(state(cold.get()).begin(pending.token))
            assertNull(state(cold.get()).request(item, false, false))
            cold.resume()
            assertEquals(MediaEntryState.Phase.REVIEW, state(cold.get()).pending?.phase)
        } finally { cold.pause().destroy() }
    }
}
