package dev.omniflow.omniflow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionRequestPolicyTest {
    @Test fun requiredPlanIdentity() {
        assertTrue(ActionRequestPolicy.validPlan("a-" + "A".repeat(24), 1))
        assertFalse(ActionRequestPolicy.validPlan("intent://arbitrary", 1))
        assertFalse(ActionRequestPolicy.validPlan("a-" + "A".repeat(24), 0))
    }
    @Test fun timeMustRemainFutureAtNativeHandoff() {
        assertTrue(ActionRequestPolicy.alarmTimeIsFutureToday(17, 0, 16, 59))
        assertFalse(ActionRequestPolicy.alarmTimeIsFutureToday(17, 0, 17, 0))
        assertFalse(ActionRequestPolicy.alarmTimeIsFutureToday(17, 0, 17, 1))
        assertFalse(ActionRequestPolicy.alarmTimeIsFutureToday(25, 0, 11, 0))
    }
    @Test fun onlyAllowlistedActionsReachNativeHost() {
        for (id in listOf("open_app", "search", "alarm", "calendar_draft", "copy_text")) {
            assertTrue(ActionRequestPolicy.allowedNativeAction(id))
        }
        for (id in listOf("run_shell", "write_calendar", "save_content", "intent_uri")) {
            assertFalse(ActionRequestPolicy.allowedNativeAction(id))
        }
    }
}
