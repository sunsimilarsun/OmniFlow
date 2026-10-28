package dev.omniflow.omniflow.content

import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Strict syntactic boundary for S02's portable JSON. org.json accepts some
 * non-standard JSON spellings and some implementations keep the last duplicate
 * key, which silently discards a previous source ID or relation. Inspect the
 * original text BEFORE constructing JSONObject, including nested B10 anchors.
 *
 * This is a bounded validator, not a second persistence engine or serializer.
 */
internal object S02StrictJson {
    private const val MAX_DEPTH = 32
    private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    private val HEX = "0123456789abcdefABCDEF"

    fun decodeUtf8(bytes: ByteArray, maximumBytes: Int = 4 * 1024 * 1024): String {
        if (bytes.size > maximumBytes) throw S02Rejected("S02_FILE_TOO_LARGE")
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            throw S02Rejected("S02_INVALID_UTF8")
        }
    }

    fun check(raw: String) {
        ContentContract.requireUnicode(raw)
        Parser(raw).validate()
    }

    private class Parser(private val text: String) {
        private var offset = 0
        private fun fail(): Nothing = throw S02Rejected("S02_INVALID_JSON_SYNTAX")
        private fun spaces() {
            while (offset < text.length && text[offset] in " \t\n\r") offset++
        }
        private fun expect(char: Char) {
            if (offset >= text.length || text[offset] != char) fail()
            offset++
        }

        fun validate() {
            spaces()
            parseValue(0)
            spaces()
            if (offset != text.length) fail()
        }

        private fun parseValue(depth: Int) {
            if (depth > MAX_DEPTH || offset >= text.length) fail()
            when (text[offset]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> string()
                else -> {
                    val start = offset
                    while (offset < text.length &&
                        text[offset] !in " \t\n\r,]}") offset++
                    val word = text.substring(start, offset)
                    if (word !in setOf("true", "false", "null") && !NUMBER.matches(word)) fail()
                }
            }
        }

        private fun parseObject(depth: Int) {
            expect('{')
            spaces()
            if (offset < text.length && text[offset] == '}') { offset++; return }
            val seen = HashSet<String>()
            while (true) {
                spaces()
                if (offset >= text.length || text[offset] != '"') fail()
                val key = string()
                if (!seen.add(key)) throw S02Rejected("S02_DUPLICATE_JSON_KEY")
                spaces()
                expect(':')
                spaces()
                parseValue(depth)
                spaces()
                if (offset < text.length && text[offset] == '}') { offset++; return }
                expect(',')
                spaces()
                if (offset >= text.length || text[offset] == '}') fail()
            }
        }

        private fun parseArray(depth: Int) {
            expect('[')
            spaces()
            if (offset < text.length && text[offset] == ']') { offset++; return }
            while (true) {
                parseValue(depth)
                spaces()
                if (offset < text.length && text[offset] == ']') { offset++; return }
                expect(',')
                spaces()
                if (offset >= text.length || text[offset] == ']') fail()
            }
        }

        /** JSONTokener is used only to decode the already bounded string token
         * (including escaped key names); the surrounding grammar is our strict
         * scanner. Duplicate keys compare their unescaped spelling. */
        private fun string(): String {
            val start = offset
            expect('"')
            var terminated = false
            while (offset < text.length) {
                val c = text[offset++]
                if (c == '"') { terminated = true; break }
                if (c.code < 32) fail()
                if (c == '\\') {
                    if (offset >= text.length) fail()
                    val escaped = text[offset++]
                    if (escaped == 'u') {
                        if (offset + 4 > text.length ||
                            (offset until offset + 4).any { text[it] !in HEX }) fail()
                        offset += 4
                    } else if (escaped !in "\"\\/bfnrt") fail()
                }
            }
            if (!terminated) fail()
            return try {
                val value = JSONTokener(text.substring(start, offset)).nextValue()
                (value as? String) ?: fail()
            } catch (e: S02Rejected) { throw e }
            catch (_: Exception) { fail() }
        }
    }
}
