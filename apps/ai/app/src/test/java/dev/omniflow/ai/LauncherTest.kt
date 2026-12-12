package dev.omniflow.ai

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Go through the manifest's launcher and real Android views, including worker callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class LauncherTest {
    private val app get() = RuntimeEnvironment.getApplication() as PromptApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val db get() = app.database

    private fun drain() {
        repeat(4) {
            app.io.submit {}.get(20, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Before fun launch() {
        val intent = checkNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
        assertEquals("dev.omniflow.ai", app.packageName)
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        app.deleteDatabase(PromptStore.DATABASE)
        controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        drain()
        assertEquals(Screen.LIBRARY, activity.page)
        assertEquals(Kind.TEMPLATE, activity.currentTab)
    }

    @After fun finish() {
        if (::controller.isInitialized) {
            controller.pause().stop().destroy()
            drain()
        }
    }

    private fun view(tag: String) = checkNotNull(activity.window.decorView.findViewWithTag<View>(tag)) {
        "Missing $tag on " + activity.page
    }
    private fun read(tag: String) = (view(tag) as TextView).text.toString()
    private fun set(tag: String, text: String) = (view(tag) as EditText).setText(text)
    /** performClick() alone can succeed below an oversized header or outside the viewport. */
    private fun measureChrome() {
        val host = activity.findViewById<ViewGroup>(android.R.id.content)
        val width = activity.resources.configuration.screenWidthDp
        val height = activity.resources.configuration.screenHeightDp - 72
        fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        host.measure(exact(width), exact(height))
        host.layout(0, 0, width, height)
        val area = Rect(0, 0, width, height)
        val screen = activity.page
        assertTrue("Header on $screen", activity.header.height in 48..115)
        assertTrue("Scroll area on $screen", activity.scroller.height > height / 3)
        assertTrue("Footer on $screen", activity.footer.height >= 48)
        for (i in 0 until activity.footer.childCount) {
            val target = activity.footer.getChildAt(i)
            val frame = Rect(0, 0, target.width, target.height)
            host.offsetDescendantRectToMyCoords(target, frame)
            assertTrue("Clipped " + target.tag + " on $screen at $frame within $area",
                frame.width() >= 48 && frame.height() >= 48 && area.contains(frame))
        }
    }

    private fun click(tag: String) {
        measureChrome()
        val target = view(tag)
        assertTrue(tag, target.isShown && target.isEnabled)
        assertTrue(tag, target.performClick())
        drain()
    }
    private fun dialog() = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
    private fun answer(positive: Boolean) {
        val button = if (positive) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE
        assertTrue(dialog().getButton(button).performClick())
        drain()
    }

    @Test fun presetMissingValueRotationAutosaveAndExplicitSnapshot() {
        click("preset_0")
        click("use_template")
        click("preview")
        assertEquals(Screen.DRAFT, activity.page)
        assertTrue(read("notice").contains("读者"))
        assertEquals(0L, db.list(Kind.HISTORY).total)
        set("var_读者", "设计团队")
        set("var_材料", "保留 {{读者}} 与 $5 🌿")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        drain()
        assertEquals("已自动保存到本机", read("save_state"))
        assertEquals(1L, db.list(Kind.DRAFT).total)
        set("var_读者", "产品团队")
        controller.recreate()
        drain()
        assertEquals("产品团队", read("var_读者"))
        click("preview")
        val output = read("output")
        assertTrue(output.startsWith("请为产品团队"))
        assertTrue(output.endsWith("保留 {{读者}} 与 $5 🌿"))
        assertEquals(0L, db.list(Kind.HISTORY).total)
        click("archive")
        assertEquals(Screen.HISTORY, activity.page)
        assertEquals(output, read("output"))
        val id = db.list(Kind.HISTORY).items.single().id
        click("trace")
        assertTrue(read("source_pattern").contains("{{材料}}"))
        click("reuse")
        set("var_材料", "新任务")
        click("save_draft")
        assertEquals(2L, db.list(Kind.DRAFT).total)
        click("tab_HISTORY")
        click("entry_$id")
        assertEquals(output, read("output"))
        click("delete_history")
        answer(false)
        assertEquals(1L, db.list(Kind.HISTORY).total)
        click("delete_history")
        answer(true)
        assertEquals(0L, db.list(Kind.HISTORY).total)
        assertEquals(2L, db.list(Kind.DRAFT).total)
    }

    @Config(sdk = [33], qualifiers = "w390dp-h844dp-mdpi")
    @Test fun createEditCustomTemplateAndReopenItsIndependentDraft() {
        click("new_template")
        set("name", "演示模板")
        set("body", "写给{{对象")
        click("save_template")
        assertEquals(0L, db.list(Kind.TEMPLATE).total)
        assertTrue(read("notice").contains("缺少"))
        set("body", "写给{{对象}}，欢迎{{对象}}！")
        click("save_template")
        assertEquals(Screen.TEMPLATE, activity.page)
        val template = db.list(Kind.TEMPLATE).items.single().id
        click("use_template")
        set("var_对象", "同学")
        click("save_draft")
        val draft = db.list(Kind.DRAFT).items.single().id
        click("tab_TEMPLATE")
        click("entry_$template")
        click("edit_template")
        set("body", "改版后的正文")
        click("save_template")
        assertEquals(2L, db.get(template).revision)
        click("back")
        click("tab_DRAFT")
        click("entry_$draft")
        assertEquals("同学", read("var_对象"))
        click("preview")
        assertEquals("写给同学，欢迎同学！", read("output"))
        click("return_edit")
        click("toggle_body")
        set("body", "改为固定内容")
        click("drop_unused")
        answer(true)
        click("save_draft")
        assertEquals(emptyMap<String, String>(), db.get(draft).inputs)
        assertEquals(0L, db.list(Kind.HISTORY).total)
    }

    @Test fun resultPickerCancelThenWriteExactPreviewWithoutCreatingHistory() {
        click("tab_DRAFT")
        click("new_draft")
        set("name", "本机文件")
        set("body", "第一行\n第二行🌿")
        click("preview")
        click("export_preview")
        val first = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, first.intent.action)
        assertEquals("text/plain", first.intent.type)
        assertFalse(first.intent.toUri(0).contains("第一行"))
        shadowOf(activity).receiveResult(first.intent, Activity.RESULT_CANCELED, Intent())
        drain()
        assertTrue(read("notice").contains("已取消"))
        assertEquals("第一行\n第二行🌿", read("output"))
        val uri = Uri.parse("content://test.local/documents/preview")
        val bytes = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, bytes)
        click("export_preview")
        val next = shadowOf(activity).nextStartedActivityForResult
        shadowOf(activity).receiveResult(next.intent, Activity.RESULT_OK, Intent().setData(uri))
        drain()
        assertTrue(read("notice").contains("导出完成"))
        assertEquals(read("output"), bytes.toString("UTF-8"))
        assertEquals(0L, db.list(Kind.HISTORY).total)
    }

    @Test fun insertFieldAndCancelUnsavedTemplateOnlyAfterConfirmation() {
        click("new_template")
        set("name", "不保留")
        click("add_variable")
        val field = dialog().window!!.decorView.findViewWithTag<EditText>("variable_name")
        field.setText("话题")
        answer(true)
        assertEquals("{{话题}}", read("body"))
        click("cancel_edit")
        answer(false)
        assertEquals(Screen.TEMPLATE_EDIT, activity.page)
        assertEquals("{{话题}}", read("body"))
        click("back")
        answer(true)
        assertEquals(Screen.LIBRARY, activity.page)
        assertEquals(0L, db.list(Kind.TEMPLATE).total)
    }
}
