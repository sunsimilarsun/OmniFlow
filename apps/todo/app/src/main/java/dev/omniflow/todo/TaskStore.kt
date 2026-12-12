package dev.omniflow.todo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The app owns this one private database. No imports, file paths from intents or shared providers.
 * The framework's default corruption handler may erase a file. Leave a damaged file in place
 * instead, let the operation fail, and make the screen offer an explicit re-read.
 */
internal class TaskStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    FILE_NAME,
    null,
    1,
    DatabaseErrorHandler { database -> runCatching { database.close() } },
) {
    companion object {
        const val FILE_NAME = "standalone-todo.db"
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE task (
                sequence INTEGER PRIMARY KEY,
                task_key TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL CHECK(length(title) BETWEEN 1 AND 120),
                due_day INTEGER,
                complete INTEGER NOT NULL CHECK(complete IN (0, 1)),
                revision INTEGER NOT NULL CHECK(revision > 0)
            )""",
        )
        db.execSQL(
            """CREATE TABLE last_completion (
                slot INTEGER PRIMARY KEY CHECK(slot = 1),
                task_key TEXT NOT NULL REFERENCES task(task_key),
                after_revision INTEGER NOT NULL,
                prior_done INTEGER NOT NULL CHECK(prior_done IN (0, 1))
            )""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing Todo database migration")
    }

    /** All entry points run on the application writer, never on the UI thread. */
    @Synchronized
    fun read(): Board = snapshot(readableDatabase)

    @Synchronized
    fun change(action: Change): Board {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = snapshot(db)
            val expected = when (action) {
                is Change.Save -> save(db, current, action)
                is Change.Toggle -> {
                    val before = current.expected(action.key, action.expectedRevision)
                    val after = before.copy(done = !before.done, revision = before.revision + 1)
                    update(db, after)
                    replaceUndo(db, Completion(after.key, after.revision, before.done))
                    after
                }
                is Change.Undo -> {
                    if (current.undo != action.receipt) throw OutOfDate()
                    val before = current.expected(action.receipt.taskKey, action.receipt.afterRevision)
                    val after = before.copy(done = action.receipt.priorDone, revision = before.revision + 1)
                    update(db, after)
                    replaceUndo(db, null)
                    after
                }
                is Change.Dismiss -> {
                    if (current.undo != action.receipt) throw OutOfDate()
                    replaceUndo(db, null)
                    null
                }
            }
            // Verify the mutation and its receipt together before making them visible to readers.
            val observed = snapshot(db)
            if (expected != null) check(observed.tasks.single { it.key == expected.key } == expected)
            when (action) {
                is Change.Toggle -> check(observed.undo?.taskKey == action.key)
                is Change.Undo, is Change.Dismiss -> check(observed.undo == null)
                is Change.Save -> Unit
            }
            db.setTransactionSuccessful()
            return observed
        } finally {
            db.endTransaction()
        }
    }

    private fun Board.expected(key: String, revision: Long) =
        tasks.singleOrNull { it.key == key && it.revision == revision } ?: throw OutOfDate()

    private fun save(db: SQLiteDatabase, current: Board, action: Change.Save): Task {
        val title = checkedTitle(action.title)
        val next: Task
        if (action.expectedRevision == null) {
            next = Task(action.key, title, action.due, done = false, revision = 1)
            val duplicate = current.tasks.firstOrNull { it.key == action.key }
            if (duplicate != null) {
                if (duplicate == next) return duplicate
                throw OutOfDate()
            }
            db.insertOrThrow("task", null, next.values())
        } else {
            val prior = current.expected(action.key, action.expectedRevision)
            if (prior.title == title && prior.due == action.due) return prior
            next = prior.copy(title = title, due = action.due, revision = prior.revision + 1)
            update(db, next)
        }
        replaceUndo(db, null)
        return next
    }

    private fun Task.values() = ContentValues().apply {
        put("task_key", key)
        put("title", title)
        if (due == null) putNull("due_day") else put("due_day", due.key)
        put("complete", done)
        put("revision", revision)
    }

    private fun update(db: SQLiteDatabase, task: Task) {
        val changed = db.update(
            "task",
            task.values(),
            "task_key = ? AND revision = ?",
            arrayOf(task.key, (task.revision - 1).toString()),
        )
        if (changed != 1) throw OutOfDate()
    }

    private fun replaceUndo(db: SQLiteDatabase, value: Completion?) {
        db.delete("last_completion", "slot = 1", null)
        if (value != null) {
            val values = ContentValues().apply {
                put("slot", 1)
                put("task_key", value.taskKey)
                put("after_revision", value.afterRevision)
                put("prior_done", value.priorDone)
            }
            db.insertOrThrow("last_completion", null, values)
        }
    }

    private fun snapshot(db: SQLiteDatabase): Board {
        val tasks = mutableListOf<Task>()
        db.rawQuery(
            """SELECT task_key, title, due_day, complete, revision FROM task
               ORDER BY complete, due_day IS NULL, due_day, sequence DESC""",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                tasks.add(
                    Task(
                        key = cursor.getString(0),
                        title = cursor.getString(1),
                        due = if (cursor.isNull(2)) null else TaskDay.decode(cursor.getInt(2)),
                        done = cursor.flag(3),
                        revision = cursor.getLong(4),
                    ),
                )
            }
        }
        val undo = db.rawQuery(
            "SELECT task_key, after_revision, prior_done FROM last_completion WHERE slot = 1",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                Completion(cursor.getString(0), cursor.getLong(1), cursor.flag(2))
            } else null
        }
        return Board(tasks, undo)
    }

    private fun Cursor.flag(index: Int): Boolean = when (getInt(index)) {
        0 -> false
        1 -> true
        else -> error("Invalid Todo status")
    }
}
