package dev.omniflow.omniflow

import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Full Activity event dispatch, including cancellation of the original child click. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w400dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserAddressBarActivityTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun bounds(view: View) = Rect().also { assertTrue(view.getGlobalVisibleRect(it)) }

    private fun dispatch(activity: BrowserActivity, x: Float, y: Float, dx: Float, dy: Float) {
        val down = SystemClock.uptimeMillis()
        val points = listOf(Triple(MotionEvent.ACTION_DOWN, x, y),
            Triple(MotionEvent.ACTION_MOVE, x + dx / 2, y + dy / 2),
            Triple(MotionEvent.ACTION_MOVE, x + dx, y + dy),
            Triple(MotionEvent.ACTION_UP, x + dx, y + dy))
        points.forEachIndexed { index, point ->
            val event = MotionEvent.obtain(down, down + index * 30L, point.first, point.second, point.third, 0)
            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun horizontalBarSwipesNavigateExactlyOnceWithoutOpeningSearch() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity = controller.get()
            val views = descendants(activity.window.decorView)
            val browser = views.filterIsInstance<WebView>().single()
            val panel = views.filterIsInstance<BrowserChromePanel>().single()
            // Robolectric does not run Chromium: supply completed navigation entries.
            shadowOf(browser).pushEntryToHistory("https://example.org/first")
            shadowOf(browser).pushEntryToHistory("https://example.org/second")
            val bar = panel.footerBounds()
            assertTrue(browser.canGoBack())
            dispatch(activity, bar.exactCenterX(), bar.exactCenterY(), 100f, 0f)
            assertEquals(1, shadowOf(browser).goBackInvocations)
            assertFalse(panel.overlayOpen)
            assertTrue(browser.canGoForward())
            dispatch(activity, bar.exactCenterX(), bar.exactCenterY(), -100f, 0f)
            assertEquals(1, shadowOf(browser).goForwardInvocations)
            assertFalse(panel.overlayOpen)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun upwardSwipeShowsMenuWithoutKeyboardAndMenuButtonStillToggles() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity = controller.get()
            val panel = descendants(activity.window.decorView).filterIsInstance<BrowserChromePanel>().single()
            val bar = panel.footerBounds()
            dispatch(activity, bar.exactCenterX(), bar.exactCenterY(), 0f, -100f)
            assertTrue(panel.overlayOpen)
            assertFalse(panel.isSearching)
            assertFalse(panel.input.hasFocus())
            val button = bounds(panel.menuAnchor)
            dispatch(activity, button.exactCenterX(), button.exactCenterY(), 0f, 0f)
            assertFalse(panel.overlayOpen)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun smallBarDragCancelsClickAndEditingSwipesDoNotNavigate() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().visible()
        try {
            val activity = controller.get()
            val views = descendants(activity.window.decorView)
            val panel = views.filterIsInstance<BrowserChromePanel>().single()
            val browser = views.filterIsInstance<WebView>().single()
            shadowOf(browser).pushEntryToHistory("https://example.org/first")
            shadowOf(browser).pushEntryToHistory("https://example.org/second")
            val button = bounds(panel.menuAnchor)
            dispatch(activity, button.exactCenterX(), button.exactCenterY(), -24f, 0f)
            assertFalse(panel.overlayOpen)
            val label = bounds(views.single { it.contentDescription == "打开浏览器搜索" })
            dispatch(activity, label.exactCenterX(), label.exactCenterY(), 0f, 0f)
            assertTrue(panel.isSearching)
            shadowOf(Looper.getMainLooper()).idle()
            val input = bounds(panel.input)
            dispatch(activity, input.exactCenterX(), input.exactCenterY(), 100f, 0f)
            assertEquals(0, shadowOf(browser).goBackInvocations)
            assertTrue(panel.isSearching)
        } finally { controller.pause().stop().destroy() }
    }
}
