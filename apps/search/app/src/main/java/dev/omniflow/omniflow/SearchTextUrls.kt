package dev.omniflow.omniflow

import java.net.IDN
import java.net.URI
import java.util.Locale

/** Text suggestions only: no navigation, source selection, network or query rewriting. */
internal object SearchTextUrls {
    const val MAX_LINKS = 4
    private const val MAX_INPUT = 8192
    private const val MAX_URL = 2048
    private val starts = Regex(
        "https?://|www\\.|[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+",
        RegexOption.IGNORE_CASE)
    private val blockedScheme = Regex("(?:javascript|file|intent|data|content|ftp|mailto):", RegexOption.IGNORE_CASE)
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", RegexOption.IGNORE_CASE)
    private val topLevel = Regex("(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})", RegexOption.IGNORE_CASE)
    private const val HARD_BOUNDARIES = "<>\"`，。！？；：、‘’“”「」『』【】《》〈〉（）"

    /** An existing direct address is not prose: preserve its legal punctuation and length. */
    fun wholeWebAddress(raw: String): String? {
        val input = raw.trim()
        if (input.length > MAX_INPUT || input.any { it.isWhitespace() || it.isISOControl() || it in HARD_BOUNDARIES } ||
            !(input.startsWith("http://", true) || input.startsWith("https://", true) || input.startsWith("www.", true)))
            return null
        return normalize(input, MAX_INPUT)?.second
    }

    /** Preserve the first spelling and order. Only missing http(s) schemes are supplied. */
    fun extract(raw: String, limit: Int = MAX_LINKS): List<String> {
        if (limit <= 0) return emptyList()
        wholeWebAddress(raw)?.let { return listOf(it) }
        if (raw.length > MAX_INPUT || '\u0000' in raw) return emptyList()
        val found = linkedMapOf<String, String>()
        var position = 0
        while (position < raw.length && found.size < limit.coerceAtMost(MAX_LINKS)) {
            val match = starts.find(raw, position) ?: break
            val start = match.range.first
            var end = start
            while (end < raw.length && !boundary(raw[end])) end++
            position = end.coerceAtLeast(match.range.last + 1)
            // Do not turn an email, another protocol, or part of a host/path into a new URL.
            if (start > 0 && (raw[start - 1].isAsciiWord() || raw[start - 1] in "_@-./:%+\\")) continue
            val tokenStart = (start - 1 downTo 0).firstOrNull { boundary(raw[it]) && raw[it] != '"' }?.plus(1) ?: 0
            if (blockedScheme.containsMatchIn(raw.substring(tokenStart, start))) continue
            val candidate = trimSentenceEnd(raw.substring(start, end), raw.getOrNull(start - 1) == '\'')
            val validated = normalize(candidate) ?: continue
            found.putIfAbsent(validated.first, validated.second)
        }
        return found.values.toList()
    }

    private fun boundary(char: Char) = char.isWhitespace() || char.isISOControl() || char in HARD_BOUNDARIES
    private fun Char.isAsciiWord() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    private fun trimSentenceEnd(value: String, quoted: Boolean): String {
        var end = value.length
        while (end > 0) {
            val last = value[end - 1]
            if (last in ".," || (quoted && last == '\'')) { end--; continue }
            val opening = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
            if (opening != null) {
                val content = value.substring(0, end)
                if (content.count { it == last } > content.count { it == opening }) { end--; continue }
            }
            break
        }
        return value.substring(0, end)
    }

    /** Key and launch URL; the key folds only scheme/host, never path, parameters or escapes. */
    private fun normalize(candidate: String, maxSize: Int = MAX_URL): Pair<String, String>? {
        if (candidate.isEmpty() || candidate.length > maxSize || '\\' in candidate) return null
        val explicit = candidate.startsWith("https://", true) || candidate.startsWith("http://", true)
        val value = if (explicit) candidate else "https://$candidate"
        if (value.length > maxSize) return null
        val uri = try { URI(value) } catch (_: IllegalArgumentException) { return null }
            catch (_: java.net.URISyntaxException) { return null }
        val authority = uri.rawAuthority ?: return null
        if (authority.isEmpty() || '@' in authority) return null
        val host: String
        val port: String
        if (authority.startsWith('[')) {
            val closing = authority.indexOf(']')
            if (closing < 0 || uri.host == null) return null
            host = authority.substring(0, closing + 1)
            port = authority.substring(closing + 1)
        } else {
            host = authority.substringBefore(':')
            port = authority.substring(host.length)
            val ascii = try { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }
                catch (_: IllegalArgumentException) { return null }
            val labels = ascii.removeSuffix(".").split('.')
            if (ascii.length !in 1..253 || labels.any { !label.matches(it) }) return null
            if (ascii.all { it.isDigit() || it == '.' }) {
                if (!explicit || labels.size != 4 || labels.any { (it.toIntOrNull() ?: 256) !in 0..255 }) return null
            } else if (!explicit && (labels.size < 2 || !topLevel.matches(labels.last()))) return null
        }
        if (port.isNotEmpty() && (!port.startsWith(':') || port.length < 2 ||
                port.drop(1).any { it !in '0'..'9' } || (port.drop(1).toIntOrNull() ?: -1) !in 1..65535)) return null
        val suffix = value.substring(value.indexOf("://") + 3 + authority.length)
        val key = uri.scheme.lowercase(Locale.ROOT) + "://" + host.lowercase(Locale.ROOT) + port + suffix
        return key to value
    }
}
