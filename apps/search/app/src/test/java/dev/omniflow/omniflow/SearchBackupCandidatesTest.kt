package dev.omniflow.omniflow

import android.content.Context
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SearchBackupCandidatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val adapters = SearchBackupCandidates.ADAPTERS
    private val shortcuts = SearchBackupCandidates.SHORTCUTS
    private val keep = SearchImportPolicy.Mode.KEEP_CURRENT
    private val replace = SearchImportPolicy.Mode.REPLACE_CONFLICTS

    private fun worker(block: () -> Unit) {
        val job = FutureTask(block)
        Thread(job, "candidate-backup-test").start()
        try {
            job.get(30, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw error.cause!!
        }
    }

    private fun candidate(id: String, name: String) =
        JSONObject().put("id", id).put("name", name).put("packageName", "test.search.target")

    private fun adapter(id: String, name: String) = candidate(id, name)
        .put("urlTemplate", "https://example.org/$id?q={query}")
        .put("evidence", "user_supplied").put("referenceUrl", "")

    private fun shortcut(id: String, name: String) = candidate(id, name)
        .put("uri", "targetdemo://action/$id")

    private fun library(field: String, vararg rows: JSONObject) =
        JSONObject().put("schemaVersion", 1).put(field, JSONArray(rows.toList())).toString()

    @Before fun clearLibraries() {
        listOf("search_app_adapters_v1", "search_app_shortcut_candidates_v1").forEach {
            check(app.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit())
        }
        SearchImportedShortcutRegistry.load(app)
    }

    private fun export() = SearchBackupStore.decode(SearchBackupStore.export(app, setOf(adapters, shortcuts)))

    @Test fun bothLibrariesRoundTripWithoutPromotingCandidatesOrExportingBuiltIns() = worker {
        val initialRules = NativeRouteStore.loadAll(app)
        val a = library("adapters", adapter("my-search", "我的搜索"))
        val s = library("shortcuts", shortcut("my-shortcut", "我的快捷入口"))
        SearchAppAdapterRegistry.replaceCustom(app, a)
        SearchImportedShortcutRegistry.replaceCustom(app, s)
        val bundle = export()
        assertEquals(setOf(adapters, shortcuts), bundle.sections.keys)
        assertEquals(SearchAppAdapterRegistry.parse(a), SearchAppAdapterRegistry.parse(bundle.sections.getValue(adapters)))
        clearLibraries()
        bundle.sections.keys.forEach { key ->
            val plan = SearchBackupStore.preview(app, bundle, key, keep)
            assertEquals(SearchImportPolicy.Change.ADD, plan.rows.single().change)
            SearchBackupStore.apply(app, plan)
            val repeat = SearchBackupStore.preview(app, bundle, key, keep)
            assertEquals(SearchImportPolicy.Change.SAME, repeat.rows.single().change)
        }
        assertEquals(SearchAppAdapterRegistry.parse(a), SearchAppAdapterRegistry.parse(SearchAppAdapterRegistry.exportCustom(app)))
        assertEquals(SearchImportedShortcutRegistry.parse(s), SearchImportedShortcutRegistry.load(app).entries)
        assertEquals(initialRules, NativeRouteStore.loadAll(app))
    }

    @Test fun conflictsKeepOrReplaceOnlySameIdAndDoNotReorderUnrelatedCandidates() = worker {
        val backup = library("shortcuts", shortcut("book", "备份名称"), shortcut("new-item", "新增"))
        val current = library("shortcuts", shortcut("book", "本机名称"), shortcut("local-only", "仅本机"))
        SearchImportedShortcutRegistry.replaceCustom(app, backup)
        val bundle = export()
        SearchImportedShortcutRegistry.replaceCustom(app, current)
        val first = SearchBackupStore.preview(app, bundle, shortcuts, keep)
        assertEquals(listOf(SearchImportPolicy.Change.CONFLICT, SearchImportPolicy.Change.ADD), first.rows.map { it.change })
        SearchBackupStore.apply(app, first)
        assertEquals(listOf("本机名称", "仅本机", "新增"), SearchImportedShortcutRegistry.load(app).entries.map { it.name })
        SearchBackupStore.apply(app, SearchBackupStore.preview(app, bundle, shortcuts, replace))
        assertEquals(listOf("备份名称", "仅本机", "新增"), SearchImportedShortcutRegistry.load(app).entries.map { it.name })
    }

    @Test fun staleCandidatePreviewsAreRejectedEvenAfterAnEqualImport() = worker {
        val a = library("adapters", adapter("my-search", "查询"))
        val s = library("shortcuts", shortcut("my-shortcut", "入口"))
        SearchAppAdapterRegistry.replaceCustom(app, a)
        SearchImportedShortcutRegistry.replaceCustom(app, s)
        val bundle = export()
        val plans = listOf(adapters, shortcuts).map { SearchBackupStore.preview(app, bundle, it, keep) }
        SearchAppAdapterRegistry.replaceCustom(app, a)
        SearchImportedShortcutRegistry.replaceCustom(app, s)
        for (plan in plans) assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.apply(app, plan) }
    }

    @Test fun rejectsTargetCollisionAcrossIdsAtPreview() = worker {
        val a = library("adapters", adapter("old-id", "原库"))
        val incoming = library("adapters", adapter("old-id", "备份").put("id", "other-id"))
        SearchAppAdapterRegistry.replaceCustom(app, incoming)
        val bundle = export()
        SearchAppAdapterRegistry.replaceCustom(app, a)
        assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.preview(app, bundle, adapters, replace) }
        assertEquals(a, SearchAppAdapterRegistry.exportCustom(app))
    }
}
