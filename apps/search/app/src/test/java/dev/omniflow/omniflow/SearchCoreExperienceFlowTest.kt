package dev.omniflow.omniflow

import android.Manifest
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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

/** Exercises Search's real views and stores. No third-party app is installed or launched. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchCoreExperienceFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
        NativeLocalSearch.invalidateCaches()
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun text(view: View) = views(view).filterIsInstance<TextView>().map { it.text.toString() }

    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }

    @Test fun savedCommunityFunctionAppearsInLocalSearchWithoutPermissionButtons() {
        val entry = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }
        val rule = SearchEntryCatalog.toRule(entry)
        // Represents a previously confirmed save; creating this fixture is not device verification.
        NativeRouteStore.save(app, NativeRouteStore.defaults() + rule)
        val controller = Robolectric.buildActivity(SearchMainActivity::class.java).setup()
        try {
            val panel = views(controller.get().window.decorView).filterIsInstance<FloatingSearchPanel>().single()
            await("saved entry on landing") { rule.name in text(panel.results) }
            assertFalse(text(panel).any { it.contains("获取助手权限") || it.contains("获取 Root 权限") })
            panel.input.setText("支付宝 扫一扫")
            await("saved community entry in multi-term local search") {
                views(panel.results).any { it.isEnabled && it.isClickable &&
                    it.contentDescription?.toString()?.startsWith(rule.name + "，") == true }
            }
            assertFalse(text(panel.results).any { it.startsWith("开启联系人") || it.startsWith("开启日程") })
            assertNull(shadowOf(controller.get()).lastRequestedPermission)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun openingCatalogShowsCommunityCandidatesWithoutStartingDeviceDiscovery() {
        val controller = Robolectric.buildActivity(SearchCatalogActivity::class.java).setup()
        try {
            val root = controller.get().window.decorView
            await("curated catalog") { text(root).any { it.contains("尚未扫描本机") } }
            assertTrue(text(root).any { it == "支付宝扫一扫" })
            assertTrue(text(root).any { it.contains("社区方案") })
            assertTrue(text(root).any { it == "实验发现" })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            assertTrue(NativeRouteStore.loadAll(app).none { it.name == "支付宝扫一扫" })
        } finally { controller.pause().stop().destroy() }
    }
}
