package dev.omniflow.omniflow

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Worker-thread only. Separate additive presentation preferences; old rule schemas stay intact. */
internal object SearchProductPreferencesStore {
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "search_presentation_v1.json"))
    @Synchronized fun read(context: Context): SearchProductPreferences {
        val atomic = file(context)
        val data = try { atomic.openRead().use { it.readBytesBounded(4096) } }
            catch (error: FileNotFoundException) {
                if (atomic.baseFile.exists()) throw error
                return SearchProductPreferences()
            }
        val json = JSONObject(data.toString(Charsets.UTF_8))
        require(json.keys().asSequence().toSet() == setOf("version", "keyboard", "material", "textPercent")) {
            "外观配置字段无效；原数据未覆盖"
        }
        require(json.opt("version") is Int && json.getInt("version") == 1)
        require(json.opt("keyboard") is Boolean && json.opt("material") is String && json.opt("textPercent") is Int)
        return SearchProductPreferences(json.getBoolean("keyboard"), json.getString("material"), json.getInt("textPercent"))
    }
    @Synchronized fun update(context: Context, transform: (SearchProductPreferences) -> SearchProductPreferences): SearchProductPreferences {
        val next = transform(read(context))
        val json = JSONObject().put("version", 1).put("keyboard", next.keyboard)
            .put("material", next.material).put("textPercent", next.textPercent)
        val atomic = file(context)
        val output = atomic.startWrite()
        try { output.write(json.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (e: Exception) { atomic.failWrite(output); throw e }
        // Read-back prevents presenting an unverified save as success.
        check(read(context) == next) { "外观保存结果未确认，请重新读取" }
        return next
    }
    private fun java.io.InputStream.readBytesBounded(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            val n = read(buffer); if (n < 0) break
            require(out.size() + n <= max) { "外观配置过大；原数据未覆盖" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
