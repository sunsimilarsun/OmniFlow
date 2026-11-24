package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import org.robolectric.shadows.ShadowAlertDialog

/** Android handoffs are recorded by Robolectric; no real Alipay install or scan is claimed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchCatalogTrialFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val scan = SearchEntryCatalog.appFunctions.single { it.key == "alipay-scan" }

    @Before fun prepare() {
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun await(note: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (condition()) return
            Thread.sleep(8)
        }
        fail("Timed out: $note")
    }

    private fun catalog() = Robolectric.buildActivity(SearchCatalogActivity::class.java,
        Intent(app, SearchCatalogActivity::class.java).putExtra("catalog_query", "支付宝")
            .putExtra("catalog_group", SearchCompactPolicy.SHORTCUTS)).setup()

    private fun rowButton(activity: SearchCatalogActivity, title: String): Button? {
        val label = views(activity.window.decorView).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == title } ?: return null
        return views(label.parent as View).filterIsInstance<Button>().firstOrNull()
    }

    private fun clickRow(activity: SearchCatalogActivity, title: String, action: String) {
        await("$title / $action") { rowButton(activity, title)?.let { it.isEnabled && it.text.toString() == action } == true }
        assertTrue(requireNotNull(rowButton(activity, title)).performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialog(button: String): AlertDialog {
        var result: AlertDialog? = null
        await("dialog $button") {
            result = ShadowAlertDialog.getLatestAlertDialog()
            result?.let { it.isShowing && it.getButton(AlertDialog.BUTTON_POSITIVE)?.text?.toString() == button } == true
        }
        return requireNotNull(result)
    }

    private fun startTrial(activity: SearchCatalogActivity, action: String = "试运行"): Intent {
        clickRow(activity, scan.title, action)
        assertTrue(dialog("打开目标 App").getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        val launch = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, launch.action)
        assertEquals(scan.packageName, launch.`package`)
        assertNull(launch.component)
        assertEquals(scan.urlTemplate, launch.dataString)
        assertNull("PM is deliberately visibility-filtered in this simulation", app.packageManager.resolveActivity(launch, 0))
        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
        return launch
    }

    @Test fun alipayTrialReturnsConfirmsSavesAndOpensTheSameBoundUriWithoutPmVisibility() {
        val controller = catalog()
        try {
            val activity = controller.get()
            startTrial(activity)
            assertFalse(NativeRouteStore.loadAll(app).any { SearchEntryCatalog.alreadyAdded(scan, listOf(it)) })
            controller.userLeaving().pause().stop().start().resume()
            assertTrue(dialog("正常，添加").getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            await("saved enabled scan rule") { NativeRouteStore.loadAll(app).any {
                it.enabled && SearchEntryCatalog.alreadyAdded(scan, listOf(it))
            } }
            clickRow(activity, scan.title, "打开")
            var opened: Intent? = null
            await("open saved scan") { opened = shadowOf(activity).nextStartedActivity; opened != null }
            assertEquals(scan.packageName, opened!!.`package`)
            assertEquals(scan.urlTemplate, opened!!.dataString)
            assertNull(opened!!.component)
            assertEquals(1, NativeRouteStore.loadAll(app).count { SearchEntryCatalog.alreadyAdded(scan, listOf(it)) })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun disabledScanCanBeExplicitlyRestoredWithoutReplacingUserConfiguration() {
        val disabled = SearchEntryCatalog.toRule(scan).copy(id = "saved-alipay", name = "我的扫码", alias = "pay-scan",
            enabled = false, iconKey = "star", showInDock = true)
        NativeRouteStore.save(app, NativeRouteStore.defaults() + disabled)
        val controller = catalog()
        try {
            startTrial(controller.get(), "试运行 / 启用")
            controller.userLeaving().pause().resume()
            val confirmation = dialog("正常，重新启用")
            assertFalse(NativeRouteStore.loadAll(app).single { it.id == disabled.id }.enabled)
            assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            await("original saved rule re-enabled") { NativeRouteStore.loadAll(app).single { it.id == disabled.id }.enabled }
            assertEquals(disabled.copy(enabled = true), NativeRouteStore.loadAll(app).single { it.id == disabled.id })
            assertEquals(1, NativeRouteStore.loadAll(app).count { SearchEntryCatalog.alreadyAdded(scan, listOf(it)) })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun recreationAloneCannotConfirmButRealDepartureSurvivesSavedState() {
        var controller = catalog()
        try {
            startTrial(controller.get())
            controller.recreate()
            await("catalog after rotation") { rowButton(controller.get(), scan.title)?.isEnabled == true }
            assertFalse("rotation must not look like a return from Alipay", ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            assertNull("restore must not reopen Alipay", shadowOf(controller.get()).nextStartedActivity)
            controller.userLeaving().pause()
            val state = Bundle()
            controller.saveInstanceState(state)
            assertEquals("AWAY", state.getString("catalog_trial_journey"))
            assertTrue(state.getBoolean("catalog_trial_dispatched"))
            val intent = controller.get().intent
            controller.stop().destroy()
            controller = Robolectric.buildActivity(SearchCatalogActivity::class.java, intent).setup(state)
            assertTrue(dialog("正常，添加").getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            assertFalse(NativeRouteStore.loadAll(app).any { SearchEntryCatalog.alreadyAdded(scan, listOf(it)) })
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun acceptedHandoffWithoutDepartureCanBeCanceledOrWaitedButNeverConfirmed() {
        val controller = catalog()
        try {
            startTrial(controller.get())
            // Automatic foreground refresh stays silent until there is departure evidence.
            controller.pause().resume()
            await("catalog refreshed without departure") { rowButton(controller.get(), scan.title)?.isEnabled == true }
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            clickRow(controller.get(), scan.title, "试运行")
            assertTrue(dialog("继续等待").getButton(AlertDialog.BUTTON_POSITIVE).performClick())
            shadowOf(Looper.getMainLooper()).idle()
            val waiting = Bundle()
            controller.saveInstanceState(waiting)
            assertEquals(scan.key, waiting.getString("catalog_pending_test"))
            assertEquals("WAITING_FOR_LEAVE", waiting.getString("catalog_trial_journey"))
            assertFalse(NativeRouteStore.loadAll(app).any { SearchEntryCatalog.alreadyAdded(scan, listOf(it)) })
            clickRow(controller.get(), scan.title, "试运行")
            assertTrue(dialog("继续等待").getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            // AlertController posts button callbacks to the main Handler; process the actual
            // cancel listener before inspecting saved state under Robolectric's paused looper.
            shadowOf(Looper.getMainLooper()).idle()
            val canceled = Bundle()
            controller.saveInstanceState(canceled)
            assertFalse(canceled.containsKey("catalog_pending_test"))
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            // Cancellation releases the pending gate, so another explicit trial can start.
            startTrial(controller.get())
        } finally { controller.pause().stop().destroy() }
    }
}
