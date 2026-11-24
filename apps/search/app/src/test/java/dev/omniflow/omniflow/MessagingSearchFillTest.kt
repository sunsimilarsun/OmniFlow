package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAccessibilityService
import org.robolectric.util.ReflectionHelpers

@Implements(AccessibilityService::class)
class MessagingWindowShadow : ShadowAccessibilityService() {
    companion object { var root: AccessibilityNodeInfo? = null }
    @Suppress("DEPRECATION")
    @Implementation fun getRootInActiveWindow(): AccessibilityNodeInfo? = root?.let { AccessibilityNodeInfo.obtain(it) }
}

class MessagingLauncherTestActivity : Activity() {
    val launches = mutableListOf<Intent>()
    override fun startActivity(intent: Intent) {
        launches += intent
        if (intent.component?.className == MessagingSearchTarget.WECHAT.page) throw SecurityException("private page")
    }
}

@Suppress("DEPRECATION")
internal object MessagingTestWindow {
    fun control(target: MessagingSearchTarget, id: Int, editor: Boolean = false): AccessibilityNodeInfo =
        AccessibilityNodeInfo.obtain().apply {
            packageName = target.pkg
            className = if (editor) "android.widget.EditText" else "android.view.ViewGroup"
            isVisibleToUser = true
            isEnabled = true
            isEditable = editor
            if (editor) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            val window = AccessibilityWindowInfo.obtain()
            shadowOf(window).setId(id)
            shadowOf(this).setAccessibilityWindowInfo(window)
        }

    fun connect(service: MessagingSearchAccessibilityService) {
        ReflectionHelpers.callInstanceMethod<Unit>(service, "onServiceConnected")
    }

    fun event(service: MessagingSearchAccessibilityService, target: MessagingSearchTarget, id: Int,
              cls: String = target.page, time: Long = SystemClock.uptimeMillis()) {
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        event.eventTime = time
        event.packageName = target.pkg
        event.className = cls
        ReflectionHelpers.setField(event, "mSourceWindowId", id)
        service.onAccessibilityEvent(event)
        shadowOf(Looper.getMainLooper()).idle()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [MessagingWindowShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class MessagingSearchFillTest {
    private val qq = MessagingSearchTarget.QQ
    private val wx = MessagingSearchTarget.WECHAT
    private val query = "周末 & 50% + 🙂"
    private val own = "dev.omniflow.search"
    private val id = 7
    private fun request() = MessagingSearchFill(qq, query, 0)
    private fun editor() = MessagingTestWindow.control(qq, id, true)
    private fun root(vararg children: AccessibilityNodeInfo) = MessagingTestWindow.control(qq, id).also {
        children.forEach(shadowOf(it)::addChild)
    }

    @Test fun restoredRulesCarryTheKeywordOnlyForTheTwoKnownPackageAndPagePairs() {
        for (target in MessagingSearchTarget.entries) {
            val rule = NativeRouteStore.Rule("search", target.label, "", "", "specifiedApp",
                "app_search", target.pkg, target.page, entryType = "search_page")
            val restored = NativeRouteStore.decode(NativeRouteStore.encode(listOf(rule))).single()
            fun resolved(r: NativeRouteStore.Rule) = NativeRouteStore.resolve(query, r, listOf(r), false)
            assertEquals(query, resolved(restored).query)
            assertEquals("", resolved(rule.copy(packageName = "org.example.chat")).query)
            assertEquals("", resolved(rule.copy(targetClass = target.pkg + ".ChatActivity")).query)
            assertNull(rule.copy(actionType = "activity", entryType = "").fillTarget)
        }
    }

    @Test fun onlyTheIdentifiedSearchWindowCanReceiveText() {
        val request = request()
        val writes = mutableListOf<String>()
        val field = editor()
        shadowOf(field).setOnPerformActionListener { action, args ->
            assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action)
            writes += args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
            true
        }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(field, own))
        request.windowChanged(qq.pkg, qq.page, id + 1)
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(field, own))
        request.windowChanged(qq.pkg, qq.page, id)
        assertEquals(MessagingSearchFill.Result.FILLED, request.inspect(field, own))
        assertEquals(listOf(query), writes)
        assertFalse(request.windowChanged(qq.pkg, qq.pkg + ".ChatActivity", id))
        assertEquals(MessagingSearchFill.Result.LEFT, request.inspect(MessagingTestWindow.control(wx, id, true), own))
    }

