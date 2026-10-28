package dev.omniflow.omniflow

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Tests real SQLite query shape using an IN-MEMORY fixture only. No production
 * DB is opened or modified. SOURCE ONLY until consolidated Batch B acceptance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class PortableTodoLegacySqliteCaptureTest {
    private fun id(label: String): String =
        UUID.nameUUIDFromBytes(("S04-sqlite-fixture:" + label).toByteArray(
            StandardCharsets.UTF_8)).toString()
    private val listId get() = id("list")
    private val itemId get() = id("item")

    private fun fixture(): SQLiteDatabase = SQLiteDatabase.create(null).apply {
        version = 1
        execSQL("""CREATE TABLE todo_lists (
            id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL,
            sort_order INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)""")
        execSQL("""CREATE TABLE todo_items (
            id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL,
            detail TEXT NOT NULL DEFAULT '', list_id TEXT NOT NULL DEFAULT 'inbox',
            tags_json TEXT NOT NULL DEFAULT '[]',
            priority INTEGER NOT NULL DEFAULT 1,
            completed_at INTEGER, due_date TEXT, due_time TEXT, due_zone TEXT,
            repeat_rule TEXT NOT NULL DEFAULT '', parent_id TEXT,
            linked_content_item_id TEXT,
            remind_enabled INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
            revision INTEGER NOT NULL DEFAULT 1)""")
        execSQL("""CREATE TABLE todo_schedule (
            item_id TEXT NOT NULL PRIMARY KEY, item_revision INTEGER NOT NULL,
            trigger_at INTEGER, snooze_until INTEGER,
            state TEXT NOT NULL, updated_at INTEGER NOT NULL)""")
    }

    private fun createTask(
        db: SQLiteDatabase, name: String = itemId,
        parent: String? = null, taskList: String = listId
    ) {
        db.execSQL("""INSERT INTO todo_items
          (id,title,detail,list_id,tags_json,priority,completed_at,
           due_date,due_time,due_zone,repeat_rule,parent_id,linked_content_item_id,
           remind_enabled,created_at,updated_at,revision)
           VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            arrayOf<Any?>(
                name, "函数与集合", "反函数复习\n求解思路", taskList,
                "[\"知识点\",\"计算\"]", 2, null, "2032-02-29", "15:30",
                "Asia/Shanghai", "weekly", parent, id("B05-linked-note"),
                1, 100L, 101L, 7L
            )
        )
    }
    private fun createList(db: SQLiteDatabase, id: String = listId) {
        db.execSQL("INSERT INTO todo_lists(id,title,sort_order,created_at) VALUES (?,?,?,?)",
            arrayOf<Any?>(id, "复习", 5L, 12L))
    }
    private fun schedule(db: SQLiteDatabase, state: String = "scheduled_exact") {
        db.execSQL("""INSERT INTO todo_schedule
            (item_id,item_revision,trigger_at,snooze_until,state,updated_at)
            VALUES (?,?,?,?,?,?)""",
            arrayOf<Any?>(itemId, 7L, 1_962_000_000_000L,
                1_962_000_600_000L, state, 102L))
    }
    private fun reject(code: String, fn: () -> Unit) {
        try { fn(); fail("Expected " + code) }
        catch (e: PortableTodoRejected) { assertEquals(code, e.code) }
    }

    @Test fun extractionReadsEveryLegacyTableInOneTransactionAndRetainsIdentity() {
        fixture().use { db ->
            createList(db)
            createTask(db)
            schedule(db)
            val captured = PortableTodoLegacySqliteCapture.capture(db)
            assertFalse(db.inTransaction())
            assertEquals(1, captured.declaredListCount)
            assertEquals(1, captured.declaredTaskCount)
            assertEquals(1, captured.declaredScheduleCount)
            assertEquals(5L, captured.listRows.single()["sort_order"])
            val row = captured.joinedTaskRows.single()
            assertEquals(itemId, row["id"])
            assertEquals("反函数复习\n求解思路", row["detail"])
            assertEquals(listOf("知识点", "计算"), row["tags"])
            assertEquals(7L, row["revision"])
            assertEquals(id("B05-linked-note"), row["linkedContentItemId"])
            assertEquals("scheduled_exact", row["scheduleState"])
            assertEquals(1_962_000_000_000L, row["scheduledFor"])
            assertEquals(1_962_000_600_000L, row["snoozeUntil"])
            val audit = PortableTodoLegacyAudit.inspect(captured)
            assertTrue(audit.blockers.toString(), audit.blockers.isEmpty())
            assertFalse(audit.safeToActivate)
            assertFalse(audit.snapshotCandidate!!.source.complete)
            val text = PortableTodoJson.encode(audit.snapshotCandidate)
            assertEquals(audit.snapshotCandidate, PortableTodoJson.decode(text))
            assertNotNull(audit.captureFingerprint)
        }
    }

    @Test fun orderIndependentCaptureAndScheduleOnlyEditChangesPrivateFingerprint() {
        fixture().use { db ->
            createList(db)
            createTask(db)
            schedule(db)
            val before = PortableTodoLegacyAudit.inspect(PortableTodoLegacySqliteCapture.capture(db))
            db.execSQL("UPDATE todo_schedule SET state='fired',updated_at=103 WHERE item_id=?",
                arrayOf<Any?>(itemId))
            val after = PortableTodoLegacyAudit.inspect(PortableTodoLegacySqliteCapture.capture(db))
            assertEquals(before.previewHash, after.previewHash)
            assertNotEquals(before.privateScheduleHash, after.privateScheduleHash)
            assertNotEquals(before.captureFingerprint, after.captureFingerprint)
        }
    }

    @Test fun emptyOldDatabaseHasNoInventedInboxOrTaskRecords() {
        fixture().use { db ->
            val data = PortableTodoLegacySqliteCapture.capture(db)
            assertTrue(data.listRows.isEmpty())
            assertTrue(data.joinedTaskRows.isEmpty())
            assertTrue(data.scheduleRows.isEmpty())
            val audit = PortableTodoLegacyAudit.inspect(data)
            assertTrue(audit.blockers.isEmpty())
            assertEquals(0, audit.snapshotCandidate!!.tasks.size)
            assertFalse(audit.snapshotCandidate.source.complete)
        }
    }

    @Test fun crossListParentIsPreservedNotReparented() {
        fixture().use { db ->
            val otherList = id("second-list")
            createList(db)
            createList(db, otherList)
            createTask(db)
            val childId = id("child")
            createTask(db, childId, parent = itemId, taskList = otherList)
            val inspected = PortableTodoLegacyAudit.inspect(
                PortableTodoLegacySqliteCapture.capture(db))
            assertTrue(inspected.blockers.toString(), inspected.blockers.isEmpty())
            assertTrue(inspected.warnings.contains("LEGACY_CROSS_LIST_PARENT:" + childId))
            val child = inspected.snapshotCandidate!!.tasks.single { it.id == childId }
            assertEquals(itemId, child.parentId)
            assertEquals(otherList, child.listId)
        }
    }

    @Test fun refusesWrongSchemaAndExistingTransactionWithoutDeletingRows() {
        fixture().use { db ->
            createList(db)
            createTask(db)
            db.version = 2
            reject("UNSUPPORTED_LEGACY_DB_VERSION") {
                PortableTodoLegacySqliteCapture.capture(db)
            }
            assertFalse(db.inTransaction())
            db.version = 1
            db.beginTransactionNonExclusive()
            try {
                reject("LEGACY_TRANSACTION_ALREADY_ACTIVE") {
                    PortableTodoLegacySqliteCapture.capture(db)
                }
                assertTrue(db.inTransaction())
            } finally { db.endTransaction() }
            assertEquals(1, PortableTodoLegacySqliteCapture.capture(db).declaredTaskCount)
        }
    }

    @Test fun refusesInvalidTagsIntegerFieldsAndMisleadingReminderFlag() {
        fixture().use { db ->
            createList(db)
            createTask(db)
            db.execSQL("UPDATE todo_items SET tags_json='[one,]' WHERE id=?",
                arrayOf<Any?>(itemId))
            reject("INVALID_JSON_SYNTAX") { PortableTodoLegacySqliteCapture.capture(db) }
            db.execSQL("UPDATE todo_items SET tags_json='[]',priority='bad' WHERE id=?",
                arrayOf<Any?>(itemId))
            reject("LEGACY_COLUMN_TYPE_MISMATCH") { PortableTodoLegacySqliteCapture.capture(db) }
            db.execSQL("UPDATE todo_items SET priority=1,remind_enabled=7 WHERE id=?",
                arrayOf<Any?>(itemId))
            reject("LEGACY_REMIND_INVALID") { PortableTodoLegacySqliteCapture.capture(db) }
            assertFalse(db.inTransaction())
        }
    }

    @Test fun refusesBrokenSubtaskWithoutPartialSuccessAndLeavesSqliteUnchanged() {
        fixture().use { db ->
            createList(db)
            createTask(db, parent = id("missing-parent"))
            reject("MISSING_PARENT") {
                PortableTodoLegacySqliteCapture.capture(db)
            }
            assertFalse(db.inTransaction())
            db.rawQuery("SELECT parent_id FROM todo_items WHERE id=?",
                arrayOf(itemId)).use {
                assertTrue(it.moveToFirst())
                assertEquals(id("missing-parent"), it.getString(0))
            }
        }
    }

    @Test fun largeCountsFailClosedBeforeUnboundedRowAllocation() {
        fixture().use { db ->
            repeat(1001) { index ->
                createList(db, id("list-" + index))
            }
            reject("LEGACY_RECORD_LIMIT") { PortableTodoLegacySqliteCapture.capture(db) }
            assertFalse(db.inTransaction())
        }
    }
}
