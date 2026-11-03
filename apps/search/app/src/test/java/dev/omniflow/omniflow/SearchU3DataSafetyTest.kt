package dev.omniflow.omniflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Backward-compatibility and failure-safe data policy checks. */
class SearchU3DataSafetyTest {
    private val old = NativeRouteStore.defaults()
    private val appended = old + NativeRouteStore.Rule("new-android-source",
        "新来源", "new", "https://example.org/?q={query}", "system")

    @Test fun bulkImportWithOneRuleChangeStillRejectsConcurrentAddition() {
        val imported = old.map { if (it.id == "google") it.copy(name = "谷歌") else it }
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(old, imported, appended,
                SearchRuleEditPolicy.Operation.REPLACE_ALL)
        }
        assertEquals(imported, SearchRuleEditPolicy.reconcile(old, imported, old,
            SearchRuleEditPolicy.Operation.REPLACE_ALL))
    }

    @Test fun evenIdenticalResetCannotOverwriteNewerRules() {
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(old, old, appended,
                SearchRuleEditPolicy.Operation.REPLACE_ALL)
        }
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(old, listOf(old[1], old[0]) + old.drop(2), appended,
                SearchRuleEditPolicy.Operation.REORDER)
        }
    }

    @Test fun unrelatedIncrementalChangeStillMergesWithoutDroppingTheCatalogEntry() {
        val requested = old.map { if (it.id == "google") it.copy(enabled = false) else it }
        val merged = SearchRuleEditPolicy.reconcile(old, requested, appended)
        assertEquals(requested + appended.last(), merged)
        assertEquals(appended.map { it.id }, merged.map { it.id })
    }

    @Test fun savedJsonRejectsInvalidBooleanTypesInsteadOfSilentlyConverting() {
        for (key in listOf("enabled", "showInDock")) {
            val doc = JSONObject(NativeRouteStore.encode(old))
            doc.getJSONArray("rules").getJSONObject(0).put(key, "false")
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.decode(doc.toString())
            }
        }
    }

    @Test fun savedJsonRejectsWrongIdNameOrOptionalFieldTypes() {
        for ((key, value) in listOf(
            "id" to 7, "name" to 99, "alias" to 123,
            "iconKey" to true, "packageName" to 123
        )) {
            val doc = JSONObject(NativeRouteStore.encode(old))
            doc.getJSONArray("rules").getJSONObject(0).put(key, value)
            assertThrows(IllegalArgumentException::class.java) {
                NativeRouteStore.decode(doc.toString())
            }
        }
    }

    @Test fun schemaVersionMustBeAnIntegerButLegacyV1StillDecodes() {
        val invalid = JSONObject(NativeRouteStore.encode(old))
            .put("schemaVersion", "2")
        assertThrows(IllegalArgumentException::class.java) {
            NativeRouteStore.decode(invalid.toString())
        }
        val legacy = JSONObject(NativeRouteStore.encode(old))
            .put("schemaVersion", 1)
        assertEquals(old, NativeRouteStore.decode(legacy.toString()))
        assertEquals(old, NativeRouteStore.decode(NativeRouteStore.encode(old)))
    }

    @Test fun choosingAnIdenticalShortcutTwiceReusesTheExistingIdentity() {
        val draft = NativePickedShortcutStore.Draft("扫一扫", "example.app",
            "intent:#Intent;action=android.intent.action.VIEW;package=example.app;end")
        val oldSaved = NativePickedShortcutStore.Entry("one", "我的扫一扫",
            draft.owner, draft.intentUri)
        assertSame(oldSaved, NativePickedShortcutStore.existingTarget(listOf(oldSaved), draft))
        // A different intent is a different shortcut, even under the same app.
        assertNull(NativePickedShortcutStore.existingTarget(listOf(oldSaved),
            draft.copy(intentUri = "intent:#Intent;action=android.intent.action.MAIN;package=example.app;end")))
        assertNull(NativePickedShortcutStore.existingTarget(listOf(oldSaved),
            draft.copy(owner = "other.app")))
    }

    @Test fun revokingRuntimePermissionsCannotEnableContactOrCalendarSearch() {
        assertFalse(SearchScopes().contacts)
        assertFalse(SearchScopes().calendar)
        assertEquals("permission_denied", NativeLocalSearch.providerState(true, false, "王"))
        assertEquals("permission_denied", NativeLocalSearch.providerState(true, false, "数学"))
        assertEquals("disabled", NativeLocalSearch.providerState(false, true, "王"))
        assertEquals("available", NativeLocalSearch.providerState(true, true, "王"))
    }

    @Test fun staleShortcutDeletionDoesNotRemoveAnotherIdentity() {
        val before = NativePickedShortcutStore.Entry(
            "request-a", "扫一扫", "example.app", "intent:scan")
        val changed = before.copy(label = "付款码")
        assertEquals(before, NativePickedShortcutStore.requireSameEntry(
            listOf(before), before))
        assertThrows(IllegalArgumentException::class.java) {
            NativePickedShortcutStore.requireSameEntry(listOf(changed), before)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativePickedShortcutStore.requireSameEntry(emptyList(), before)
        }
    }

    @Test fun defaultIsNotSilentlyChangedAfterDeletingOrDisablingItsSource() {
        val entries = old.map { SearchSourcePolicy.Entry(
            it.id, it.actionType, it.entryType, it.enabled) }
        assertEquals("google", SearchSourcePolicy.defaultId("google", entries))
        val without = entries.filterNot { it.id == "google" }
        assertNull(SearchSourcePolicy.defaultId("google", without))
        val disabled = entries.map { if (it.id == "google") it.copy(enabled = false) else it }
        assertNull(SearchSourcePolicy.defaultId("google", disabled))
    }
}
