package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import android.os.Build
import dev.omniflow.media.MediaHandoffActivity
import dev.omniflow.media.MediaHandoffContract
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaBackNavigationRobolectricTest {
    @Test fun modernPlayerBackExitsFullscreenBeforeFinishingAndUnregisters() = playerBack(fullscreen = true)

    @Test fun modernPlayerBackFromNormalModeFinishes() = playerBack(fullscreen = false)

    @Test @Config(sdk = [24])
    fun legacyPlayerBackExitsFullscreenBeforeFinishing() = playerBack(fullscreen = true)

    @Test fun modernHandoffBackReportsUnknownOnceWorkMayHaveBeenAccepted() = handoffBack(busy = true)

    @Test fun modernHandoffBackBeforeConfirmationReportsCancellation() = handoffBack(busy = false)

    @Test @Config(sdk = [24])
    fun legacyHandoffBackStillReportsUnknownForBusyWork() = handoffBack(busy = true)

    private fun playerBack(fullscreen: Boolean) {
        enableModernBackIfSupported()
        val controller = Robolectric.buildActivity(MediaPlayerActivity::class.java)
        val activity = controller.get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        val mode = PlayerModeState(if (fullscreen) PlayerDisplayMode.LANDSCAPE else PlayerDisplayMode.NORMAL)
        val panel = MediaPlayerPanel(activity, {}, {})
        activity.setContentView(panel)
        setField(activity, "modeState", mode)
        setField(activity, "panel", panel)
        setField(activity, "modes", PlayerModeController(activity, "back-fixture", -1))
        invokePrivate(activity, "registerBackCallback")
        val dispatcher = dispatcherIfSupported(activity)
        try {
            triggerBack(activity, dispatcher)
            if (fullscreen) {
                assertEquals(PlayerDisplayMode.NORMAL, mode.mode)
                assertFalse("First back should retain the player page", activity.isFinishing)
                triggerBack(activity, dispatcher)
            }
            assertTrue("Back from normal mode finishes the page", activity.isFinishing)
        } finally {
            controller.destroy()
        }
        if (dispatcher != null) assertNull("Destroyed Activity must remove its callback", topCallback(dispatcher))
    }

    private fun handoffBack(busy: Boolean) {
        enableModernBackIfSupported()
        val request = MediaHandoffContract.Request("back-request", MediaHandoffContract.Operation.PLAY,
            "https://fixture.invalid/clip.mp4")
        val intent = Intent(MediaHandoffContract.ACTION).putExtra(MediaHandoffContract.EXTRA_REQUEST, request.toJson())
        val controller = Robolectric.buildActivity(MediaHandoffActivity::class.java, intent).create()
        val activity = controller.get()
        val operation = MediaHandoffActivity::class.java.getDeclaredField("operation").apply { isAccessible = true }.get(activity)
        operation.javaClass.getDeclaredField("busy").apply { isAccessible = true }.setBoolean(operation, busy)
        val dispatcher = dispatcherIfSupported(activity)
        try {
            triggerBack(activity, dispatcher)
            assertTrue(activity.isFinishing)
            val result = shadowOf(activity).resultIntent
            assertNotNull(result)
            val receipt = JSONObject(checkNotNull(result.getStringExtra(MediaHandoffContract.EXTRA_RECEIPT)))
            assertEquals("back-request", receipt.getString("requestId"))
            assertEquals(if (busy) MediaHandoffContract.Reason.RESULT_UNKNOWN else MediaHandoffContract.Reason.USER_CANCELLED,
                receipt.getString("reason"))
        } finally {
            controller.destroy()
        }
        if (dispatcher != null) assertNull(topCallback(dispatcher))
    }

    private fun enableModernBackIfSupported() {
        if (Build.VERSION.SDK_INT < 33) return
        // Config.NONE has no manifest flags. Opt this test app in just as the
        // production manifest does, then exercise the real registered callback.
        val info = RuntimeEnvironment.getApplication().applicationInfo
        info.javaClass.getMethod("setEnableOnBackInvokedCallback", Boolean::class.javaPrimitiveType).invoke(info, true)
        ReflectionHelpers.setStaticField(Class.forName("android.window.WindowOnBackInvokedDispatcher"),
            "ENABLE_PREDICTIVE_BACK", true)
    }

    private fun dispatcherIfSupported(activity: Activity): Any? =
        if (Build.VERSION.SDK_INT >= 33) activity.onBackInvokedDispatcher else null

    private fun topCallback(dispatcher: Any): Any? {
        if (dispatcher.javaClass.name == "android.window.ProxyOnBackInvokedDispatcher") {
            // Before the Activity window attaches, Android keeps registrations
            // on its proxy. Read that real platform list; after attachment read
            // the actual window dispatcher to which Android transferred them.
            val actual = ReflectionHelpers.getField<Any?>(dispatcher, "mActualDispatcher")
            if (actual != null) return topCallback(actual)
            val registrations = ReflectionHelpers.getField<List<android.util.Pair<*, *>>>(dispatcher, "mCallbacks")
            return registrations.withIndex().maxWithOrNull(
                compareBy<IndexedValue<android.util.Pair<*, *>>> { it.value.second as Int }.thenBy { it.index }
            )?.value?.first
        }
        return dispatcher.javaClass.getMethod("getTopCallback").invoke(dispatcher)
    }

    private fun triggerBack(activity: Activity, dispatcher: Any?) {
        if (dispatcher == null) invokePrivate(activity, "onBackPressed") else {
            val callback = topCallback(dispatcher)
            assertNotNull("Activity must register with the platform dispatcher", callback)
            checkNotNull(callback).javaClass.getMethod("onBackInvoked").apply { isAccessible = true }.invoke(callback)
        }
    }

    private fun setField(activity: Activity, name: String, value: Any) {
        activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }

    private fun invokePrivate(activity: Activity, name: String) {
        activity.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    }
}
