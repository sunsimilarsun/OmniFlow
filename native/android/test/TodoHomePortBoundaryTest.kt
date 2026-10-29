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
import java.util.UUID

/** Real SQLite journal and mirror checks across the optional Core contracts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class TodoHomePortBoundaryTest {
    private lateinit var app: Context
    private val installedCache = ModuleBuildProfile::class.java
        .getDeclaredField("installedCache").apply { isAccessible = true }
    private var originalInstalled: Any? = null
    private val allModules get() = ModuleCatalog.modules.map { it.id }.toSet()

    // Models the process-local membership cache of a different signed build.
    // This does not enable unsupported user switches or alter production gates.
    private fun withInstalledModules(ids: Set<String>) { installedCache.set(null, ids) }

    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        originalInstalled = installedCache.get(null)
        withInstalledModules(allModules)
        TodoStoreTestIsolation.reset()
        app.deleteDatabase("omniflow_tasks.db")
        for (name in listOf("omniflow_home_summary_v1", "omniflow_modules_v1",
            "omniflow_todo_preferences")) {
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        HomeSnapshotStore.suspendVisibility()
    }

    @After fun finish() {
        TodoStoreTestIsolation.reset()
        app.deleteDatabase("omniflow_tasks.db")
        app.getSharedPreferences("omniflow_modules_v1", Context.MODE_PRIVATE).edit().clear().commit()
        HomeSnapshotStore.suspendVisibility()
        installedCache.set(null, originalInstalled)
    }

    private fun create(store: TodoStore): String = UUID.randomUUID().toString().also { id ->
        store.create(mapOf("id" to id, "title" to "仅待办拥有的数据",
            "detail" to "正文不进入Home", "dueDate" to TodoStore.localDay()))
    }

    @Test fun homeReconcileNeverCreatesAnAbsentTodoDatabase() {
        assertFalse(app.getDatabasePath("omniflow_tasks.db").exists())
        assertFalse(HomeFocusNativePublisher.reconcileExisting(app).todos)
        assertFalse(app.getDatabasePath("omniflow_tasks.db").exists())
    }

    @Test fun absentHomeDoesNotBlockTodoCommitOrAcknowledgeAnUnpublishedGeneration() {
        withInstalledModules(allModules - "home")
        val store = TodoStore.get(app)
        val id = create(store)
        assertEquals("仅待办拥有的数据", store.getItem(id)["title"])
        assertTrue(store.homeJournal().pending)
        assertNull(HomeSnapshotStore.read(app).focus)
        withInstalledModules(allModules)
        assertTrue(TodoHomeProjectionPublisher.publishTodos(app, store))
        assertFalse(store.homeJournal().pending)
        assertEquals(listOf(id), HomeSnapshotStore.forDisplay(HomeSnapshotStore.read(app)).focus!!.todo.itemIds)
    }

    @Test fun absentTodoHidesItsOldHomeMirrorAndRejectsCachedClicks() {
        val store = TodoStore.get(app)
        val id = create(store)
        val cached = HomeSnapshotStore.forDisplay(HomeSnapshotStore.read(app)).focus!!
        assertEquals(listOf(id), cached.todo.itemIds)
        withInstalledModules(allModules - "todo")
        assertFalse(HomeFocusNativePublisher.reconcileExisting(app).todos)
        val visible = HomeSnapshotStore.forDisplay(HomeSnapshotStore.read(app)).focus!!
        assertTrue(visible.todo.itemIds.isEmpty())
        assertNull(HomeFocusNativePublisher.resolveClick(app,
            HomeCard("cached", HomeCardKind.TODAY_TODO), cached))
        assertEquals("仅待办拥有的数据", store.getItem(id)["title"])
    }

    @Test fun oldCapturedSourceCannotPublishOrAcknowledgeANewerTodoRevision() {
        val store = TodoStore.get(app)
        val id = create(store)
        val old = TodoHomeProjectionPublisher.captureTodos(app, store)!!
        store.edit(mapOf("id" to id, "expectedRevision" to 1L, "title" to "新版本",
            "dueDate" to TodoStore.localDay()))
        val current = store.homeJournal().stamp
        assertNotEquals(old.source, current)
        assertFalse(TodoHomeProjectionPublisher.publishTodoCapture(app, store, old))
        assertFalse(store.acknowledgeHome(old.source))
        assertEquals(current, store.homeJournal().stamp)
        assertEquals("新版本", store.getItem(id)["title"])
    }
}
