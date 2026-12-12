package dev.omniflow.omniflow

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaMainDraftRobolectricTest {
    @Test fun editableUrlFormatAndOptInUserAgentSurvivePageSwitchAndBundleRecreation() {
        var controller = Robolectric.buildActivity(MediaMainActivity::class.java).create().start().resume()
        try {
            val first = controller.get()
            input(first, "媒体链接").setText("https://media.invalid/stream?token=private")
            views(first.window.decorView).filterIsInstance<Switch>().single().isChecked = true
            input(first, "自定义 User-Agent").setText("Personal Player/3")
            views(first.window.decorView).filterIsInstance<TextView>().first { it.text.startsWith("格式：") }.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.listView.performItemClick(null, 1, 1)
            click(first, "下载"); click(first, "播放器")
            assertDraft(first)
            val saved = Bundle()
            controller.saveInstanceState(saved).pause().stop().destroy()
            controller = Robolectric.buildActivity(MediaMainActivity::class.java).create(saved).start().resume()
            assertDraft(controller.get())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun permissionPendingRequestRestoresInActivityWithoutAutomaticallyStartingAnotherSave() {
        var controller = Robolectric.buildActivity(MediaMainActivity::class.java).create().start().resume()
        try {
            val first = controller.get()
            input(first, "媒体链接").setText("https://media.invalid/song.mp3")
            click(first, "仅下载")
            val original = state(first).pending
            assertNotNull(original); assertEquals(MediaEntryState.Phase.PERMISSION, original?.phase)
            val saved = Bundle()
            controller.saveInstanceState(saved).pause().stop().destroy()
            controller = Robolectric.buildActivity(MediaMainActivity::class.java).create(saved).start().resume()
            assertEquals(original?.token, state(controller.get()).pending?.token)
            assertEquals(MediaEntryState.Phase.PERMISSION, state(controller.get()).pending?.phase)
            assertEquals("https://media.invalid/song.mp3", input(controller.get(), "媒体链接").text.toString())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun saveResultWaitsForResumedActivityAndNavigatesOnlyOnce() {
        val controller = Robolectric.buildActivity(MediaMainActivity::class.java).create().start().resume()
        try {
            val activity = controller.get()
            val entry = state(activity).apply { url = "https://media.invalid/song.mp3" }
            val pending = checkNotNull(entry.request(entry.chosen(), false, false))
            entry.begin(pending.token); entry.submitted(pending.token)
            controller.pause()
            entry.complete(pending.token, Result.success(MediaOfflineDownloads.AddResult.STARTED))
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(MediaEntryState.Phase.COMPLETE, entry.pending?.phase)
            controller.resume()
            assertEquals(MediaDownloadsActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
            controller.pause().resume()
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun assertDraft(activity: MediaMainActivity) {
        assertEquals("https://media.invalid/stream?token=private", input(activity, "媒体链接").text.toString())
        assertEquals("Personal Player/3", input(activity, "自定义 User-Agent").text.toString())
        assertTrue(views(activity.window.decorView).filterIsInstance<Switch>().single().isChecked)
        assertEquals("HLS", state(activity).kind)
    }
    private fun state(activity: MediaMainActivity) = MediaMainActivity::class.java.getDeclaredField("entry")
        .apply { isAccessible = true }.get(activity) as MediaEntryState
    private fun input(activity: MediaMainActivity, description: String) = views(activity.window.decorView).filterIsInstance<EditText>()
        .single { it.contentDescription == description }
    private fun click(activity: MediaMainActivity, text: String) {
        assertTrue(views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }.performClick())
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
}
