package dev.omniflow.notes

import dev.omniflow.omniflow.content.ContentContract
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** Public-facing reasons are fixed strings. Never log untrusted content or a provider URI. */
internal enum class ClipIssue(val explanation: String) {
    SIZE("摘录文件超过 32 KiB，未导入。"),
    ENCODING("文件不是有效的 UTF-8 文本，未导入。"),
    FORMAT("摘录文件已损坏或字段不符合要求，未导入。"),
    VERSION("不支持这个摘录版本，请选择 omniflow.clip/v1 文件。"),
    ID("摘录 ID 格式不正确，未导入。"),
    LENGTH("标题和来源须为 1–120 个字符，正文须为 1–4,000 个字符，均不能为空白。"),
    READ("无法读取所选文件，请在本机重新选择。"),
    PICKER("未找到可用的系统文件选择器。"),
    SELECTION("请仅选择一个本地摘录文件。"),
    DAMAGED("相同 ID 的原笔记无法核验，已停止导入并保留原文件。")
}
internal class ClipFailure(val reason: ClipIssue) : IllegalArgumentException(reason.name)
internal class AlreadyImported(val original: Note) : IllegalStateException("Duplicate clip")

/** The source key is data, never a file path or an executable URL. */
internal data class Origin(val key: String, val label: String) {
    init {
        if (!BrowserClip.validId(key) || !BrowserClip.validText(label,120)) throw ClipFailure(ClipIssue.FORMAT)
    }
    // Stable UUIDv8 maps one Browser ID to one note, including in Trash.
    // A full key equality check is still required when reading an existing directory.
    val noteId: String get() {
        val h = ContentContract.sourceFingerprint("browser",key)
        val variant = "89ab"[h[16].digitToInt(16) and 3]
        return h.take(8)+"-"+h.substring(8,12)+"-8"+h.substring(13,16)+"-"+variant+
            h.substring(17,20)+"-"+h.substring(20,32)
    }
}

/** Only the checked reader below can construct a file preview. */
internal class BrowserClip private constructor(
    val origin: Origin, val title: String, val text: String
) {
    companion object {
        const val SCHEMA = "omniflow.clip/v1"
        const val LIMIT = 32 * 1024
        private val keyPattern = Regex("clip_[a-f0-9]{12,64}")
        fun validId(value: String) = keyPattern.matches(value)
        fun validText(s: String, max: Int) = s.length <= max * 2 &&
            s.codePointCount(0,s.length) in 1..max &&
            s.any { !it.isWhitespace() && it != '\uFEFF' && it != '\u0085' }

        /** Bounded streaming. A deceptive, absent or stale provider length cannot bypass this cap. */
        fun read(input: InputStream): BrowserClip {
            val buffer = ByteArray(LIMIT+1)
            var size = 0
            while (size < buffer.size) {
                val n = input.read(buffer,size,buffer.size-size)
                if (n == -1) break
                if (n <= 0 || n > buffer.size-size) throw ClipFailure(ClipIssue.READ)
                size += n
            }
            if (size > LIMIT) throw ClipFailure(ClipIssue.SIZE)
            val raw = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer,0,size)).toString()
            } catch (_: CharacterCodingException) { throw ClipFailure(ClipIssue.ENCODING) }
            val fields = StringsOnly(raw.removePrefix("\uFEFF")).parse()
            if (fields.getValue("schema") != SCHEMA) throw ClipFailure(ClipIssue.VERSION)
            val id = fields.getValue("id")
            if (!validId(id)) throw ClipFailure(ClipIssue.ID)
            val title = fields.getValue("title")
            val text = fields.getValue("text")
            val label = fields.getValue("source")
            if (!validText(title,120) || !validText(text,4000) || !validText(label,120))
                throw ClipFailure(ClipIssue.LENGTH)
            return BrowserClip(Origin(id,label),title,text)
        }
    }

    /**
     * A deliberately closed JSON grammar, not Android's permissive JSONTokener.
     * Maximum depth two. No numbers, type coercion, comments, duplicate names or trailing commas.
     * Decoded property names are compared so escaped duplicate names are also rejected.
     */
    private class StringsOnly(private val input: String) {
        private var pos = 0
        private fun bad(): Nothing = throw ClipFailure(ClipIssue.FORMAT)
        private fun whitespace() {
            while (pos < input.length && input[pos] in " \t\r\n") pos++
        }
        private fun take(c: Char): Boolean {
            whitespace()
            if (input.getOrNull(pos) != c) return false
            pos++
            return true
        }
        private fun expect(c: Char) { if (!take(c)) bad() }
        private fun next() = input.getOrNull(pos++) ?: bad()
        private fun quoted(): String {
            expect('"')
            val result = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> {
                        val value = result.toString()
                        try { ContentContract.requireUnicode(value) }
                        catch (_: IllegalArgumentException) { bad() }
                        return value
                    }
                    '\\' -> when (val esc = next()) {
                        '"','\\','/' -> result.append(esc)
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000C')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            var x = 0
                            repeat(4) {
                                val hex = next()
                                if (hex !in "0123456789abcdefABCDEF") bad()
                                x = x*16+hex.digitToInt(16)
                            }
                            result.append(x.toChar())
                        }
                        else -> bad()
                    }
                    in '\u0000'..'\u001F' -> bad()
                    else -> result.append(c)
                }
            }
        }
        private fun source(): String {
            expect('{')
            if (quoted() != "label") bad()
            expect(':')
            val label = quoted()
            expect('}')
            return label
        }
        fun parse(): Map<String,String> {
            val required = setOf("schema","id","title","text","source")
            val fields = mutableMapOf<String,String>()
            expect('{')
            do {
                val key = quoted()
                if (key !in required || key in fields) bad()
                expect(':')
                fields[key] = if (key == "source") source() else quoted()
            } while (take(','))
            expect('}')
            whitespace()
            if (pos != input.length || fields.keys != required) bad()
            return fields
        }
    }
}
