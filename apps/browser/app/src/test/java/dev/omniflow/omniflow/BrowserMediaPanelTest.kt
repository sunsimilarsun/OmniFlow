package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun button(dialog: AlertDialog, row: Int, text: String): Button = descendants(
        dialog.listView.adapter.getView(row, null, dialog.listView)).filterIsInstance<Button>().single { it.text == text }
    private fun webToggle(dialog: AlertDialog): Button = descendants(dialog.window!!.decorView)
        .filterIsInstance<Button>().single { it.text.startsWith("网页播放入口（") }
    @Test fun updatesVisibleRowsAndSelectsTheCurrentCandidateWithoutReopening() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var selected: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { selected = it }, {}, {}, {})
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

    @Test fun saveClosesThePanelAndRefreshDoesNotReopenIt() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var saves = 0; var scans = 0
        val panel = BrowserMediaPanel(controller.get(), {}, { saves++ }, {}, { scans++ })
        try {
            panel.show(listOf(MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.REQUEST)), "资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(View.GONE, dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            assertEquals(1, scans); assertTrue(panel.showing)
            button(dialog, 0, "保存").performClick()
            assertEquals(1, saves); assertFalse(panel.showing)
            panel.dismiss(); panel.update(emptyList(), "结束")
            assertFalse(panel.showing)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun verifiedResourcesAppearFirstAndSelectionStillUsesTheDisplayedCandidate() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var selected: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { selected = it }, {}, {}, {})
        val web = MediaSniffer.Candidate("blob:https://page.example/internal-id", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val verified = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.PROBE,
            status = MediaSniffer.Status.VERIFIED, title = "已核验视频", pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        try {
            panel.show(listOf(web, verified), "检测到两个条目")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(1, dialog.listView.adapter.count)
            assertTrue(dialog.listView.adapter.getItem(0).toString().startsWith("已核验视频\n"))
            assertTrue(webToggle(dialog).text.contains("展开"))
            webToggle(dialog).performClick()
            assertEquals(2, dialog.listView.adapter.count)
            assertTrue(dialog.listView.adapter.getItem(1).toString().contains("网页播放入口"))
            assertFalse(dialog.listView.adapter.getItem(1).toString().contains("internal-id"))
            assertEquals(View.GONE, button(dialog, 1, "保存").visibility)
            assertEquals(View.GONE, button(dialog, 1, "更多").visibility)
            dialog.listView.performItemClick(dialog.listView.adapter.getView(0, null, dialog.listView), 0, 0)
            assertEquals(verified, selected)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun updatedPlayerGuidanceDoesNotKeepBlockedAlternativesOrOverrideProtection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val panel = BrowserMediaPanel(controller.get(), {}, {}, {}, {})
        val web = MediaSniffer.Candidate("blob:https://page.example/internal-id", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val verified = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.PROBE,
            status = MediaSniffer.Status.VERIFIED, pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        try {
            panel.show(listOf(web, verified), "有可用资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            panel.update(listOf(web, verified.copy(status = MediaSniffer.Status.UNSUPPORTED, playbackBlocked = true)), "资源已过期")
            val webRow = dialog.listView.adapter.getItem(1).toString()
            assertFalse(webRow.contains("已找到本页可播放资源"))
            assertTrue(webRow.contains("继续检测选项"))
            panel.update(listOf(web.copy(status = MediaSniffer.Status.PROTECTED), verified), "受保护内容")
            assertEquals(1, dialog.listView.adapter.count)
            webToggle(dialog).performClick()
            val protectedRow = dialog.listView.adapter.getItem(1).toString()
            assertTrue(protectedRow.contains("请使用网页播放"))
            assertFalse(protectedRow.contains("已找到本页可播放资源"))
            assertFalse(protectedRow.contains("继续检查动态资源"))
            assertSame(dialog, ShadowAlertDialog.getLatestAlertDialog())
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun explicitPlayAndMoreButtonsUseTheResourceAndDoNotRequireVerification() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val candidate = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.REQUEST)
        var played: MediaSniffer.Candidate? = null; var more: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { played = it }, {}, { more = it }, {})
        try {
            panel.show(listOf(candidate), "资源")
            button(ShadowAlertDialog.getLatestAlertDialog(), 0, "播放").performClick()
            assertEquals(candidate, played); assertNull(more); assertFalse(panel.showing)
            panel.show(listOf(candidate), "资源")
            button(ShadowAlertDialog.getLatestAlertDialog(), 0, "更多").performClick()
            assertEquals(candidate, more); assertFalse(panel.showing)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun retainedRowDoesNotOperateOnAnUnrelatedResourceAfterUpdate() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val first = MediaSniffer.Candidate("https://cdn.example/first.mp4", "VIDEO", MediaSniffer.Source.REQUEST)
        val next = first.copy(url = "https://cdn.example/next.mp4")
        var saved: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), {}, { saved = it }, {}, {})
        try {
            panel.show(listOf(first), "资源")
            val staleSave = button(ShadowAlertDialog.getLatestAlertDialog(), 0, "保存")
            panel.update(listOf(next), "资源")
            staleSave.performClick()
            assertNull(saved)
            button(ShadowAlertDialog.getLatestAlertDialog(), 0, "保存").performClick()
            assertEquals(next, saved)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun internalPlayerWithoutAlternativesOffersExplanationAndDisablesSave() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val web = MediaSniffer.Candidate("blob:https://page.example/internal", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY)
        var viewed: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), {}, {}, { viewed = it }, {})
        try {
            panel.show(listOf(web), "资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertFalse(button(dialog, 0, "保存").isEnabled)
            assertEquals(View.GONE, button(dialog, 0, "保存").visibility)
            button(dialog, 0, "查看网页入口").performClick()
            assertEquals(web, viewed)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun expandedPageEntryOpensItsOriginalDetailsWithoutPlayingOrSavingOtherMedia() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val web = MediaSniffer.Candidate("blob:https://page.example/internal", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val media = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.REQUEST,
            pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        var played: MediaSniffer.Candidate? = null; var saved: MediaSniffer.Candidate? = null
        var viewed: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), { played = it }, { saved = it }, { viewed = it }, {})
        try {
            panel.show(listOf(web, media), "1 个媒体资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            webToggle(dialog).performClick()
            webToggle(dialog).performClick()
            assertEquals(1, dialog.listView.adapter.count)
            webToggle(dialog).performClick()
            button(dialog, 1, "查看网页入口").performClick()
            assertEquals(web, viewed)
            assertNull(played); assertNull(saved)
            assertFalse(panel.showing)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }

    @Test fun newlyDiscoveredMediaCollapsesPageEntryAndRetainedHiddenRowCannotAct() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val web = MediaSniffer.Candidate("blob:https://page.example/internal", "WEB", MediaSniffer.Source.DOM,
            status = MediaSniffer.Status.WEB_ONLY, pageUrl = "https://page.example/watch", pageGeneration = 2)
        val media = MediaSniffer.Candidate("https://cdn.example/video.mp4", "VIDEO", MediaSniffer.Source.REQUEST,
            pageUrl = web.pageUrl, pageGeneration = web.pageGeneration)
        var viewed: MediaSniffer.Candidate? = null
        val panel = BrowserMediaPanel(controller.get(), {}, {}, { viewed = it }, {})
        try {
            panel.show(listOf(web), "等待动态资源")
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val retainedView = button(dialog, 0, "查看网页入口")
            panel.update(listOf(web, media), "1 个媒体资源")
            assertEquals(1, dialog.listView.adapter.count)
            assertTrue(dialog.listView.adapter.getItem(0).toString().contains("video.mp4"))
            assertEquals(View.VISIBLE, webToggle(dialog).visibility)
            retainedView.performClick()
            assertNull(viewed)
            assertTrue(panel.showing)
        } finally { panel.dismiss(); controller.pause().stop().destroy() }
    }
}
