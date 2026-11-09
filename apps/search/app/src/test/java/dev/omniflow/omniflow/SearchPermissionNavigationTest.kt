package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real navigation/view/lifecycle checks. System authorization and task rendering on an OEM
 * device remain separate acceptance work; these tests never grant a permission implicitly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPermissionNavigationTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }

    private fun assertAccessNavigation(intent: Intent) {
        assertEquals(ComponentName(app, SearchAccessActivity::class.java), intent.component)
        assertFalse("navigation must not replay a privileged action", intent.hasExtra("request_permission"))
        assertFalse("ordinary navigation must show the full permission page", intent.hasExtra("focus_permission"))
        assertEquals(0, intent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }

    @Test fun hubHasOnePermissionEntryAndOpensTheSingleAccessPageDirectly() {
        val controller = Robolectric.buildActivity(SearchSettingsHubActivity::class.java).setup()
        try {
            val activity = controller.get()
            val permissionButtons = views(activity.window.decorView).filterIsInstance<Button>().filter { button ->
                listOf("权限", "助手", "Root", "联系人", "日程").any { it in button.text.toString() }
            }
            assertEquals(listOf("权限与能力"), permissionButtons.map { it.text.toString() })
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(permissionButtons.single().performClick())
            val target = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertAccessNavigation(target)
            assertEquals("keep the existing settings task", 0, target.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            assertNull("no intermediate Product page", shadowOf(activity).nextStartedActivity)
            assertNull(shadowOf(activity).lastRequestedPermission)
            assertFalse("Back should return to settings", activity.isFinishing)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun legacyProductIntentForwardsOnceFinishesAndCannotReplayItsRequestExtra() {
        val oldIntent = Intent(app, SearchProductActivity::class.java).putExtra("page", "permissions")
            .putExtra("request_permission", "root").putExtra("focus_permission", "root")
        val controller = Robolectric.buildActivity(SearchProductActivity::class.java, oldIntent).create().start().resume()
        try {
            val activity = controller.get()
            assertTrue("legacy forwarding activity must not remain under Access", activity.isFinishing)
            assertAccessNavigation(requireNotNull(shadowOf(activity).nextStartedActivity))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertNull(shadowOf(activity).lastRequestedPermission)
            val saved = Bundle()
            controller.saveInstanceState(saved)
            assertEquals("permissions", saved.getString("page"))
            assertTrue(saved.getBoolean("permissions_redirected"))
            @Suppress("DEPRECATION")
            activity.onBackPressed()
            assertNull("Back must not create another Access page", shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun restoredLegacyPermissionPageForwardsButRestoredForwardingDoesNotLaunchTwice() {
        val state = Bundle().apply {
            putString("page", "permissions")
            putStringArrayList("back_stack", arrayListOf("settings", "permissions"))
        }
        val oldIntent = Intent(app, SearchProductActivity::class.java).putExtra("page", "settings")
        val first = Robolectric.buildActivity(SearchProductActivity::class.java, oldIntent).create(state).start().resume()
        val forwarded = Bundle()
        try {
            assertTrue(first.get().isFinishing)
            assertAccessNavigation(requireNotNull(shadowOf(first.get()).nextStartedActivity))
            first.saveInstanceState(forwarded)
        } finally { first.pause().stop().destroy() }
        val restored = Robolectric.buildActivity(SearchProductActivity::class.java, oldIntent).create(forwarded).start().resume()
        try {
            assertTrue(restored.get().isFinishing)
            assertNull("configuration restore must not add a second Access activity", shadowOf(restored.get()).nextStartedActivity)
            assertNull(shadowOf(restored.get()).lastRequestedPermission)
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun publicProductPermissionEntryBypassesTheOldActivity() {
        SearchProductActivity.open(app, "permissions")
        val target = requireNotNull(shadowOf(app).nextStartedActivity)
        assertAccessNavigation(target)
        assertNotEquals(0, target.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun normalProductSettingsOpenAccessWithoutAddingAnInternalPermissionBackStackPage() {
        val intent = Intent(app, SearchProductActivity::class.java).putExtra("page", "settings")
        val controller = Robolectric.buildActivity(SearchProductActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            fun entry(): View? = views(activity.window.decorView).firstOrNull {
                it.isClickable && it.contentDescription?.toString()?.startsWith("权限与能力，") == true
            }
            await("product settings permission entry") { entry() != null }
            assertTrue(requireNotNull(entry()).performClick())
            assertAccessNavigation(requireNotNull(shadowOf(activity).nextStartedActivity))
            assertNull(shadowOf(activity).nextStartedActivity)
            val saved = Bundle()
            controller.saveInstanceState(saved)
            assertEquals("settings", saved.getString("page"))
            assertFalse(saved.getStringArrayList("back_stack").orEmpty().contains("permissions"))
            assertNull(shadowOf(activity).lastRequestedPermission)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun accessManifestThemeIsOpaqueBeforeAnyPermissionViewsAreInflated() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, SearchAccessActivity::class.java), 0)
        assertFalse(info.exported)
        assertEquals("dev.omniflow.search.settings", info.taskAffinity)
        val themed = ContextThemeWrapper(app, info.themeResource)
        val attributes = themed.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent,
            android.R.attr.windowIsFloating, android.R.attr.windowBackground))
        try {
            assertFalse(attributes.getBoolean(0, true))
            assertFalse(attributes.getBoolean(1, true))
            assertEquals("the system starting window must cover the page below", 255,
                Color.alpha(attributes.getColor(2, Color.TRANSPARENT)))
        } finally { attributes.recycle() }
    }
}
