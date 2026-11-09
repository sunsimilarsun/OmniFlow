package dev.omniflow.media

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Receipt metadata stays in this app's sandbox and is excluded from Android backup. */
internal object MediaReceiptStore {
    @Volatile private var ledger: MediaRequestLedger? = null
    fun get(context: Context): MediaRequestLedger = ledger ?: synchronized(this) {
        ledger ?: MediaRequestLedger(PrivateStore(context.applicationContext)).also { ledger = it }
    }

    private class PrivateStore(context: Context) : MediaRequestLedger.Storage {
        private val file = AtomicFile(File(context.noBackupFilesDir, "media_handoff_receipts_v1.json"))
        override fun read(): String? {
            if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
            return file.openRead().use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= MediaRequestLedger.MAX_BYTES)
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
        }
        override fun write(snapshot: String) {
            val output = file.startWrite()
            try {
                output.write(snapshot.toByteArray(Charsets.UTF_8))
                output.fd.sync()
                file.finishWrite(output)
            }
            catch (failure: Exception) { file.failWrite(output); throw failure }
            // finishWrite ends the write transaction. Older Android AtomicFile.failWrite
            // deletes the committed base file when its backup has already been removed;
            // verification failure must never roll back an already-finished transaction.
            // Some versions log a rename failure instead of throwing, so still read back.
            check(read() == snapshot) { "Receipt journal commit could not be verified" }
        }
    }
}
