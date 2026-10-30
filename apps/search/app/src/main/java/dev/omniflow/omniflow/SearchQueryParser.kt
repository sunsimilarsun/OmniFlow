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
        val alias: String? = null
    )

    private val aliasSyntax = Regex("[A-Za-z0-9_-]{1,20}")
    private val termSeparators = Regex("[\\s,，;；、]+")

    fun parse(
        raw: String,
        sourceAliases: Map<String, String> = emptyMap(),
        looksLikeFormula: (String) -> Boolean = { false }
    ): Parsed {
        val input = raw.trim()
        if (input.isEmpty()) return Parsed(Kind.EMPTY, "")
        val lower = input.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("www.")) {
            return Parsed(Kind.URL, input)
        }
        if (looksLikeFormula(input)) return Parsed(Kind.FORMULA, input)

        val prefix = input.takeWhile { !it.isWhitespace() }
        if (aliasSyntax.matches(prefix)) {
            val source = sourceAliases.entries.firstOrNull {
                it.key.isNotEmpty() && it.key.equals(prefix, ignoreCase = true) && it.value.isNotBlank()
            }?.value
            if (source != null) {
                val payload = input.substring(prefix.length).trim()
                return if (payload.isEmpty()) {
                    Parsed(Kind.SOURCE_SELECT, "", sourceId = source, alias = prefix)
                } else {
                    Parsed(Kind.COMMAND, payload, splitTerms(payload), source, prefix)
                }
            }
        }
        return Parsed(Kind.TEXT, input, splitTerms(input))
    }

    private fun splitTerms(input: String): List<String> =
        input.split(termSeparators).asSequence().filter(String::isNotBlank)
            .take(16).toList()
}
