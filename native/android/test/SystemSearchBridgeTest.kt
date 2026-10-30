package dev.omniflow.omniflow

import android.app.Activity
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class SystemSearchBridgeTest {
    private class Reply : MethodChannel.Result {
        var count = 0
        var code: String? = null
        var value: Any? = null
        override fun success(value: Any?) { count++; this.value = value }
        override fun error(code: String, message: String?, details: Any?) { count++; this.code = code }
        override fun notImplemented() { count++ }
    }

    @Test fun typingAndCloseSettleEachPendingRequestOnceBeforeProviderDispatch() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val bridge = SystemSearchBridge(controller.get())
        try {
            val first = Reply(); val second = Reply()
            bridge.handle(MethodCall("searchLocalContent", mapOf("query" to "微")), first)
            bridge.handle(MethodCall("searchLocalContent", mapOf("query" to "微信")), second)
            assertEquals("SEARCH_CANCELLED", first.code)
            assertEquals(1, first.count)
            assertEquals(0, second.count)
            bridge.close()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("HOST_CLOSED", second.code)
            assertEquals(1, second.count)
        } finally { bridge.close(); controller.pause().stop().destroy() }
    }

    @Test fun unknownResultTokensCannotForgeAnIntentOrShortcut() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val bridge = SystemSearchBridge(controller.get())
        try {
            val reply = Reply()
            bridge.handle(MethodCall("openLocalResult", mapOf("resultId" to "1:0",
                "kind" to "shortcut", "packageName" to "arbitrary", "shortcutId" to "send")), reply)
            assertEquals("RESULT_STALE", reply.code)
            assertEquals(1, reply.count)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
            val permission = Reply()
            bridge.handle(MethodCall("requestLocalPermission", mapOf("kind" to "shortcut")), permission)
            assertEquals("INVALID_PERMISSION", permission.code)
        } finally { bridge.close(); controller.pause().stop().destroy() }
    }

    @Test fun legacyChannelOmitsNativeOnlyKindsAndDoesNotRegisterTheirActions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scopes = SearchScopes(apps = true, contacts = false, calendar = false,
            content = false, memos = false, todos = false)
        OmniUiPreferences.write(app, SearchUiPreferences(scopes = scopes))
        NativeLocalSearch.invalidateCaches()
        val worker = Executors.newSingleThreadExecutor()
        try {
            val native = worker.submit(Callable { NativeLocalSearch.search(app, "蓝牙", scopes = scopes) })
                .get(10, TimeUnit.SECONDS)
            assertTrue(native.items.any { it.kind == "setting" })
        } finally { worker.shutdownNow() }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val bridge = SystemSearchBridge(controller.get())
        try {
            val reply = Reply()
            bridge.handle(MethodCall("searchLocalContent", mapOf("query" to "蓝牙")), reply)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (reply.count == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10)
                shadowOf(Looper.getMainLooper()).idle()
            }
            assertEquals(1, reply.count)
            assertNull(reply.code)
            val items = (reply.value as Map<*, *>)["items"] as List<*>
            assertTrue(items.all { (it as Map<*, *>)["kind"] in setOf("app", "contact", "calendar") })
            // The next index would have belonged to a filtered native result.
            val hidden = Reply()
            bridge.handle(MethodCall("openLocalResult", mapOf("resultId" to "1:${items.size}")), hidden)
            assertEquals("RESULT_STALE", hidden.code)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        } finally { bridge.close(); controller.pause().stop().destroy() }
    }
}
