package dev.omniflow.omniflow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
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
    companion object {
        var root: AccessibilityNodeInfo? = null
        var subscribed: List<String> = emptyList()
        var events: Int = 0
    }
    @Implementation fun setServiceInfo(info: AccessibilityServiceInfo) {
        subscribed = info.packageNames.toList()
        events = info.eventTypes
    }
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
        for (target in listOf(qq, wx)) {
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

    @Test fun genericSearchRequiresUniqueSearchSemanticsAndSkipsChatAndPasswordEditors() {
        val target = MessagingSearchTarget("org.example.notes", "org.example.notes.Main", "笔记", "", SearchPageFillSpec())
        val request = MessagingSearchFill(target, query, 0)
        request.windowChanged(target.pkg, target.page, id)
        fun field() = MessagingTestWindow.control(target, id, true).apply {
            shadowOf(this).setOnPerformActionListener { _, _ -> true }
        }
        fun page(vararg controls: AccessibilityNodeInfo) = MessagingTestWindow.control(target, id).also {
            controls.forEach(shadowOf(it)::addChild)
        }
        val anonymous = field()
        val chat = field().apply { hintText = "输入消息"; viewIdResourceName = target.pkg + ":id/search_box" }
        val password = field().apply { hintText = "搜索"; inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val foreignId = field().apply { viewIdResourceName = "org.example.other:id/search_box" }
        val decoy = field().apply { viewIdResourceName = target.pkg + ":id/research_notes" }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(page(anonymous, chat, password, foreignId, decoy), own))
        val search = field().apply { hintText = "搜索笔记" }
        val other = field().apply { viewIdResourceName = target.pkg + ":id/search_box" }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(page(other, search), own))
        assertEquals(MessagingSearchFill.Result.FILLED, request.inspect(page(chat, search, anonymous), own))
        assertTrue(shadowOf(chat).performedActions.isEmpty())
        assertTrue(shadowOf(anonymous).performedActions.isEmpty())
    }

    @Test fun singleActivityClicksOnlySavedButtonThenRequiresMatchingMarkerAndBothEditorSelectors() {
        val target = MessagingSearchTarget("org.example.notes", "ui.MainPage", "笔记", "ui.MainPage",
            SearchPageFillSpec(editorId = "editor", editorHint = "请输入", marker = "搜索历史",
                homeClass = "ui.MainPage", buttonId = "open", buttonLabel = "查找"))
        val request = MessagingSearchFill(target, query, 0)
        request.windowChanged(target.pkg, target.page, id)
        val actions = mutableListOf<Int>()
        fun control(editable: Boolean = false) = MessagingTestWindow.control(target, id, editable).apply {
            shadowOf(this).setOnPerformActionListener { action, _ -> actions += action; true }
        }
        fun page(vararg controls: AccessibilityNodeInfo) = control().also { controls.forEach(shadowOf(it)::addChild) }
        val matching = control(true).apply { viewIdResourceName = target.pkg + ":id/editor"; hintText = "请输入" }
        val otherHint = control(true).apply { viewIdResourceName = target.pkg + ":id/editor"; hintText = "标题" }
        val button = control().apply { isClickable = true; contentDescription = "查找"; viewIdResourceName = target.pkg + ":id/open" }
        val wrongButton = control().apply { isClickable = true; contentDescription = "查找"; viewIdResourceName = target.pkg + ":id/close" }
        val marker = control().apply { text = "搜索历史" }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(page(matching, wrongButton), own))
        assertTrue(actions.isEmpty())
        repeat(2) { assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(page(matching, button), own)) }
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), actions)
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(page(marker, otherHint), own))
        assertEquals(MessagingSearchFill.Result.FILLED, request.inspect(page(marker, matching), own))
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK, AccessibilityNodeInfo.ACTION_SET_TEXT), actions)
    }

    @Test fun sharedActivityWithUnmarkedGenericIdWaitsUntilHomeButtonIsGone() {
        val target = MessagingSearchTarget("org.example.notes", "ui.Main", "笔记", "ui.Main",
            SearchPageFillSpec(editorId = "input", homeClass = "ui.Main", buttonId = "open_search"))
        val request = MessagingSearchFill(target, query, 0)
        request.windowChanged(target.pkg, target.page, id)
        val field = MessagingTestWindow.control(target, id, true).apply {
            viewIdResourceName = target.pkg + ":id/input"
            shadowOf(this).setOnPerformActionListener { _, _ -> true }
        }
        val button = MessagingTestWindow.control(target, id).apply {
            viewIdResourceName = target.pkg + ":id/open_search"
            isClickable = true
            shadowOf(this).setOnPerformActionListener { _, _ -> true }
        }
        val home = MessagingTestWindow.control(target, id).apply {
            shadowOf(this).addChild(field)
            shadowOf(this).addChild(button)
        }
        assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(field, own))
        repeat(2) { assertEquals(MessagingSearchFill.Result.WAIT, request.inspect(home, own)) }
        assertTrue(shadowOf(field).performedActions.isEmpty())
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_CLICK), shadowOf(button).performedActions)
        assertEquals(MessagingSearchFill.Result.FILLED, request.inspect(field, own))
    }

    @Test fun captureHasOnePackageAndStopsAtReplacementTimeoutAndInterruption() {
        val service = Robolectric.buildService(MessagingSearchAccessibilityService::class.java).create()
        try {
            MessagingTestWindow.connect(service.get())
            val seen = mutableListOf<String>()
            var ended = 0
            fun start(target: MessagingSearchTarget) {
                assertTrue(MessagingSearchAccessibilityService.startRecording(target.pkg,
                    { event, _ -> seen += event.packageName.toString() }, { ended++ }))
                assertEquals(listOf(target.pkg), MessagingWindowShadow.subscribed)
                assertTrue(MessagingWindowShadow.events and AccessibilityEvent.TYPE_VIEW_CLICKED != 0)
            }
            assertEquals(0, MessagingWindowShadow.events)
            start(qq)
            MessagingTestWindow.event(service.get(), wx, id)
            MessagingTestWindow.event(service.get(), qq, id)
            start(wx)
            assertEquals(1, ended)
            MessagingTestWindow.event(service.get(), qq, id)
            MessagingTestWindow.event(service.get(), wx, id)
            shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS)
            assertEquals(2, ended)
            assertEquals(0, MessagingWindowShadow.events)
            MessagingTestWindow.event(service.get(), wx, id)
            assertEquals(listOf(qq.pkg, wx.pkg), seen)
            start(qq)
            service.get().onInterrupt()
            assertEquals(3, ended)
            assertEquals(0, MessagingWindowShadow.events)
        } finally {
            service.destroy()
        }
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
