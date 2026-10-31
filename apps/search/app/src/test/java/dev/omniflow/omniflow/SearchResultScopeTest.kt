package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchResultScopeTest {
    @Test fun filtersOnlyAlreadyRetrievedLocalResultKinds() {
        assertTrue(SearchResultScope.accepts("all", "app"))
        assertTrue(SearchResultScope.accepts("app", "app"))
        assertFalse(SearchResultScope.accepts("app", "contact"))
        for (kind in listOf("shortcut", "picked_shortcut", "configured_shortcut")) {
            assertTrue(SearchResultScope.accepts("shortcut", kind))
        }
        assertFalse(SearchResultScope.accepts("shortcut", "app"))
        assertTrue(SearchResultScope.accepts("contact", "contact"))
        assertTrue(SearchResultScope.accepts("calendar", "calendar"))
        assertTrue(SearchResultScope.accepts("setting", "setting"))
        assertTrue(SearchResultScope.accepts("setting", "calculator"))
        assertFalse(SearchResultScope.accepts("calendar", "contact"))
    }

    @Test fun unsupportedScopeNeverMatchesAndAllVisualOptionsAreBounded() {
        assertFalse(SearchResultScope.accepts("history", "contact"))
        assertFalse(SearchResultScope.valid("history"))
        assertEquals(6, SearchResultScope.choices.size)
        assertEquals(6, SearchResultScope.choices.map { it.first }.toSet().size)
        assertEquals("全部", SearchResultScope.choices.first().second)
    }
}
