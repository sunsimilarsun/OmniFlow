package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import dev.omniflow.browser.R
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real Activity, reader menu, selected text, preview, picker intent/result and writer.
 * Chromium extraction and DocumentsUI / the storage provider are simulated by Robolectric. */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [24, 33, 35], qualifiers = "w360dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class BrowserReaderExportActivityTest {
    private val title = "沿着湖岸，走进松林"
    private val quote = "沿着北岸的小路走，鞋底压过一层松针，脚步声一下子轻了下来。"
    private val prefix = "这个未选中的段落不能出现在导出文件里。\n\n"
    private val suffix = "\n\n这里是另一段没有被选中的正文。"
    private val page = "https://journal.invalid/story-do-not-export?layout=compact#part"
    private val target = Uri.parse("content://fixture.invalid/documents/selection.json")

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()

    private fun reader(
        selection: String = quote,
        heading: String = title,
        verify: ActivityController<BrowserActivity>.(BrowserActivity, TextView) -> Unit
    ) {
        val controller = Robolectric.buildActivity(BrowserActivity::class.java,
            Intent(Intent.ACTION_VIEW, Uri.parse(page))).setup().visible()
        try {
            val activity = controller.get()
            val root = activity.window.decorView
            val chrome = descendants(root).filterIsInstance<BrowserChromePanel>().single()
            val web = descendants(root).filterIsInstance<WebView>().single()
            chrome.openMenu()
            descendants(chrome).filterIsInstance<TextView>().single { it.text.toString() == "阅读模式" }.performClick()
            val payload = JSONObject().put("title", heading).put("text", prefix + selection + suffix)
            shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(JSONObject.quote(payload.toString()))
            val body = descendants(root).filterIsInstance<TextView>().single {
                it.text.toString() == prefix + selection + suffix
            }
            assertTrue(body.isTextSelectable)
            assertNotNull(body.customSelectionActionModeCallback)
            controller.verify(activity, body)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun select(body: TextView, text: String = quote, reverse: Boolean = false) {
        val start = prefix.length
        val end = start + text.length
        Selection.setSelection(body.text as Spannable, if (reverse) end else start, if (reverse) start else end)
        val mode = checkNotNull(body.startActionMode(body.customSelectionActionModeCallback!!))
        assertEquals("导出给 Notes", mode.menu.findItem(R.id.browser_clip_export).title.toString())
        assertTrue(mode.menu.performIdentifierAction(R.id.browser_clip_export, 0))
    }

    private fun choose(activity: BrowserActivity): Intent {
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(BrowserReaderExport.REQUEST, request.requestCode)
        val picker = request.intent
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
        assertTrue(picker.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("application/json", picker.type)
        assertEquals(setOf(Intent.EXTRA_TITLE), picker.extras!!.keySet())
        assertTrue(Regex("omniflow-clip-[0-9a-f]{16}\\.json").matches(picker.getStringExtra(Intent.EXTRA_TITLE)!!))
        assertNull(picker.`package`)
        assertNull(picker.data)
        assertNull(picker.clipData)
        return picker
    }

    private fun expectNotice(activity: BrowserActivity, resource: Int) {
        val expected = activity.getString(resource)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (descendants(activity.window.decorView).filterIsInstance<TextView>().any {
                it.visibility == View.VISIBLE && it.text.toString() == expected
            }) return
            Thread.yield()
        } while (System.nanoTime() < deadline)
        fail("Missing document status $expected")
    }

    @Test fun menuSelectionPreviewAndSystemResultWriteOnlyTheConfirmedRange() = reader { activity, body ->
        select(body, reverse = true)
        val preview = ShadowAlertDialog.getLatestAlertDialog()
        val message = preview.findViewById<TextView>(android.R.id.message).text.toString()
        for (part in listOf(title, quote, "journal.invalid")) assertTrue(message.contains(part))
        for (part in listOf(prefix, suffix, "story-do-not-export", "layout=compact")) assertFalse(message.contains(part))
        assertNull(shadowOf(activity).peekNextStartedActivityForResult())
        val picker = choose(activity)
        val closed = CountDownLatch(1)
        val stream = object : ByteArrayOutputStream() {
            override fun close() { super.close(); closed.countDown() }
        }
        shadowOf(activity.contentResolver).registerOutputStream(target, stream)
        // The native selection can change while the system picker has focus.
        Selection.selectAll(body.text as Spannable)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(target))
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        val expected = BrowserReaderClip.create(title, quote, "journal.invalid")
        assertArrayEquals(expected.json.toByteArray(Charsets.UTF_8), stream.toByteArray())
        // Independent digest for the host-only UI sample. The historic Notes fixture uses 山屿志.
        assertEquals(309, stream.size())
        assertEquals("5786dac4295c3bf8c431fb17c1f8767cdf8db9bf2b1d779a58ce9648d68f6f8f",
            MessageDigest.getInstance("SHA-256").digest(stream.toByteArray()).joinToString("") { "%02x".format(it) })
        assertEquals(expected.fileName, picker.getStringExtra(Intent.EXTRA_TITLE))
        expectNotice(activity, R.string.browser_clip_saved)
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test fun dismissPreviewAndCancelPickerDoNotWriteOrOpenNotes() = reader { activity, body ->
        val stream = ByteArrayOutputStream()
        shadowOf(activity.contentResolver).registerOutputStream(target, stream)
        select(body)
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(activity).peekNextStartedActivityForResult())
        select(body)
        val picker = choose(activity)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_CANCELED, Intent().setData(target))
        assertEquals(0, stream.size())
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test fun emptyWhitespaceAndLongSelectionsNeverLaunchThePicker() {
        val tooLong = "🍂".repeat(4001)
        reader("  " + tooLong) { activity, body ->
            for (bad in listOf("", "  ", "  " + tooLong)) {
                select(body, bad)
                assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
                assertNull(shadowOf(activity).peekNextStartedActivityForResult())
            }
        }
    }

    @Test fun closingTheReaderInvalidatesThePendingPickerResult() = reader { activity, body ->
        select(body)
        val picker = choose(activity)
        val stream = ByteArrayOutputStream()
        shadowOf(activity.contentResolver).registerOutputStream(target, stream)
        descendants(activity.window.decorView).filterIsInstance<TextView>().single {
            it.text.toString() == "返回网页"
        }.performClick()
        assertFalse(body.isAttachedToWindow)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(target))
        expectNotice(activity, R.string.browser_clip_expired)
        assertEquals(0, stream.size())
    }

    @Test fun recreatingTheActivityCannotExportThePreviousSelection() = reader { activity, body ->
        select(body)
        val picker = choose(activity)
        recreate()
        val replacement = get()
        assertNotSame(activity, replacement)
        val stream = ByteArrayOutputStream()
        shadowOf(replacement.contentResolver).registerOutputStream(target, stream)
        shadowOf(replacement).receiveResult(picker, Activity.RESULT_OK, Intent().setData(target))
        expectNotice(replacement, R.string.browser_clip_expired)
        assertEquals(0, stream.size())
        assertNull(shadowOf(replacement).nextStartedActivityForResult)
    }

    @Test fun refusesDirectPathsAndNeverUsesThePageUrlAsTitle() = reader(heading = page) { activity, body ->
        select(body)
        val message = ShadowAlertDialog.getLatestAlertDialog().findViewById<TextView>(android.R.id.message).text
        assertFalse(message.contains("story-do-not-export"))
        assertTrue(message.contains("网页摘录"))
        val picker = choose(activity)
        val unsupported = Uri.fromParts("file", "rejected", null)
        val stream = ByteArrayOutputStream()
        shadowOf(activity.contentResolver).registerOutputStream(unsupported, stream)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(unsupported))
        expectNotice(activity, R.string.browser_clip_invalid_target)
        assertEquals(0, stream.size())
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test fun providerFailureIsReportedAndTheUserCanRetry() = reader { activity, body ->
        val unavailable = object : java.io.OutputStream() {
            override fun write(value: Int) { throw java.io.IOException("synthetic provider failure") }
        }
        shadowOf(activity.contentResolver).registerOutputStream(target, unavailable)
        select(body)
        val picker = choose(activity)
        shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(target))
        expectNotice(activity, R.string.browser_clip_failed)
        assertNull(shadowOf(activity).nextStartedActivityForResult)
        val second = ByteArrayOutputStream()
        shadowOf(activity.contentResolver).registerOutputStream(target, second)
        select(body)
        val retry = choose(activity)
        shadowOf(activity).receiveResult(retry, Activity.RESULT_OK, Intent().setData(target))
        expectNotice(activity, R.string.browser_clip_saved)
        assertEquals(309, second.size())
    }
}
