package dev.omniflow.omniflow

import java.util.Locale

/**
 * Stateless, side-effect-free Router input classification.
 *
 * This does not execute a command or change the selected search source.
 * A command is recognized ONLY when its alias is already configured.
 * It can be extracted into a standalone Search APK without Android dependencies.
 */
internal object SearchQueryParser {
    enum class Kind { EMPTY, TEXT, URL, FORMULA, COMMAND, SOURCE_SELECT }

    data class Parsed(
        val kind: Kind,
        val text: String,
        val terms: List<String> = emptyList(),
        val sourceId: String? = null,
        val alias: String? = null,
        val quotedTerms: Set<String> = emptySet(),
        val error: String? = null
    )

    private val aliasSyntax = Regex("[A-Za-z0-9_-]{1,20}")
    private const val MAX_TERMS = 16
    private data class Tokens(val terms: List<String>, val quoted: Set<String>, val error: String?)

    private fun text(kind: Kind, input: String, source: String? = null, alias: String? = null): Parsed {
        val tokens = tokenize(input)
        return Parsed(kind, input, tokens.terms, source, alias, tokens.quoted, tokens.error)
    }

    fun parse(
        raw: String,
        sourceAliases: Map<String, String> = emptyMap(),
        looksLikeFormula: (String) -> Boolean = { false }
    ): Parsed {
        val input = raw.trim()
        if (input.length > 8192 || '\u0000' in input)
            return Parsed(Kind.TEXT, input, error = "查询过长或含无效字符")
        if (input.isEmpty()) return Parsed(Kind.EMPTY, "")
        if (SearchTextUrls.wholeWebAddress(input) != null) {
            return Parsed(Kind.URL, input)
        }
        if (looksLikeFormula(input)) return Parsed(Kind.FORMULA, input)

        val prefix = input.takeWhile { !it.isWhitespace() }
        if (aliasSyntax.matches(prefix)) {
            val matches = sourceAliases.entries.filter {
                it.key.isNotEmpty() && it.key.equals(prefix, ignoreCase = true) && it.value.isNotBlank()
            }.map { it.value }.distinct()
            if (matches.size > 1) return Parsed(Kind.SOURCE_SELECT, "", alias = prefix,
                error = "来源别名不唯一，请在来源管理中修正")
            val source = matches.singleOrNull()
            if (source != null) {
                val payload = input.substring(prefix.length).trim()
                return if (payload.isEmpty()) {
                    Parsed(Kind.SOURCE_SELECT, "", sourceId = source, alias = prefix)
                } else {
                    text(Kind.COMMAND, payload, source, prefix)
                }
            }
        }
        return text(Kind.TEXT, input)
    }

    /** Reserve the longest full name first. Only a unique enabled target at that length can run. */
    fun parseNamed(raw: String, sources: Sequence<Pair<String, String>>,
                   enabled: (String) -> Boolean = { true }): Parsed {
        if (raw.length > 8192 || '\u0000' in raw)
            return Parsed(Kind.SOURCE_SELECT, "", error = "查询过长或含无效字符")
        val input = raw.trim().removePrefix("@")
        val matches = sources.filter { (name, id) ->
            id.isNotBlank() && name.isNotBlank() && input.startsWith(name, ignoreCase = true) &&
                (input.length == name.length || input[name.length].isWhitespace())
        }.toList()
        // An unresolved @target is never executable. Preserve only a keyword preview for explicit re-selection.
        val length = matches.maxOfOrNull { it.first.length } ?: input.indexOfFirst { it.isWhitespace() }
        val payload = if (length > 0) input.substring(length).trim() else ""
        val ids = matches.filter { it.first.length == length }.map { it.second }.distinct()
        val id = ids.singleOrNull(enabled)
            ?: return Parsed(Kind.SOURCE_SELECT, payload, sourceId = ids.singleOrNull())
        return if (payload.isEmpty()) Parsed(Kind.SOURCE_SELECT, "", sourceId = id)
            else text(Kind.COMMAND, payload, id)
    }

    /** Quotes group a literal phrase; escaping only applies to a quote or backslash. */
    private fun tokenize(input: String): Tokens {
        val terms = mutableListOf<String>()
        val quoted = linkedSetOf<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var index = 0
        var emptyPhrase = false
        fun emit(isQuoted: Boolean) {
            val value = java.text.Normalizer.normalize(token.toString(), java.text.Normalizer.Form.NFKC).trim()
            token.setLength(0)
            if (isQuoted && value.isEmpty()) emptyPhrase = true
            if (value.isNotEmpty()) { terms += value; if (isQuoted) quoted += value }
        }
        while (index < input.length) {
            val c = input[index]
            val closing = quote
            if (c == '\\' && index + 1 < input.length &&
                (input[index + 1] in charArrayOf('"', '“', '”', '\\'))) {
                token.append(input[++index])
            } else if (closing != null) {
                if (c == closing) { emit(true); quote = null } else token.append(c)
            } else if (c == '"' || c == '“') {
                emit(false); quote = if (c == '“') '”' else '"'
            } else if (c.isWhitespace() || c in charArrayOf(',', '，', ';', '；', '、')) {
                emit(false)
            } else token.append(c)
            if (terms.size > MAX_TERMS) return Tokens(emptyList(), emptySet(), "本机查询最多支持 $MAX_TERMS 个关键词或短语")
            index++
        }
        if (quote != null) return Tokens(emptyList(), emptySet(), "引号尚未闭合，请补齐短语引号")
        emit(false)
        if (emptyPhrase) return Tokens(emptyList(), emptySet(), "引号内需要有效关键词，空短语未执行")
        if (terms.size > MAX_TERMS) return Tokens(emptyList(), emptySet(), "本机查询最多支持 $MAX_TERMS 个关键词或短语")
        return Tokens(terms.distinct(), quoted, null)
    }
}
