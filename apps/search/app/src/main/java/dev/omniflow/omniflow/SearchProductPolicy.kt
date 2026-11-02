package dev.omniflow.omniflow

/** Product UI v1.0 policy. No device data, Android objects or prototype fixtures. */
internal data class SearchProductPreferences(
    val keyboard: Boolean = true,
    val material: String = "balanced",
    val textPercent: Int = 100
) {
    init {
        require(material in MATERIALS) { "不支持的玻璃材质" }
        require(textPercent in TEXT_SIZES) { "不支持的文字大小" }
    }
    val textScale: Float get() = textPercent / 100f
    companion object {
        val MATERIALS = listOf("thin", "balanced", "highcontrast")
        val TEXT_SIZES = listOf(100, 115, 130)
    }
}

internal object SearchProductPolicy {
    const val TOUCH_DP = 48
    const val SEARCH_DP = 60
    const val RESULT_MIN_DP = 68
    const val RESULT_GAP_DP = 8
    const val PAGE_SIZE = 40
    const val MAX_SEARCH_TEXT = 8192
    val sections = setOf("settings", "appearance", "launch", "preferences", "diagnostics")
    fun section(value: String?) = value?.takeIf { it in sections } ?: "settings"
    fun dockHeight(labels: Boolean, textPercent: Int): Int =
        if (labels) 75 + ((textPercent - 100).coerceAtLeast(0) * 16 + 99) / 100 else 60
    fun effectiveMaterial(material: String, blur: Boolean): String =
        if (!blur) "highcontrast" else material
    fun origin(static: Boolean, kind: String): String = when {
        static -> "static"
        kind == "APP_SEARCH" -> "protocol"
        kind == "APP_LAUNCH" -> "launcher"
        else -> "builtin"
    }
    fun originLabel(value: String): String = when (value) {
        "static" -> "应用安装包"
        "protocol" -> "公开搜索协议"
        "launcher" -> "应用启动入口"
        "creator" -> "应用提供"
        "system" -> "系统快捷方式"
        else -> "适配规则库"
    }
    // Named targets may be used with @Name without mutating the persisted default.
    data class Qualified(val target: String, val query: String)
    fun qualified(raw: String, names: Map<String, String>): Qualified? {
        val input = raw.trim()
        if (!input.startsWith("@")) return null
        val split = input.indexOfFirst(Char::isWhitespace)
        if (split < 2) return null
        val name = input.substring(1, split)
        val target = names.entries.firstOrNull { it.key.equals(name, true) }?.value ?: return null
        val query = input.substring(split).trim()
        return query.takeIf(String::isNotEmpty)?.let { Qualified(target, it) }
    }
}
