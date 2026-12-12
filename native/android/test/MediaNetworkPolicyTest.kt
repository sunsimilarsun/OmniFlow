package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaNetworkPolicyTest {
    @Test fun unmeteredCellularDoesNotPassWifiOnly() {
        assertFalse(MediaNetworkPolicy.allows(true, false, false))
        assertFalse(MediaNetworkPolicy.allows(true, false, true))
        assertFalse(MediaNetworkPolicy.allows(true, true, true))
        assertTrue(MediaNetworkPolicy.allows(true, true, false))
    }
    @Test fun explicitlyAllowingCellularRemovesOnlyTheWifiGate() {
        assertTrue(MediaNetworkPolicy.allows(false, false, true))
        assertTrue(MediaNetworkPolicy.allows(false, true, true))
    }
}
