package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Core-owned boundary for user-approved external media playback.
 *
 * Browser can invoke an external ACTION_VIEW player even without the optional
 * OmniFlow Media module. No Cookie, Authorization, Referer or User-Agent is
 * sent to the external application.
 */
internal object ExternalMediaRoutePolicy {
    const val MAX_URL_LENGTH = 8192

    data class Request(
        val url: String,
        val mimeType: String,
        val host: String,
        val hasQuery: Boolean
    )

    fun prepare(rawUrl: String, rawKind: String?): Request? {
        if (rawUrl.isEmpty() || rawUrl.length > MAX_URL_LENGTH ||
            rawUrl.any { it.code <= 32 || it.code == 127 }) return null
        val uri = try { URI(rawUrl) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in setOf("http", "https") ||
            uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.rawFragment != null || uri.port > 65535 || uri.port == 0) return null

        val mime = when (rawKind?.uppercase(Locale.ROOT)) {
            "AUDIO", "MP3", "M4A", "AAC", "FLAC" -> "audio/*"
            "VIDEO", "MP4", "HLS", "DASH", "WEBM", "M3U8" -> "video/*"
            else -> "video/*"
        }
        return Request(rawUrl, mime, uri.host.lowercase(Locale.ROOT),
            !uri.rawQuery.isNullOrEmpty())
    }
}
