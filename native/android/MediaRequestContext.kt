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
    fun forCandidate(
        pageUrl: String,
        mediaUrl: String,
        requestHeaders: Map<String, String>,
        webViewUserAgent: String
    ): Map<String, String> {
        // Media owns this policy. A standalone player must not pull the
        // Browser sniffer (or a WebView) into its dependency closure.
        if (!safeHttpUrl(mediaUrl)) return emptyMap()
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

    // Keep the context sanitizer a stateless compile-time helper: Browser may
    // also compile it without depending on the player's private source policy.
    private fun safeHttpUrl(raw: String): Boolean {
        if (raw.length !in 1..8192 || raw.any { it.code <= 32 || it.code == 127 }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port <= 65535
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
