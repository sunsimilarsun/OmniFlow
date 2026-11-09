package dev.omniflow.omniflow

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Resetter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [VoiceStateServiceShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchAssistantVoiceStateTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun prepare() {
        VoiceStateServiceShadow.resetFixture()
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_ASSISTANT)
        shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
            .setHasShortcutHostPermission(false)
        OmniUiPreferences.write(app, SearchUiPreferences())
    }

    @After fun cleanup() { VoiceStateServiceShadow.resetFixture() }

    @Test fun knownInactiveServiceIsDistinctFromAQueryFailure() {
        val state = SearchAssistantAccess.inspect(app)
        assertTrue(state.roleHeld)
        assertFalse(state.voiceActive)
        assertFalse(state.voiceQueryFailed)
        assertEquals("host_permission_required", state.hostStatus)
        assertEquals(false, SearchAssistantAccess.activeOrNull(app))
        assertFalse(SearchAssistantAccess.active(app))
        assertEquals(ComponentName(app, SearchVoiceInteractionService::class.java), VoiceStateServiceShadow.requested)
    }

    @Test fun failedServiceQueryIsUnknownAndASubsequentSuccessRecovers() {
        VoiceStateServiceShadow.failure = SecurityException("private service detail")
        assertNull(SearchAssistantAccess.activeOrNull(app))
        assertFalse("the legacy capability API stays conservative", SearchAssistantAccess.active(app))
        val failed = SearchAssistantAccess.inspect(app)
        assertTrue(failed.roleHeld)
        assertFalse(failed.voiceActive)
        assertTrue(failed.voiceQueryFailed)
        assertEquals("host_permission_required", failed.hostStatus)
        assertFalse(failed.toString().contains("private service detail"))
        VoiceStateServiceShadow.failure = null
        VoiceStateServiceShadow.result = true
        val recovered = SearchAssistantAccess.inspect(app)
        assertTrue(recovered.voiceActive)
        assertFalse(recovered.voiceQueryFailed)
        assertTrue(SearchAssistantAccess.active(app))
    }

    @Test fun accessPageShowsUnknownUntilTheMonitorCanReadARealInactiveState() {
        VoiceStateServiceShadow.failure = IllegalStateException("service unavailable")
        val controller = Robolectric.buildActivity(SearchAccessActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun views(view: View): List<View> = buildList {
                add(view)
                if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
            }
            fun text() = views(activity.window.decorView).filterIsInstance<TextView>()
                .joinToString("\n") { it.text.toString() }
            fun await(condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    if (condition()) return
                    Thread.sleep(8)
                }
                fail("Voice status did not update: ${text()}")
            }
            await { "系统语音服务匹配：查询失败（状态未知）" in text() }
            assertFalse("query failure must not be reported as unmatched", "系统语音服务匹配：未匹配" in text())
            assertTrue("助手状态暂未确认" in text())
            assertTrue("目前不能判断是否需要重新选择" in text())
            assertTrue(views(activity.window.decorView).filterIsInstance<Button>()
                .any { it.text.toString() == "更改默认助手" })
            assertNull("status inspection cannot reopen authorization", shadowOf(activity).nextStartedActivity)
            assertNull(shadowOf(activity).lastRequestedPermission)
            VoiceStateServiceShadow.failure = null
            SearchPermissionStateMonitor.announceAssistantChange(app)
            await { "系统语音服务匹配：未匹配" in text() }
            assertFalse("查询失败（状态未知）" in text())
            assertTrue(views(activity.window.decorView).filterIsInstance<Button>()
                .any { it.text.toString() == "重新选择 Search" })
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun selectedButUnmatchedAssistantOpensSettingsAndRecoversAutomaticallyOnReturn() {
        shadowOf(app.getSystemService(RoleManager::class.java)).addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SearchAccessActivity::class.java).setup()
        try {
            val activity = controller.get()
            fun views(view: View): List<View> = buildList {
                add(view)
                if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
            }
            fun text() = views(activity.window.decorView).filterIsInstance<TextView>()
                .joinToString("\n") { it.text.toString() }
            fun button(label: String) = views(activity.window.decorView).filterIsInstance<Button>()
                .firstOrNull { it.text.toString() == label }
            fun await(condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                    if (condition()) return
                    Thread.sleep(8)
                }
                fail("Assistant recovery did not update: ${text()}")
            }
            await { button("重新选择 Search") != null }
            assertTrue("助手已选择，系统服务尚未切换" in text())
            assertTrue("读取资格尚未生效" in text())
            assertTrue("先选择“无”或原来的助手" in text())
            assertTrue("再选择“OmniFlow Search”" in text())
            assertNull(shadowOf(activity).nextStartedActivity)
            val oldAssistant = Settings.Secure.getString(app.contentResolver, "assistant")
            val oldVoice = Settings.Secure.getString(app.contentResolver, "voice_interaction_service")
            assertTrue(requireNotNull(button("重新选择 Search")).performClick())
            val target = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, target.action)
            assertNull("one explicit settings launch, no extra role request", shadowOf(activity).nextStartedActivity)
            assertEquals(oldAssistant, Settings.Secure.getString(app.contentResolver, "assistant"))
            assertEquals(oldVoice, Settings.Secure.getString(app.contentResolver, "voice_interaction_service"))
            controller.pause()
            VoiceStateServiceShadow.result = true
            shadowOf(app.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps)
                .setHasShortcutHostPermission(true)
            controller.resume()
            await { button("更改默认助手") != null && "快捷方式读取已可用" in text() }
            assertTrue("系统语音服务匹配：已匹配" in text())
            assertNull(button("重新选择 Search"))
            assertFalse("读取资格尚未生效" in text())
            assertNull("returning must only reread status", shadowOf(activity).nextStartedActivity)
            assertNull(shadowOf(activity).lastRequestedPermission)
        } finally { controller.pause().stop().destroy() }
    }
}

@Implements(VoiceInteractionService::class)
class VoiceStateServiceShadow {
    companion object {
        @Volatile var result = false
        @Volatile var failure: RuntimeException? = null
        @Volatile var requested: ComponentName? = null

        @JvmStatic @Implementation fun isActiveService(context: Context, service: ComponentName): Boolean {
            requested = service
            failure?.let { throw it }
            return result
        }

        @JvmStatic @Resetter fun resetFixture() { result = false; failure = null; requested = null }
    }
}
