package dev.omniflow.omniflow

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.nio.charset.StandardCharsets

/**
 * Adapter for an EXISTING TodoStore SQLiteDatabase, supplied by its owner.
 * No new DB, helper, schema, query index, writer or background thread.
 *
 * B2 calls this only on TodoStore's serialized database worker. A short
 * BEGIN IMMEDIATE (Android beginTransactionNonExclusive) ensures that all
 * three tables/counts come from one transaction. It issues SELECT only.
 * Unlike a pinned/frozen source revision, this consistency proves NOTHING
 * about writes that may happen after endTransaction().
 *
 * Strict bounded extraction: never substitute TodoStore.listItems pagination,
 * never drop excess rows, never infer tombstones or occurrence relationships.
 */
internal object PortableTodoLegacySqliteCapture {
    private const val MAX_LISTS = 1000
    private const val MAX_TASKS = 50_000
    private const val MAX_CAPTURE_BYTES = 24 * 1024 * 1024

    private const val LIST_SQL =
        "SELECT id,title,sort_order,created_at FROM todo_lists ORDER BY id"
    private const val TASK_SQL = """
        SELECT t.id,t.title,t.detail,t.list_id,t.tags_json,t.priority,
               t.completed_at,t.due_date,t.due_time,t.due_zone,t.repeat_rule,
               t.parent_id,t.linked_content_item_id,t.remind_enabled,
               t.created_at,t.updated_at,t.revision,
               s.state AS schedule_state,
               s.trigger_at AS trigger_at,s.snooze_until AS snooze_until
        FROM todo_items AS t
        LEFT JOIN todo_schedule AS s ON s.item_id=t.id
        ORDER BY t.id
    """
    private const val SCHEDULE_SQL = """
        SELECT item_id,item_revision,trigger_at,snooze_until,state,updated_at
        FROM todo_schedule ORDER BY item_id
    """

    private fun fail(code: String): Nothing = throw PortableTodoRejected(code)

    private class ByteBudget {
        var used = 0L
        fun account(text: String) {
            used += text.toByteArray(StandardCharsets.UTF_8).size.toLong() + 8
            if (used > MAX_CAPTURE_BYTES) fail("LEGACY_CAPTURE_TOO_LARGE")
        }
    }

    /** No implicit coercion from INTEGER/TEXT/BLOB to the expected column type. */
    private fun Cursor.text(key: String, budget: ByteBudget, nullable: Boolean = false): String? {
        val index = getColumnIndexOrThrow(key)
        if (getType(index) == Cursor.FIELD_TYPE_NULL && nullable) return null
        if (getType(index) != Cursor.FIELD_TYPE_STRING) fail("LEGACY_COLUMN_TYPE_MISMATCH")
        val value = getString(index) ?: fail("LEGACY_COLUMN_TYPE_MISMATCH")
        budget.account(value)
        return value
    }
    private fun Cursor.integer(key: String, nullable: Boolean = false): Long? {
        val index = getColumnIndexOrThrow(key)
        if (getType(index) == Cursor.FIELD_TYPE_NULL && nullable) return null
        if (getType(index) != Cursor.FIELD_TYPE_INTEGER) fail("LEGACY_COLUMN_TYPE_MISMATCH")
        return getLong(index)
    }
    private fun Cursor.requiredText(key: String, budget: ByteBudget): String =
        text(key, budget) ?: fail("LEGACY_COLUMN_TYPE_MISMATCH")
    private fun Cursor.requiredInt(key: String): Long =
        integer(key) ?: fail("LEGACY_COLUMN_TYPE_MISMATCH")

    private fun count(db: SQLiteDatabase, table: String, max: Int): Int {
        val value = db.rawQuery("SELECT COUNT(*) FROM " + table, null).use {
            if (!it.moveToFirst() || it.getType(0) != Cursor.FIELD_TYPE_INTEGER)
                fail("LEGACY_COUNT_INVALID")
            it.getLong(0)
        }
        if (value < 0L || value > max.toLong()) fail("LEGACY_RECORD_LIMIT")
        return value.toInt()
    }

