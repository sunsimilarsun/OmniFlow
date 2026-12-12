package dev.omniflow.actions

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Walk the launcher and the actual Android views, including native dialog buttons. */
@RunWith(RobolectricTestRunner::class)
abstract class LauncherJourneys {
    protected lateinit var context: Context
    protected lateinit var controller: ActivityController<MainActivity>
    protected val app get() = controller.get()
    protected val dialog: Dialog get() = app.popup!!.also { assertTrue(it.isShowing) }
    protected val body get() = app.findViewById<ViewGroup>(R.id.root)

    @Before fun before() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(LocalBook.FILE)
        launch()
    }
    @After fun after() {
        controller.pause().stop().destroy()
        context.deleteDatabase(LocalBook.FILE)
    }

    protected fun launch(intent: Intent? = null) {
        val launcher = intent ?: context.packageManager.getLaunchIntentForPackage(context.packageName)!!
        controller=Robolectric.buildActivity(MainActivity::class.java,launcher).setup()
        ShadowLooper.idleMainLooper()
    }
    protected fun restart(intent: Intent? = null) {
        controller.pause().stop().destroy()
        launch(intent)
    }
    protected fun click(node: View) {
        assertTrue("disabled: ${node.contentDescription}",node.isEnabled)
        assertTrue(node.performClick())
        ShadowLooper.idleMainLooper()
    }
    protected fun hit(id: Int) = click(app.findViewById(id))
    protected fun ok(id: Int = R.id.dialog_ok) = click(dialog.findViewById(id))
    protected fun menu(tag: String) = click(dialog.findViewById<ViewGroup>(R.id.dialog_body).findViewWithTag(tag))
    protected fun page(tag: String) = click(body.findViewWithTag(tag))
    protected fun text(id: Int) = app.findViewById<TextView>(id).text.toString()
    protected fun type(value: String) = app.findViewById<EditText>(R.id.text_input).setText(value)
    protected fun value(value: String) = dialog.findViewById<EditText>(R.id.dialog_field).setText(value)
    protected fun started(): Intent? = shadowOf(app).nextStartedActivity

    @Test
    fun realLauncherApplyAndUndoOnSupportedApis() {
        val launcher=context.packageManager.getLaunchIntentForPackage(context.packageName)!!
        assertTrue(launcher.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(Intent.ACTION_MAIN,launcher.action)
        assertEquals(MainActivity::class.java.name,launcher.component!!.className)
        assertEquals("dev.omniflow.actions",context.packageName)
        assertFalse(app.findViewById<Button>(R.id.preview).isEnabled)
        assertTrue(app.book.history().isEmpty())
        val raw="  白鹭  \n  \n白鹭\n  水面"
        type(raw)
        hit(R.id.preview)
        assertEquals("白鹭\n水面",text(R.id.output))
        hit(R.id.compare)
        assertEquals(raw,text(R.id.preview_original))
        assertEquals(View.VISIBLE,app.findViewById<View>(R.id.preview_original).visibility)
        assertTrue(app.book.history().isEmpty())
        hit(R.id.back_edit)
        assertEquals(raw,text(R.id.text_input))
        hit(R.id.preview)
        hit(R.id.apply)
        assertEquals("白鹭\n水面",text(R.id.text_input))
        assertEquals(RecordType.REPLACED,app.book.history().single().kind)
        hit(R.id.undo)
        assertEquals(raw,text(R.id.text_input))
        hit(R.id.redo)
        assertEquals("白鹭\n水面",text(R.id.text_input))
        assertNull(started())
    }

    @Test
    fun backDismissesConsentThenLeavesReviewWithoutApplyingOrSending() {
        val dispatcher = app.onBackPressedDispatcher
        assertFalse(dispatcher.hasEnabledCallbacks())
        val raw = "   白鹭  "
        type(raw)
        hit(R.id.preview)
        assertTrue(dispatcher.hasEnabledCallbacks())
        hit(R.id.share)
        val stale = dialog.findViewById<View>(R.id.share_confirm)
        dispatcher.onBackPressed()
        ShadowLooper.idleMainLooper()
        assertNull(app.popup)
        assertEquals("白鹭",text(R.id.output))
        stale.performClick()
        assertTrue(dispatcher.hasEnabledCallbacks())
        dispatcher.onBackPressed()
        ShadowLooper.idleMainLooper()
        assertFalse(dispatcher.hasEnabledCallbacks())
        assertNull(app.workspace.review)
        assertEquals(raw,text(R.id.text_input))
        assertFalse(app.isFinishing)
        assertTrue(app.book.history().isEmpty())
        assertNull(started())
    }

}

