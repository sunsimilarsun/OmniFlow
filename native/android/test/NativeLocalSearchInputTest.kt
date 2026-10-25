package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

/** Pure input gate: URL/long-text routes must not query contacts/calendars. */
class NativeLocalSearchInputTest {
    @Test fun commonNamesCanSearch() {
        assertTrue(NativeLocalSearch.shouldSearchLocal("联系人"))
        assertTrue(NativeLocalSearch.shouldSearchLocal("Calendar event"))
    }

    @Test fun remoteInputsSkipLocalProviders() {
        assertFalse(NativeLocalSearch.shouldSearchLocal("https://example.com/video"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("http://example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("www.example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("file:///tmp/private"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("foo@example.org"))
        assertFalse(NativeLocalSearch.shouldSearchLocal("a".repeat(81)))
        assertFalse(NativeLocalSearch.shouldSearchLocal("   "))
    }
}
