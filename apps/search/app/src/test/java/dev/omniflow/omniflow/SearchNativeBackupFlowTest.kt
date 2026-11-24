package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class SearchNativeBackupFlowTest {
    private fun tree(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(tree(root.getChildAt(i)))
    }
    private fun click(page: Activity, text: String) {
        tree(page.window.decorView).filterIsInstance<Button>().single { it.text == text }.performClick()
    }
    private fun awaitText(page: Activity, part: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (tree(page.window.decorView).filterIsInstance<TextView>().any { part in it.text }) return
            Thread.sleep(10)
        }
        fail("Missing UI: $part")
    }
    private fun result(page: Activity, code: Int, uri: Uri) {
        ReflectionHelpers.callInstanceMethod<Unit>(page, "onActivityResult",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, code),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, Activity.RESULT_OK),
            ReflectionHelpers.ClassParameter.from(Intent::class.java, Intent().setData(uri)))
    }
    @Test fun cancellingTheDestinationKeepsTheDraftUntilItIsDiscarded() {
        val controller = Robolectric.buildActivity(SearchBackupActivity::class.java).setup()
        val page = controller.get()
        click(page, "选择分区并导出备份")
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        awaitText(page, "备份包大小")
        val drafts = File(page.cacheDir, "search-backup-drafts")
        val file = drafts.listFiles()!!.single()
        assertTrue(file.length() > 0)
        click(page, "选择位置并保存")
        val request = shadowOf(page).nextStartedActivityForResult.requestCode
        ReflectionHelpers.callInstanceMethod<Unit>(page, "onActivityResult",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, request),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, Activity.RESULT_CANCELED),
            ReflectionHelpers.ClassParameter.from(Intent::class.java, null))
        awaitText(page, "选择位置并保存")
        assertTrue(file.isFile)
        click(page, "取消导出")
        assertFalse(file.exists())
        controller.pause().stop().destroy()
    }
    @Test fun pickerRoundTripDistinguishesOmittedFromEmptyAndOnlyRestoresAfterConfirmation() {
        val controller = Robolectric.buildActivity(SearchBackupActivity::class.java).setup()
        val page = controller.get()
        val settings = CompletableFuture.supplyAsync {
            SearchDisplayOptions.update(page) { it.copy(textScale = 1.3f) }
        }.get(10, TimeUnit.SECONDS)
        click(page, "选择分区并导出备份")
        val choose = ShadowAlertDialog.getLatestAlertDialog()
        choose.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        awaitText(page, "备份包大小")
        click(page, "选择位置并保存")
        val write = shadowOf(page).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, write.intent.action)
        assertEquals("application/zip", write.intent.type)
        val uri = Uri.parse("content://test.documents/search-backup.zip")
        val file = ByteArrayOutputStream()
        shadowOf(page.contentResolver).registerOutputStream(uri, file)
        result(page, write.requestCode, uri)
        awaitText(page, "已保存 Search 备份包")
        assertTrue(file.size() > 0)
        CompletableFuture.supplyAsync { SearchDisplayOptions.update(page) { it.copy(textScale = 1f) } }
            .get(10, TimeUnit.SECONDS)
        click(page, "打开 Search 备份包")
        val read = shadowOf(page).nextStartedActivityForResult
        shadowOf(page.contentResolver).registerInputStream(uri, file.toByteArray().inputStream())
        result(page, read.requestCode, uri)
        awaitText(page, "应用偏好 · 0 项")
        awaitText(page, "本次未导出：搜索历史")
        val heading = tree(page.window.decorView).filterIsInstance<TextView>()
            .single { it.text.startsWith(SearchBackupStore.titles.getValue("display") + " · ") }
        val rows = heading.parent as ViewGroup
        (rows.getChildAt(rows.indexOfChild(heading) + 2) as Button).performClick()
        awaitText(page, "确认导入此分区")
        assertEquals(1f, SearchDisplayOptions.peek().textScale, 0f)
        click(page, "确认导入此分区")
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        awaitText(page, "此分区写入完成")
        assertEquals(settings, SearchDisplayOptions.peek())
        controller.pause().stop().destroy()
    }
}
