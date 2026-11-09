package dev.omniflow.omniflow

import java.net.URI

/** Bounded metadata extraction only. No segment/key fetch, decoder or playback engine. */
object BrowserMediaManifest {
    data class Variant(val url: String, val resolution: String? = null, val bandwidth: Long? = null)
    data class Summary(
        val type: String,
        val variants: List<Variant> = emptyList(),
        val segmentUrls: Set<String> = emptySet(),
        val durationSeconds: Double? = null,
        val protectedContent: Boolean = false,
        val supported: Boolean = true,
        val note: String = ""
    )

    const val MAX_VARIANTS = 24
    const val MAX_SEGMENTS = 256

    fun parseHls(baseUrl: String, text: String, complete: Boolean): Summary {
        if (!text.trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("#EXTM3U"))
            return Summary("UNKNOWN", supported = false, note = "服务器未返回有效的 HLS 清单")
        val lines = text.lineSequence().take(4097).map { it.trim() }.toList()
        if (lines.size > 4096 || lines.any { it.length > 4096 })
            return Summary("UNKNOWN", supported = false, note = "HLS 清单超过解析上限")
        val variants = mutableListOf<Variant>()
        val segments = linkedSetOf<String>()
        var pending: Map<String, String>? = null
        var master = false
        var media = false
        var encrypted = false
        var unsupported = !complete
        var total = 0.0
        var durations = 0
        var mediaUris = 0
        var ended = false
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:") -> {
                    // Even identity AES-128 needs separate key handling. Do not export/fetch keys.
                    val attrs = attributes(line.substringAfter(':'))
                    if (attrs["METHOD"] != "NONE" || attrs["KEYFORMAT"]?.let { it != "identity" } == true)
                        encrypted = true
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    master = true
                    pending = attributes(line.substringAfter(':'))
                }
                line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") || line.startsWith("#EXT-X-DEFINE:") -> {
                    master = true
                    unsupported = true // Variable substitution / I-frame-only source is not reconstructed.
                }
                line.startsWith("#EXT-X-MEDIA:") -> master = true
                line.startsWith("#EXT-X-MAP:") -> {
                    val raw = attributes(line.substringAfter(':'))["URI"]
                    resolve(baseUrl, raw)?.let { if (segments.size < MAX_SEGMENTS) segments += it }
                }
                line.startsWith("#EXTINF:") -> {
                    media = true
                    val duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                    if (duration != null && duration.isFinite() && duration >= 0 && duration < 86400) {
                        total += duration; durations++
                    } else unsupported = true
                }
                line == "#EXT-X-ENDLIST" -> ended = true
                line.startsWith("#EXT-X-TARGETDURATION:") -> media = true
                line.startsWith("#EXT-X-PART:") || line.startsWith("#EXT-X-PRELOAD-HINT:") -> {
                    media = true
                    val raw = attributes(line.substringAfter(':'))["URI"]
                    resolve(baseUrl, raw)?.let { if (segments.size < MAX_SEGMENTS) segments += it }
                }
                line.isNotBlank() && !line.startsWith('#') -> {
                    val url = resolve(baseUrl, line)
                    val attrs = pending
                    if (attrs != null) {
                        if (url == null || variants.size >= MAX_VARIANTS) unsupported = true
                        else variants += Variant(url,
                            attrs["RESOLUTION"]?.takeIf { Regex("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}").matches(it) },
                            attrs["BANDWIDTH"]?.toLongOrNull()?.takeIf { it > 0 })
                        pending = null
                    } else if (url != null) {
                        mediaUris++
                        if (segments.size < MAX_SEGMENTS) segments += url
                    } else unsupported = true
                }
            }
        }
        if (pending != null || (!master && !media) || (master && variants.isEmpty()) ||
            (media && mediaUris == 0)) unsupported = true
        val type = if (master) "MASTER" else if (media) "MEDIA" else "UNKNOWN"
        return Summary(type, variants.distinctBy { it.url }, segments,
            if (type == "MEDIA" && complete && ended && durations > 0 && !unsupported) total else null,
            encrypted, !unsupported,
            when {
                encrypted -> "清单包含加密/密钥声明；仅网页内播放，Browser 不获取或导出密钥"
                !complete -> "清单超过读取上限，尚不能确认完整内容或保护状态"
                unsupported -> "识别为 HLS，但存在未支持或不完整的清单特性"
                type == "MASTER" -> "HLS 主清单；清晰度来自清单标注，子清单及实际播放尚未验证"
                ended -> "HLS 媒体清单；未下载分片，尚未验证完整播放"
                else -> "HLS 直播媒体清单；内容会随时间变化，未下载分片"
            })
    }

    fun parseDash(text: String, complete: Boolean): Summary {
        // Do not run an XML parser or entity resolver on untrusted MPDs.
        val protected = Regex("<(?:[A-Za-z_][\\w.-]*:)?ContentProtection\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(text)
        val dynamic = Regex("\\btype\\s*=\\s*['\"]dynamic['\"]", RegexOption.IGNORE_CASE).containsMatchIn(text)
        val reasons = buildList {
            if (!complete) add("MPD 超过读取上限")
            if (Regex("<!DOCTYPE|<!ENTITY", RegexOption.IGNORE_CASE).containsMatchIn(text)) add("不解析外部实体")
            if (dynamic) add("动态直播")
            if (Regex("<(?:[A-Za-z_][\\w.-]*:)?Period\\b").findAll(text).take(2).count() > 1) add("多 Period")
            if (Regex("<(?:[A-Za-z_][\\w.-]*:)?SegmentTemplate\\b").containsMatchIn(text)) add("SegmentTemplate")
        }
        return Summary("MPD", protectedContent = protected, supported = false,
            note = if (protected) "MPD 包含 ContentProtection；不导出 DRM 密钥或交接下载"
                else "已识别 DASH MPD；当前仅识别，不解析/重建分段" +
                    (if (reasons.isEmpty()) "" else "（${reasons.joinToString("、")}）"))
    }

    private fun attributes(value: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val matcher = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
        for (match in matcher.findAll(value).take(40))
            result[match.groupValues[1]] = match.groupValues[2].trim().removeSurrounding("\"")
        return result
    }

    private fun resolve(base: String, relative: String?): String? = try {
        if (relative.isNullOrBlank() || relative.contains("{$")) null
        else MediaSniffer.safeHttpUrl(URI(base).resolve(relative).toASCIIString())
    } catch (_: Exception) { null }
}
