package dev.omniflow.media

import androidx.media3.common.MimeTypes
import java.net.URI
import java.util.Locale

/** Normalize playback hints to Media3's exact MIME names without fetching the resource. */
internal object MediaTrialContentType {
    private val hlsAliases = setOf("application/x-mpegurl", "application/vnd.apple.mpegurl",
        "application/mpegurl", "audio/mpegurl", "audio/x-mpegurl")
    private val audioExtensions = setOf("mp3", "m4a", "aac", "ogg", "oga", "wav", "flac", "opus")

    /** Audio is descriptive metadata; a wildcard must not force a Media3 extractor. */
    fun kind(uri: String, declaredMime: String?): String = when (mimeType(uri, declaredMime)) {
        MimeTypes.APPLICATION_M3U8 -> "HLS"
        MimeTypes.APPLICATION_MPD -> "DASH"
        else -> {
            val mime = declaredMime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            val extension = runCatching { URI(uri).path?.substringAfterLast('.', "")?.lowercase(Locale.ROOT) }.getOrNull()
            if (mime?.startsWith("audio/") == true || extension in audioExtensions) "AUDIO" else "VIDEO"
        }
    }

    fun mimeType(uri: String, declaredMime: String?): String? {
        val mime = declaredMime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (mime in hlsAliases) return MimeTypes.APPLICATION_M3U8
        if (mime == "application/dash+xml") return MimeTypes.APPLICATION_MPD
        // Generic or unrecognized MIME hints must not hide a manifest's path extension.
        val path = try { URI(uri).path?.lowercase(Locale.ROOT) } catch (_: Exception) { null }
        return when {
            path?.endsWith(".m3u8") == true -> MimeTypes.APPLICATION_M3U8
            path?.endsWith(".mpd") == true -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }
}
