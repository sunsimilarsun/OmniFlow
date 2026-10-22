package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Suggest an existing saved file when a signed resource URL changes.
 *
 * A match is only an unverified HINT for a human confirmation. Two URLs with
 * identical host and path may legitimately point to different videos when
 * their query strings differ. NEVER use this helper to merge cache keys or
 * schedule an automatic playback/download.
 */
object MediaSavedCandidateMatch {
    fun sameLocationDifferentQuery(current: String, saved: String): Boolean {
        val first = parse(current) ?: return false
        val second = parse(saved) ?: return false
        return first.origin == second.origin &&
            first.path == second.path &&
            first.query != second.query
    }

    private data class SafeLocation(
        val origin: String, val path: String, val query: String?
    )

    private fun parse(url: String): SafeLocation? {
        return try {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host.isBlank() || uri.rawUserInfo != null || uri.rawFragment != null ||
            uri.port > 65535 || uri.port < -1) return null
        val path = uri.rawPath.orEmpty()
        if (path.isBlank() || path == "/") return null
        val lowered = path.lowercase(Locale.ROOT)
        if (lowered.contains("/../") || lowered.contains("/./") ||
            lowered.endsWith("/..") || lowered.endsWith("/.") ||
            "%2e" in lowered || "%2f" in lowered || "%5c" in lowered ||
            '\\' in path) return null
        val normalizedPort = when {
            uri.port == -1 -> ""
            scheme == "https" && uri.port == 443 -> ""
            scheme == "http" && uri.port == 80 -> ""
            else -> ":${uri.port}"
        }
        val normalizedHost = if (host.contains(':')) "[$host]" else host
        SafeLocation("$scheme://$normalizedHost$normalizedPort", path, uri.rawQuery)
        } catch (_: Exception) {
            null
        }
    }
}
