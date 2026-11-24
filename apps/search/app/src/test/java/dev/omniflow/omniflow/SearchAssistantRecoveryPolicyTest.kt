package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchAssistantRecoveryPolicyTest {
    private val mismatch = SearchAssistantAccess.State(true, false, "host_permission_required", false)

    @Test fun selectedRoleWithKnownUnmatchedServiceExplainsTheExplicitRecovery() {
        assertTrue(mismatch.needsReselection)
        val guidance = SearchAssistantRecoveryPolicy.describe(mismatch)
        assertEquals("reselect", guidance.kind)
        assertEquals("助手已选择，系统服务尚未切换", guidance.title)
        assertTrue(guidance.message.contains("读取资格尚未生效"))
        val steps = guidance.reselectionSteps.lines()
        assertEquals(3, steps.size)
        assertTrue(steps[0].contains("“无”或原来的助手"))
        assertTrue(steps[1].contains("OmniFlow Search"))
        assertTrue(steps[2].contains("返回此页"))
    }

    @Test fun failedVoiceOrRoleQueriesNeverRecommendReselectionAsAKnownMismatch() {
        for (unknown in listOf(mismatch.copy(voiceQueryFailed = true), mismatch.copy(roleQueryFailed = true))) {
            assertFalse(unknown.needsReselection)
            val guidance = SearchAssistantRecoveryPolicy.describe(unknown)
            assertEquals("unknown", guidance.kind)
            assertTrue(guidance.reselectionSteps.isEmpty())
            assertFalse(guidance.message.contains("读取资格尚未生效"))
        }
    }

    @Test fun existingHostGrantIsPreservedEvenWhenServiceSelectionNeedsRecovery() {
        val granted = mismatch.copy(hostStatus = "available")
        assertTrue(granted.needsReselection)
        val guidance = SearchAssistantRecoveryPolicy.describe(granted)
        assertEquals("reselect", guidance.kind)
        assertTrue(guidance.message.contains("当前已有快捷方式读取资格"))
        assertFalse(guidance.message.contains("尚未生效"))
        val uncertain = SearchAssistantRecoveryPolicy.describe(mismatch.copy(hostStatus = "service_unavailable"))
        assertTrue(uncertain.message.contains("资格暂未确认"))
        assertFalse(uncertain.message.contains("尚未生效"))
    }

    @Test fun matchingServiceDoesNotImplyHostGrantAndUnsupportedIsNotPending() {
        val matched = mismatch.copy(voiceActive = true)
        assertFalse(matched.needsReselection)
        assertEquals("waiting_host", SearchAssistantRecoveryPolicy.describe(matched).kind)
        assertEquals("ready", SearchAssistantRecoveryPolicy.describe(matched.copy(hostStatus = "available")).kind)
        assertEquals("unsupported", SearchAssistantRecoveryPolicy.describe(matched.copy(hostStatus = "unsupported")).kind)
        assertEquals("checking", SearchAssistantRecoveryPolicy.describe(null).kind)
    }
}
