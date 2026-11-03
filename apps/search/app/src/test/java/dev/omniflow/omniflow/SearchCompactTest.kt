package dev.omniflow.omniflow

import org.junit.Test
import org.junit.Assert.assertEquals

class SearchCompactTest {
    @Test fun compactPoliciesAndStaleBatchGuards() { assertEquals(41, SearchCompactChecks.run()) }
}
