package dev.omniflow.omniflow

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w640dp-h900dp-mdpi")
class BrowserChromePanelTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    private fun button(panel: BrowserChromePanel, text: String): TextView =
        descendants(panel).filterIsInstance<TextView>().single { it.text.toString() == text }

    private fun actionScroll(panel: BrowserChromePanel): ScrollView =
        button(panel, "媒体检测").parent.parent.parent as ScrollView

    private fun layout(panel: BrowserChromePanel, width: Int, height: Int) {
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, width, height)
    }

    private fun scrollToAction(scroll: ScrollView, action: View) {
        val bounds = Rect(0, 0, action.width, action.height)
        (scroll.getChildAt(0) as ViewGroup).offsetDescendantRectToMyCoords(action, bounds)
        // Reach the action itself, not the trailing row margin. On a viewport
        // barely taller than one button, forcing the absolute end can clip its
        // top even though scrolling to its own bounds makes it fully visible.
        scroll.scrollTo(0, bounds.top)
    }

    @Test fun shortWindowKeepsHeadingVisibleAndLastActionsReachable() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val commands = mutableListOf<String>()
            val panel = BrowserChromePanel(controller.get(), commands::add, { _, _ -> }, {}, {})
            controller.get().setContentView(panel)
            panel.menuAnchor.performClick()
            layout(panel, 640, 280)
            val scroll = actionScroll(panel)
            val heading = button(panel, "全部操作")
            val titlePosition = IntArray(2).also { heading.getLocationOnScreen(it) }
            assertTrue(scroll.height > 0)
            assertTrue(scroll.getChildAt(0).height > scroll.height)
            assertTrue(scroll.canScrollVertically(1))
            assertTrue(titlePosition[1] >= 0)
            val last = button(panel, "媒体检测")
            scrollToAction(scroll, last)
            assertTrue(scroll.scrollY > 0)
            val visible = Rect()
            assertTrue(last.getLocalVisibleRect(visible))
            assertEquals(last.height, visible.height())
            assertArrayEquals(titlePosition, IntArray(2).also { heading.getLocationOnScreen(it) })
            assertTrue(last.performClick())
            assertEquals(listOf("sniffing"), commands)
            assertFalse(panel.overlayOpen)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun normalWindowShowsAllActionsWithoutScrollingAndPreservesNavigationState() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val commands = mutableListOf<String>()
            val panel = BrowserChromePanel(controller.get(), commands::add, { _, _ -> }, {}, {})
            controller.get().setContentView(panel)
            panel.update("https://example.org", true, false, 3, 2)
            panel.menuAnchor.performClick()
            layout(panel, 360, 800)
            val scroll = actionScroll(panel)
            assertFalse(scroll.canScrollVertically(1))
            assertFalse(scroll.canScrollVertically(-1))
            assertEquals(scroll.getChildAt(0).height, scroll.height)
            assertTrue(button(panel, "后退").isEnabled)
            assertFalse(button(panel, "前进").isEnabled)
            assertEquals(.4f, button(panel, "前进").alpha, .001f)
            assertTrue(button(panel, "标签 3").isEnabled)
            button(panel, "后退").performClick()
            assertEquals(listOf("back"), commands)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun searchMenuCanScrollAfterAvailableHeightShrinks() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val panel = BrowserChromePanel(controller.get(), {}, { _, _ -> }, {}, {})
            controller.get().setContentView(panel)
            panel.openSearch(true)
            layout(panel, 360, 800)
            val scroll = actionScroll(panel)
            assertFalse(scroll.canScrollVertically(1))
            layout(panel, 360, 220)
            assertTrue(scroll.height > 0)
            assertTrue(scroll.canScrollVertically(1))
            val last = button(panel, "媒体检测")
            scrollToAction(scroll, last)
            val visible = Rect()
            assertTrue(last.getLocalVisibleRect(visible))
            assertEquals(last.height, visible.height())
            assertTrue(panel.isSearching)
            assertTrue(panel.back())
            assertTrue(panel.isSearching)
            assertEquals(View.GONE, (scroll.parent as View).visibility)
        } finally { controller.pause().stop().destroy() }
    }
}
