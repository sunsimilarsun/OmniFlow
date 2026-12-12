package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Real Android dialog content: an adapter alone does not prove a list is attached or visible. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserSubscriptionsActivityTest {
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun openRecommendations(activity: BrowserSubscriptionsActivity): AlertDialog {
        descendants(activity.window.decorView).filterIsInstance<Button>()
            .single { it.text.toString().startsWith("从推荐订阅选择") }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(dialog.isShowing)
        val list = requireNotNull(dialog.listView)
        assertNotNull("The recommendation list must be attached, not hidden behind a message", list.parent)
        assertTrue("The recommendation list must be visible to the user", list.isShown)
        assertEquals(2, list.adapter.count)
        return dialog
    }

    /** Wait for already queued manager work without advancing the automatic-update timer. */
    private fun drainManager(context: Context) {
        val manager = BrowserSubscriptionManager.get(context)
        val workerField = BrowserSubscriptionManager::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }
        val worker = workerField.get(manager) as ThreadPoolExecutor
        worker.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertNoSubscription(context: Context) {
        drainManager(context)
        assertNull(context.getSharedPreferences("omniflow_browser_subscriptions_b21", Context.MODE_PRIVATE)
            .getString("subscriptions", null))
    }

    @Test fun recommendationsAreVisibleAndCancelDoesNotAddAnything() {
        val controller = Robolectric.buildActivity(BrowserSubscriptionsActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            drainManager(activity)
            val dialog = openRecommendations(activity)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
            assertNoSubscription(activity)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun eachRecommendationRequiresConfirmationAndCancelPreservesEmptyStore() {
        val controller = Robolectric.buildActivity(BrowserSubscriptionsActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            drainManager(activity)
            val expected = listOf(
                "EasyList" to "https://easylist.to/easylist/easylist.txt",
                "AdGuard" to "https://filters.adtidy.org/extension/chromium/filters/224.txt"
            )
            for ((index, item) in expected.withIndex()) {
                val selection = openRecommendations(activity)
                val list = selection.listView
                list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
                shadowOf(Looper.getMainLooper()).idle()
                val confirmation = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
                assertNotSame(selection, confirmation)
                assertTrue(confirmation.isShowing)
                val message = confirmation.findViewById<TextView>(android.R.id.message).text.toString()
                assertTrue(message.contains(item.first))
                assertTrue(message.contains(item.second))
                assertTrue(message.contains("32 MiB"))
                assertEquals("下载并添加", confirmation.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                assertNoSubscription(activity)
                confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(confirmation.isShowing)
                assertNoSubscription(activity)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
