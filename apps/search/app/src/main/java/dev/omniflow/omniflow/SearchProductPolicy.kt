package dev.omniflow.omniflow

import java.text.Normalizer
import java.util.Locale

/** Android-free presentation rules. Filters never mutate a source or its execution identity. */
internal object SearchProductPolicy {
    const val PAGE_SIZE = 40
    const val WEB = "web"
    const val APP_SEARCH = "appsearch"
    const val ACTION = "action"
    val kinds = listOf("all" to "全部", WEB to "网页搜索", APP_SEARCH to "应用内搜索", ACTION to "快捷入口")
    val origins = listOf("all" to "全部", "static" to "静态声明", "protocol" to "搜索协议",
        "builtin" to "适配库", "device" to "设备功能", "launcher" to "应用启动")
    fun kind(action: String, entry: String): String = when {
        action == "url" -> WEB
        action == "app_search" && entry != "open_only" -> APP_SEARCH
        else -> ACTION
    }
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()
    fun matches(query: String, fields: List<String>): Boolean {
        val haystack = fields.joinToString(" ") { fold(it) }
        return fold(query).split(Regex("[\\s,，;；、]+")).filter(String::isNotBlank).all { it in haystack }
    }
    fun pageCount(count: Int): Int = ((count.coerceAtLeast(0).toLong() + PAGE_SIZE - 1) / PAGE_SIZE).toInt().coerceAtLeast(1)
    /** First-run fallback must not move to another provider after edits/reordering. */
    fun preservedDefault(persisted: String?, effectiveBeforeEdit: String?): String? =
        persisted ?: effectiveBeforeEdit
    fun pageStart(count: Int, page: Int): Int = page.coerceIn(0, pageCount(count) - 1) * PAGE_SIZE
    fun routeKey(id: String) = "rule:$id"
    fun pickedKey(id: String) = "picked:$id"
    fun staticKey(id: String) = "static:$id"
    fun fontScale(value: Float) = when (value) { 1f, 1.15f, 1.3f -> value; else -> 1f }
    fun material(value: String) = value.takeIf { it in setOf("thin", "balanced", "highcontrast") } ?: "balanced"
}
