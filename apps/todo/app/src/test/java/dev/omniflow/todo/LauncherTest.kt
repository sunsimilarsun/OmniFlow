package dev.omniflow.todo

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Resolve the launcher declared in the real application manifest. These tests use Android
 * framework views and a Robolectric SQLite file, not a WebView, fixture Activity or fake store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 33, 35], qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LauncherTest {
    private val app: TodoApplication get() = RuntimeEnvironment.getApplication() as TodoApplication
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val list get() = find<ListView>(R.id.tasks)
    private val editor get() = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())

    // SQLiteOpenHelper does not implement AutoCloseable on API 24.
    private fun <T> withStore(block: (TaskStore) -> T): T {
        val database = TaskStore(app)
        return try { block(database) } finally { database.close() }
    }

    private fun launch(allowFailure: Boolean = false) {
        assertEquals("dev.omniflow.todo", app.packageName)
        val entry = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
        assertEquals(Intent.ACTION_MAIN, entry.action)
        assertTrue(entry.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(MainActivity::class.java.name, entry.component?.className)
        controller = Robolectric.buildActivity(MainActivity::class.java, entry).setup()
        settled(allowFailure)
    }

    private fun settled(allowFailure: Boolean = false) {
        val queue = shadowOf(Looper.getMainLooper())
        val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (app.session.state.busy && System.nanoTime() < limit) {
            Thread.sleep(5)
            queue.idle()
        }
        queue.idle()
        assertFalse("Database writer timed out", app.session.state.busy)
        if (!allowFailure) assertNull(app.session.state.failure)
        val decor = activity.window.decorView
        val display = activity.resources.displayMetrics
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(display.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(display.heightPixels, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        queue.idle()
    }

    private fun <V : View> find(id: Int): V = activity.findViewById(id)

    private fun tap(view: View) {
        assertTrue("Control not shown: " + view.id, view.isShown)
        assertTrue("Control not enabled: " + view.id, view.isEnabled)
        assertTrue("Control not clickable: " + view.id, view.isClickable)
        val handled = view.performClick()
        settled()
        // A RadioGroup handles selection without requiring an OnClickListener on each button.
        if (view is RadioButton) assertTrue("Radio choice did not change", view.isChecked)
        else assertTrue("Control has no click handler: " + view.id, handled)
    }

    private fun tap(id: Int) = tap(find<View>(id))

    private fun row(id: Int): View = requireNotNull(list.getChildAt(0)).findViewById(id)

    private fun input(value: String) = editor.findViewById<EditText>(R.id.task_name).setText(value)

    private fun submit() = tap(editor.getButton(AlertDialog.BUTTON_POSITIVE))

    @After
    fun finish() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
    }

    @Test
    fun launchCreateEditFilterCompleteAndUndo() {
        launch()
        assertEquals(0, list.count)
        assertTrue(find<View>(R.id.empty).isShown)
        tap(R.id.create)
        input("   ")
        submit()
        assertTrue(editor.findViewById<View>(R.id.field_error).isShown)
        assertTrue(withStore { it.read() }.tasks.isEmpty())
        input("字".repeat(121))
        submit()
        assertTrue(editor.findViewById<View>(R.id.field_error).isShown)
        assertTrue(withStore { it.read() }.tasks.isEmpty())
        input("  整理本周阅读笔记  ")
        assertFalse(editor.findViewById<View>(R.id.field_error).isShown)
        submit()
        assertEquals(1, list.count)
        assertEquals("整理本周阅读笔记", (row(R.id.task_title) as TextView).text.toString())
        tap(row(R.id.open_task))
        input("准备读书会提纲")
        tap(editor.findViewById<View>(R.id.due_tomorrow))
        submit()
        assertTrue(find<RadioButton>(R.id.filter_all).isChecked)
        assertEquals("准备读书会提纲", (row(R.id.task_title) as TextView).text.toString())
        assertEquals(TaskDay.at(offsetDays = 1), withStore { it.read() }.tasks.single().due)
        tap(R.id.filter_today)
        assertEquals(0, list.count)
        tap(R.id.filter_all)
        tap(row(R.id.complete))
        assertTrue((row(R.id.complete) as CheckBox).isChecked)
        assertTrue(find<View>(R.id.undo_bar).isShown)
        tap(R.id.undo)
        assertFalse((row(R.id.complete) as CheckBox).isChecked)
        assertFalse(find<View>(R.id.undo_bar).isShown)
        assertFalse(withStore { it.read() }.tasks.single().done)
    }

    @Test
    fun undatedKeyboardSaveAndCancelledEdit() {
        launch()
        tap(R.id.filter_undated)
        tap(R.id.create)
        assertTrue(editor.findViewById<RadioButton>(R.id.due_none).isChecked)
        input("无日期样例")
        editor.findViewById<EditText>(R.id.task_name).onEditorAction(EditorInfo.IME_ACTION_DONE)
        settled()
        assertEquals(1, list.count)
        tap(row(R.id.open_task))
        input("这个改名应当被取消")
        tap(editor.findViewById<View>(R.id.due_today))
        tap(editor.getButton(AlertDialog.BUTTON_NEGATIVE))
        val record = withStore { it.read() }.tasks.single()
        assertEquals("无日期样例", record.title)
        assertNull(record.due)
        tap(R.id.filter_today)
        assertEquals(0, list.count)
        tap(R.id.filter_all)
        assertEquals(1, list.count)
    }

    @Test
    fun nativeDatePickerAndRecreatedDraftDoNotWriteUntilSaved() {
        launch()
        tap(R.id.create)
        input("闰日安排")
        tap(editor.findViewById<View>(R.id.choose_day))
        val picker = editor as DatePickerDialog
        picker.updateDate(2032, 1, 29)
        tap(picker.getButton(AlertDialog.BUTTON_POSITIVE))
        controller.recreate()
        settled()
        assertEquals("闰日安排", editor.findViewById<EditText>(R.id.task_name).text.toString())
        assertTrue(editor.findViewById<TextView>(R.id.choose_day).text.toString().contains("2032"))
        assertTrue(withStore { it.read() }.tasks.isEmpty())
        submit()
        val single = withStore { it.read() }.tasks.single()
        assertEquals(20320229, single.due?.key)
    }

    @Test
    fun launcherLoadsPriorFileAndCanUndoAcrossOpen() {
        withStore {
            it.change(Change.Save("preexisting", null, "今天带书", TaskDay.at()))
            it.change(Change.Toggle("preexisting", 1))
        }
        launch()
        assertEquals(1, list.count)
        assertTrue((row(R.id.complete) as CheckBox).isChecked)
        tap(R.id.undo)
        val found = withStore { it.read() }
        assertFalse(found.tasks.single().done)
        assertNull(found.undo)
    }

    @Test
    fun unreadableSchemaShowsAnExplicitRetryInsteadOfAFalseEmptyState() {
        withStore { it.writableDatabase.version = 9 }
        launch(allowFailure = true)
        assertEquals(Failure.STORAGE, app.session.state.failure)
        assertTrue(find<View>(R.id.retry).isShown)
        assertFalse(find<View>(R.id.create).isEnabled)
        app.openOrCreateDatabase(TaskStore.FILE_NAME, 0, null).use { it.version = 1 }
        tap(R.id.retry)
        assertTrue(find<View>(R.id.create).isEnabled)
        assertFalse(find<View>(R.id.retry).isShown)
        assertEquals(0, list.count)
    }

    @Test
    fun calendarChangeRefreshesTodayWithoutMovingAnExplicitDraftDate() {
        val initialZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("GMT-12:00"))
            val old = TaskDay.at()
            launch()
            tap(R.id.create)
            input("跨区前")
            submit()
            tap(R.id.create)
            input("保留明确日期")
            assertTrue(editor.findViewById<RadioButton>(R.id.due_today).isChecked)
            controller.pause().stop()
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+14:00"))
            assertTrue(TaskDay.at() != old)
            controller.restart().start().resume()
            settled()
            assertEquals(0, list.count)
            assertFalse(editor.findViewById<RadioButton>(R.id.due_today).isChecked)
            submit()
            assertTrue(find<RadioButton>(R.id.filter_all).isChecked)
            assertEquals(2, list.count)
            assertEquals(listOf(old, old), withStore { it.read() }.tasks.map { it.due })
        } finally {
            TimeZone.setDefault(initialZone)
        }
    }

    @Test
    fun conflictingEditShowsRecoveryAndRereadsWithoutReplayingTheDraft() {
        launch()
        tap(R.id.create)
        input("原始任务")
        submit()
        tap(row(R.id.open_task))
        input("过期草稿")
        withStore {
            val previous = it.read().tasks.single()
            it.change(Change.Save(previous.key, previous.revision, "已生效的新标题", previous.due))
        }
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        settled(allowFailure = true)
        assertEquals(Failure.STALE, app.session.state.failure)
        assertTrue(editor.findViewById<View>(R.id.field_error).isShown)
        assertFalse(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        settled(allowFailure = true)
        tap(R.id.retry)
        assertEquals("已生效的新标题", (row(R.id.task_title) as TextView).text.toString())
        assertEquals("已生效的新标题", withStore { it.read() }.tasks.single().title)
    }

    private fun capture(tag: String, target: View = find(R.id.root)) {
        val directory = System.getenv("TODO_LAYOUT_CAPTURE_DIR") ?: return
        val bitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        target.draw(canvas)
        File(directory, "$tag.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    /** Rendering a recycled checkbox must never show a previous row's completion. */
    private fun assertRowsMatchDatabase() {
        val persisted = withStore { it.read() }.visible(Filter.TODAY, TaskDay.at())
        assertEquals(persisted.size, list.count)
        for (index in 0 until list.childCount) {
            val task = persisted[list.firstVisiblePosition + index]
            val child = list.getChildAt(index)
            val check = child.findViewById<CheckBox>(R.id.complete)
            val label = child.findViewById<TextView>(R.id.task_title)
            assertEquals(task.title, label.text.toString())
            assertEquals(task.done, check.isChecked)
            assertEquals(task.done, (label.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG) != 0)
            // A state change can be correct even if a running drawable still shows the old mark.
            val bitmap = Bitmap.createBitmap(check.width, check.height, Bitmap.Config.ARGB_8888)
            check.draw(Canvas(bitmap))
            val tint = activity.getColor(R.color.fern)
            var ink = 0
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == tint) ink++
            }
            bitmap.recycle()
            assertTrue("Checkbox did not draw for ${task.title}", ink > 24)
            assertEquals("Rendered check for ${task.title} ($ink px)", task.done, ink > 160)
        }
    }

    private fun checkPhone(width: Int, name: String) {
        launch()
        val root = find<View>(R.id.root)
        assertEquals(width, root.width)
        val controls = intArrayOf(R.id.create, R.id.filter_all, R.id.filter_today, R.id.filter_undated)
        for (id in controls) {
            val control = find<View>(id)
            val position = IntArray(2)
            control.getLocationInWindow(position)
            assertTrue(control.isShown && control.height >= 48 && control.width >= 48)
            assertTrue(position[0] >= 0 && position[0] + control.width <= root.width)
        }
        capture("$name-empty")
        val samples = listOf("整理本周阅读笔记", "确认插画稿", "补齐周末露营用品", "傍晚去公园散步")
        for (title in samples) {
            tap(R.id.create)
            input(title)
            submit()
        }
        assertEquals(samples.size, list.count)
        tap(row(R.id.complete))
        assertTrue(find<View>(R.id.undo).isShown)
        assertTrue(find<View>(R.id.create).isShown)
        assertTrue(list.height > 60)
        assertRowsMatchDatabase()
        capture("$name-filled")
        tap(R.id.undo)
        assertRowsMatchDatabase()
        tap(row(R.id.open_task))
        val date = editor.findViewById<TextView>(R.id.choose_day)
        assertEquals(1, date.lineCount)
        for (id in intArrayOf(R.id.due_today, R.id.due_tomorrow, R.id.due_none)) {
            val option = editor.findViewById<RadioButton>(id)
            assertEquals("Quick date option wraps: ${option.text}", 1, option.lineCount)
            assertTrue(option.width >= 48 && option.height >= 48)
        }
        assertTrue(date.contentDescription.contains(activity.dateLabel(TaskDay.at())))
        capture("$name-editor", editor.window!!.decorView)
        tap(editor.getButton(AlertDialog.BUTTON_NEGATIVE))
        tap(R.id.create)
        input("标题很长".repeat(30))
        submit()
        assertTrue(row(R.id.open_task).width >= 48)
        capture("$name-long")
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactPhoneLayout() = checkPhone(360, "360")

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largePhoneLayout() = checkPhone(390, "390")

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeFontLayout() {
        RuntimeEnvironment.setFontScale(1.6f)
        checkPhone(320, "320")
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w640dp-h360dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapeLayout() = checkPhone(640, "landscape")
}
