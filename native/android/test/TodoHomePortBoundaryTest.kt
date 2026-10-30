package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/** File-primary Todo to optional Home mirror. No source DB is ever opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class TodoHomePortBoundaryTest {
    private lateinit var app: Context
    private fun file() = File(app.filesDir, "Tasks/tasks.json")
    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        TodoStoreTestIsolation.reset()
        File(app.filesDir, "Tasks").deleteRecursively()
        for (name in listOf("omniflow_home_summary_v1", "omniflow_modules_v1",
            "omniflow_todo_preferences", "omniflow_todo_home_ack_v1")) {
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        HomeSnapshotStore.suspendVisibility()
        ModuleBuildProfile.invalidate()
    }
    @After fun finish() {
        TodoStoreTestIsolation.reset()
        File(app.filesDir, "Tasks").deleteRecursively()
        app.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE).edit().clear().commit()
        HomeSnapshotStore.suspendVisibility()
        ModuleBuildProfile.invalidate()
    }
    private fun create(store: TodoStore) = UUID.randomUUID().toString().also {
        store.create(mapOf("id" to it, "title" to "仅待办拥有的数据",
            "detail" to "正文不进入Home", "dueDate" to TodoStore.localDay()))
    }

    @Test fun noPrimaryFileNoLegacyDatabaseOrFakeHomeItems() {
        assertFalse(file().exists())
        assertFalse(TodoHomeSourcePortAdapter().reconcileExisting(app, System.currentTimeMillis()))
        assertFalse(file().exists())
        assertFalse(app.getDatabasePath("omniflow_tasks.db").exists())
    }

    @Test fun homeProjectionCanOnlyFollowCommittedFileGeneration() {
        val store = TodoStore.get(app)
        val id = create(store)
        assertTrue(file().isFile)
        val old = store.homeJournal()
        assertTrue(old.stamp.generation > 0L)
        assertEquals(id, store.homeFocusSnapshot(System.currentTimeMillis()).first.itemIds.first())
        store.edit(mapOf("id" to id, "expectedRevision" to 1L, "title" to "新版本"))
        val new = store.homeJournal()
        assertTrue(new.stamp.generation > old.stamp.generation)
        assertFalse(store.acknowledgeHome(old.stamp))
        assertEquals("新版本", store.getItem(id)["title"])
    }

    @Test fun completedTaskCannotValidateAnOldHomeClick() {
        val store = TodoStore.get(app)
        val id = create(store)
        val adapter = TodoHomeSourcePortAdapter()
        val now = System.currentTimeMillis()
        assertTrue(adapter.validateOpen(app, id, null, now))
        store.complete(mapOf("id" to id, "expectedRevision" to 1L, "completed" to true))
        assertFalse(adapter.validateOpen(app, id, null, now))
        assertTrue(store.homeFocusSnapshot(now).first.itemIds.isEmpty())
    }

    @Test fun deletedTaskCannotBeOpenedFromStaleHomeMirror() {
        val store = TodoStore.get(app)
        val id = create(store)
        val adapter = TodoHomeSourcePortAdapter()
        assertTrue(adapter.validateOpen(app, id, null, System.currentTimeMillis()))
        store.delete(mapOf("id" to id, "expectedRevision" to 1L))
        assertFalse(store.homeFocusSnapshot(System.currentTimeMillis()).first.itemIds.contains(id))
        // A stale cached Home ID always fails its authoritative Todo recheck.
        assertFalse(runCatching {
            adapter.validateOpen(app, id, null, System.currentTimeMillis())
        }.getOrDefault(false))
    }
}
