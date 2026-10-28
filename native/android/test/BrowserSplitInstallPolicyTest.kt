package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSplitInstallPolicyTest {
    @Test fun sharedLocalAndNetworkCompatibilityGate() {
        assertTrue(BrowserSplitInstallChecks.runAll() >= 38)
    }
}
