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

    @Test fun verifiedResourcesAppearFirstAndSelectionStillUsesTheDisplayedCandidate() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var selected: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { selected = it }, {}, {})
        val web = MediaSniffer.Candidate("blob:https://page.example/internal-id", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val verified = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.PROBE,
            status = MediaSniffer.Status.VERIFIED, title = "已核验视频", pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        try {
            panel.show(listOf(web, verified), "检测到两个条目")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(2, dialog.listView.adapter.count)
            assertTrue(dialog.listView.adapter.getItem(0).toString().startsWith("已核验视频\n"))
            assertTrue(dialog.listView.adapter.getItem(1).toString().contains("请查看本页已核验资源"))
            assertFalse(dialog.listView.adapter.getItem(1).toString().contains("internal-id"))
            dialog.listView.performItemClick(dialog.listView.adapter.getView(0, null, dialog.listView), 0, 0)
            assertEquals(verified, selected)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun updatedPlayerGuidanceDoesNotKeepExpiredAlternativesOrOverrideProtection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val panel = BrowserMediaPanel(controller.get(), {}, {}, {})
        val web = MediaSniffer.Candidate("blob:https://page.example/internal-id", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val verified = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.PROBE,
            status = MediaSniffer.Status.VERIFIED, pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        try {
            panel.show(listOf(web, verified), "有可用资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            panel.update(listOf(web, verified.copy(status = MediaSniffer.Status.EXPIRED)), "资源已过期")
            val webRow = dialog.listView.adapter.getItem(1).toString()
            assertFalse(webRow.contains("请查看本页已核验资源"))
            assertTrue(webRow.contains("继续检查动态资源"))
            panel.update(listOf(web.copy(status = MediaSniffer.Status.PROTECTED), verified), "受保护内容")
            val protectedRow = dialog.listView.adapter.getItem(1).toString()
            assertTrue(protectedRow.contains(MediaSniffer.Status.PROTECTED.label))
            assertFalse(protectedRow.contains("请查看本页已核验资源"))
            assertFalse(protectedRow.contains("继续检查动态资源"))
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }
}
