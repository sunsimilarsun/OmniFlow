package dev.omniflow.notes

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.content.DialogInterface
import java.io.ByteArrayInputStream
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.util.concurrent.TimeUnit

/** All actions go through the launcher Activity. Real private files, no store doubles. */
abstract class LauncherHarness {
    protected lateinit var session: ActivityController<NotesActivity>
    protected val activity: NotesActivity get() = session.get()
    protected val root: View get() = activity.window.decorView
    protected val documents: File get() = File(activity.noBackupFilesDir,"Notes")

    protected fun launch(saved: Bundle? = null) {
        session = Robolectric.buildActivity(NotesActivity::class.java)
        if (saved == null) session.setup() else session.setup(saved)
        settle()
    }
    protected fun settle() {
        val end = System.nanoTime()+TimeUnit.SECONDS.toNanos(30)
        val main = shadowOf(Looper.getMainLooper())
        do {
            main.idle()
            if (!activity.book.busy) {
                main.idle()
                if (!activity.book.busy) return
            }
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        fail("Launcher still busy: " + activity.book.page)
    }
    protected fun node(name: String): View = root.findViewWithTag<View>(name)
        ?: error("Missing $name on " + activity.book.page + ", " + activity.book.warning)
    protected fun absent(name: String) { assertNull(name,root.findViewWithTag<View>(name)) }
    protected fun text(name: String) = (node(name) as TextView).text.toString()
    protected fun input(name: String, value: String) {
        val field = node(name) as EditText
        field.setText(value)
        field.setSelection(field.length())
    }
    protected fun tap(name: String) {
        val view = node(name)
        assertTrue("Expected visible: $name",view.isShown && view.isEnabled)
        assertTrue("Expected clickable: $name",view.performClick())
        settle()
    }
    protected fun respond(positive: Boolean) {
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        val choice = if (positive) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE
        dialog.getButton(choice).performClick()
        settle()
    }
    protected fun write(title: String, body: String, tags: String = "") {
        tap("new")
        input("editor.title",title)
        input("editor.body",body)
        input("editor.tags",tags)
        tap("save")
        assertEquals(title,text("reader.title"))
    }
    protected fun restart(saved: Bundle? = null) {
        session.pause()
        if (saved != null) session.saveInstanceState(saved)
        session.stop().destroy()
        launch(saved)
    }
    protected fun fixture(name: String = "browser-sample.json"): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/$name")).use { it.readBytes() }

    protected fun openPicker(): Intent {
        tap("import")
        val launched = requireNotNull(shadowOf(activity).nextStartedActivityForResult)
        return launched.intent.also { intent ->
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,intent.action)
            assertEquals("application/json",intent.type)
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false))
            assertFalse(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,true))
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
            assertNull(intent.data)
        }
    }
    protected fun selectBytes(bytes: ByteArray) {
        val pick = openPicker()
        val uri = Uri.parse("content://dev.omniflow.synthetic.fixture/document/selected.json")
        var closed = false
        var opened = 0
        var wasMain = false
        shadowOf(activity.contentResolver).registerInputStreamSupplier(uri) {
            opened++
            wasMain = Looper.myLooper() == Looper.getMainLooper()
            object : ByteArrayInputStream(bytes) {
                override fun close() { closed = true; super.close() }
            }
        }
        assertEquals(0,opened)
        shadowOf(activity).receiveResult(pick,Activity.RESULT_OK,Intent().setData(uri))
        settle()
        assertEquals(1,opened)
        assertTrue("The selected file must be closed after parsing",closed)
        assertFalse("The content provider must not block the main thread",wasMain)
        assertTrue(activity.contentResolver.persistedUriPermissions.isEmpty())
    }

    @After fun stopHarness() {
        if (this::session.isInitialized && !activity.isDestroyed) session.pause().stop().destroy()
    }
}
