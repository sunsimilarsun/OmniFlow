package dev.omniflow.actions

import android.app.Application
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.window.BackEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerGlobal

/** Exercise the window callback registered by AndroidX via Robolectric's gesture bridge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class PredictiveBackTest {
    private val raw = "  浅滩  \n\n 浅滩 \n 白鹭  "

    private fun inReview(block: (MainActivity) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase(LocalBook.FILE)
        ShadowApplication.setEnableOnBackInvokedCallback(true)
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        val controller = Robolectric.buildActivity(MainActivity::class.java, launcher).setup()
        try {
            val app = controller.get()
            app.findViewById<EditText>(R.id.text_input).setText(raw)
            assertTrue(app.findViewById<View>(R.id.preview).performClick())
            ShadowLooper.idleMainLooper()
            assertEquals("浅滩\n白鹭", app.findViewById<TextView>(R.id.output).text.toString())
            block(app)
            assertFalse(app.isFinishing)
            assertEquals(raw, app.workspace.editor.raw)
            assertTrue(app.book.history().isEmpty())
            assertNull(shadowOf(app).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
            context.deleteDatabase(LocalBook.FILE)
        }
    }

    private fun swipe(cancel: Boolean) {
        val edge = if (cancel) BackEvent.EDGE_LEFT else BackEvent.EDGE_RIGHT
        val gesture = ShadowWindowManagerGlobal.startPredictiveBackGesture(edge)
        checkNotNull(gesture) { "No window back animation callback registered" }.use {
            it.moveBy(if (cancel) 48f else -128f, 0f)
            if (cancel) it.cancel()
        }
        ShadowLooper.idleMainLooper()
    }

    @Test fun backFromTheShareWindowDismissesConsentAndInvalidatesItsButton() = inReview { app ->
        assertTrue(app.findViewById<View>(R.id.share).performClick())
        ShadowLooper.idleMainLooper()
        val consent = checkNotNull(app.popup)
        val stale = consent.findViewById<View>(R.id.share_confirm)
        swipe(cancel = true)
        assertTrue(consent.isShowing)
        swipe(cancel = false)
        assertFalse(consent.isShowing)
        assertNull(app.popup)
        stale.performClick()
        assertEquals("浅滩\n白鹭", app.findViewById<TextView>(R.id.output).text.toString())
    }

    @Test fun cancelKeepsReviewAndCommitReturnsToEditorWithoutChangingText() = inReview { app ->
        val snapshot = checkNotNull(app.workspace.review)
        swipe(cancel = true)
        assertSame(snapshot, app.workspace.review)
        assertEquals("浅滩\n白鹭", app.findViewById<TextView>(R.id.output).text.toString())
        swipe(cancel = false)
        assertNull(app.workspace.review)
        assertFalse(app.onBackPressedDispatcher.hasEnabledCallbacks())
        assertEquals(raw, app.findViewById<EditText>(R.id.text_input).text.toString())
    }
}
