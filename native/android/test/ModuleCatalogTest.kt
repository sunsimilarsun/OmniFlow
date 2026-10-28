package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleCatalogTest {
    @Test fun policyAndWireContract() {
        assertTrue(ModuleCatalogChecks.runAll() >= 30)
    }
}
