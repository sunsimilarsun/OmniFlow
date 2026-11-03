package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchPerformanceTest {
    @Test fun schedulingAndBindingRegression() {
        assertEquals(15, runSearchPerformanceChecks())
    }
}
