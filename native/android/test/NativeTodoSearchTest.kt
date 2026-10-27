package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** Test source only, pending the user's consolidated Kotlin/Android acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
internal class NativeTodoSearchTest {
    @Test fun titleProjectionQueriesRealStoreWithoutReadingDetailsOrFakeItems() {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
