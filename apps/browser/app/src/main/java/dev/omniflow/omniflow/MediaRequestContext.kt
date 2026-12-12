package dev.omniflow.omniflow

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/**
 * Safe, minimal request context for a user-selected media URL.
 *
 * Never forwards Cookie, Authorization, proxy headers, request bodies or
 * arbitrary page-controlled headers. Referer is reduced to HTTPS page origin
 * (no path, search query, fragment or credentials) to avoid token exposure.
 */
object MediaRequestContext {
    private val identityHeaders = setOf("cookie", "authorization", "user-agent", "referer", "origin")
    private const val HEX = "0123456789abcdef"

    internal fun sha256(value: String): String = hex(MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)))

    private fun hex(bytes: ByteArray): String {
        val result = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 255
            result[i * 2] = HEX[value ushr 4]
            result[i * 2 + 1] = HEX[value and 15]
        }
        return String(result)
    }

    /** A non-reversible, in-memory identity. Never pass raw credentials to collectors. */
    fun identity(requestHeaders: Map<String, String>): String {
        val entries = requestHeaders.entries
            .filter { it.key.lowercase(Locale.ROOT) in identityHeaders }
            .sortedBy { it.key.lowercase(Locale.ROOT) }
        val digest = MessageDigest.getInstance("SHA-256")
        for ((index, entry) in entries.withIndex()) {
            if (index != 0) digest.update(0.toByte())
            digest.update(entry.key.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
            digest.update('='.code.toByte())
            // Hash the entire value: truncation can merge different long Cookie/Auth contexts.
            // Update one header at a time instead of retaining a joined plaintext credential string.
            digest.update(entry.value.toByteArray(Charsets.UTF_8))
        }
        return hex(digest.digest())
    }

    /** Re-sanitize at the network boundary; callers cannot opt into credentials here. */
    fun safeHeaders(values: Map<String, String>): Map<String, String> = buildMap {
        for ((key, value) in values) {
            if (value.length !in 1..384 || value.any { it.code < 32 || it.code == 127 }) continue
            when {
                key.equals("User-Agent", true) -> put("User-Agent", value)
                key.equals("Referer", true) -> httpsOrigin(value)?.let { put("Referer", it) }
            }
        }
    }

    fun origin(raw: String): String? = try {
        val uri = MediaSniffer.httpUri(raw)
        if (uri == null) null else {
            val scheme = uri.scheme.lowercase(Locale.ROOT)
            val host = uri.host.lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
            val address = if (host.contains(":")) "[$host]" else host
            val port = if (uri.port < 0 || (scheme == "https" && uri.port == 443) ||
                (scheme == "http" && uri.port == 80)) "" else ":${uri.port}"
            "$scheme://$address$port"
        }
    } catch (_: Exception) { null }

    /** All transmitted headers are origin-scoped, matching the standalone handoff contract. */
    fun forRedirect(values: Map<String, String>, from: String, to: String): Map<String, String> {
        val safe = safeHeaders(values)
        val fromOrigin = origin(from)
        return if (fromOrigin != null && fromOrigin == origin(to)) safe else emptyMap()
    }

    /** Suitable for status/UI/logs: no path, signed query, fragment or userinfo. */
    fun redactedUrl(raw: String): String = origin(raw)?.plus("/…") ?: "不可分享的网页资源"

    fun forCandidate(
        pageUrl: String,
        mediaUrl: String,
        requestHeaders: Map<String, String>,
        webViewUserAgent: String
    ): Map<String, String> {
        if (MediaSniffer.safeHttpUrl(mediaUrl) == null) return emptyMap()
        val result = linkedMapOf<String, String>()
        val ua = webViewUserAgent.takeIf { it.length in 1..384 && it.none { ch -> ch.code < 32 || ch.code == 127 } }
        if (ua != null) result["User-Agent"] = ua

        // Do not send page origin over cleartext media links, or send HTTPS
        // origin from a non-HTTPS document.
        val origin = httpsOrigin(pageUrl)
        if (origin != null && mediaUrl.startsWith("https://", ignoreCase = true)) {
            val observedRef = requestHeaders.entries.firstOrNull {
                it.key.equals("referer", ignoreCase = true)
            }?.value
            val observedOrigin = requestHeaders.entries.firstOrNull {
                it.key.equals("origin", ignoreCase = true)
            }?.value
            // The source must be the actual top-level document, or be absent.
            // Do not accept a cross-origin, page-injected Referer.
            val mismatch = listOfNotNull(observedRef, observedOrigin).any {
                httpsOrigin(it) != origin
            }
            if (!mismatch) result["Referer"] = origin
        }
        return result
    }

    private fun httpsOrigin(raw: String): String? = try {
        val uri = URI(raw)
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port > 65535) null
        else {
            val host = uri.host.lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
            val address = if (host.contains(":")) "[$host]" else host
            "https://" + address + (if (uri.port < 0 || uri.port == 443) "" else ":" + uri.port) + "/"
        }
    } catch (_: Exception) { null }
}
