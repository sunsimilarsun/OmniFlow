package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** File-primary Todo behavior; never creates SQLite or accesses Notes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class TodoFileStoreTest {
    private lateinit var app: Context
    private lateinit var store: TodoStore
    private fun id() = UUID.randomUUID().toString()
    private fun primary() = File(app.filesDir, "Tasks/tasks.json")
    private fun clean() {
        TodoStoreTestIsolation.reset()
        File(app.filesDir, "Tasks").deleteRecursively()
        for (name in listOf("omniflow_todo_schedule_cache_v1", "omniflow_todo_home_ack_v1")) {
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        clean()
        store = TodoStore.get(app)
    }
    @After fun tearDown() {
        if (::app.isInitialized) clean()
    }
    private fun create(title: String = "数学练习", extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val id = id()
        return store.create(mapOf("id" to id, "title" to title) + extra)["item"] as Map<String, Any?>
    }
    private fun rejected(code: String, block: () -> Unit) {
        try { block(); fail("Expected " + code) }
        catch (error: TodoRejected) { assertEquals(code, error.code) }
    }

    @Test fun recognizesLegacyBackupWithoutTreatingUncommittedNewFileAsAuthority() {
        primary().parentFile!!.mkdirs()
        File(primary().path + ".new").writeText("incomplete")
        assertFalse(store.hasPrimaryFile())
        File(primary().path + ".bak").writeText("recoverable")
        assertTrue(store.hasPrimaryFile())
    }

    @Test fun acceptsCanonicalUuidAndRejectsMissingSegment() {
        val uuid = "93c4dc59-65fb-4e51-b134-7157c7f11a9a"
        assertEquals(uuid, TodoStore.validId(uuid.uppercase()))
        rejected("INVALID_ID") { TodoStore.validId("93c4dc59-65fb-4e51-7157c7f11a9a") }
    }

    @Test fun createsAndReadsRealJsonWithoutSQLiteOrNotes() {
        assertFalse(primary().exists())
        val item = create(extra = mapOf("priority" to 3, "tags" to listOf("几何"),
            "dueDate" to "2035-05-02"))
        assertTrue(primary().isFile)
        assertEquals("数学练习", store.getItem(item["id"] as String)["title"])
        assertEquals(1L, (store.getItem(item["id"] as String)["revision"] as Long))
        assertEquals(1, store.listItems("pending", "", null, 50)["items"].let { (it as List<*>).size })
        assertFalse(app.getDatabasePath("omniflow_tasks.db").exists())
        val file = PortableTodoJson.decodeUtf8(primary().readBytes())
        assertEquals("file_primary", file.source.origin)
        assertTrue(file.source.complete)
        assertEquals(1, file.tasks.size)
        assertEquals(1, store.searchTitleCandidates("数学", 10).size)
        assertTrue(store.searchTitleCandidates("几何", 10).isEmpty())
    }

    @Test fun listSubtaskAndRevisionChecksPreserveSingleAuthority() {
        val group = id()
        store.createList(mapOf("id" to group, "title" to "周计划"))
        val parent = create(extra = mapOf("listId" to group))
        val child = create("子任务", mapOf("listId" to group, "parentId" to parent["id"]))
        assertEquals(2, (store.listItems("pending", "", group, 20)["items"] as List<*>).size)
        val edited = store.edit(mapOf("id" to child["id"], "expectedRevision" to 1L,
            "title" to "子任务已编辑"))["item"] as Map<*, *>
        assertEquals(2L, edited["revision"])
        rejected("STALE_REVISION") {
            store.edit(mapOf("id" to child["id"], "expectedRevision" to 1L, "title" to "旧版本"))
        }
        store.deleteList(mapOf("id" to group))
        assertEquals("inbox", store.getItem(child["id"] as String)["listId"])
        assertEquals(3L, store.getItem(child["id"] as String)["revision"])
    }

    @Test fun recurringCompletionCreatesExactlyOneNextIdentityAndPreservesMonthlyAnchor() {
        val first = create("月末结算", mapOf("dueDate" to "2035-01-31",
            "repeatRule" to "monthly", "dueTime" to "10:30", "zone" to "Asia/Shanghai"))
        val firstId = first["id"] as String
        val nextId = store.complete(mapOf("id" to firstId, "expectedRevision" to 1L,
            "completed" to true))["nextId"] as String
        assertNotEquals(firstId, nextId)
        val second = store.getItem(nextId)
        assertEquals("2035-02-28", second["dueDate"])
        assertEquals(firstId, store.snapshot().tasks.first { it.id == nextId }.generatedFromId)
        rejected("STALE_REVISION") {
            store.complete(mapOf("id" to firstId, "expectedRevision" to 1L,
                "completed" to true))
        }
        val thirdId = store.complete(mapOf("id" to nextId, "expectedRevision" to 1L,
            "completed" to true))["nextId"] as String
        assertEquals("2035-03-31", store.getItem(thirdId)["dueDate"])
        assertEquals(3, store.snapshot().tasks.size)
        assertEquals(2, (store.listItems("completed", "", null, 20)["items"] as List<*>).size)
    }

    @Test fun deletionIsTombstonedAndCannotResurrectOldAlarmOrIdentity() {
        val first = create("删除再建", mapOf("remind" to true,
            "dueDate" to "2035-05-02", "dueTime" to "10:30", "zone" to "Asia/Shanghai"))
        val key = first["id"] as String
        val generation = store.scheduleMark(key, 1L, 998877665544L, "scheduled_exact")
        assertNull(store.consumeAlarm(key, 1L, 998877665544L, generation - 1))
        assertNotNull(store.consumeAlarm(key, 1L, 998877665544L, generation))
        assertNull(store.consumeAlarm(key, 1L, 998877665544L, generation))
        store.delete(mapOf("id" to key, "expectedRevision" to 1L))
        assertNull(store.scheduleSnapshot(key))
        rejected("NOT_FOUND") { store.getItem(key) }
        rejected("ID_TOMBSTONED") { store.create(mapOf("id" to key, "title" to "复活")) }
        assertNotNull(store.snapshot().tasks.first { it.id == key }.deletedAt)
    }

    @Test fun invalidCivilTimeAndTamperedFileFailClosed() {
        rejected("DST_GAP") {
            create("跳时", mapOf("dueDate" to "2027-03-14",
                "dueTime" to "02:30", "zone" to "America/New_York"))
        }
        val item = create()
        val before = primary().readText()
        primary().writeText(before.replace("数学练习", "物理练习"))
        rejected("TASK_FILE_HASH_MISMATCH") { store.getItem(item["id"] as String) }
        rejected("TASK_FILE_HASH_MISMATCH") {
            store.create(mapOf("id" to id(), "title" to "不可覆盖坏文件"))
        }
        assertTrue(primary().readText().contains("物理练习"))
    }

    @Test fun exportAndConfirmedRestoreRespectRevisionAndValidation() {
        val first = create()
        val export = store.exportJson()
        val version = store.snapshot().source.revision
        rejected("CONFIRMATION_REQUIRED") { store.restoreJson(export, version, false) }
        rejected("STALE_REVISION") { store.restoreJson(export, "9999", true) }
        assertTrue(store.restoreJson(export, version, true)["restored"] == true)
        assertEquals(first["id"], store.getItem(first["id"] as String)["id"])
        assertNotEquals(version, store.snapshot().source.revision)
        val snapshot = store.snapshot()
        assertEquals(PortableTodoJson.decode(export).tasks, snapshot.tasks)
    }

    @Test fun damagedPrimaryCanOnlyBeRecoveredWithEvidenceAndAnExplicitBackup() {
        val item = create("原始事项")
        val key = item["id"] as String
        val exported = store.exportJson()
        rejected("RECOVERY_REQUIRES_DAMAGED_FILE") {
            store.recoverCorruptJson(exported, true)
        }
        val damaged = primary().readText().replace("原始事项", "被篡改事项")
        primary().writeText(damaged)
        rejected("CONFIRMATION_REQUIRED") { store.recoverCorruptJson(exported, false) }
        val receipt = store.recoverCorruptJson(exported, true)
        assertEquals(true, receipt["recovered"])
        val name = receipt["evidenceName"] as String
        assertEquals(damaged, File(app.filesDir, "Tasks/recovery/$name").readText())
        assertEquals("原始事项", store.getItem(key)["title"])
        assertNotEquals(PortableTodoJson.decode(exported).snapshotId, store.snapshot().snapshotId)
        assertEquals("file_primary", store.snapshot().source.origin)
    }

    @Test fun cannotRestoreAnOlderSnapshotToReviveADeletedTask() {
        val item = create("即将删除")
        val backup = store.exportJson()
        val id = item["id"] as String
        store.delete(mapOf("id" to id, "expectedRevision" to 1L))
        rejected("RESTORE_TOMBSTONE_RESURRECTION") {
            store.restoreJson(backup, store.snapshot().source.revision, true)
        }
        assertNotNull(store.snapshot().tasks.first { it.id == id }.deletedAt)
    }

    @Test fun homeAndSearchAreDerivedFromCommittedFile() {
        val item = create(extra = mapOf("dueDate" to TodoStore.localDay()))
        val journal = store.homeJournal()
        assertTrue(journal.stamp.generation >= 1L)
        assertTrue(store.acknowledgeHome(journal.stamp))
        assertFalse(store.homeJournal().pending)
        val (focus, reminder) = store.homeFocusSnapshot(System.currentTimeMillis())
        assertEquals(listOf(item["id"]), focus.itemIds)
        assertEquals("missing", reminder.status)
        assertEquals(item["id"], store.recentTitleCandidates(5).single().id)
    }
}
