package dev.omniflow.omniflow

import org.junit.Test

class RouterOpenConfigTest {
    @Test fun portableContractScenarios() {
        check(RouterOpenConfigChecks.runAll() == 11)
    }
}
