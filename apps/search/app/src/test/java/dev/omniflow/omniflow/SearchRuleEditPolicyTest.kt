package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchRuleEditPolicyTest {
    private val original = NativeRouteStore.defaults()
    private val extra = NativeRouteStore.Rule("extra-demo", "Example", "example",
        "https://example.org/?q={query}", "system")
    private val newest = original + extra

    @Test fun unchangedSnapshotPermitsExistingOperations() {
        val changed = original.map { if (it.id == "google") it.copy(enabled = false) else it }
        assertEquals(changed, SearchRuleEditPolicy.reconcile(original, changed, original))
        val moved = listOf(original[1], original[0]) + original.drop(2)
        assertEquals(moved, SearchRuleEditPolicy.reconcile(original, moved, original))
    }

    @Test fun concurrentCatalogAdditionIsPreservedDuringUnrelatedToggle() {
        val modified = original.map { if (it.id == "google") it.copy(enabled = false) else it }
        val merged = SearchRuleEditPolicy.reconcile(original, modified, newest)
        assertEquals(modified + extra, merged)
        assertTrue(merged.last().enabled)
    }

    @Test fun concurrentUnrelatedEditSurvivesSingleRuleUpdate() {
        val changed = original.map { if (it.id == "google") it.copy(name = "New Google") else it }
        val external = original.map { if (it.id == "bing") it.copy(enabled = false) else it }
        val merged = SearchRuleEditPolicy.reconcile(original, changed, external)
        assertEquals("New Google", merged.first().name)
        assertFalse(merged[1].enabled)
    }

    @Test fun concurrentAdditionDoesNotDisappearAfterDelete() {
        val without = original.filterNot { it.id == "bing" }
        val merged = SearchRuleEditPolicy.reconcile(original, without, newest)
        assertTrue(merged.none { it.id == "bing" })
        assertEquals(extra, merged.last())
    }

    @Test fun concurrentAdditionDoesNotDisappearAfterAnotherAppend() {
        val another = NativeRouteStore.Rule("another-demo", "Another", "another",
            "https://another.example/?q={query}", "system")
        val merged = SearchRuleEditPolicy.reconcile(original, original + another, newest)
        assertEquals(newest + another, merged)
    }

    @Test fun simultaneousModificationOfSameRuleIsRejectedWithoutOverwriting() {
        val user = original.map { if (it.id == "google") it.copy(enabled = false) else it }
        val other = original.map { if (it.id == "google") it.copy(name = "Changed elsewhere") else it }
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(original, user, other)
        }
    }

    @Test fun concurrentDeletionOrIdReuseIsRejected() {
        val user = original.map { if (it.id == "bing") it.copy(enabled = false) else it }
        val missing = original.filterNot { it.id == "bing" }
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(original, user, missing)
        }
        val renamed = original.map { if (it.id == "bing") it.copy(name = "Replaced") else it }
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(original, missing, renamed)
        }
    }

    @Test fun staleReorderAndBulkReplaceMustNotOverwriteLatest() {
        val reordered = listOf(original[1], original[0]) + original.drop(2)
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(original, reordered, newest)
        }
        val reset = listOf(original.first())
        assertThrows(IllegalStateException::class.java) {
            SearchRuleEditPolicy.reconcile(original, reset, newest)
        }
    }

    @Test fun unchangedRequestKeepsLatestWithoutRedoingWrites() {
        assertEquals(newest, SearchRuleEditPolicy.reconcile(original, original, newest))
    }
}
