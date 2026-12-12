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
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]") ?: return null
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


/**
 * Media-owned inbound resource and persisted-header validation. Browser discovery
 * is deliberately not part of the Media compile/runtime dependency closure.
 * All URL parsing uses the JDK: no dependency on Core's internal Kotlin symbols.
 */
internal object MediaSourcePolicy {
    private const val MAX_URL_LENGTH = 8192
    private val kindByExtension = mapOf(
        "m3u8" to "HLS", "mpd" to "DASH",
        "mp4" to "VIDEO", "m4v" to "VIDEO", "webm" to "VIDEO",
        "mp3" to "AUDIO", "m4a" to "AUDIO", "aac" to "AUDIO",
        "ogg" to "AUDIO", "oga" to "AUDIO", "wav" to "AUDIO"
    )

    fun safeHttpUrl(raw: String): String? {
        if (raw.isBlank() || raw.length > MAX_URL_LENGTH ||
            raw.any { it.code <= 32 || it.code == 127 }) return null
        val uri = try { URI(raw) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.rawFragment != null || uri.port < -1 ||
            uri.port == 0 || uri.port > 65535) return null
        return raw
    }

    fun detectKind(raw: String): String? {
        val valid = safeHttpUrl(raw) ?: return null
        val path = try { URI(valid).path.lowercase(Locale.ROOT) }
            catch (_: Exception) { return null }
        return kindByExtension[path.substringAfterLast('.', "")]
    }

    fun sameOrigin(first: String, second: String): Boolean {
        return try {
            val left = URI(safeHttpUrl(first) ?: return false)
            val right = URI(safeHttpUrl(second) ?: return false)
            fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
            left.scheme.equals(right.scheme, true) && left.host.equals(right.host, true) && port(left) == port(right)
        } catch (_: Exception) { false }
    }

    /** Never persist/forward Cookie, Authorization, query-bearing Referer or arbitrary headers. */
    fun safeHeaders(mediaUrl: String, offered: Map<String, String>): Map<String, String> {
        val valid = safeHttpUrl(mediaUrl) ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        offered["User-Agent"]?.takeIf {
            it.length in 1..384 && it.none { ch -> ch.code < 32 || ch.code == 127 }
        }?.let { result["User-Agent"] = it }
        if (valid.startsWith("https://", ignoreCase = true)) {
            val reference = offered["Referer"].orEmpty()
            val origin = httpsOrigin(reference)
            if (origin != null) result["Referer"] = origin
        }
        return result
    }

    private fun httpsOrigin(value: String): String? {
        val uri = try { URI(value) } catch (_: Exception) { return null }
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port > 65535 || uri.port == 0) return null
        val host = uri.host.lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        val label = if (host.contains(":")) "[$host]" else host
        return "https://" + label +
            (if (uri.port == -1 || uri.port == 443) "" else ":" + uri.port) + "/"
    }
}


/**
 * A completed DownloadIndex row is necessary but not sufficient evidence of a
 * complete direct media file. HLS/DASH manifests require end-to-end offline
 * verification and never become VERIFIED from one cache span.
 */
internal object MediaCompletedCachePolicy {
    enum class Evidence { VERIFIED, MISSING, UNKNOWN }

    fun classify(kind: String, expectedBytes: Long, fullyCached: Boolean, indexedBytes: Long = -1): Evidence {
        val direct = kind.uppercase(Locale.ROOT) in setOf(
            "VIDEO", "AUDIO", "MP4", "M4V", "WEBM",
            "MP3", "M4A", "AAC", "OGG", "OGA", "WAV", "OPUS", "FLAC"
        )
        if (!direct || expectedBytes < 0L) return Evidence.UNKNOWN
        if (expectedBytes > 0L && indexedBytes > 0L && expectedBytes != indexedBytes) return Evidence.MISSING
        if (expectedBytes == 0L) return Evidence.MISSING
        return if (fullyCached) Evidence.VERIFIED else Evidence.MISSING
    }
}
