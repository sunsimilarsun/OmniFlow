package dev.omniflow.todo

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 33, 35], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TaskStoreTest {
    private lateinit var context: Context
    private lateinit var store: TaskStore
    private val sample = Change.Save("only-this-database", null, "  讨论稿 '一'  ", TaskDay(2028, 2, 29))

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(TaskStore.FILE_NAME)
        store = TaskStore(context)
    }

    @After
    fun close() {
        store.close()
        context.deleteDatabase(TaskStore.FILE_NAME)
    }

    private fun reopen(): Board {
        store.close()
        store = TaskStore(context)
        return store.read()
    }

    @Test
    fun emptyDatabaseThenCreateEditAndReadAfterClose() {
        assertTrue(store.read().tasks.isEmpty())
        val first = store.change(sample)
        assertEquals("讨论稿 '一'", first.tasks.single().title)
        assertEquals(first, reopen())
        val edited = store.change(sample.copy(expectedRevision = 1, title = "修订版", due = null))
        assertEquals(Task(sample.key, "修订版", null, false, 2), edited.tasks.single())
        assertEquals(edited, reopen())
        assertTrue(context.getDatabasePath(TaskStore.FILE_NAME).isFile)
    }

    @Test
    fun retriesCannotDuplicateOrReplaceAnExistingTask() {
        val original = store.change(sample)
        assertEquals(original, store.change(sample))
        assertThrows(OutOfDate::class.java) { store.change(sample.copy(title = "不覆盖")) }
        assertThrows(IllegalArgumentException::class.java) {
            store.change(sample.copy(key = "new", title = "    "))
        }
        assertEquals(original, reopen())
    }

    @Test
    fun latestCompletionAndUndoBothSurviveReopening() {
        store.change(sample)
        val marked = store.change(Change.Toggle(sample.key, 1))
        assertTrue(marked.tasks.single().done)
        val undo = requireNotNull(reopen().undo)
        val restored = store.change(Change.Undo(undo))
        assertFalse(restored.tasks.single().done)
        assertNull(restored.undo)
        assertThrows(OutOfDate::class.java) { store.change(Change.Undo(undo)) }
        assertEquals(restored, reopen())
    }

    @Test
    fun staleEditAndUndoCannotOverwriteALaterChange() {
        store.change(sample)
        val completion = requireNotNull(store.change(Change.Toggle(sample.key, 1)).undo)
        assertThrows(OutOfDate::class.java) { store.change(sample.copy(expectedRevision = 1)) }
        val changed = store.change(sample.copy(expectedRevision = 2, title = "新内容"))
        assertTrue(changed.tasks.single().done)
        assertNull(changed.undo)
        assertThrows(OutOfDate::class.java) { store.change(Change.Undo(completion)) }
        assertEquals(changed, reopen())
    }

    @Test
    fun undoAlsoRestoresAccidentalReopeningAndCanBeDismissed() {
        store.change(sample)
        store.change(Change.Toggle(sample.key, 1))
        val opened = store.change(Change.Toggle(sample.key, 2))
        assertFalse(opened.tasks.single().done)
        val restored = store.change(Change.Undo(requireNotNull(opened.undo)))
        assertTrue(restored.tasks.single().done)
        val again = store.change(Change.Toggle(sample.key, 4))
        val dismissed = store.change(Change.Dismiss(requireNotNull(again.undo)))
        assertNull(dismissed.undo)
        assertEquals(again.tasks, dismissed.tasks)
        assertEquals(dismissed, reopen())
    }

    @Test
    fun stableSortAndUndatedRowsPersist() {
        store.change(sample.copy(key = "a", due = null))
        store.change(sample.copy(key = "b"))
        store.change(sample.copy(key = "c"))
        store.change(sample.copy(key = "d", due = TaskDay(2026, 1, 1)))
        assertEquals(listOf("d", "c", "b", "a"), reopen().tasks.map { it.key })
        store.change(Change.Toggle("d", 1))
        assertEquals(listOf("c", "b", "a", "d"), reopen().tasks.map { it.key })
    }

    @Test
    fun rejectedReceiptWriteRollsBackTheCompletion() {
        val before = store.change(sample)
        store.writableDatabase.execSQL(
            """CREATE TRIGGER reject_receipt BEFORE INSERT ON last_completion
               BEGIN SELECT RAISE(ABORT, 'synthetic storage failure'); END""",
        )
        assertThrows(SQLiteException::class.java) { store.change(Change.Toggle(sample.key, 1)) }
        assertEquals(before, reopen())
    }

    @Test
    fun damagedFileIsNeverReplacedByAFreshEmptyDatabase() {
        store.close()
        val path = context.getDatabasePath(TaskStore.FILE_NAME)
        path.parentFile!!.mkdirs()
        val damaged = ByteArray(4096) { (it % 127 + 1).toByte() }
        path.writeBytes(damaged)
        assertThrows(SQLiteException::class.java) { reopen() }
        assertTrue(path.isFile)
        assertArrayEquals(damaged, path.readBytes())
    }

    @Test
    fun unknownSchemaDoesNotResetData() {
        store.change(sample)
        store.writableDatabase.version = 9
        assertThrows(SQLiteException::class.java) { reopen() }
        context.openOrCreateDatabase(TaskStore.FILE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertEquals(9, db.version)
            db.rawQuery("SELECT title FROM task", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("讨论稿 '一'", c.getString(0))
            }
        }
    }
}
