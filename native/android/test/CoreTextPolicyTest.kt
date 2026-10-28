package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTextPolicyTest {
    @Test fun stableCoreUnicodeHashAndUuidContractsMatchNotes() {
        assertTrue(CoreTextPolicyChecks.runAll() >= 20)
    }
}
