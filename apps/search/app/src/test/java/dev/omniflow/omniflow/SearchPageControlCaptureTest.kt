package dev.omniflow.omniflow

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchPageControlCaptureTest {
    private val pkg = "com.wandoujia.phoenix2"
    private val page = "com.pp.assistant.activity.PPSearchActivity"
    private val window = 7

    private fun node(editable: Boolean) = AccessibilityNodeInfo.obtain().apply {
        packageName = pkg; isEnabled = true; isVisibleToUser = true; isEditable = editable
        if (editable) addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
        val ownerWindow = AccessibilityWindowInfo.obtain()
        shadowOf(ownerWindow).setId(this@SearchPageControlCaptureTest.window)
        shadowOf(this).setAccessibilityWindowInfo(ownerWindow)
    }

    private fun event(type: Int, pkgName: String = pkg, cls: String = page,
                      win: Int = window, node: AccessibilityNodeInfo? = null) = AccessibilityEvent.obtain(type).apply {
        packageName = pkgName; className = cls
        shadowOf(this).setWindowId(win)
        node?.let { shadowOf(this).setSourceNode(it) }
    }

    @Test fun pointAtEditorRetainsOnlySelectedIdAndHintAcrossDifferentClassNamespace() {
        val recorder = SearchPageControlCapture(pkg, true) { it == page }
        val field = node(true).apply {
            viewIdResourceName = "$pkg:id/search_input"; hintText = "找应用"; text = "机主此前输入的文字"
        }
        val root = node(false)
        val focus = event(AccessibilityEvent.TYPE_VIEW_FOCUSED, node = field)
        recorder.observe(focus, root)
        assertTrue(recorder.choices.isEmpty())
        recorder.observe(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED), root)
        recorder.observe(event(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, node = field), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_FOCUSED, pkgName = "org.other", node = field), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_FOCUSED, win = 4, node = field), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_FOCUSED, node = node(true).apply {
            isPassword = true; hintText = "密码"
        }), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_FOCUSED, node = node(true).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hintText = "口令"
        }), root)
        assertTrue(recorder.choices.isEmpty())
        recorder.observe(focus, root)
        assertEquals(listOf(SearchPageControlCapture.Choice(page, "$pkg:id/search_input", "找应用")), recorder.choices)
    }

    @Test fun homeModeIgnoresFocusAndNeverPreservesPrivateTextOnClickedControl() {
        val recorder = SearchPageControlCapture(pkg, false) { it == page }
        val root = node(false)
        val editable = node(true).apply { text = "机主输入的文字" }
        recorder.observe(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_CLICKED, node = editable), root)
        val button = node(false).apply { viewIdResourceName = "$pkg:id/open"; text = "搜索" }
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_FOCUSED, node = button), root)
        assertTrue(recorder.choices.isEmpty())
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_CLICKED, node = button), root)
        assertEquals(listOf(SearchPageControlCapture.Choice(page, "$pkg:id/open", "搜索")), recorder.choices)
        recorder.observe(event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, cls = "android.app.Dialog", win = window + 1), root)
        recorder.observe(event(AccessibilityEvent.TYPE_VIEW_CLICKED, node = node(false).apply {
            viewIdResourceName = "$pkg:id/second"
        }), root)
        assertEquals(1, recorder.choices.size)
    }
}
