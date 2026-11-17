package dev.omniflow.omniflow

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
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
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Only the clipboard platform boundary is controlled. Real Activity, ICU, worker, selection and Intent flow. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-mdpi", shadows = [TextSelectionClipboardShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchTextSelectionFlowTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun reset() { TextSelectionClipboardShadow.clip = ClipData.newPlainText("fixture", "剪贴板测试文本"); TextSelectionClipboardShadow.reads = 0 }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun button(activity: Activity, text: String) = views(activity.window.decorView).filterIsInstance<Button>().first { it.text.toString() == text }
    private fun input(activity: Activity) = views(activity.window.decorView).filterIsInstance<EditText>().single()
    private fun blocks(activity: Activity) = views(activity.window.decorView).filterIsInstance<CheckBox>().filter { it.tag is Int }
    private fun output(activity: Activity) = views(activity.window.decorView).filterIsInstance<TextView>()
        .single { it.contentDescription == "组合文本预览" }.text.toString()
    private fun await(note: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < until) {
            // Advance the explicit edit debounce on PAUSED looper; no wall-clock performance assertion.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Timed out: $note")
    }
    private fun ready(activity: SearchTextSelectionActivity) = await("segmentation") {
        ReflectionHelpers.getField<List<*>?>(activity, "blocks") != null
    }

    @Test fun openingDoesNotReadClipboardAndExplicitButtonReadsOnlyPlainText() {
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java,
            SearchTextSelectionActivity.intent(app)).setup()
        try {
            val activity = controller.get(); ready(activity)
            assertEquals(0, TextSelectionClipboardShadow.reads)
            assertEquals("", input(activity).text.toString())
            assertFalse(button(activity, "填入搜索").isEnabled)
            button(activity, "读取剪贴板").performClick()
            ready(activity)
            assertEquals(1, TextSelectionClipboardShadow.reads)
            assertEquals("剪贴板测试文本", input(activity).text.toString())
            TextSelectionClipboardShadow.clip = ClipData("URI fixture", arrayOf("image/png"), ClipData.Item(Uri.parse("content://test/private")))
            button(activity, "读取剪贴板").performClick()
            assertEquals("剪贴板测试文本", input(activity).text.toString())
            assertTrue(views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString().contains("没有可读取的文本") })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun prefillingUsesOpaqueTokenAndSelectionCopiesAndSendsInOriginalOrder() {
        val launch = SearchTextSelectionActivity.intent(app, "北京大学 alpha beta")
        assertNull(launch.getCharSequenceExtra(Intent.EXTRA_TEXT))
        assertFalse(launch.toUri(0).contains("北京大学"))
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java, launch).setup()
        try {
            val activity = controller.get(); ready(activity)
            assertEquals(0, TextSelectionClipboardShadow.reads)
            assertNull(activity.intent.extras)
            val selectable = blocks(activity)
            selectable.last().isChecked = true
            selectable.first().isChecked = true
            val chosen = output(activity)
            assertTrue(chosen.startsWith(selectable.first().text.toString()))
            assertTrue(chosen.endsWith("beta"))
            button(activity, "复制组合").performClick()
            assertEquals(chosen, TextSelectionClipboardShadow.clip?.getItemAt(0)?.text.toString())
            button(activity, "填入搜索").performClick()
            val sent = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(SearchMainActivity::class.java.name, sent.component?.className)
            assertEquals(Intent.ACTION_SEND, sent.action); assertEquals("text/plain", sent.type)
            assertEquals(chosen, sent.getStringExtra(Intent.EXTRA_TEXT))
            assertNull(sent.data)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun characterModeMergeAndRotationKeepOnlyTheInMemoryDraft() {
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java,
            SearchTextSelectionActivity.intent(app, "北京大学 👩🏽‍💻")).setup()
        try {
            var activity = controller.get(); ready(activity)
            views(activity.window.decorView).filterIsInstance<CheckBox>().first { it.tag == null }.isChecked = true
            ready(activity)
            blocks(activity).take(4).forEach { it.isChecked = true }
            button(activity, "合并选中词块").performClick()
            assertEquals("北京大学", output(activity))
            assertEquals("👩🏽‍💻", blocks(activity).last().text.toString())
            val state = Bundle(); controller.saveInstanceState(state)
            assertFalse(state.toString().contains("北京大学"))
            controller.recreate(); activity = controller.get(); ready(activity)
            assertEquals("北京大学 👩🏽‍💻", input(activity).text.toString())
            assertEquals("北京大学", output(activity))
            assertEquals("北京大学", blocks(activity).first().text.toString())
            assertEquals(0, TextSelectionClipboardShadow.reads)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun editAndPauseRevokeOldSelectionAndResumeOnlyProcessesLatestText() {
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java,
            SearchTextSelectionActivity.intent(app, "old words")).setup()
        try {
            val activity = controller.get(); ready(activity)
            button(activity, "全选").performClick(); assertTrue(button(activity, "填入搜索").isEnabled)
            input(activity).setText("new latest")
            assertFalse(button(activity, "填入搜索").isEnabled)
            assertTrue(blocks(activity).isEmpty())
            controller.pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(button(activity, "填入搜索").isEnabled)
            controller.resume(); ready(activity)
            assertEquals(listOf("new", "latest"), blocks(activity).map { it.text.toString() })
            assertFalse(button(activity, "填入搜索").isEnabled)
            button(activity, "反选").performClick(); assertEquals("new latest", output(activity))
            button(activity, "清空选择").performClick(); assertFalse(button(activity, "复制组合").isEnabled)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun oversizedClipboardOrPrefillIsRejectedWithoutReplacingExistingDraft() {
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java,
            SearchTextSelectionActivity.intent(app, "保留")).setup()
        try {
            val activity = controller.get(); ready(activity)
            TextSelectionClipboardShadow.clip = ClipData.newPlainText("fixture", "x".repeat(SearchTextSelectionPolicy.MAX_TEXT + 1))
            button(activity, "读取剪贴板").performClick()
            assertEquals("保留", input(activity).text.toString())
            assertTrue(runCatching { SearchTextSelectionActivity.intent(app, "x".repeat(SearchTextSelectionPolicy.MAX_TEXT + 1)) }.isFailure)
            // Editable replacement models a user paste; setText constructs a new empty destination.
            input(activity).text.replace(0, input(activity).text.length, "x".repeat(SearchTextSelectionPolicy.MAX_TEXT + 1))
            assertEquals("保留", input(activity).text.toString())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun rawExtraTextIsConsumedButProcessRecreationDoesNotReplayItOrReadClipboard() {
        val launch = Intent(app, SearchTextSelectionActivity::class.java).putExtra(Intent.EXTRA_TEXT, "临时原文")
        val controller = Robolectric.buildActivity(SearchTextSelectionActivity::class.java, launch).setup()
        val state = Bundle()
        try {
            val activity = controller.get(); ready(activity)
            assertEquals("临时原文", input(activity).text.toString()); assertNull(activity.intent.extras)
            controller.saveInstanceState(state)
        } finally { controller.pause().stop().destroy() }
        val replacement = Robolectric.buildActivity(SearchTextSelectionActivity::class.java, launch).create(state).start().restoreInstanceState(state).resume().visible()
        try {
            ready(replacement.get())
            assertEquals("", input(replacement.get()).text.toString())
            assertEquals(0, TextSelectionClipboardShadow.reads)
        } finally { replacement.pause().stop().destroy() }
    }
}

@Implements(ClipboardManager::class)
class TextSelectionClipboardShadow {
    companion object { var clip: ClipData? = null; var reads = 0 }
    @Implementation fun getPrimaryClip(): ClipData? { reads++; return clip }
    @Implementation fun setPrimaryClip(value: ClipData) { clip = value }
    @Implementation fun hasPrimaryClip(): Boolean = clip != null
    @Implementation fun getPrimaryClipDescription(): ClipDescription? = clip?.description
}
