package dev.omniflow.omniflow

import android.content.Intent
import android.os.Bundle
import android.webkit.WebView
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Exercises the SAME browser screen shipped in ZIP, with Android simulated by Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33], manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserZipIntegrationTest {
    private fun web(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) web(view.getChildAt(i))?.let { return it }
        return null
    }
    @Test fun realBrowserScreenNavigatesAndRestoresUrlAfterRecreation() {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent().putExtra(FeatureEntryPoints.BROWSER_URL,"https://example.org/zip-test")).setup()
        try {
            val browser = web(controller.get().window.decorView)
            assertNotNull(browser)
            assertEquals("https://example.org/zip-test",shadowOf(browser!!).lastLoadedUrl)
            controller.recreate()
            val restored = web(controller.get().window.decorView)
            assertNotNull(restored)
            assertEquals("https://example.org/zip-test",shadowOf(restored!!).lastLoadedUrl)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun signedEntrySelectsBrowserAndSubscriptionsScreens() {
        val controller=Robolectric.buildActivity(BrowserActivity::class.java).setup()
        try {
            val entry=BrowserZipEntry()
            assertEquals("OMNIFLOW_BROWSER_OK",entry.selfTest())
            assertTrue(entry.create(controller.get()) is BrowserScreen)
            controller.get().intent.putExtra("browserScreen","subscriptions")
            assertTrue(entry.create(controller.get()) is BrowserSubscriptionsScreen)
        } finally { controller.pause().stop().destroy() }
    }
}
