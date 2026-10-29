package dev.omniflow.omniflow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ZipProbeOperationTest {
    private lateinit var context: Context

    @Before fun reset() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("omniflow_zip_probe_v1", Context.MODE_PRIVATE)
            .edit().clear().commit()
        forgetProcessState()
    }

    private fun forgetProcessState() {
        // Models a new process reading only disk; never restart an in-flight test worker.
        ZipProbeOperation::class.java.getDeclaredField("current").apply {
            isAccessible = true
            set(null, null)
        }
    }

    private fun awaitTerminal(): Map<String, Any?> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val state = ZipProbeOperation.state(context)
            if (state["busy"] != true) return state
            Thread.yield()
        }
        throw AssertionError("Operation did not produce a terminal receipt")
    }

    @Test fun duplicateRequestIsRejectedInsteadOfQueued() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executions = AtomicInteger()
        try {
            assertTrue(ZipProbeOperation.start(context, "INSTALL") {
                executions.incrementAndGet()
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                ZipProbeRuntime.Result("PROBE_OK", "测试完成")
            })
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(ZipProbeOperation.state(context)["busy"] == true)
            assertFalse(ZipProbeOperation.start(context, "INSTALL") {
                executions.incrementAndGet()
                ZipProbeRuntime.Result("SHOULD_NOT_RUN", "")
            })
            ZipProbeOperation.report(context, "PICK_CANCELLED", "不应覆盖正在运行的任务")
            assertEquals("INSTALL", ZipProbeOperation.state(context)["code"])
        } finally {
            release.countDown()
        }
        assertEquals("PROBE_OK", awaitTerminal()["code"])
        assertEquals(1, executions.get())
    }

    @Test fun orphanedRunningReceiptBecomesInterruptedAndDoesNotExecuteCode() {
        context.getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
            .edit().putBoolean("busy", true).putString("result_code", "LOADING_PROBE")
            .putString("result_message", "旧进程正在加载").commit()
        val recovered = ZipProbeOperation.state(context)
        assertEquals(false, recovered["busy"])
        assertEquals("OPERATION_INTERRUPTED", recovered["code"])
        assertFalse(context.getSharedPreferences("omniflow_zip_probe_ui_v1", Context.MODE_PRIVATE)
            .getBoolean("busy", true))
        forgetProcessState()
        assertEquals("OPERATION_INTERRUPTED", ZipProbeOperation.state(context)["code"])
    }

    @Test fun cancellationAndTerminalReceiptsSurviveANewReader() {
        ZipProbeOperation.report(context, "PICK_CANCELLED", "未安装")
        forgetProcessState()
        assertEquals("PICK_CANCELLED", ZipProbeOperation.state(context)["code"])
        assertTrue(ZipProbeOperation.start(context, "VERIFY") {
            ZipProbeRuntime.Result("PROBE_OK", "自检完成")
        })
        assertEquals("PROBE_OK", awaitTerminal()["code"])
        forgetProcessState()
        assertEquals("PROBE_OK", ZipProbeOperation.state(context)["code"])
    }

    @Test fun readFailureIsTerminalAndDoesNotLeakProviderDetails() {
        assertTrue(ZipProbeOperation.start(context, "INSTALL") {
            throw SecurityException("content://private/user-document?secret=do-not-emit")
        })
        val receipt = awaitTerminal()
        assertEquals("SOURCE_ACCESS_DENIED", receipt["code"])
        assertFalse(receipt.toString().contains("private"))
        assertFalse(receipt.toString().contains("secret"))
        assertFalse(receipt.toString().contains("content://"))
    }

    @Test fun selfTestAssertionProducesFailureInsteadOfLeavingBusyForever() {
        assertTrue(ZipProbeOperation.start(context, "VERIFY") { throw AssertionError("private details") })
        val receipt = awaitTerminal()
        assertEquals(false, receipt["busy"])
        assertEquals("PROBE_SELF_TEST_FAILED", receipt["code"])
        assertFalse(receipt.toString().contains("private details"))
    }

    @Test fun registeredVersionIsMetadataAndDoesNotClaimSuccessfulVerification() {
        context.getSharedPreferences("omniflow_zip_probe_v1", Context.MODE_PRIVATE).edit()
            .putString("active", "7-${"a".repeat(64)}.jar").commit()
        val state = ZipProbeOperation.state(context)
        assertEquals(7L, state["registeredVersion"])
        assertEquals("NOT_INSTALLED", state["code"])
        assertTrue(ZipProbeRuntime.status(context).contains("已登记"))
    }
}
