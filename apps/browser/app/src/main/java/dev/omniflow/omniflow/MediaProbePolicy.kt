package dev.omniflow.omniflow

import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * Pure classification and public-address rules for opt-in B3.2b probing.
 * No network operations are performed by this class.
 */
object MediaProbePolicy {
    const val MAX_PROBES_PER_SCAN = 12
    const val MAX_PENDING_REQUESTS = 80
    const val MAX_RESPONSE_BYTES = 32 * 1024
    const val MAX_REDIRECTS = 3
    const val MAX_EXCHANGES = 6
    const val MAX_CONCURRENT = 2
    const val TOTAL_TIMEOUT_MS = 8_000L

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

    fun canProbe(url: String): Boolean {
        val safe = MediaSniffer.safeHttpUrl(url) ?: return false
        return try {
            val uri = URI(safe)
            uri.scheme.lowercase(Locale.ROOT) in setOf("https", "http") &&
                uri.host.isNotBlank() && (uri.port == -1 || uri.port in 1..65535)
        } catch (_: Exception) { false }
    }

    /** Filter obvious assets/fragments; unknown API endpoints need a media path hint. */
    fun couldContainMedia(url: String, method: String, mainFrame: Boolean): Boolean {
        if (mainFrame || !method.equals("GET", ignoreCase = true) || !canProbe(url)) return false
        if (MediaSniffer.isFragment(url)) return false
        val uri = try { URI(url) } catch (_: Exception) { return false }
        val path = uri.path.lowercase(Locale.ROOT)
        val excluded = setOf("js", "css", "html", "htm", "json", "xml", "png", "jpg",
            "jpeg", "gif", "svg", "ico", "woff", "woff2", "ttf", "otf", "webp",
            "avif", "map", "txt", "pdf", "zip", "apk", "vtt", "srt")
        if (path.substringAfterLast('.', "") in excluded) return false
        val hint = listOf("video", "stream", "playlist", "manifest", "master", "media",
            "play", "hls", "dash", "vod", "m3u8", "mpd")
        val pathQuery = (path + "?" + uri.rawQuery.orEmpty().take(180)).lowercase(Locale.ROOT)
        return MediaSniffer.detectKind(url) != null || hint.any { it in pathQuery }
    }

    fun classify(contentType: String?, bytes: ByteArray): Finding? {
        val type = contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (type in setOf("text/html", "application/json", "application/javascript",
                "text/javascript", "image/png", "image/jpeg")) return null
        val prefix = bytes.take(MAX_RESPONSE_BYTES).toByteArray()
            .toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (prefix.startsWith("#EXTM3U")) {
            val playlist = when {
                prefix.contains("#EXT-X-STREAM-INF") || prefix.contains("#EXT-X-MEDIA:") -> "MASTER"
                prefix.contains("#EXTINF") || prefix.contains("#EXT-X-TARGETDURATION") -> "MEDIA"
                else -> "UNKNOWN"
            }
            return Finding("HLS", "HLS 清单签名", playlist)
        }
        if (Regex("<(?:[A-Za-z_][\\w.-]*:)?MPD(?:\\s|>)").containsMatchIn(prefix.take(4096))) {
            return Finding("DASH", "DASH MPD 签名")
        }
        if (bytes.size >= 12 && bytes.copyOfRange(4, 8)
                .contentEquals(byteArrayOf(102, 116, 121, 112))) {
            return Finding(if (type == "audio/mp4") "AUDIO" else "VIDEO", "MP4 ftyp 文件头")
        }
        if (bytes.size >= 3 && bytes[0] == 73.toByte() && bytes[1] == 68.toByte() &&
            bytes[2] == 51.toByte()) return Finding("AUDIO", "MP3 ID3 文件头")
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
