package dev.omniflow.omniflow

import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCapabilityProtocolTest {
    @Test fun mediaCapabilityV1ContractIsStrictAndIdempotencyFingerprintIsStable() {
        assertTrue(MediaCapabilityProtocolChecks.runAll() >= 30)
    }
}
