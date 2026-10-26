package dev.omniflow.omniflow
import org.junit.Test
import org.junit.Assert.assertEquals
class PlaybackUiContractTest {
    @Test fun policyMatrix() { assertEquals(50, PlaybackUiContractChecks.run()) }
}
