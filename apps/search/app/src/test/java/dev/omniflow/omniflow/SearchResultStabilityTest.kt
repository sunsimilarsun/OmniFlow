package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchResultStabilityTest {
    @Test fun gestureRetainsTargetsButRevocationsAreImmediate() {
        assertEquals(listOf("b", "a", "c"), SearchResultStability.order(listOf("b", "revoked", "a"), listOf("c", "a", "b"), true))
    }
    @Test fun settledOrderUsesLatestRanks() {
        assertEquals(listOf("c", "a", "b"), SearchResultStability.order(listOf("b", "a", "c"), listOf("c", "a", "b"), false))
    }
}
