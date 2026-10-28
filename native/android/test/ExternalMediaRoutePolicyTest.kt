package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalMediaRoutePolicyTest {
    @Test fun userSelectedThirdPartyPlaybackWithoutMediaModule() {
        assertTrue(ExternalMediaRouteChecks.runAll() >= 19)
    }
}
