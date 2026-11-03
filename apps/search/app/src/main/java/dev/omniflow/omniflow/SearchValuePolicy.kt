package dev.omniflow.omniflow

import java.util.UUID

/** Strict file-field validation: never coerce numbers/booleans to identifiers or truncate decimals. */
internal object SearchValuePolicy {
    fun text(value: Any?, name: String, limit: Int, allowBlank: Boolean = false): String {
        val text = value as? String ?: error("$name 必须是文本，原数据未改动")
        require(text.length <= limit && (allowBlank || text.isNotBlank()) && !text.any(Char::isISOControl)) {
            "$name 含无效内容，原数据未改动"
        }
        return text
    }
    fun nonNegativeLong(value: Any?, name: String): Long {
        val number = when (value) {
            is Long -> value
            is Int -> value.toLong()
            else -> error("$name 必须是整数，原数据未改动")
        }
        require(number >= 0) { "$name 不能为负数" }
        return number
    }
    fun versionOne(value: Any?) { require(nonNegativeLong(value, "格式版本") == 1L) { "格式版本不支持，原数据未改动" } }
    fun uuid(value: Any?): String {
        val id = text(value, "记录身份", 36)
        require(UUID.fromString(id).toString() == id) { "记录身份格式无效，原数据未改动" }
        return id
    }
}
