package dev.omniflow.omniflow

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Deterministic, bounded Config/home-layout.json codec.
 *
 * The JSON parser in Android can normalize duplicate object keys. Detect them
 * in raw bytes FIRST; otherwise a malicious import could silently drop an ID,
 * field or Widget placeholder before domain validation.
 *
 * Never reads a Provider, permission, database or legacy Home store.
 */
internal object HomePortableLayoutJson {
    /** Platform-independent string quoting for a stable cross-device hash. */
    private fun quoted(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 32) {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else append(char)
            }
        }
        append('"')
    }

    private fun canonical(value: Any?): String = when (value) {
        null -> "null"
        is String -> quoted(value)
        is Boolean, is Int, is Long -> value.toString()
        is Map<*, *> -> {
            require(value.keys.all { it is String }) { "BAD_JSON_KEY" }
            value.keys.map { it as String }.sorted().joinToString(
                separator = ",", prefix = "{", postfix = "}"
            ) { key -> quoted(key) + ":" + canonical(value[key]) }
        }
        is List<*> -> value.joinToString(separator = ",", prefix = "[", postfix = "]") {
            canonical(it)
        }
        else -> throw HomePortableError("UNSUPPORTED_JSON_VALUE")
    }

    /** A small lexical JSON guard; full JSON value parsing still uses org.json. */
    private class UniqueKeys(private val raw: String) {
        private var cursor = 0
        private fun fail(code: String): Nothing = throw HomePortableError(code)
        private fun spaces() {
            while (cursor < raw.length && raw[cursor] in " \t\r\n") cursor++
        }
        private fun next(): Char = raw.getOrNull(cursor) ?: fail("BAD_JSON")
        private fun consume(c: Char) {
            spaces()
            if (next() != c) fail("BAD_JSON")
            cursor++
        }
        private fun quotedString(): String {
            spaces()
            if (next() != '"') fail("BAD_JSON")
            val begin = cursor++
            while (cursor < raw.length) {
                val char = raw[cursor++]
                if (char == '"') {
                    val literal = raw.substring(begin, cursor)
                    return try { JSONArray("[$literal]").getString(0) }
                    catch (_: JSONException) { fail("BAD_JSON") }
                }
                if (char.code < 32) fail("BAD_JSON")
                if (char == '\\') {
                    if (cursor >= raw.length) fail("BAD_JSON")
                    val escape = raw[cursor++]
                    if (escape == 'u') {
                        if (cursor + 4 > raw.length ||
                            raw.substring(cursor, cursor + 4).any {
                                it !in "0123456789abcdefABCDEF"
                            }) fail("BAD_JSON")
                        cursor += 4
                    } else if (escape !in "\"\\/bfnrt") fail("BAD_JSON")
                }
            }
            fail("BAD_JSON")
        }
        private fun value(depth: Int) {
            if (depth > 12) fail("JSON_DEPTH_EXCEEDED")
            spaces()
            when (next()) {
                '{' -> {
                    cursor++
                    spaces()
                    if (raw.getOrNull(cursor) == '}') { cursor++; return }
                    val names = mutableSetOf<String>()
                    while (true) {
                        val key = quotedString()
                        if (!names.add(key)) fail("DUPLICATE_JSON_KEY")
                        consume(':')
                        value(depth + 1)
                        spaces()
                        when (next()) {
                            '}' -> { cursor++; return }
                            ',' -> cursor++
                            else -> fail("BAD_JSON")
                        }
                    }
                }
                '[' -> {
                    cursor++
                    spaces()
                    if (raw.getOrNull(cursor) == ']') { cursor++; return }
                    var count = 0
                    while (true) {
                        if (++count > 256) fail("JSON_ARRAY_TOO_LARGE")
                        value(depth + 1)
                        spaces()
                        when (next()) {
                            ']' -> { cursor++; return }
                            ',' -> cursor++
                            else -> fail("BAD_JSON")
                        }
                    }
                }
                '"' -> { quotedString(); return }
                else -> {
                    val begin = cursor
                    while (cursor < raw.length && raw[cursor] !in ",]} \t\r\n") cursor++
                    if (begin == cursor) fail("BAD_JSON")
                }
            }
        }
        fun check() {
            value(0)
            spaces()
            if (cursor != raw.length) fail("BAD_JSON")
        }
    }

    private fun parsed(value: Any?, depth: Int): Any? {
        if (depth > 12) throw HomePortableError("JSON_DEPTH_EXCEEDED")
        return when (value) {
            null, JSONObject.NULL -> null
            is JSONObject -> {
                if (value.length() > 48) throw HomePortableError("JSON_OBJECT_TOO_LARGE")
                value.keys().asSequence().associateWith { key ->
                    parsed(value.get(key), depth + 1)
                }
            }
            is JSONArray -> {
                if (value.length() > 256) throw HomePortableError("JSON_ARRAY_TOO_LARGE")
                (0 until value.length()).map { parsed(value.get(it), depth + 1) }
            }
            is Int, is Long, is Boolean, is String -> value
            else -> throw HomePortableError("UNSUPPORTED_JSON_VALUE")
        }
    }

    fun encode(layout: HomePortableLayout): String {
        val wire = HomePortableLayoutCodec.encode(layout)
        val json = canonical(wire)
        if (json.toByteArray(Charsets.UTF_8).size > HomePortableLayoutCodec.MAX_BYTES)
            throw HomePortableError("LAYOUT_TOO_LARGE")
        return json
    }

    fun decode(json: String): HomePortableLayout {
        if (json.toByteArray(Charsets.UTF_8).size > HomePortableLayoutCodec.MAX_BYTES)
            throw HomePortableError("LAYOUT_TOO_LARGE")
        UniqueKeys(json).check()
        val raw = try { parsed(JSONObject(json), 0) as Map<*, *> }
        catch (_: JSONException) { throw HomePortableError("BAD_JSON") }
        return HomePortableLayoutCodec.decode(raw)
    }

    fun encodeUtf8(layout: HomePortableLayout): ByteArray =
        encode(layout).toByteArray(Charsets.UTF_8)

    fun decodeUtf8(bytes: ByteArray): HomePortableLayout {
        if (bytes.size > HomePortableLayoutCodec.MAX_BYTES)
            throw HomePortableError("LAYOUT_TOO_LARGE")
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw HomePortableError("BAD_UTF8")
        }
        return decode(text)
    }

    /** Hash exactly the bytes S00 must stage and read back; no private IDs. */
    fun sha256(layout: HomePortableLayout): String {
        val bytes = encode(layout).toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val alphabet = "0123456789abcdef"
        return buildString(64) {
            digest.forEach { octet ->
                val value = octet.toInt() and 255
                append(alphabet[value ushr 4])
                append(alphabet[value and 15])
            }
        }
    }
}
