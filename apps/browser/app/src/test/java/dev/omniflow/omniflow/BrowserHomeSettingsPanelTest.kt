package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp-mdpi")
class BrowserHomeSettingsPanelTest {
    @Before fun clear() {
        RuntimeEnvironment.getApplication().getSharedPreferences(BrowserPreferences.PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun text(root: View, value: String): TextView = descendants(root).filterIsInstance<TextView>()
        .single { it.text.toString() == value }

    @Test fun homeUsesExistingSearchCallbackAndRendersOnlyRequestedLocalItems() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val events = mutableListOf<String>()
            val home = BrowserHomePanel(controller.get(), events::add,
                { events += "search" }, { events += "bookmarks" }, { events += "settings" })
            controller.get().setContentView(home)
            home.render(listOf(BrowserHomePanel.Item("Fixed site", "https://example.org/?token=secret")),
                listOf(BrowserHomePanel.Item("Recent site", "https://recent.example.org")), showRecent = true)
            assertTrue(descendants(home).none { it is EditText })
            assertTrue(text(home, "搜索网页或输入网址").performClick())
            (text(home, "Fixed site").parent as View).performClick()
            text(home, "管理收藏").performClick()
            text(home, "浏览器设置").performClick()
            assertEquals(listOf("search", "https://example.org/?token=secret", "bookmarks", "settings"), events)
            assertTrue(descendants(home).filterIsInstance<TextView>().none { it.text.contains("token=secret") })
            assertNotNull(text(home, "Recent site"))
            home.render(emptyList(), listOf(BrowserHomePanel.Item("Recent site", "https://recent.example.org")), false)
            assertTrue(descendants(home).filterIsInstance<TextView>().none { it.text.toString() == "Recent site" })
            assertTrue(home.getChildAt(0).paddingBottom >= 88)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun settingsChangesPersistAndLinksDelegateWithoutRecreatingActivity() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val preferences = BrowserPreferences(activity)
            val commands = mutableListOf<String>()
            var changes = 0
            BrowserSettingsPanel(activity, preferences, commands::add, { changes++ }).show()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val root = dialog.window!!.decorView
            val checkbox = text(root, "记录浏览历史") as CheckBox
            assertTrue(checkbox.isChecked)
            checkbox.performClick()
            assertFalse(BrowserPreferences(activity).recordHistory)
            assertEquals(1, changes)
            (text(root, "过滤订阅").parent as View).performClick()
            assertEquals(listOf("subscriptions"), commands)
            assertFalse(dialog.isShowing)
            assertFalse(activity.isFinishing)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun invalidHomepageRetainsOldPreferenceAndEditorForCorrection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val preferences = BrowserPreferences(controller.get())
            preferences.save(preferences.read().copy(homepageUrl = "https://example.org"))
            var changes = 0
            BrowserSettingsPanel(controller.get(), preferences, {}, { changes++ }).show()
            val settings = ShadowAlertDialog.getLatestAlertDialog()
            (text(settings.window!!.decorView, "首页").parent as View).performClick()
            val edit = ShadowAlertDialog.getLatestAlertDialog()
            // Android delivers OnShow through the main queue; the editor installs
            // its validating button listener there, just as it does on a device.
            shadowOf(Looper.getMainLooper()).idle()
            val input = descendants(edit.window!!.decorView).filterIsInstance<EditText>().single()
            input.setText("javascript:alert(1)")
            edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(edit.isShowing)
            assertNotNull(input.error)
            assertEquals("https://example.org", preferences.homepageUrl)
            assertEquals(0, changes)
            input.setText("new.example.org/start")
            edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertFalse(edit.isShowing)
            assertEquals("https://new.example.org/start", preferences.homepageUrl)
            assertEquals(1, changes)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun settingsBodyScrollsToTheLastControlInSmallViewport() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            BrowserSettingsPanel(controller.get(), BrowserPreferences(controller.get()), {}, {}).show()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            val scroll = descendants(dialog.window!!.decorView).filterIsInstance<ScrollView>()
                .single { descendants(it).any { v -> v is TextView && v.text.toString() == "恢复常规设置" } }
            scroll.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
            scroll.layout(0, 0, 320, 180)
            assertTrue(scroll.canScrollVertically(1))
            val last = text(scroll, "恢复常规设置").parent as View
            assertTrue(last.minimumHeight >= 48)
            scroll.scrollTo(0, scroll.getChildAt(0).height - scroll.height)
            assertTrue(scroll.scrollY > 0)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun explicitThemeKeepsSettingsInputsReadableInLightActivity() {
        for (theme in listOf("dark", "light")) {
            val controller = Robolectric.buildActivity(Activity::class.java)
            val activity = controller.get()
            activity.setTheme(android.R.style.Theme_Material_Light_NoActionBar)
            controller.setup()
            try {
                val preferences = BrowserPreferences(activity)
                preferences.save(preferences.read().copy(theme = theme))
                val palette = OmniPalette.current(activity)
                BrowserSettingsPanel(activity, preferences, {}, {}).show()
                val settings = ShadowAlertDialog.getLatestAlertDialog()
                val root = settings.window!!.decorView
                val checkbox = text(root, "记录浏览历史") as CheckBox
                assertEquals(palette.text, checkbox.currentTextColor)
                val tint = checkbox.buttonTintList
                assertNotNull(tint)
                assertEquals(palette.accent, tint!!.getColorForState(intArrayOf(android.R.attr.state_checked), 0))
                assertEquals(palette.secondary, tint.getColorForState(intArrayOf(), 0))
                (text(root, "首页").parent as View).performClick()
                val editor = ShadowAlertDialog.getLatestAlertDialog()
                shadowOf(Looper.getMainLooper()).idle()
                val input = descendants(editor.window!!.decorView).filterIsInstance<EditText>().single()
                assertEquals(palette.text, input.currentTextColor)
                assertEquals(palette.muted, input.currentHintTextColor)
                assertEquals(palette.panel, ((input.parent as View).background as ColorDrawable).color)
                editor.dismiss()
                settings.dismiss()
            } finally { controller.pause().stop().destroy() }
        }
    }
}
