package dev.omniflow.omniflow

import java.security.MessageDigest

/** The only bytes allowed across the file boundary. No implicit URL or activity data. */
internal class BrowserReaderClip private constructor(
    val title: String, val text: String, val label: String, val id: String, val json: String
) {
    val byteCount: Int get() = json.toByteArray(Charsets.UTF_8).size
    val fileName: String get() = "omniflow-clip-" + id.removePrefix("clip_").take(16) + ".json"

    companion object {
        const val SCHEMA = "omniflow.clip/v1"
        const val MAX_BYTES = 32 * 1024
        private const val HEX = "0123456789abcdef"

        private fun checkPart(value: String, part: String, max: Int) {
            require(value.length <= max * 2 && value.codePointCount(0, value.length) <= max) {
                "$part 不能超过 $max 个字符"
            }
            require(value.any { !it.isWhitespace() && it != '\uFEFF' && it != '\u0085' }) {
                "$part 不能为空"
            }
            var i = 0
            while (i < value.length) {
                val point = value.codePointAt(i)
                require(point !in 0xD800..0xDFFF) { "选区包含不完整的字符，请重新选择" }
                i += Character.charCount(point)
            }
        }

        /** JSON.stringify-compatible escaping is essential for IDs to match the web exporter. */
        private fun quote(value: String) = buildString {
            append('"')
            value.forEach { c ->
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 32) {
                        append("\\u00").append(HEX[c.code ushr 4]).append(HEX[c.code and 15])
                    } else append(c)
                }
            }
            append('"')
        }

        fun create(title: String, text: String, label: String): BrowserReaderClip {
            checkPart(title, "标题", 120)
            checkPart(text, "选中文字", 4000)
            checkPart(label, "来源", 120)
            val t = quote(title)
            val x = quote(text)
            val s = quote(label)
            val identity = "[\"$SCHEMA\",$t,$x,$s]"
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            val id = buildString {
                append("clip_")
                digest.forEach {
                    val byte = it.toInt() and 255
                    append(HEX[byte ushr 4]).append(HEX[byte and 15])
                }
            }
            val json = "{\n  \"schema\": \"$SCHEMA\",\n  \"id\": \"$id\",\n" +
                "  \"title\": $t,\n  \"text\": $x,\n  \"source\": {\n    \"label\": $s\n  }\n}\n"
            require(json.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "文件超过 32 KiB" }
            return BrowserReaderClip(title, text, label, id, json)
        }
    }
}
