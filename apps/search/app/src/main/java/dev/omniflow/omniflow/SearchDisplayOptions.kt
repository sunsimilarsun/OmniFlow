package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import org.json.JSONObject

/** Presentation-only fields. Theme/default source/Dock labels keep their existing sole owner. */
internal data class SearchDisplayOptions(
    val keyboard: Boolean = true,
    val material: String = "balanced",
    val textScale: Float = 1f,
    val reduceMotion: Boolean = false
) {
    companion object {
        private const val FILE = "search_product_display_v1"
        @Volatile private var snapshot = SearchDisplayOptions()
        fun peek() = snapshot
        @Synchronized fun read(context: Context): SearchDisplayOptions {
            check(Looper.myLooper() != Looper.getMainLooper()) { "外观配置应在后台读取" }
            val p = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            if (p.all.isEmpty()) return readLegacyOptions(context).also { snapshot = it }
            val material = p.getString("material", "balanced") ?: "balanced"
            val scale = p.getFloat("textScale", 1f)
            require(material == SearchProductPolicy.material(material) && scale == SearchProductPolicy.fontScale(scale)) {
                "外观配置无效，未覆盖原设置"
            }
            return SearchDisplayOptions(p.getBoolean("keyboard", true), material, scale,
                p.getBoolean("reduceMotion", false)).also { snapshot = it }
        }
        // The parallel v0.25 build stored these three fields in an AtomicFile.
        // Only an explicit preference edit writes the current format.
        private fun readLegacyOptions(context: Context): SearchDisplayOptions {
            val file = AtomicFile(File(context.filesDir, "search_presentation_v1.json"))
            val raw = try {
                file.openRead().use { stream ->
                    require(stream.channel.size() <= 4096) { "旧外观配置过大，原记录未覆盖" }
                    stream.readBytes().toString(Charsets.UTF_8)
                }
            } catch (error: FileNotFoundException) {
                if (file.baseFile.exists()) throw error
                return SearchDisplayOptions()
            }
            val json = JSONObject(raw)
            require(json.opt("version") == 1 && json.opt("keyboard") is Boolean &&
                json.opt("textPercent") is Int && json.opt("material") is String) { "旧外观配置无效" }
            val material = json.getString("material")
            val percent = json.getInt("textPercent")
            require(material == SearchProductPolicy.material(material) && percent in setOf(100, 115, 130)) { "旧外观选项无效" }
            return SearchDisplayOptions(json.getBoolean("keyboard"), material, percent / 100f)
        }
        @Synchronized fun update(context: Context, transform: (SearchDisplayOptions) -> SearchDisplayOptions): SearchDisplayOptions {
            val next = transform(read(context))
            require(next.material == SearchProductPolicy.material(next.material) &&
                next.textScale == SearchProductPolicy.fontScale(next.textScale))
            check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putBoolean("keyboard", next.keyboard).putString("material", next.material)
                .putFloat("textScale", next.textScale).putBoolean("reduceMotion", next.reduceMotion)
                .putString("write_nonce", UUID.randomUUID().toString()).commit()) { "外观保存结果未确认，请重新读取" }
            snapshot = next
            return next
        }
    }
}
