package dev.omniflow.omniflow

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Bounded, deterministic preview/merge. No storage mutation or platform grants. */
internal object SearchImportPolicy {
    const val MAX_BYTES = 2 * 1024 * 1024
    // Opt-in limit for schema-2 backups with bounded, embedded PNG assets.
    const val MAX_BACKUP_BYTES = 48 * 1024 * 1024
    enum class Mode { KEEP_CURRENT, REPLACE_CONFLICTS }
    enum class Change { ADD, SAME, CONFLICT }
    data class Difference<T>(val key: String, val before: T?, val after: T, val change: Change)
    data class Plan<T>(val rows: List<Difference<T>>, val merged: List<T>)
    fun <T> plan(current: List<T>, incoming: List<T>, key: (T) -> String,
                 mode: Mode, limit: Int): Plan<T> {
        require(limit in 1..2048 && current.size <= limit && incoming.size <= limit) { "条数超过安全限制" }
        fun checked(values: List<T>) = values.associateBy(key).also { map ->
            require(map.size == values.size && map.keys.none(String::isBlank)) { "导入或现有数据含重复/空身份" }
        }
        val existing = checked(current); checked(incoming)
        val rows = incoming.map { value ->
            val id = key(value); val before = existing[id]
            Difference(id, before, value, when { before == null -> Change.ADD; before == value -> Change.SAME; else -> Change.CONFLICT })
        }
        val result = LinkedHashMap(existing)
        rows.forEach { row ->
            if (row.change == Change.ADD || mode == Mode.REPLACE_CONFLICTS) result[row.key] = row.after
        }
        require(result.size <= limit) { "合并后的条数超过上限，未写入任何数据" }
        return Plan(rows, result.values.toList())
    }
    fun requireUnchanged(expected: Any?, current: Any?) {
        require(expected == current) { "预览后数据已变化，请重新生成预览再确认" }
    }
    fun readUtf8(input: InputStream, limit: Int = MAX_BYTES): String {
        require(limit in 1..MAX_BACKUP_BYTES)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) { // A nonconforming provider must not cause an unbounded tight loop.
                val next = input.read(); if (next < 0) break
                require(output.size() < limit) { "导入文件过大" }; output.write(next)
            } else {
                require(output.size() + count <= limit) { "导入文件过大" }; output.write(buffer, 0, count)
            }
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString()
    }
    /** Before JSONObject: bound nesting; braces in strings do not affect depth. */
    fun checkShape(text: String, limit: Int = MAX_BYTES) {
        require(limit in 1..MAX_BACKUP_BYTES)
        require(text.toByteArray(Charsets.UTF_8).size <= limit && text.isNotBlank()) { "备份为空或过大" }
        val stack = ArrayList<Char>()
        var quoted = false; var escaped = false
        var started = false; var finished = false
        for (c in text) {
            if (finished) { require(c in " \r\n\t") { "JSON对象之后含多余内容" }; continue }
            if (!started) {
                if (c in " \r\n\t") continue
                require(c == '{') { "备份必须是单一JSON对象" }; started = true
            }
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
                require(c.code >= 32) { "JSON字符串包含控制字符" }
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> { stack += c; require(stack.size <= 20) { "JSON嵌套过深" } }
                '}', ']' -> {
                    require(stack.isNotEmpty() && stack.removeAt(stack.lastIndex) == if (c == '}') '{' else '[') { "JSON括号不匹配" }
                    if (stack.isEmpty()) finished = true
                }
                else -> require(!c.isISOControl() || c in "\r\n\t") { "备份含非法控制字符" }
            }
        }
        require(started && finished && !quoted && !escaped && stack.isEmpty()) { "JSON不完整" }
        require(text.trim().startsWith('{') && text.trim().endsWith('}')) { "备份必须是JSON对象" }
    }
}