    @Test fun ambiguousEditorsPasswordsAndForeignChildrenAreSkipped() {
        val request = request()
        request.windowChanged(qq.pkg, qq.page, id)
        val first = editor()
        val second = editor()
        val password = editor().apply { isPassword = true; hintText = "搜索" }
        val message = editor().apply { hintText = "发送消息" }
        val foreign = MessagingTestWindow.control(wx, id, true).apply { hintText = "搜索" }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(root(message), own))
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(root(first, second, password, foreign), own))
        val writes = mutableListOf<Int>()
        second.hintText = "搜索联系人、群聊和聊天记录"
        shadowOf(second).setOnPerformActionListener { action, _ -> writes += action; true }
        assertEquals(MessagingSearchFill.Result.FILLED, request.inspect(root(first, second, password, foreign), own))
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), writes)
        assertTrue(shadowOf(first).performedActions.isEmpty())
        assertTrue(shadowOf(password).performedActions.isEmpty())
        assertTrue(shadowOf(foreign).performedActions.isEmpty())
    }

    @Test fun homeFallbackClicksOnlySearchAndWaitsForTheSearchPageBeforeWriting() {
        val request = request()
        val actions = mutableListOf<Int>()
        fun track(node: AccessibilityNodeInfo) = node.also {
            shadowOf(it).setOnPerformActionListener { action, _ -> actions += action; true }
        }
        val search = track(root().apply { contentDescription = "搜索"; isClickable = true })
        val input = track(editor())
        request.windowChanged(qq.pkg, qq.pkg + ".ChatActivity", id)
        request.inspect(root(input, search), own)
        assertTrue(actions.isEmpty())
        request.windowChanged(qq.pkg, qq.home, id)
        repeat(2) { request.inspect(root(input, search), own) }
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), actions)
        request.windowChanged(qq.pkg, qq.page, id)
        request.inspect(input, own)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK, AccessibilityNodeInfo.ACTION_SET_TEXT), actions)
    }

    @Test fun serviceDiscardsExpiredReplacedAndInterruptedRequests() {
        val service = Robolectric.buildService(MessagingSearchAccessibilityService::class.java).create()
        val host = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val main = shadowOf(Looper.getMainLooper())
        val writes = mutableListOf<String>()
        try {
            MessagingTestWindow.connect(service.get())
            val field = editor()
            shadowOf(field).setOnPerformActionListener { _, args ->
                writes += args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
                true
            }
            MessagingWindowShadow.root = field
            fun open(q: String) = MessagingSearchAccessibilityService.open(host.get(), qq, q)
            fun event() = MessagingTestWindow.event(service.get(), qq, id)
            open("")
            event()
            open("过期")
            main.idleFor(11, TimeUnit.SECONDS)
            event()
            open("取消")
            service.get().onInterrupt()
            event()
            open("旧词")
            main.idleFor(1, TimeUnit.MILLISECONDS)
            open(query)
            MessagingTestWindow.event(service.get(), qq, id, time = SystemClock.uptimeMillis() - 1)
            assertTrue(writes.isEmpty())
            event()
            event()
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(listOf(query), writes)
            open("断开")
            service.get().onUnbind(Intent())
            event()
            assertFalse(MessagingSearchAccessibilityService.isConnected)
            assertEquals(listOf(query), writes)
        } finally {
            MessagingWindowShadow.root = null
            service.destroy()
            host.pause().stop().destroy()
        }
    }

    @Test fun unavailableDirectPageOpensTheSamePublicLauncherAndThenFillsItsSearchPage() {
        val service = Robolectric.buildService(MessagingSearchAccessibilityService::class.java).create()
        val host = Robolectric.buildActivity(MessagingLauncherTestActivity::class.java).setup()
        try {
            MessagingTestWindow.connect(service.get())
            val home = ComponentName(wx.pkg, wx.home)
            val pm = shadowOf(host.get().packageManager)
            pm.addActivityIfNotPresent(home)
            pm.addIntentFilterForActivity(home, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
            val route = NativeRouteStore.Rule("wechat", "微信", "", "", "specifiedApp", "app_search", wx.pkg, wx.page, entryType = "search_page")
            NativeRouteDispatch.execute(host.get(), NativeRouteStore.resolve(query, route, listOf(route), false)) { fail("external target") }
            assertEquals(listOf(ComponentName(wx.pkg, wx.page), home), host.get().launches.map { it.component })
            val actions = mutableListOf<Int>()
            fun track(node: AccessibilityNodeInfo) = node.apply {
                shadowOf(this).setOnPerformActionListener { action, _ -> actions += action; true }
            }
            MessagingWindowShadow.root = track(MessagingTestWindow.control(wx, id).apply { isClickable = true; contentDescription = "搜索" })
            MessagingTestWindow.event(service.get(), wx, id, wx.home)
            MessagingWindowShadow.root = track(MessagingTestWindow.control(wx, id + 1, true))
            MessagingTestWindow.event(service.get(), wx, id + 1)
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK, AccessibilityNodeInfo.ACTION_SET_TEXT), actions)
        } finally {
            MessagingWindowShadow.root = null
            service.destroy()
            host.pause().stop().destroy()
        }
    }
}
