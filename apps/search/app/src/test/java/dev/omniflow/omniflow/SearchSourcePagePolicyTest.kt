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
        assertEquals(264, SearchSourcePagePolicy.count(500, 999))
        assertEquals(264, SearchSourcePagePolicy.next(240, 264))
        assertEquals(264, SearchSourcePagePolicy.next(264, 264))
        val max = SearchSourcePagePolicy.MAX_CATALOG_CANDIDATES
        assertEquals(24, SearchSourcePagePolicy.count(24, 321, max))
        assertEquals(321, SearchSourcePagePolicy.count(400, 321, max))
        assertEquals(321, SearchSourcePagePolicy.next(312, 321, max))
        assertEquals(400, SearchSourcePagePolicy.count(1000, 1000, max))
        assertEquals(400, SearchSourcePagePolicy.next(400, 1000, max))
    }
}
