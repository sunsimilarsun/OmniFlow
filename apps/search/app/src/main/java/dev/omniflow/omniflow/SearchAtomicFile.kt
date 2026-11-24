package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

/** Bounded UTF-8 storage for Search-owned new features. Callers provide their own store lock. */
internal object SearchAtomicFile {
    private const val MAX_BYTES = 512 * 1024
    private fun file(context: Context, name: String): AtomicFile {
        check(Looper.myLooper() != Looper.getMainLooper()) { "请在后台读写个人搜索设置" }
        require(name == "search_history_v1.json" || name == "search_app_choices_v1.json" ||
            name == "search_button_icons_v1.json" || name == "search_quick_actions_v1.json")
        return AtomicFile(File(context.filesDir, name))
    }
    fun read(context: Context, name: String): String? {
        val atomic = file(context, name)
        return try {
            atomic.openRead().use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_BYTES) { "个人搜索数据超过安全上限，原文件未改动" }
                    output.write(buffer, 0, count)
                }
                // A malformed UTF-8 document must not silently change a stored identity.
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                decoder.decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString()
            }
        } catch (error: FileNotFoundException) {
            if (atomic.baseFile.exists() || File(atomic.baseFile.path + ".bak").exists()) throw error
            null
        }
    }
    fun write(context: Context, name: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "个人搜索数据过大，未写入" }
        val atomic = file(context, name)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
        check(read(context, name) == text) { "写入回读未确认，请重新打开页面核对；未自动重置数据" }
    }
}
