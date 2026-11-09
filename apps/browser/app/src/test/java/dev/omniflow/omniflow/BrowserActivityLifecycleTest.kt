package dev.omniflow.omniflow

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

/** Android lifecycle regression; does not simulate Chromium or remote websites. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserActivityLifecycleTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun rendererExitDisposesViewAndWaitsForExplicitRefresh() {
        val url = "https://example.org/watch?signature=keep%2Bquery"
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse(url))).create().start().resume().visible()
        val activity = controller.get()
        try {
            val root = activity.window.decorView
            val original = descendants(root).filterIsInstance<WebView>().single()
            val originalShadow = shadowOf(original)
            assertEquals(url, originalShadow.lastLoadedUrl)
            val client = originalShadow.webViewClient
            assertTrue(client.onRenderProcessGone(original, object : RenderProcessGoneDetail() {
                override fun didCrash() = true
                override fun rendererPriorityAtExit() = 0
            }))
            assertTrue(originalShadow.wasDestroyCalled())
            assertTrue(descendants(root).none { it is WebView })
            assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.contains("请点击刷新") })

            descendants(root).single { it.contentDescription == "展开全部操作" }.performClick()
            descendants(root).filterIsInstance<TextView>().single { it.text == "刷新" }.performClick()
            val replacement = descendants(root).filterIsInstance<WebView>().single()
            assertNotSame(original, replacement)
            assertEquals(url, shadowOf(replacement).lastLoadedUrl)
            // A late callback from the discarded renderer must not remove the replacement.
            assertTrue(client.onRenderProcessGone(original, object : RenderProcessGoneDetail() {
                override fun didCrash() = false
                override fun rendererPriorityAtExit() = 0
            }))
            assertSame(replacement, descendants(root).filterIsInstance<WebView>().single())
            assertFalse(shadowOf(replacement).wasDestroyCalled())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun browserStartsWithoutOtherAppsAndDestroysItsWebView() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_MAIN)).create().start().resume().visible()
        val browser = descendants(controller.get().window.decorView).filterIsInstance<WebView>().single()
        assertEquals("about:blank", shadowOf(browser).lastLoadedUrl)
        assertFalse(browser.settings.allowFileAccess)
        assertFalse(browser.settings.allowContentAccess)
        controller.pause().stop().destroy()
        assertTrue(shadowOf(browser).wasOnPauseCalled())
        assertTrue(shadowOf(browser).wasDestroyCalled())
    }

    @Test fun historySelectionRecreatesTabAfterRendererExit() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_MAIN)).create().start().resume().visible()
        val activity = controller.get()
        try {
            val target = "https://example.org/history?token=keep%2Bvalue"
            BrowserHistoryStore(activity).record(target, "Saved history")
            val root = activity.window.decorView
            val browser = descendants(root).filterIsInstance<WebView>().single()
            shadowOf(browser).webViewClient.onRenderProcessGone(browser, object : RenderProcessGoneDetail() {
                override fun didCrash() = true
                override fun rendererPriorityAtExit() = 0
            })
            descendants(root).single { it.contentDescription == "展开全部操作" }.performClick()
            descendants(root).filterIsInstance<TextView>().single { it.text == "历史" }.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val list = dialog.listView
            list.performItemClick(list.adapter.getView(0, null, list), 0, 0)
            dialog.dismiss()
            val restored = descendants(root).filterIsInstance<WebView>().single()
            assertNotSame(browser, restored)
            assertEquals(target, shadowOf(restored).lastLoadedUrl)
        } finally { controller.pause().stop().destroy() }
    }
}
