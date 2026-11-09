package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Safe, minimal request context for a user-selected media URL.
 *
 * Never forwards Cookie, Authorization, proxy headers, request bodies or
 * arbitrary page-controlled headers. Referer is reduced to HTTPS page origin
 * (no path, search query, fragment or credentials) to avoid token exposure.
 */
object MediaRequestContext {
    /** A non-reversible, in-memory identity. Never pass raw credentials to collectors. */
    fun identity(requestHeaders: Map<String, String>): String {
        val values = requestHeaders.entries
            .filter { it.key.lowercase(Locale.ROOT) in setOf("cookie", "authorization", "user-agent", "referer", "origin") }
            .sortedBy { it.key.lowercase(Locale.ROOT) }
            .joinToString("\u0000") { it.key.lowercase(Locale.ROOT) + "=" + it.value.take(16384) }
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(values.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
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
        val safe = MediaSniffer.safeHttpUrl(raw)
        val uri = safe?.let(::URI)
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
        return if (origin(from) == origin(to)) safe else emptyMap()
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
