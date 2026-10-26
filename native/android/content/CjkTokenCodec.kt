package dev.omniflow.omniflow.content

import java.text.Normalizer
import java.util.Collections
import java.util.Locale

/** FTS4 candidate encoding, not a semantic search engine or a production index. */
internal object CjkTokenCodec {
    const val VERSION = 1
    const val MAX_QUERY_CODE_POINTS = 128
    const val MAX_INDEX_CODE_POINTS = 2 * 1024 * 1024
    const val MAX_WORD_UTF8_BYTES = 4096
    const val MAX_ENCODED_BYTES = 8 * 1024 * 1024
    private const val MAX_UNIQUE_TOKENS = 100000
    private const val HEX = "0123456789abcdef"
    internal data class Query(val version: Int, val matchArgument: String, val fragments: List<String>)

    fun normalize(value: String): String {
        ContentContract.requireUnicode(value)
        return Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    }
    // Versioned range policy, not a claim to cover every future Unicode extension.
    private fun han(c: Int): Boolean = c in 0x3400..0x4dbf || c in 0x4e00..0x9fff ||
        c in 0xf900..0xfaff || c in 0x20000..0x2fa1f || c in 0x30000..0x323af
    private fun blank(c: Int): Boolean = Character.isWhitespace(c) || Character.isSpaceChar(c)
    private fun word(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_WORD_UTF8_BYTES) throw ContentRejected("INDEX_TOO_LARGE")
        return buildString(1 + bytes.size * 2) {
            append('w')
            for (b in bytes) { val n = b.toInt() and 255; append(HEX[n ushr 4]); append(HEX[n and 15]) }
        }
    }

    private fun tokens(value: String, query: Boolean): List<String> {
        val result = linkedSetOf<String>()
        val run = StringBuilder()
        var previousHan = -1; var hanCount = 0; var encodedBytes = 0L
        fun add(token: String) {
            if (result.add(token)) {
                encodedBytes += token.length + 1L
                if (result.size > MAX_UNIQUE_TOKENS || encodedBytes > MAX_ENCODED_BYTES)
                    throw ContentRejected("INDEX_TOO_LARGE")
            }
        }
        fun flushWord() { if (run.isNotEmpty()) { add(word(run.toString())); run.setLength(0) } }
        fun flushHan() {
            if (query && hanCount == 1) add("c" + previousHan.toString(16))
            previousHan = -1; hanCount = 0
        }
        var offset = 0
        while (offset < value.length) {
            val cp = value.codePointAt(offset); offset += Character.charCount(cp)
            when {
                han(cp) -> {
                    flushWord()
                    if (!query) add("c" + cp.toString(16))
                    if (previousHan >= 0) add("b${previousHan.toString(16)}z${cp.toString(16)}")
                    previousHan = cp; hanCount++
                }
                Character.isLetterOrDigit(cp) -> {
                    flushHan(); run.appendCodePoint(cp)
                    if (run.length > MAX_WORD_UTF8_BYTES) throw ContentRejected("INDEX_TOO_LARGE")
                }
                else -> { flushWord(); flushHan() }
            }
        }
        flushWord(); flushHan()
        return result.toList()
    }

    fun index(value: String): String {
        if (value.length > MAX_INDEX_CODE_POINTS * 2L) throw ContentRejected("INDEX_TOO_LARGE")
        ContentContract.requireUnicode(value)
        if (value.codePointCount(0, value.length) > MAX_INDEX_CODE_POINTS) throw ContentRejected("INDEX_TOO_LARGE")
        val normalized = normalize(value)
        if (normalized.codePointCount(0, normalized.length) > MAX_INDEX_CODE_POINTS)
            throw ContentRejected("INDEX_TOO_LARGE")
        // Reject oversized indexing explicitly; never silently drop terms and mark indexed.
        return tokens(normalized, false).joinToString(" ")
    }

    fun query(raw: String): Query {
        if (raw.length > MAX_QUERY_CODE_POINTS * 2) throw ContentRejected("QUERY_TOO_LARGE")
        ContentContract.requireUnicode(raw)
        if (raw.codePointCount(0, raw.length) > MAX_QUERY_CODE_POINTS) throw ContentRejected("QUERY_TOO_LARGE")
        val normalized = normalize(raw)
        if (normalized.codePointCount(0, normalized.length) > MAX_QUERY_CODE_POINTS * 4)
            throw ContentRejected("QUERY_TOO_LARGE")
        val terms = tokens(normalized, true)
        if (terms.isEmpty()) throw ContentRejected("QUERY_NO_TERMS")
        val fragments = mutableListOf<String>(); val part = StringBuilder()
        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i); i += Character.charCount(cp)
            if (blank(cp)) {
                if (part.isNotEmpty()) { fragments.add(part.toString()); part.setLength(0) }
            } else part.appendCodePoint(cp)
        }
        if (part.isNotEmpty()) fragments.add(part.toString())
        // ASCII generated terms ONLY. The resulting expression still needs a bound SQL parameter.
        return Query(VERSION, terms.joinToString(" AND ") { "\"$it\"" }, Collections.unmodifiableList(fragments))
    }

    /** Always post-filter: unordered bigrams alone do not prove a continuous phrase. */
    fun verifies(query: Query, fields: List<String>): Boolean {
        if (query.version != VERSION) throw ContentRejected("TOKENIZER_VERSION_MISMATCH")
        if (query.fragments.isEmpty() || query.fragments.any { it.isBlank() }) throw ContentRejected("INVALID_QUERY")
        val normalized = fields.map(::normalize)
        return query.fragments.all { fragment -> normalized.any { fragment in it } }
    }
}
