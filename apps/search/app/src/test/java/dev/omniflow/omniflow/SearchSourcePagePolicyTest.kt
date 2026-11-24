package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchSourcePagePolicyTest {
    @Test fun firstPageDoesNotAllocateAllRows() {
        assertEquals(24, SearchSourcePagePolicy.count(24, 200))
        assertEquals(24, SearchSourcePagePolicy.count(0, 200))
        assertEquals(24, SearchSourcePagePolicy.next(0, 200))
        assertEquals(48, SearchSourcePagePolicy.next(24, 200))
    }

    @Test fun lastPageNeverExceedsTotal() {
        assertEquals(53, SearchSourcePagePolicy.next(48, 53))
        assertEquals(53, SearchSourcePagePolicy.count(264, 53))
        assertEquals(7, SearchSourcePagePolicy.count(24, 7))
        assertEquals(0, SearchSourcePagePolicy.count(24, 0))
        assertEquals(0, SearchSourcePagePolicy.next(24, 0))
    }

    @Test fun candidateListsCanDisplayAllSupportedItems() {
        assertEquals(500, SearchSourcePagePolicy.count(500, 999))
        assertEquals(1088, SearchSourcePagePolicy.next(1080, 1200))
        assertEquals(264, SearchSourcePagePolicy.next(240, 264))
        assertEquals(264, SearchSourcePagePolicy.next(264, 264))
        // The discovery catalog pages the whole scan independently of saved-rule capacity.
        val entries = (0..320).toList()
        val last = SearchAccessPolicy.page(entries, 8)
        assertEquals(listOf(320), last.items)
        assertEquals(321, last.total)
    }
}
