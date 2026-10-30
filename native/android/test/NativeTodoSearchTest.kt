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
import java.util.UUID

/** Test source only, pending the user's consolidated Kotlin/Android acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class NativeTodoSearchTest {
    private lateinit var context: Context

    @Before fun isolateStore() {
        context = ApplicationProvider.getApplicationContext()
        TodoStoreTestIsolation.reset()
        java.io.File(context.filesDir, "Tasks").deleteRecursively()
        context.getSharedPreferences("omniflow_todo_schedule_cache_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After fun closeStore() {
        try { TodoStoreTestIsolation.reset() }
        finally { if (::context.isInitialized) java.io.File(context.filesDir, "Tasks").deleteRecursively() }
    }

    @Test fun titleProjectionQueriesRealStoreWithoutReadingDetailsOrFakeItems() {
        val store = TodoStore.get(context)
        val id = UUID.randomUUID().toString()
        val token = id.substring(0, 8)
        val task = "复习计划_$token"
        store.create(mapOf(
            "id" to id,
            "title" to task,
            "detail" to "仅存在于正文的唯一关键词$token"
        ))

        val titleOnly = store.searchTitleCandidates(token, 12)
        val found = titleOnly.single { it.id == id }
        assertEquals(task, found.title)
        assertFalse(found.completed)
        assertNull(found.dueDate)
        assertTrue(store.searchTitleCandidates("仅存在于正文的唯一关键词$token", 12)
            .none { it.id == id })

        // An exact UUID is always required to navigate to a selected task.
        assertEquals(id, TodoStore.validId(found.id))
        val phonetic = NativeTodoSuggestions.search(context, "fuxijihua$token",
            cancellation = null,
            reading = { title -> if (title == task) "fu xi ji hua $token" else null })
        assertTrue(phonetic.hits.any { it.id == id && it.matchType == "拼音全拼" })
        assertEquals("ready", phonetic.status)
        assertTrue(SearchScopes().allows("todo"))
        assertFalse(SearchScopes(todos = false).allows("todo"))
    }
}

/** Robolectric destroys native SQLite pointers between tests while the Kotlin
 * singleton can survive in the reused sandbox. Reset only this test fixture,
 * on the same worker as the test; production's singleton lifecycle is unchanged.
 */
internal object TodoStoreTestIsolation {
    fun reset() = synchronized(TodoStore.Companion) {
        val field = TodoStore::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val previous = field.get(null) as? TodoStore
        try {
            previous?.close()
        } catch (stale: IllegalStateException) {
            // A sandbox already destroyed this old handle. Never suppress an
            // unrelated close failure or a failure inside a business assertion.
            if (!stale.message.orEmpty().startsWith("Illegal connection pointer")) throw stale
        } finally {
            field.set(null, null)
        }
    }
}
