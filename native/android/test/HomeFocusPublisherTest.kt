package dev.omniflow.omniflow

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import dev.omniflow.omniflow.content.ContentDatabase
import dev.omniflow.omniflow.content.ContentRepository
import dev.omniflow.omniflow.content.RoomWorkerRule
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
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

/** Source -> committed writer -> persisted Home cache -> exact-ID click checks.
 * Real SQLite/Room, real scheduler adapter; no replacement lists or mock receipts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class HomeFocusPublisherTest {
    @get:Rule val worker: TestRule = RoomWorkerRule()
    private lateinit var app: Application
    private lateinit var store: TodoStore
    private lateinit var database: ContentDatabase
    private lateinit var repo: ContentRepository
    private val name = "omniflow_home_focus_test.db"

    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        TodoStoreTestIsolation.reset()
        app.deleteDatabase("omniflow_tasks.db")
        app.getSharedPreferences("omniflow_home_summary_v1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("omniflow_todo_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        store = TodoStore.get(app)
        store.writableDatabase.delete("todo_schedule", null, null)
        store.writableDatabase.delete("todo_items", null, null)
        app.deleteDatabase(name)
        database = ContentDatabase.open(app, name)
        repo = ContentRepository(database)
    }

    @After fun finish() {
        try {
            if (::database.isInitialized) database.close()
        } finally {
            TodoStoreTestIsolation.reset()
            if (::app.isInitialized) {
                app.deleteDatabase(name)
                app.deleteDatabase("omniflow_tasks.db")
            }
        }
    }

    private fun focus() = requireNotNull(HomeSnapshotStore.read(app).focus)
    private fun newTodo(title: String, day: String? = TodoStore.localDay(),
        extra: Map<String, Any?> = emptyMap()): String {
        val id = UUID.randomUUID().toString()
        store.create(mapOf("id" to id, "title" to title, "dueDate" to day) + extra)
        return id
    }
    private fun content(title: String) = mapOf("kind" to "note", "title" to title,
        "body" to "私密正文不会进入Home快照", "bodyState" to "user_authored", "bodyCoverage" to "full")
    private fun command(method: String, args: Map<String, Any?>): Map<String, Any?> =
        repo.execute(method, args, UUID.randomUUID().toString())
    private fun newMemo(title: String): String = command("create", mapOf("content" to content(title)))["itemId"] as String
    private fun revision(id: String) = repo.execute("get", mapOf("itemId" to id))["revision"] as Long
    private fun favorite(id: String, enabled: Boolean = true) = command("setFlags",
        mapOf("itemId" to id, "expectedRevision" to revision(id), "favorite" to enabled))
    private fun card(kind: HomeCardKind, id: String? = null) = HomeCard("focus-test", kind, id)

    @Test fun todoCommitsPublishCountsExactIdsAndRejectRolledBackEdits() {
        val id = newTodo("今日\n复习")
        newTodo("无日期", null)
        newTodo("未来", TodoStore.shiftDay(TodoStore.localDay(), "daily"))
        val before = focus()
        assertEquals(1, before.todo.incompleteCount)
        assertEquals(listOf(id), before.todo.itemIds)
        assertEquals(listOf("今日 复习"), before.todo.upcoming)
        assertEquals(HomeFocusOpenTarget("todos", id),
            HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.TODAY_TODO), before))
        try {
            store.edit(mapOf("id" to id, "expectedRevision" to 999L, "title" to "未提交"))
            fail("stale write must fail")
        } catch (expected: TodoRejected) { assertEquals("STALE_REVISION", expected.code) }
        assertEquals(before, focus())
        store.complete(mapOf("id" to id, "expectedRevision" to 1L, "completed" to true))
        assertEquals(0, focus().todo.incompleteCount)
        assertTrue(focus().todo.itemIds.isEmpty())
        // A retained old cache can never open a completed task as today's task.
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.TODAY_TODO), before))
    }

    @Test fun repeatedCompletionAndDeletionDoNotRetargetAnOldHomeCard() {
        val id = newTodo("每日任务", extra = mapOf("repeatRule" to "daily"))
        val cached = focus()
        val result = store.complete(mapOf("id" to id, "expectedRevision" to 1L, "completed" to true))
        val next = result["nextId"] as String
        assertNotEquals(id, next)
        assertEquals(0, focus().todo.incompleteCount)
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.TODAY_TODO), cached))
        val second = newTodo("将删除")
        val secondCache = focus()
        store.delete(mapOf("id" to second, "expectedRevision" to 1L))
        assertEquals(0, focus().todo.incompleteCount)
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.TODAY_TODO), secondCache))
    }

    @Test fun nextReminderComesFromCurrentScheduleAndClearsAfterFireOrOptOut() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val tomorrow = TodoStore.shiftDay(TodoStore.localDay(), "daily")
        val id = newTodo("真实提醒", tomorrow, mapOf("dueTime" to "12:00",
            "zone" to TimeZone.getDefault().id, "remind" to true))
        assertEquals("missing", focus().nextReminder.status)
        TodoReminders.setOptedIn(app, true)
        val scheduled = focus()
        assertEquals("ready", scheduled.nextReminder.status)
        assertEquals(id, scheduled.nextReminder.itemId)
        val trigger = store.getItem(id)["scheduledFor"] as Long
        assertEquals(trigger, scheduled.nextReminder.dueAt)
        assertEquals(HomeFocusOpenTarget("todos", id), HomeFocusNativePublisher.resolveClick(
            app, card(HomeCardKind.NEXT_REMINDER), scheduled))
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(HomeFocusNativePublisher.reminderAvailable(app, scheduled, System.currentTimeMillis()))
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.NEXT_REMINDER), scheduled))
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Receiver's real adapter consumes a matching current generation.
        TodoReminders.notifyIfCurrent(app, id, store.getItem(id)["revision"] as Long, trigger)
        assertEquals("fired", store.getItem(id)["scheduleState"])
        assertEquals("missing", focus().nextReminder.status)
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.NEXT_REMINDER), scheduled))
        store.snooze(mapOf("id" to id, "minutes" to 10))
        TodoReminders.reconcile(app, id)
        assertEquals(id, focus().nextReminder.itemId)
        assertTrue(focus().nextReminder.dueAt < trigger)
        TodoReminders.setOptedIn(app, false)
        assertEquals("missing", focus().nextReminder.status)
    }

    @Test fun memoFavoritesPublishAfterCommitAndArchiveDeleteOrUnfavoriteInvalidate() {
        val id = newMemo("真实备忘录")
        assertTrue(focus().memos.isEmpty())
        favorite(id)
        val initial = focus()
        assertEquals(listOf(id), initial.memos.map { it.itemId })
        assertEquals("", initial.memos.single().excerpt)
        // Historical B05 snapshots may still exist in private cache, but
        // no pinned memo can open a retired Room record in the new workspace.
        assertNull(HomeFocusNativePublisher.resolveClick(
            app, card(HomeCardKind.PINNED_MEMO, id), initial, memoDatabase = database))
        command("update", mapOf("itemId" to id, "expectedRevision" to revision(id), "content" to content("已改名")))
        assertEquals("已改名", focus().memos.single().title)
        command("setNoteArchived", mapOf("itemId" to id, "expectedRevision" to revision(id), "archived" to true))
        assertTrue(focus().memos.isEmpty())
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.PINNED_MEMO, id),
            initial, memoDatabase = database))
        command("setNoteArchived", mapOf("itemId" to id, "expectedRevision" to revision(id), "archived" to false))
        assertEquals(id, focus().memos.single().itemId)
        favorite(id, false)
        assertTrue(focus().memos.isEmpty())
        favorite(id)
        val cached = focus()
        command("delete", mapOf("itemId" to id, "expectedRevision" to revision(id)))
        assertTrue(focus().memos.isEmpty())
        assertNull(HomeFocusNativePublisher.resolveClick(app, card(HomeCardKind.PINNED_MEMO, id),
            cached, memoDatabase = database))
    }

    @Test fun projectionIsBoundedAndOpeningNotesSeedsExistingFavoriteData() {
        repeat(15) { favorite(newMemo("备忘录$it")) }
        assertEquals(12, focus().memos.size)
        repeat(5) { newTodo("任务$it") }
        assertEquals(5, focus().todo.incompleteCount)
        assertEquals(3, focus().todo.upcoming.size)
        assertEquals(3, focus().todo.itemIds.size)
        app.getSharedPreferences("omniflow_home_summary_v1", Context.MODE_PRIVATE).edit().clear().commit()
        repo.execute("list", mapOf("kind" to "note"))
        assertEquals(12, focus().memos.size)
        assertEquals("missing", focus().todo.status)
    }

    @Test fun legacyV1CannotEraseNativeIdsOrRenewTheOtherSlice() {
        val id = newTodo("真实任务")
        val memo = newMemo("真实收藏")
        favorite(memo)
        val now = System.currentTimeMillis()
        HomeSnapshotStore.updateMemoFocus(app, focus().memos, now - 2 * 86_400_000L)
        HomeFocusNativePublisher.publishTodos(app, store, now)
        val before = focus()
        assertTrue(before.isMemoStaleAt(now))
        assertFalse(before.isTodoStaleAt(now))
        HomeSnapshotStore.updateFocusCards(app, mapOf("schemaVersion" to 1, "updatedAt" to now + 1,
            "todo" to mapOf("status" to "ready", "incompleteCount" to 0, "overdueCount" to 0,
                "upcoming" to emptyList<String>()),
            "nextReminder" to mapOf("status" to "missing", "itemId" to null, "title" to "", "dueAt" to 0L),
            "memos" to emptyList<Map<String, Any?>>()))
        val after = focus()
        assertEquals(listOf(id), after.todo.itemIds)
        assertEquals(before.todoUpdatedAt, after.todoUpdatedAt)
        assertEquals(before.memosUpdatedAt, after.memosUpdatedAt)
        assertEquals(before.memos, after.memos)
        assertTrue(after.isMemoStaleAt(now + 1))
    }

    @Test fun snapshotWriteFailureCannotRollBackOrMisreportCommittedContent() {
        val id = newMemo("可保存")
        val before = focus()
        database.homeSnapshotContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val prefs = super.getSharedPreferences(name, mode)
                if (name != "omniflow_home_summary_v1") return prefs
                return object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = prefs.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                                editor.putString(key, value)
                                return this
                            }
                            override fun commit(): Boolean = false
                        }
                    }
                }
            }
        }
        val result = favorite(id)
        assertEquals(2L, result["revision"])
        assertEquals(true, repo.execute("get", mapOf("itemId" to id))["favorite"])
        assertEquals(before, focus())
        // Once storage is available, an explicit Notes read repairs this slice.
        database.homeSnapshotContext = app
        repo.execute("list", mapOf("kind" to "note"))
        assertEquals(id, focus().memos.single().itemId)
    }

    @Test fun localMidnightOrZoneChangeMakesYesterdayCountsStaleWithoutReadingDatabase() {
        newTodo("今日")
        val beforeMidnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        HomeFocusNativePublisher.publishTodos(app, store, beforeMidnight)
        val cached = focus()
        assertFalse(cached.isTodoStaleAt(beforeMidnight))
        assertTrue(cached.isTodoStaleAt(beforeMidnight + 120_000L))
        // Read-only staleness check does not advance/recalculate the persisted numbers.
        assertEquals(cached, focus())
        val zone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(if (zone.id == "UTC") "Asia/Tokyo" else "UTC"))
            assertTrue(cached.isTodoStaleAt(beforeMidnight))
        } finally { TimeZone.setDefault(zone) }
    }
}
