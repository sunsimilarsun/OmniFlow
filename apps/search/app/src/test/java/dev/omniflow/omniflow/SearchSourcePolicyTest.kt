package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSourcePolicyTest {
    @Test fun directSearchDockExcludesShortcutsAndOpenOnly() {
        assertTrue(SearchSourcePolicy.showInDock("url", "", true, true))
        assertTrue(SearchSourcePolicy.showInDock("app_search", "public_intent", true, true))
        assertTrue(SearchSourcePolicy.showInDock("app_search", "public_deeplink", true, true))
        assertTrue(SearchSourcePolicy.showInDock("app_search", "public_web", true, true))
        assertTrue(SearchSourcePolicy.showInDock("app_search", "search_page", true, true))
        assertFalse(SearchSourcePolicy.showInDock("app_search", "search_page", false, true))
        assertFalse(SearchSourcePolicy.showInDock("app_search", "search_page", true, false))
        assertFalse(SearchSourcePolicy.showInDock("app_search", "open_only", true, true))
        assertFalse(SearchSourcePolicy.showInDock("activity", "", true, true))
        assertFalse(SearchSourcePolicy.showInDock("url", "", false, true))
        assertFalse(SearchSourcePolicy.showInDock("url", "", true, false))
    }

    @Test fun configuredDefaultIsNeverSilentlyReplaced() {
        val entries = listOf(
            SearchSourcePolicy.Entry("page", "app_search", "search_page", true),
            SearchSourcePolicy.Entry("web", "url", "", true),
            SearchSourcePolicy.Entry("shortcut", "activity", "", true),
            SearchSourcePolicy.Entry("app", "app_search", "public_intent", true),
            SearchSourcePolicy.Entry("disabled", "url", "", false))
        assertEquals("web", SearchSourcePolicy.defaultId(null, entries))
        assertEquals("app", SearchSourcePolicy.defaultId("app", entries))
        assertNull(SearchSourcePolicy.defaultId("shortcut", entries))
        assertNull(SearchSourcePolicy.defaultId("page", entries))
        assertNull(SearchSourcePolicy.defaultId("disabled", entries))
        assertNull(SearchSourcePolicy.defaultId("missing", entries))
    }

    @Test fun openOnlyIsNotAKeywordSearchTarget() {
        assertFalse(SearchSourcePolicy.acceptsQuery("app_search", "open_only"))
        assertTrue(SearchSourcePolicy.acceptsQuery("app_search", "public_activity"))
        assertFalse(SearchSourcePolicy.acceptsQuery("activity", ""))
        assertFalse(SearchSourcePolicy.acceptsQuery("app_search", "unknown"))
    }
}
