package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserMediaPanelTest {
    @Test fun updatesVisibleRowsAndSelectsTheCurrentCandidateWithoutReopening() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var selected: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { selected = it }, {}, {})
        try {
            panel.show(emptyList(), "自动核验中")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val candidate = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.PROBE,
                status = MediaSniffer.Status.VERIFIED, title = "测试视频", resolution = "1280x720")
            panel.update(listOf(candidate), "核验完成")
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(dialog.listView.adapter.getItem(0).toString().contains("720p"))
            dialog.listView.performItemClick(dialog.listView.adapter.getView(0, null, dialog.listView), 0, 0)
            assertEquals(candidate, selected)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun manualActionsKeepListOpenAndDismissedListNeverReopensFromAnUpdate() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var verifies = 0; var scans = 0
        val panel = BrowserMediaPanel(controller.get(), {}, { verifies++ }, { scans++ })
        try {
            panel.show(emptyList(), "等待媒体")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            assertEquals(1, verifies); assertEquals(1, scans); assertTrue(panel.showing)
            panel.dismiss(); panel.update(emptyList(), "结束")
            assertFalse(panel.showing)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }
}
