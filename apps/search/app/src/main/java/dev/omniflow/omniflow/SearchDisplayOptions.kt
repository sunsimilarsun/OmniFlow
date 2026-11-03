package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import java.util.UUID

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
            val material = p.getString("material", "balanced") ?: "balanced"
            val scale = p.getFloat("textScale", 1f)
            require(material == SearchProductPolicy.material(material) && scale == SearchProductPolicy.fontScale(scale)) {
                "外观配置无效，未覆盖原设置"
            }
            return SearchDisplayOptions(p.getBoolean("keyboard", true), material, scale,
                p.getBoolean("reduceMotion", false)).also { snapshot = it }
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
