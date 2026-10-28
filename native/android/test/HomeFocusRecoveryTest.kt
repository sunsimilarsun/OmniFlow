package dev.omniflow.omniflow

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import dev.omniflow.omniflow.content.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.TimeZone
import java.util.UUID

/** Faults target the derived cache only. Real source commits, journal rows,
 * close/reopen, CAS acknowledgements and old-schema upgrades execute on SQLite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class HomeFocusRecoveryTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    private lateinit var app: Application
    private lateinit var fault: CacheFaultContext
    private lateinit var store: TodoStore
    private lateinit var database: ContentDatabase
    private lateinit var repo: ContentRepository

    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        resetContentSingleton()
        TodoStoreTestIsolation.reset()
        app.deleteDatabase(ContentDatabase.NAME)
        app.deleteDatabase("omniflow_tasks.db")
        app.getSharedPreferences("omniflow_home_summary_v1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("omniflow_todo_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        HomeSnapshotStore.suspendVisibility()
        fault = CacheFaultContext(app)
        store = TodoStore.get(fault)
        database = ContentDatabase.instance(fault)
        repo = ContentRepository(database)
    }

    @After fun close() {
        if (::fault.isInitialized) fault.allowedCommits = null
        try { resetContentSingleton() }
        finally {
            TodoStoreTestIsolation.reset()
            if (::app.isInitialized) {
                app.deleteDatabase(ContentDatabase.NAME)
                app.deleteDatabase("omniflow_tasks.db")
                app.deleteDatabase("home_other_store.db")
            }
        }
    }

    private fun raw() = HomeSnapshotStore.read(app)
    private fun visible() = HomeSnapshotStore.forDisplay(raw())
    private fun memoJournal(): HomeProjectionJournalState {
        val row = requireNotNull(database.contentDao().homeJournal())
        return HomeProjectionJournalState(HomeProjectionStamp(row.storeId, row.generation), row.acknowledgedGeneration)
    }
    private fun draft(title: String) = mapOf("kind" to "note", "title" to title,
        "body" to "完整正文\n保留第二行", "bodyFormat" to "markdown",
        "bodyState" to "user_authored", "bodyCoverage" to "full", "tags" to listOf("保留标签"))
    private fun command(method: String, args: Map<String, Any?>) =
        repo.execute(method, args, UUID.randomUUID().toString())
    private fun revision(id: String) = repo.execute("get", mapOf("itemId" to id))["revision"] as Long
    private fun memo(title: String = "私密标题"): String {
        val id = command("create", mapOf("content" to draft(title),
            "source" to mapOf("owner" to "user", "sourceKey" to UUID.randomUUID().toString())))["itemId"] as String
        command("setFlags", mapOf("itemId" to id, "expectedRevision" to revision(id), "favorite" to true))
        return id
    }
    private fun todo(title: String = "原待办", extra: Map<String, Any?> = emptyMap()): String {
        val id = UUID.randomUUID().toString()
        store.create(mapOf("id" to id, "title" to title, "detail" to "完整待办说明",
            "dueDate" to TodoStore.localDay()) + extra)
        return id
    }
    private fun reopenContent() {
        resetContentSingleton()
        database = ContentDatabase.instance(fault)
        repo = ContentRepository(database)
    }

    @Test fun committedDeleteWithFailedCacheRemainsPendingAndNeverDisplaysOldTitleAfterRestart() {
        val id = memo()
        val before = memoJournal()
        assertEquals("私密标题", visible().focus!!.memos.single().title)
        fault.allowedCommits = 0
        val result = command("delete", mapOf("itemId" to id, "expectedRevision" to revision(id)))
        assertEquals(true, result["deleted"])
        assertEquals(before.stamp.generation + 1, memoJournal().stamp.generation)
        assertEquals(before.acknowledged, memoJournal().acknowledged)
        assertTrue(memoJournal().pending)
        // Both eager redaction and publication failed. Persistent old cache is
        // deliberately retained here to test the fail-closed display lease.
        assertEquals("私密标题", raw().focus!!.memos.single().title)
        assertTrue(visible().focus!!.memos.isEmpty())
        HomeSnapshotStore.suspendVisibility()
        reopenContent()
        assertTrue(memoJournal().pending)
        assertTrue(visible().focus!!.memos.isEmpty())
        fault.allowedCommits = null
        assertTrue(HomeFocusNativePublisher.reconcileExisting(fault).memos)
        assertFalse(memoJournal().pending)
        assertTrue(raw().focus!!.memos.isEmpty())
        assertTrue(visible().focus!!.memos.isEmpty())
    }

    @Test fun archiveAndUnfavoritePersistRedactionBeforeSourceMutationAndRecoverIdempotently() {
        val id = memo()
        fault.allowedCommits = 1 // eager redaction commits; post-source publication fails
        command("setNoteArchived", mapOf("itemId" to id, "expectedRevision" to revision(id), "archived" to true))
        assertTrue(raw().focus!!.memos.isEmpty())
        assertTrue(memoJournal().pending)
        HomeSnapshotStore.suspendVisibility()
        fault.allowedCommits = null
        HomeFocusNativePublisher.reconcileExisting(fault)
        assertFalse(memoJournal().pending)
        command("setNoteArchived", mapOf("itemId" to id, "expectedRevision" to revision(id), "archived" to false))
        assertEquals(id, visible().focus!!.memos.single().itemId)
        fault.allowedCommits = 1
        command("setFlags", mapOf("itemId" to id, "expectedRevision" to revision(id), "favorite" to false))
        assertTrue(raw().focus!!.memos.isEmpty())
        assertTrue(memoJournal().pending)
        val generation = memoJournal().stamp
        fault.allowedCommits = null
        repeat(2) { assertTrue(HomeFocusNativePublisher.reconcileExisting(fault).memos) }
        assertEquals(generation, memoJournal().stamp)
        assertFalse(memoJournal().pending)
        assertTrue(visible().focus!!.memos.isEmpty())
    }

    @Test fun todoPendingSurvivesReopenAndOldCaptureCannotAcknowledgeNewRevision() {
        val id = todo()
        val old = HomeFocusNativePublisher.captureTodos(store)
        val before = store.homeJournal()
        fault.allowedCommits = 0
        val edited = store.edit(mapOf("id" to id, "expectedRevision" to 1L,
            "title" to "新待办", "dueDate" to TodoStore.localDay()))
        assertEquals("新待办", (edited["item"] as Map<*, *>)["title"])
        assertTrue(store.homeJournal().pending)
        assertFalse(HomeFocusNativePublisher.publishTodoCapture(fault, store, old))
        assertFalse(store.acknowledgeHome(old.source))
        assertEquals(before.acknowledged, store.homeJournal().acknowledged)
        HomeSnapshotStore.suspendVisibility()
        TodoStoreTestIsolation.reset()
        store = TodoStore.get(fault)
        assertEquals(before.stamp.storeId, store.homeJournal().stamp.storeId)
        assertTrue(store.homeJournal().pending)
        assertEquals("新待办", store.getItem(id)["title"])
        assertTrue(visible().focus!!.todo.itemIds.isEmpty())
        fault.allowedCommits = null
        assertTrue(HomeFocusNativePublisher.reconcileExisting(fault).todos)
        assertFalse(store.homeJournal().pending)
        assertEquals(listOf(id), visible().focus!!.todo.itemIds)
        assertEquals(listOf("新待办"), visible().focus!!.todo.upcoming)
    }

    @Test fun todoDeleteRedactsDurablyAndScheduleOnlyWritesHaveTransactionalGenerations() {
        val id = todo()
        fault.allowedCommits = 1
        assertEquals(true, store.delete(mapOf("id" to id, "expectedRevision" to 1L))["deleted"])
        assertTrue(raw().focus!!.todo.upcoming.isEmpty())
        assertTrue(store.homeJournal().pending)
        fault.allowedCommits = null
        HomeFocusNativePublisher.reconcileExisting(fault)
        assertFalse(store.homeJournal().pending)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        TodoReminders.setOptedIn(fault, true)
        val future = todo("调度事项", mapOf("dueDate" to TodoStore.shiftDay(TodoStore.localDay(), "daily"),
            "dueTime" to "12:00", "zone" to TimeZone.getDefault().id, "remind" to true))
        val trigger = System.currentTimeMillis() + 3600_000L
        val beforeSchedule = store.homeJournal()
        store.scheduleMark(future, 1, trigger, "scheduled_inexact")
        assertEquals(beforeSchedule.stamp.generation + 1, store.homeJournal().stamp.generation)
        assertTrue(store.homeJournal().pending)
        HomeFocusNativePublisher.publishTodos(fault, store)
        assertEquals(future, visible().focus!!.nextReminder.itemId)
        val beforeFire = store.homeJournal()
        assertNotNull(store.consumeAlarm(future, 1, trigger))
        assertEquals(beforeFire.stamp.generation + 1, store.homeJournal().stamp.generation)
        assertTrue(store.homeJournal().pending)
        assertEquals("missing", visible().focus!!.nextReminder.status)
        HomeFocusNativePublisher.publishTodos(fault, store)
        assertEquals("missing", visible().focus!!.nextReminder.status)
        assertFalse(store.homeJournal().pending)
    }

    @Test fun failedSourceTransactionsDoNotAdvanceOrAcknowledgeNewJournalVersions() {
        val id = memo()
        val before = memoJournal()
        try {
            command("setFlags", mapOf("itemId" to id, "expectedRevision" to 999L, "favorite" to false))
            fail("expected revision conflict")
        } catch (expected: ContentRejected) { assertEquals("REVISION_CONFLICT", expected.code) }
        assertEquals(before, memoJournal())
        assertEquals(true, repo.execute("get", mapOf("itemId" to id))["favorite"])
        val task = todo()
        val beforeTask = store.homeJournal()
        try {
            store.edit(mapOf("id" to task, "expectedRevision" to 999L, "title" to "未提交"))
            fail("expected stale revision")
        } catch (expected: TodoRejected) { assertEquals("STALE_REVISION", expected.code) }
        assertEquals(beforeTask, store.homeJournal())
        assertEquals("原待办", store.getItem(task)["title"])
    }

    @Test fun memoOldCaptureAndOldAcknowledgementCannotClearNewPending() {
        val id = memo()
        val capture = HomeFocusNativePublisher.captureMemos(database)
        fault.allowedCommits = 0
        command("update", mapOf("itemId" to id, "expectedRevision" to revision(id), "content" to draft("新标题")))
        assertTrue(memoJournal().pending)
        assertFalse(HomeFocusNativePublisher.publishMemoCapture(fault, database, capture))
        assertEquals(0, database.contentDao().acknowledgeHomeGeneration(capture.source.storeId, capture.source.generation))
        assertTrue(memoJournal().pending)
        fault.allowedCommits = null
        HomeFocusNativePublisher.reconcileExisting(fault)
        assertEquals("新标题", visible().focus!!.memos.single().title)
        assertFalse(memoJournal().pending)
    }

    @Test fun reopenedStoreWithSameGenerationRequiresFreshCaptureAndCannotUseOldInstanceToken() {
        val id = memo("来源A")
        val oldData = raw()
        val old = HomeFocusNativePublisher.captureMemos(database)
        val generation = memoJournal().stamp
        HomeSnapshotStore.suspendVisibility()
        resetContentSingleton()
        // A restored DB can retain the same private UUID/generation. Neither
        // those counters nor the old in-memory Data may authorize its old title.
        SQLiteDatabase.openDatabase(app.getDatabasePath(ContentDatabase.NAME).path, null,
            SQLiteDatabase.OPEN_READWRITE).use { restored ->
            restored.execSQL("UPDATE content_item SET title=? WHERE item_id=?", arrayOf("替换后的标题", id))
        }
        reopenContent()
        assertEquals(generation, memoJournal().stamp)
        assertTrue(visible().focus!!.memos.isEmpty())
        assertFalse(HomeFocusNativePublisher.publishMemoCapture(fault, database, old))
        val second = ContentDatabase.open(fault, "home_other_store.db")
        try {
            val secondCapture = HomeFocusNativePublisher.captureMemos(second)
            assertNotEquals(generation.storeId, secondCapture.source.storeId)
            assertFalse(HomeFocusNativePublisher.publishMemoCapture(fault, second, old))
        } finally { second.close() }
        assertTrue(HomeFocusNativePublisher.reconcileExisting(fault).memos)
        assertEquals(generation, raw().memoSource)
        assertEquals("替换后的标题", visible().focus!!.memos.single().title)
        assertTrue(HomeSnapshotStore.forDisplay(oldData).focus!!.memos.isEmpty())
    }

    @Test fun recoveryDoesNotCreateAbsentSourceDatabasesOrShowUnverifiedPersistedTitles() {
        memo()
        HomeSnapshotStore.suspendVisibility()
        resetContentSingleton()
        TodoStoreTestIsolation.reset()
        app.deleteDatabase(ContentDatabase.NAME)
        app.deleteDatabase("omniflow_tasks.db")
        val result = HomeFocusNativePublisher.reconcileExisting(fault)
        assertFalse(result.todos)
        assertFalse(result.memos)
        assertFalse(app.getDatabasePath(ContentDatabase.NAME).exists())
        assertFalse(app.getDatabasePath("omniflow_tasks.db").exists())
        assertTrue(visible().focus!!.memos.isEmpty())
    }

    @Test fun roomV3UpgradePreservesBusinessRowsTagsSourcesAndKnownPortableCaptures() {
        val id = memo("升级保留")
        val before = repo.execute("get", mapOf("itemId" to id))
        val tags = database.contentDao().tags(id)
        val sources = database.contentDao().sources(id)
        resetContentSingleton()
        // The v3 business tables are byte-for-byte unchanged in v4. Remove only
        // the new private table and restore the checked-in v3 Room identity.
        SQLiteDatabase.openDatabase(app.getDatabasePath(ContentDatabase.NAME).path, null,
            SQLiteDatabase.OPEN_READWRITE).use { old ->
            old.execSQL("DROP TABLE home_projection_journal")
            old.execSQL("UPDATE room_master_table SET identity_hash='7f887c973647b860e9e570b2320faa10' WHERE id=42")
            old.version = 3
        }
        database = ContentDatabase.instance(fault)
        repo = ContentRepository(database)
        assertEquals(before, repo.execute("get", mapOf("itemId" to id)))
        assertEquals(tags, database.contentDao().tags(id))
        assertEquals(sources, database.contentDao().sources(id))
        assertEquals(4, database.openHelper.writableDatabase.version)
        val notes = S01LegacyNoteRoomSnapshot(database).capture()
        assertEquals(4, notes.schemaVersion)
        assertEquals(4, S01LegacyNoteAudit.audit(notes).schemaVersion)
        val bundle = S01LegacyNoteContinuityCodec.encode(notes.notes.single())
        assertFalse(bundle.supplement.contains("home_projection_journal"))
        assertEquals(4, S02LegacyRoomSnapshot(database).capture().evidence.sourceSchemaVersion)
        assertTrue(HomeFocusNativePublisher.reconcileExisting(fault).memos)
    }

    @Test fun todoV1UpgradeRetainsIdsAllBusinessFieldsAndScheduleWhilePortableDataOmitsJournal() {
        val id = todo("升级待办", mapOf("tags" to listOf("标签"), "priority" to 3,
            "dueDate" to TodoStore.shiftDay(TodoStore.localDay(), "daily"),
            "dueTime" to "12:00", "zone" to TimeZone.getDefault().id, "remind" to true))
        store.scheduleMark(id, 1, System.currentTimeMillis() + 3600_000L, "scheduled_inexact")
        val before = store.getItem(id)
        TodoStoreTestIsolation.reset()
        SQLiteDatabase.openDatabase(app.getDatabasePath("omniflow_tasks.db").path, null,
            SQLiteDatabase.OPEN_READWRITE).use { old ->
            old.execSQL("DROP TABLE todo_home_projection_journal")
            old.version = 1
        }
        store = TodoStore.get(fault)
        assertEquals(2, store.readableDatabase.version)
        assertEquals(before, store.getItem(id))
        assertTrue(store.homeJournal().pending)
        val capture = PortableTodoLegacySqliteCapture.capture(store.readableDatabase)
        assertEquals(2, capture.dbVersion)
        assertEquals(1, capture.declaredTaskCount)
        val inspected = PortableTodoLegacyAudit.inspect(capture)
        assertTrue(inspected.blockers.isEmpty())
        val exported = PortableTodoJson.encode(requireNotNull(inspected.snapshotCandidate))
        assertFalse(exported.contains("home_projection_journal"))
        assertFalse(exported.contains(store.homeJournal().stamp.storeId))
    }

    private class CacheFaultContext(base: Context) : ContextWrapper(base) {
        var allowedCommits: Int? = null
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val prefs = super.getSharedPreferences(name, mode)
            if (name != "omniflow_home_summary_v1") return prefs
            return object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val editor = prefs.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            editor.putString(key, value); return this
                        }
                        override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                            editor.putLong(key, value); return this
                        }
                        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                            editor.putBoolean(key, value); return this
                        }
                        override fun commit(): Boolean {
                            allowedCommits?.let {
                                if (it <= 0) return false
                                allowedCommits = it - 1
                            }
                            return editor.commit()
                        }
                    }
                }
            }
        }
    }

    private fun resetContentSingleton() = synchronized(ContentDatabase.Companion) {
        val field = ContentDatabase::class.java.getDeclaredField("singleton").apply { isAccessible = true }
        val previous = field.get(null) as? ContentDatabase
        try { previous?.close() }
        catch (stale: IllegalStateException) {
            if (!stale.message.orEmpty().startsWith("Illegal connection pointer")) throw stale
        } finally { field.set(null, null) }
    }
}
