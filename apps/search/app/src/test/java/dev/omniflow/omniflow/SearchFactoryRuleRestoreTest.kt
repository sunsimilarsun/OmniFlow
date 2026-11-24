package dev.omniflow.omniflow

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BackupAtomicFileRenameShadow::class])
class SearchFactoryRuleRestoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val factory = NativeRouteStore.defaults()
    private val incoming = listOf(factory[3].copy(name = "首选来源"), factory[1])
    private val backup get() = SearchBackupStore.Bundle(mapOf("rules" to NativeRouteStore.encode(incoming)))

    private fun freshInstall(test: () -> Unit) {
        val job = FutureTask {
            NativeRouteStore.save(app, factory)
            OmniUiPreferences.write(app, SearchUiPreferences())
            SearchQuickActionStore.replace(app, SearchQuickActionStore.read(app), SearchQuickActionStore.defaults)
            test()
        }
        Thread(job, "factory-restore-test").start()
        try { job.get(30, TimeUnit.SECONDS) } catch (error: ExecutionException) { throw error.cause!! }
    }

    @Test fun normalMergeCanReachTheRuleLimitAndRejectsOnlyTheOverflow() = freshInstall {
        val count = SearchRuleLimits.COUNT - factory.size
        val additions = (1..count).map { factory.first().copy(id = "custom_$it", alias = "") }
        fun section(entries: List<NativeRouteStore.Rule>) =
            SearchBackupStore.Bundle(mapOf("rules" to NativeRouteStore.encode(entries)))
        val mode = SearchImportPolicy.Mode.KEEP_CURRENT
        val wanted = factory + additions
        SearchBackupStore.apply(app, SearchBackupStore.preview(app, section(additions), "rules", mode))
        assertEquals(wanted, NativeRouteStore.loadAll(app))
        val archive = SearchBackupStore.decode(SearchBackupStore.export(app, setOf("rules")))
        assertEquals(wanted, NativeRouteStore.decode(archive.sections.getValue("rules")))
        val overflow = additions.first().copy(id = "one_extra")
        assertThrows(IllegalArgumentException::class.java) {
            SearchBackupStore.preview(app, section(listOf(overflow)), "rules", mode)
        }
        assertEquals(wanted, NativeRouteStore.loadAll(app))
    }

    @Test fun exactRestoreHasItsOwnPreviewAndKeepsOtherPreferences() = freshInstall {
        val prefs = SearchUiPreferences(showSourceLabels = false, sourceIcons = mapOf("bing" to "chat"))
        OmniUiPreferences.write(app, prefs)
        assertTrue("rules" in SearchFactoryRestore.availableSections(app, backup))
        val preview = SearchFactoryRestore.preview(app, backup, "rules")
        assertEquals(setOf("google", "bilibili"), preview.rows.filter { it.change == SearchImportPolicy.Change.REMOVE }.map { it.key }.toSet())
        assertTrue(preview.note.contains("Google → 首选来源"))
        assertEquals(factory, NativeRouteStore.loadAll(app))
        SearchBackupStore.apply(app, preview)
        assertEquals(incoming, NativeRouteStore.loadAll(app))
        assertEquals(prefs, OmniUiPreferences.read(app))
        assertFalse("rules" in SearchFactoryRestore.availableSections(app, backup))
    }

    @Test fun editedRulesDefaultOrOrphanedLocalIconPreventExactRestore() = freshInstall {
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = "google"))
        assertFalse("rules" in SearchFactoryRestore.availableSections(app, backup))
        assertThrows(IllegalArgumentException::class.java) { SearchFactoryRestore.preview(app, backup, "rules") }
        OmniUiPreferences.write(app, SearchUiPreferences(sourceIcons = mapOf("google" to "chat")))
        assertFalse("rules" in SearchFactoryRestore.availableSections(app, backup))
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, factory.reversed())
        assertFalse("rules" in SearchFactoryRestore.availableSections(app, backup))
        assertThrows(IllegalArgumentException::class.java) { SearchFactoryRestore.preview(app, backup, "rules") }
        val ordinary = SearchBackupStore.preview(app, backup, "rules", SearchImportPolicy.Mode.KEEP_CURRENT)
        SearchBackupStore.apply(app, ordinary)
        assertEquals(factory.reversed(), NativeRouteStore.loadAll(app))
    }

    @Test fun equalRewriteAndLaterDefaultSelectionInvalidatePreview() = freshInstall {
        val staleRules = SearchFactoryRestore.preview(app, backup, "rules")
        NativeRouteStore.save(app, factory)
        assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.apply(app, staleRules) }
        val stalePrefs = SearchFactoryRestore.preview(app, backup, "rules")
        val prefs = SearchUiPreferences(defaultRuleId = "bing")
        OmniUiPreferences.write(app, prefs)
        assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.apply(app, stalePrefs) }
        assertEquals(factory, NativeRouteStore.loadAll(app))
        assertEquals(prefs, OmniUiPreferences.read(app))
    }

    private fun quickBackup(actions: List<SearchQuickActionStore.Entry>) =
        SearchBackupStore.Bundle(mapOf("quickActions" to SearchQuickActionStore.encode(actions)))

    @Test fun exactQuickActionsCanRestoreAnEmptyLayoutAndDeleteOnlyOneBundledAction() = freshInstall {
        val defaults = SearchQuickActionStore.defaults
        for (incoming in listOf(emptyList(), listOf(defaults.last()))) {
            SearchQuickActionStore.replace(app, SearchQuickActionStore.read(app), defaults)
            val data = quickBackup(incoming)
            assertEquals(setOf("quickActions"), SearchFactoryRestore.availableSections(app, data))
            val preview = SearchFactoryRestore.preview(app, data, "quickActions")
            assertEquals(defaults.size - incoming.size, preview.rows.count { it.change == SearchImportPolicy.Change.REMOVE })
            assertEquals(defaults, SearchQuickActionStore.read(app))
            SearchBackupStore.apply(app, preview)
            assertEquals(incoming, SearchQuickActionStore.read(app))
            assertFalse("quickActions" in SearchFactoryRestore.availableSections(app, data))
        }
    }

    @Test fun capacityIsMeasuredOnTheFinalExactLayoutAndOrderIsPreserved() = freshInstall {
        val incoming = (1..SearchQuickActionStore.LIMIT).map {
            SearchQuickActionStore.Entry(java.util.UUID(0L, it.toLong()).toString(), "应用 $it", "app", "test.app$it")
        }.reversed()
        val preview = SearchFactoryRestore.preview(app, quickBackup(incoming), "quickActions")
        assertEquals(SearchQuickActionStore.LIMIT, preview.rows.count { it.change == SearchImportPolicy.Change.ADD })
        SearchBackupStore.apply(app, preview)
        assertEquals(incoming, SearchQuickActionStore.read(app))
    }

    @Test fun quickActionPreviewIsInvalidatedByInterveningChangesEvenAfterReturningToDefaults() = freshInstall {
        val defaults = SearchQuickActionStore.defaults
        val incoming = quickBackup(emptyList())
        val preview = SearchFactoryRestore.preview(app, incoming, "quickActions")
        SearchQuickActionStore.replace(app, defaults, defaults.reversed())
        assertFalse("quickActions" in SearchFactoryRestore.availableSections(app, incoming))
        assertThrows(IllegalArgumentException::class.java) { SearchFactoryRestore.preview(app, incoming, "quickActions") }
        SearchQuickActionStore.replace(app, defaults.reversed(), defaults)
        assertThrows(IllegalArgumentException::class.java) { SearchBackupStore.apply(app, preview) }
        assertEquals(defaults, SearchQuickActionStore.read(app))
    }
}