// Keep the native framework for at most two platform versions in any test worker.
@Config(sdk = [24,29], qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
class LegacyLauncherTest : LauncherJourneys()

@Config(sdk = [33], qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
class Android13LauncherTest : LauncherJourneys()

@Config(sdk = [35,36], qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
class LauncherTest : LauncherJourneys() {
    @Test fun exampleDoesNotPretendAnExternalActionHasCompleted() {
        hit(R.id.sample)
        assertEquals(Presets.SAMPLE,text(R.id.text_input))
        hit(R.id.preview)
        assertTrue(text(R.id.result_title).contains("示例"))
        assertTrue(app.book.history().isEmpty())
        hit(R.id.apply)
        assertTrue(text(R.id.notice).contains("示例文字"))
        assertFalse(text(R.id.notice).contains("执行成功"))
        assertEquals(RecordType.SAMPLE,app.book.history().single().kind)
        assertNull(started())
        hit(R.id.undo)
        assertEquals(Presets.SAMPLE,text(R.id.text_input))
        hit(R.id.clear_input)
        assertEquals("",text(R.id.text_input))
        hit(R.id.undo)
        assertEquals(Presets.SAMPLE,text(R.id.text_input))
    }

    @Test fun failedExtractionKeepsTextAndDisabledStepsCannotRun() {
        type("  没有网址  ")
        hit(R.id.open_library)
        menu("preset-1")
        hit(R.id.preview)
        assertTrue(text(R.id.notice).contains("没有可用结果"))
        assertEquals("  没有网址  ",text(R.id.text_input))
        assertTrue(app.book.history().isEmpty())
        page("enable-0")
        page("enable-1")
        assertFalse(app.findViewById<View>(R.id.preview).isEnabled)
        page("enable-0")
        type("详情：https://example.org/news；https://example.org/news。")
        hit(R.id.preview)
        assertEquals("https://example.org/news\nhttps://example.org/news",text(R.id.output))
        hit(R.id.back_edit)
        page("enable-1")
        hit(R.id.preview)
        assertEquals("https://example.org/news",text(R.id.output))
    }

    @Test fun composeReorderDisableRemoveUndoAndEditKeyword() {
        val raw="  todo：拍照\n  备忘\n  TODO：拍照"
        type(raw)
        hit(R.id.open_library)
        menu("new-flow")
        assertFalse(app.findViewById<Button>(R.id.preview).isEnabled)
        hit(R.id.add_step)
        menu("add-keep")
        value("  ")
        ok()
        assertEquals(View.VISIBLE,dialog.findViewById<View>(R.id.status_line).visibility)
        value("todo")
        ok()
        hit(R.id.add_step)
        menu("add-trim")
        page("more-1")
        menu("move-up")
        assertEquals(Operation.TRIM,app.workspace.editor.steps.first().operation)
        page("step-1")
        menu("move-up")
        page("more-0")
        menu("move-down")
        page("enable-0")
        assertFalse(body.findViewWithTag<CheckBox>("enable-0").isChecked)
        hit(R.id.undo)
        assertTrue(body.findViewWithTag<CheckBox>("enable-0").isChecked)
        hit(R.id.preview)
        assertEquals("todo：拍照\nTODO：拍照",text(R.id.output))
        hit(R.id.back_edit)
        page("step-1")
        menu("edit-keyword")
        value("备忘")
        ok()
        hit(R.id.preview)
        assertEquals("备忘",text(R.id.output))
        hit(R.id.back_edit)
        page("more-1")
        menu("remove-step")
        assertEquals(1,app.workspace.editor.steps.size)
        hit(R.id.undo)
        assertEquals(2,app.workspace.editor.steps.size)
        assertEquals(raw,text(R.id.text_input))
        assertNull(started())
    }

    @Test fun namedWorkflowsSurviveRelaunchButRawTextDoesNot() {
        type("不要保存的原文")
        hit(R.id.save_flow)
        value("研究记录")
        ok()
        val first=app.book.list().single()
        assertEquals("研究记录",first.preset.name)
        page("more-1")
        menu("remove-step")
        hit(R.id.save_flow)
        ok()
        assertEquals(2,app.book.list().single().preset.steps.size)
        restart()
        assertEquals("",text(R.id.text_input))
        type("另一段文字")
        hit(R.id.open_library)
        menu("custom-${first.id}")
        assertEquals("另一段文字",text(R.id.text_input))
        assertEquals(2,app.workspace.editor.steps.size)
        hit(R.id.open_library)
        menu("edit-custom-${first.id}")
        menu("copy-flow")
        value("观察备份")
        ok()
        assertEquals(2,app.book.list().size)
        menu("edit-custom-${first.id}")
        menu("rename-flow")
        value("新名称")
        ok()
        assertEquals("新名称",app.book.lookup(first.id)?.preset?.name)
        menu("edit-custom-${first.id}")
        menu("delete-flow")
        ok(R.id.dialog_cancel)
        assertEquals(2,app.book.list().size)
        hit(R.id.open_library)
        menu("edit-custom-${first.id}")
        menu("delete-flow")
        ok()
        assertEquals(1,app.book.list().size)
        hit(R.id.open_library)
        ok(R.id.restore_flow)
        assertEquals(2,app.book.list().size)
        assertTrue(app.book.history().isEmpty())
    }

    @Test fun selectedTextOnlySeedsTheEditorAndInertIntentsNeverRun() {
        val seed=Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "  input  ")
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY,false)
        restart(seed)
        assertEquals("  input  ",text(R.id.text_input))
        assertNull(app.workspace.review)
        assertTrue(app.book.history().isEmpty())
        assertNull(started())
        restart(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"ignored"))
        assertEquals("",text(R.id.text_input))
        restart(Intent(Intent.ACTION_PROCESS_TEXT).setDataAndType(Uri.parse("content://synthetic/test"),"text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT,"ignored"))
        assertEquals("",text(R.id.text_input))
        assertEquals(View.VISIBLE,app.findViewById<View>(R.id.notice).visibility)
        restart(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT,"x".repeat(16001)))
        assertEquals("",text(R.id.text_input))
        assertTrue(text(R.id.notice).contains("过长"))
        assertNull(started())
    }

    @Test fun rotationRetainsReviewButCancelsOutgoingApproval() {
        type("  准备  ")
        hit(R.id.preview)
        hit(R.id.share)
        assertTrue(dialog.isShowing)
        controller.recreate()
        ShadowLooper.idleMainLooper()
        assertNull(app.popup)
        assertEquals("准备",text(R.id.output))
        assertTrue(app.book.history().isEmpty())
        assertNull(started())
        hit(R.id.apply)
        controller.recreate()
        hit(R.id.undo)
        assertEquals("  准备  ",text(R.id.text_input))
    }

    @Test fun backgroundingDiscardsConsentAndRequiresANewConfirmation() {
        type("  不自动分享  ")
        hit(R.id.preview)
        hit(R.id.share)
        val stale = dialog.findViewById<View>(R.id.share_confirm)
        controller.pause()
        ShadowLooper.idleMainLooper()
        controller.resume()
        ShadowLooper.idleMainLooper()
        assertNull(app.popup)
        stale.performClick()
        assertNull(started())
        assertTrue(app.book.history().isEmpty())
        assertEquals("不自动分享",text(R.id.output))
        hit(R.id.share)
        assertNotSame(stale, dialog.findViewById<View>(R.id.share_confirm))
        ok(R.id.dialog_cancel)
        assertNull(started())
        assertTrue(app.book.history().isEmpty())
    }

    @Test fun shareWithNoRecipientNeverStartsAnything() {
        type("  文字  ")
        hit(R.id.preview)
        hit(R.id.share)
        assertNull(started())
        ok(R.id.share_confirm)
        assertNull(started())
        assertEquals(RecordType.NO_TARGET,app.book.history().single().kind)
        assertEquals("文字",text(R.id.output))
        hit(R.id.back_edit)
        assertEquals("  文字  ",text(R.id.text_input))
    }

    @Suppress("DEPRECATION")
    @Test fun consentChoosesOneSystemTargetWithExactPlainOutputAndNoOtherData() {
        val send=Intent(Intent.ACTION_SEND).setType("text/plain")
        val info=ResolveInfo().apply {
            isDefault=true
            activityInfo=ActivityInfo().apply {
                name="synthetic.share.TextReceiver"
                packageName="synthetic.share"
                applicationInfo=ApplicationInfo().apply { packageName="synthetic.share" }
                exported=true
            }
        }
        shadowOf(app.packageManager).addResolveInfoForIntent(send,info)
        type("  A  \n\nA\n  B  ")
        hit(R.id.preview)
        assertNull(started())
        hit(R.id.share)
        assertNull(started())
        ok(R.id.dialog_cancel)
        assertTrue(app.book.history().isEmpty())
        assertNull(started())
        hit(R.id.share)
        val button=dialog.findViewById<View>(R.id.share_confirm)
        click(button)
        val chooser=started()!!
        assertEquals(Intent.ACTION_CHOOSER,chooser.action)
        val inner=chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND,inner.action)
        assertEquals("text/plain",inner.type)
        assertEquals("A\nB",inner.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT),inner.extras!!.keySet())
        assertNull(inner.component)
        assertNull(inner.getPackage())
        assertNull(inner.data)
        assertEquals(0,inner.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        assertTrue(text(R.id.notice).contains("发送情况未知"))
        assertEquals(RecordType.CHOOSER,app.book.history().single().kind)
        button.performClick()
        assertNull(started())
        assertEquals(1,app.book.history().size)
        assertEquals("A\nB",text(R.id.output))
        hit(R.id.back_edit)
        assertEquals("  A  \n\nA\n  B  ",text(R.id.text_input))
    }

    @Test fun unchangedAndOversizedTextStaySafe() {
        type("x".repeat(TextFlow.MAX_TEXT + 1))
        assertFalse(app.findViewById<Button>(R.id.preview).isEnabled)
        assertEquals(TextFlow.MAX_TEXT+1,text(R.id.text_input).length)
        type("文字")
        hit(R.id.preview)
        assertFalse(app.findViewById<Button>(R.id.apply).isEnabled)
        assertTrue(app.book.history().isEmpty())
    }

    @Test fun noPermissionsOrExecutableBackgroundComponents() {
        @Suppress("DEPRECATION")
        val info=app.packageManager.getPackageInfo(app.packageName,PackageManager.GET_PERMISSIONS or
            PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or PackageManager.GET_SERVICES)
        assertTrue(info.requestedPermissions.isNullOrEmpty())
        assertTrue(info.receivers.isNullOrEmpty())
        assertTrue(info.providers.isNullOrEmpty())
        assertTrue(info.services.isNullOrEmpty())
    }

    @Test fun clearHistoryNeedsConfirmationAndNeverDeletesTemplates() {
        type(" A ")
        hit(R.id.save_flow)
        value("流程")
        ok()
        hit(R.id.preview)
        hit(R.id.apply)
        hit(R.id.top_history)
        ok(R.id.log_clear)
        ok(R.id.dialog_cancel)
        assertEquals(1,app.book.history().size)
        hit(R.id.top_history)
        ok(R.id.log_clear)
        ok()
        assertTrue(app.book.history().isEmpty())
        assertEquals("流程",app.book.list().single().preset.name)
        assertEquals("A",text(R.id.text_input))
    }
}
