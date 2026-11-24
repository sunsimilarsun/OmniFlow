package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class SearchBackupTransactionTest {
    @Test fun failedWriteAfterMemoryChangeRestoresAndVerifiesOriginalState() {
        var value = "before"
        val attempts = mutableListOf<String>()
        val result = runCatching {
            SearchBackupTransaction.commit("before", "next", { value }) {
                value = it; attempts += it
                if (it == "next") error("disk full after memory changed")
            }
        }
        assertTrue(result.isFailure)
        assertEquals(listOf("next", "before"), attempts)
        assertEquals("before", value)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("已恢复"))
    }
    @Test fun unconfirmedRollbackIsReportedAsUnconfirmedNotSuccess() {
        var value = "before"
        val result = runCatching {
            SearchBackupTransaction.commit("before", "next", { value }) {
                value = it; error("storage unavailable")
            }
        }
        assertTrue(result.exceptionOrNull()!!.message!!.contains("回滚均未确认"))
        assertEquals(1, result.exceptionOrNull()!!.suppressed.size)
    }
    @Test fun staleStateNeverInvokesWriteOrRollback() {
        var writes = 0
        val result = runCatching {
            SearchBackupTransaction.commit("before", "next", { "concurrent" }) { writes++ }
        }
        assertTrue(result.isFailure)
        assertEquals(0, writes)
    }
}
