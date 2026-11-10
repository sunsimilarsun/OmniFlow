package dev.omniflow.omniflow

import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * Pure classification and public-address rules for bounded media verification.
 * No network operations are performed by this class.
 */
object MediaProbePolicy {
    const val MAX_PROBES_PER_SCAN = 12
    /** Automatic work never retries an identifier or exceeds this budget for one page generation. */
    const val MAX_AUTO_PROBES_PER_PAGE = 12
    const val MAX_PENDING_REQUESTS = 80
    const val MAX_RESPONSE_BYTES = 32 * 1024
    const val MAX_REDIRECTS = 3
    const val MAX_EXCHANGES = 6
    const val MAX_CONCURRENT = 2
    const val TOTAL_TIMEOUT_MS = 8_000L
    private val excludedExtensions = setOf("js", "css", "html", "htm", "json", "xml", "png", "jpg",
        "jpeg", "gif", "svg", "ico", "woff", "woff2", "ttf", "otf", "webp",
        "avif", "map", "txt", "pdf", "zip", "apk", "vtt", "srt")
    private val mediaHints = listOf("video", "stream", "playlist", "manifest", "master", "media",
        "play", "hls", "dash", "vod", "m3u8", "mpd")
    private val nonMediaTypes = setOf("text/html", "application/json", "application/javascript",
        "text/javascript", "image/png", "image/jpeg")
    private val mpdSignature = Regex("<(?:[A-Za-z_][\\w.-]*:)?MPD(?:\\s|>)")

    data class Finding(val kind: String, val evidence: String, val playlistType: String = "")
    data class Result(
        val kind: String?,
        val evidence: String,
        val statusCode: Int? = null,
        val playlistType: String = "",
        val state: MediaSniffer.Status = if (kind == null) MediaSniffer.Status.UNVERIFIED else MediaSniffer.Status.VERIFIED,
        val finalUrl: String? = null,
        val mimeType: String? = null,
        val sizeBytes: Long? = null,
        val manifest: BrowserMediaManifest.Summary? = null,
        val requestCount: Int = 0,
        val bytesRead: Int = 0,
        val effectiveHeaders: Map<String, String> = emptyMap()
    )

    fun canProbe(url: String): Boolean = MediaSniffer.httpUri(url) != null

    /** Filter obvious assets/fragments; unknown API endpoints need a media path hint. */
    fun couldContainMedia(url: String, method: String, mainFrame: Boolean): Boolean =
        potentialUri(url, method, mainFrame) != null

    internal fun potentialUri(url: String, method: String, mainFrame: Boolean): URI? {
        if (mainFrame || !method.equals("GET", ignoreCase = true)) return null
        val uri = MediaSniffer.httpUri(url) ?: return null
        val extension = MediaSniffer.pathExtension(uri)
        if (MediaSniffer.isFragmentExtension(extension) || extension in excludedExtensions) return null
        if (MediaSniffer.kindForExtension(extension) != null) return uri
        val path = uri.path.lowercase(Locale.ROOT)
        val pathQuery = (path + "?" + uri.rawQuery.orEmpty().take(180)).lowercase(Locale.ROOT)
        return if (mediaHints.any { it in pathQuery }) uri else null
    }

    fun classify(contentType: String?, bytes: ByteArray): Finding? {
        val type = contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (type in nonMediaTypes) return null
        // Inspect binary signatures before decoding a 32 KiB sample as text. Embedded XML
        // metadata inside a genuine MP4/MP3 must not be mistaken for a DASH manifest.
        if (bytes.size >= 12 && bytes[4] == 102.toByte() && bytes[5] == 116.toByte() &&
            bytes[6] == 121.toByte() && bytes[7] == 112.toByte())
            return Finding(if (type == "audio/mp4") "AUDIO" else "VIDEO", "MP4 ftyp 文件头")
        if (bytes.size >= 3 && bytes[0] == 73.toByte() && bytes[1] == 68.toByte() && bytes[2] == 51.toByte())
            return Finding("AUDIO", "MP3 ID3 文件头")
        val prefix = String(bytes, 0, minOf(bytes.size, MAX_RESPONSE_BYTES), Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (prefix.startsWith("#EXTM3U")) {
            val playlist = when {
                prefix.contains("#EXT-X-STREAM-INF") || prefix.contains("#EXT-X-MEDIA:") -> "MASTER"
                prefix.contains("#EXTINF") || prefix.contains("#EXT-X-TARGETDURATION") -> "MEDIA"
                else -> "UNKNOWN"
            }
            return Finding("HLS", "HLS 清单签名", playlist)
        }
        if (mpdSignature.containsMatchIn(prefix.take(4096))) {
            return Finding("DASH", "DASH MPD 签名")
        }
        return when (type) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl",
            "audio/mpegurl", "audio/x-mpegurl" -> Finding("HLS", "服务器媒体 Content-Type")
            "application/dash+xml" -> Finding("DASH", "服务器媒体 Content-Type")
            "video/mp4", "video/webm", "video/quicktime" ->
                Finding("VIDEO", "服务器媒体 Content-Type")
            "audio/mpeg", "audio/mp4", "audio/aac", "audio/ogg", "audio/wav" ->
                Finding("AUDIO", "服务器媒体 Content-Type")
            else -> null
        }
    }

    /**
     * Strictly public address policy. Used by OkHttp's actual socket DNS
     * resolution, NOT a separate preflight that could suffer DNS rebinding.
     */
    fun isPublicAddress(ip: InetAddress): Boolean {
        if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress ||
            ip.isSiteLocalAddress || ip.isMulticastAddress) return false
        val b = ip.address.map { it.toInt() and 0xff }
        if (b.size == 4) {
            val a = b[0]
            val c = b[1]
            val d = b[2]
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && c in 64..127) &&
                !(a == 169 && c == 254) &&
                !(a == 172 && c in 16..31) &&
                !(a == 192 && (c == 168 || c == 0 || (c == 88 && d == 99))) &&
                !(a == 198 && (c in 18..19 || (c == 51 && d == 100))) &&
                !(a == 203 && c == 0 && d == 113)
        }
        if (b.size == 16) {
            // Only unicast 2000::/3, excluding documentation range 2001:db8::/32.
            return (b[0] and 0xe0) == 0x20 &&
                !(b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8)
        }
        return false
    }
}
