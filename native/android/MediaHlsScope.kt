package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * A restricted, directory-bound HLS context scope. Never follows a redirect
 * across origins, and never authorizes arbitrary siblings or root-wide paths.
 */
object MediaHlsScope {
    data class Scope(val origin: String, val directory: String)

    fun scopeForManifest(url: String): Scope? {
        val uri = httpsUri(url) ?: return null
        val path = uri.rawPath.orEmpty()
        val dir = path.substringBeforeLast('/', "")
        // Root-level manifests do not grant a whole-origin header scope.
        if (dir.isEmpty() || dir == "/") return null
        return Scope(origin(uri), "$dir/")
    }

    fun matches(scope: Scope, url: String): Boolean {
        val uri = httpsUri(url) ?: return false
        return origin(uri) == scope.origin &&
            uri.rawPath.orEmpty().startsWith(scope.directory) &&
            uri.rawPath.orEmpty().length > scope.directory.length
    }

    private fun httpsUri(url: String): URI? = try {
        val uri = URI(url)
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port !in -1..65535 || uri.rawFragment != null ||
            uri.rawPath.orEmpty().contains("/../") ||
            uri.rawPath.orEmpty().contains("/./") ||
            // A terminal /.. or /. also traverses/aliases a directory on
            // servers that normalize paths (the previous checks miss these).
            uri.rawPath.orEmpty().endsWith("/..") ||
            uri.rawPath.orEmpty().endsWith("/.") ||
            // Reject encoded dot/slash/backslash path aliases. Proxy/CDN
            // canonicalization can otherwise escape a restricted directory.
            uri.rawPath.orEmpty().lowercase(Locale.ROOT).let {
                "%2e" in it || "%2f" in it || "%5c" in it || '\\' in it
            }) null else uri
    } catch (_: Exception) { null }

    private fun origin(uri: URI): String {
        val host = uri.host.lowercase(Locale.ROOT)
        return "https://" + (if (host.contains(':')) "[$host]" else host) +
            (if (uri.port < 0 || uri.port == 443) "" else ":${uri.port}") + "/"
    }
}