    private fun <T> read(
        db: SQLiteDatabase, sql: String, expected: Int, transform: (Cursor) -> T
    ): List<T> {
        val output = ArrayList<T>(expected.coerceAtMost(512))
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                if (output.size == expected) fail("LEGACY_COUNT_MISMATCH")
                output += transform(cursor)
            }
        }
        if (output.size != expected) fail("LEGACY_COUNT_MISMATCH")
        return output
    }

    private fun tags(raw: String): List<String> {
        PortableTodoJsonGuard.rejectDuplicateKeys(raw)
        val values = try { JSONArray(raw) }
        catch (_: Exception) { fail("LEGACY_TAGS_INVALID") }
        if (values.length() > 12) fail("LEGACY_TAGS_INVALID")
        return (0 until values.length()).map { index ->
            values.get(index) as? String ?: fail("LEGACY_TAGS_INVALID")
        }
    }

    /**
     * Invoked with TodoStore's existing readable/writable SQLiteDatabase,
     * NOT a path or Context. A read-only/locked/invalid DB is a hard error.
     * Nonexclusive Android SQLite transactions have an IMMEDIATE write-lock
     * reservation despite all issued SQL being SELECT: do this off UI thread.
     */
    fun capture(db: SQLiteDatabase): PortableTodoLegacyCapture {
        if (!db.isOpen) fail("LEGACY_DATABASE_CLOSED")
        if (db.inTransaction()) fail("LEGACY_TRANSACTION_ALREADY_ACTIVE")
        if (db.isReadOnly) fail("LEGACY_DATABASE_READ_ONLY")
        try { db.beginTransactionNonExclusive() }
        catch (_: Exception) { fail("LEGACY_TRANSACTION_UNAVAILABLE") }
        try {
            if (db.version != 1 && (db.version != 2 || !knownV2Journal(db)))
                fail("UNSUPPORTED_LEGACY_DB_VERSION")
            val nLists = count(db, "todo_lists", MAX_LISTS)
            val nTasks = count(db, "todo_items", MAX_TASKS)
            val nSchedules = count(db, "todo_schedule", MAX_TASKS)
            val budget = ByteBudget()
            val listRows = read(db, LIST_SQL, nLists) { cursor ->
                mapOf<String, Any?>(
                    "id" to cursor.requiredText("id", budget),
                    "title" to cursor.requiredText("title", budget),
                    "sort_order" to cursor.requiredInt("sort_order"),
                    "created_at" to cursor.requiredInt("created_at")
                )
            }
            val taskRows = read(db, TASK_SQL, nTasks) { cursor ->
                val tags = tags(cursor.requiredText("tags_json", budget))
                val enabled = cursor.requiredInt("remind_enabled")
                if (enabled !in 0L..1L) fail("LEGACY_REMIND_INVALID")
                mapOf<String, Any?>(
                    "id" to cursor.requiredText("id", budget),
                    "title" to cursor.requiredText("title", budget),
                    "detail" to cursor.requiredText("detail", budget),
                    "listId" to cursor.requiredText("list_id", budget),
                    "tags" to tags,
                    "priority" to cursor.requiredInt("priority"),
                    "completedAt" to cursor.integer("completed_at", true),
                    "dueDate" to cursor.text("due_date", budget, true),
                    "dueTime" to cursor.text("due_time", budget, true),
                    "zone" to cursor.text("due_zone", budget, true),
                    "repeatRule" to cursor.requiredText("repeat_rule", budget),
                    "parentId" to cursor.text("parent_id", budget, true),
                    "linkedContentItemId" to cursor.text("linked_content_item_id", budget, true),
                    "remind" to (enabled == 1L),
                    "createdAt" to cursor.requiredInt("created_at"),
                    "updatedAt" to cursor.requiredInt("updated_at"),
                    "revision" to cursor.requiredInt("revision"),
                    "scheduleState" to (cursor.text("schedule_state", budget, true) ?: "off"),
                    "scheduledFor" to cursor.integer("trigger_at", true),
                    "snoozeUntil" to cursor.integer("snooze_until", true)
                )
            }
            val scheduleRows = read(db, SCHEDULE_SQL, nSchedules) { cursor ->
                mapOf<String, Any?>(
                    "item_id" to cursor.requiredText("item_id", budget),
                    "item_revision" to cursor.requiredInt("item_revision"),
                    "trigger_at" to cursor.integer("trigger_at", true),
                    "snooze_until" to cursor.integer("snooze_until", true),
                    "state" to cursor.requiredText("state", budget),
                    "updated_at" to cursor.requiredInt("updated_at")
                )
            }
            val snapshot = PortableTodoLegacyCapture(
                dbVersion = db.version,
                declaredListCount = nLists, declaredTaskCount = nTasks,
                declaredScheduleCount = nSchedules,
                listRows = listRows, joinedTaskRows = taskRows,
                scheduleRows = scheduleRows
            )
            // Validate closure while the source transaction is still held;
            // do not let a partial capture leave this function as a success.
            val audit = PortableTodoLegacyAudit.inspect(snapshot)
            if (audit.blockers.isNotEmpty()) fail(audit.blockers.first())
            if (audit.snapshotCandidate == null) fail("LEGACY_CAPTURE_AUDIT_FAILED")
            db.setTransactionSuccessful()
            return snapshot
        } catch (e: PortableTodoRejected) {
            throw e
        } catch (_: Exception) {
            fail("LEGACY_SQLITE_READ_FAILED")
        } finally {
            db.endTransaction()
        }
    }

    /** v2 adds only a private projection journal; never export that runtime state. */
    private fun knownV2Journal(db: SQLiteDatabase): Boolean = runCatching {
        db.rawQuery("PRAGMA table_info(todo_home_projection_journal)", null).use { c ->
            val columns = buildMap<String, String> {
                while (c.moveToNext()) put(c.getString(c.getColumnIndexOrThrow("name")),
                    c.getString(c.getColumnIndexOrThrow("type")))
            }
            columns == mapOf("slot" to "INTEGER", "store_id" to "TEXT",
                "generation" to "INTEGER", "acknowledged_generation" to "INTEGER")
        }
    }.getOrDefault(false)
}
