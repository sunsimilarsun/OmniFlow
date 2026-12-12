package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserGestureSettingsDialogTest {
    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    @Test fun webpageGestureSettingsDoNotOverwriteLegacyBarPreference() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences(
            "omniflow_browser_gestures_v1", Context.MODE_PRIVATE)
        preferences.edit().putString("up", "tabs").apply()
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_MAIN)).create().start().resume().visible()
        try {
            val root = controller.get().window.decorView
            descendants(root).single { it.contentDescription == "展开全部操作" }.performClick()
            descendants(root).filterIsInstance<TextView>().single { it.text == "设置" }.performClick()
            val settings = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            descendants(settings.window!!.decorView).filterIsInstance<TextView>()
                .single { it.text == "手势设置" }.parent.let { (it as View).performClick() }
            val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            val controls = descendants(dialog.window!!.decorView)
            val selectors = controls.filterIsInstance<Spinner>()
            assertEquals(3, selectors.size)
            assertTrue(controls.filterIsInstance<TextView>().any {
                it.text.toString().contains("右滑后退、左滑前进、上滑展开全部操作")
            })
            assertFalse(controls.filterIsInstance<TextView>().any { it.text == "上滑 · 底栏" })
            selectors.first().setSelection(BrowserGestureSettings.actions.toList().indexOf("media"))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("media", preferences.getString("down", null))
            assertEquals("tabs", preferences.getString("up", null))
        } finally { controller.pause().stop().destroy() }
    }
}
