package dev.omniflow.media

import android.content.Context
import android.util.AtomicFile
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** Real AtomicFile disk writes with one injected read failure; not an Android 8 device test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaReceiptStoreRobolectricTest {
    @Test fun verificationFailureAfterFinishCannotRollBackOrDeleteTheCommittedJournal() {
        val app: Context = RuntimeEnvironment.getApplication()
        val path = File(app.noBackupFilesDir, "receipt-readback-boundary.json")
        var failNextRead = false
        var rollbackCount = 0
        val atomic = object : AtomicFile(path) {
            override fun openRead(): FileInputStream {
                if (failNextRead) {
                    failNextRead = false
                    throw IOException("injected read failure after commit")
                }
                return super.openRead()
            }
            override fun failWrite(output: FileOutputStream?) {
                rollbackCount++
                super.failWrite(output)
            }
        }
        // Inject only the read-back fault/call observer into the real private storage adapter.
        // startWrite, byte writes, fd.sync, finishWrite and subsequent reads use AtomicFile.
        val type = Class.forName("dev.omniflow.media.MediaReceiptStore\$PrivateStore")
        val storage = type.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
            .newInstance(app) as MediaRequestLedger.Storage
        type.getDeclaredField("file").apply { isAccessible = true }.set(storage, atomic)
        val request = MediaHandoffContract.Request("readback-request", MediaHandoffContract.Operation.DOWNLOAD,
            "https://fixture.invalid/video.mp4")
        val receipt = MediaHandoffContract.Receipt(request.requestId, "accepted", "a".repeat(64))
        val ledger = MediaRequestLedger(storage)
        val claim = ledger.begin("browser", request) as MediaRequestLedger.Claim.New
        failNextRead = true
        val failure = runCatching { ledger.complete("browser", request, claim, receipt) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("A finished transaction must never receive failWrite", 0, rollbackCount)
        assertTrue(path.isFile)
        ledger.abandon("browser", request.requestId, claim)
        val replay = MediaRequestLedger(storage).begin("browser", request) as MediaRequestLedger.Claim.Replay
        assertEquals(receipt.taskId, replay.receipt.taskId)
        assertEquals("reused", replay.receipt.status)
    }
}
