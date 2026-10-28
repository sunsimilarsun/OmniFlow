package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceContractTest {
    @Test fun workspaceNavigationContract() {
        assertEquals(19, WorkspaceContractChecks.runAll().size)
    }
}
