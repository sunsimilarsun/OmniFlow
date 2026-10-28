package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleCapabilityProtocolTest {
    @Test fun v1ContractAndMissingProvidersAreFailClosed() {
        assertTrue(ModuleCapabilityProtocolChecks.runAll() >= 80)
    }
}
