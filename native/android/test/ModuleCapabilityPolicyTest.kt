package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleCapabilityPolicyTest {
    @Test fun optionalModuleResolution() {
        assertTrue(ModuleCapabilityPolicyChecks.runAll() >= 15)
    }
}
