package dev.omniflow.omniflow

import android.app.Activity
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android result adapter must distinguish durable acceptance from subsequent UI launch failure. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BrowserMediaReceiptSenderTest {
    private fun receipt(status: String, requestId: String = "save-request", reason: String? = "PLAYBACK_UNAVAILABLE") = Intent()
        .putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST,
            "{\"requestId\":\"$requestId\",\"status\":\"$status\",\"taskId\":\"saved-task\",\"reason\":" +
                (reason?.let { "\"$it\"" } ?: "null") + "}")

    @Test fun acceptedAndReusedTasksKeepTheirIdentityAndExplainPlayerLaunchFailure() {
        for (status in listOf("accepted", "reused")) {
            val result = BrowserMediaHandoffSender.receive(Activity.RESULT_OK, receipt(status), "save-request")
            assertEquals(if (status == "accepted") BrowserMediaHandoffSender.ReceiptStatus.ACCEPTED
                else BrowserMediaHandoffSender.ReceiptStatus.REUSED, result.status)
            assertEquals("saved-task", result.taskId)
            assertTrue(result.needsTaskAttention)
            assertTrue(result.message.contains("播放器或任务页面未能打开"))
            assertTrue(result.message.contains("不要重复提交"))
        }
    }

    @Test fun unrelatedLaunchFailureReceiptCannotConfirmThePendingTask() {
        val result = BrowserMediaHandoffSender.receive(Activity.RESULT_OK,
            receipt("accepted", "different-request"), "save-request")
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT, result.status)
        assertNull(result.taskId)
        assertFalse(result.needsTaskAttention)
        assertFalse(result.message.contains("已接受"))
    }

    @Test fun cancelledActivityResultDoesNotConfirmTheAcceptedWireReceipt() {
        val result = BrowserMediaHandoffSender.receive(Activity.RESULT_CANCELED, receipt("accepted"), "save-request")
        assertEquals(BrowserMediaHandoffSender.ReceiptStatus.UNKNOWN_RESULT, result.status)
        assertNull(result.taskId)
        assertFalse(result.needsTaskAttention)
        assertFalse(result.message.contains("已接受"))
    }

    @Test fun normalAcceptanceRejectionAndTrialReceiptsDoNotClaimSavedTaskAttention() {
        for (status in listOf("accepted", "reused")) {
            assertFalse(BrowserMediaHandoffSender.receive(Activity.RESULT_OK,
                receipt(status, reason = null), "save-request").needsTaskAttention)
            assertFalse(BrowserMediaHandoffSender.receiveTrial(Activity.RESULT_OK,
                receipt(status), "save-request").needsTaskAttention)
        }
        assertFalse(BrowserMediaHandoffSender.receive(Activity.RESULT_CANCELED,
            receipt("rejected"), "save-request").needsTaskAttention)
        assertFalse(BrowserMediaHandoffSender.receive(Activity.RESULT_OK,
            receipt("reused", reason = "TASK_PAUSED"), "save-request").needsTaskAttention)
        assertFalse(BrowserMediaHandoffSender.receive(Activity.RESULT_OK, null, "save-request").needsTaskAttention)
    }
}
