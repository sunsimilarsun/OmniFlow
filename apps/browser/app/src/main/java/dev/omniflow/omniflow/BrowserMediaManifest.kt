package dev.omniflow.omniflow

import java.net.URI

/** Bounded metadata extraction only. No segment/key fetch, decoder or playback engine. */
object BrowserMediaManifest {
    data class Variant(
        val url: String,
        val resolution: String? = null,
        val bandwidth: Long? = null,
        val name: String? = null,
        val audioGroupId: String? = null,
        val codecs: String? = null
    )
    /** A null URL means that this rendition is carried in the variant, not a missing URL. */
    data class AudioTrack(
        val groupId: String,
        val name: String,
        val url: String? = null,
        val language: String? = null,
        val isDefault: Boolean = false
    )
    data class Summary(
        val type: String,
        val variants: List<Variant> = emptyList(),
        val segmentUrls: Set<String> = emptySet(),
        val durationSeconds: Double? = null,
        val protectedContent: Boolean = false,
        val supported: Boolean = true,
        val note: String = "",
        val audioTracks: List<AudioTrack> = emptyList(),
        val segmentCount: Int? = null,
        val isLive: Boolean? = null,
        /** Standard identity AES-128 can be tried by a player, but is outside Browser's download contract. */
        val standardEncryption: Boolean = false
    )

    const val MAX_VARIANTS = 24
    const val MAX_AUDIO_TRACKS = 24
    const val MAX_SEGMENTS = 256

    fun parseHls(baseUrl: String, text: String, complete: Boolean): Summary {
        val normalized = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (normalized.lineSequence().firstOrNull()?.trim() != "#EXTM3U")
            return Summary("UNKNOWN", supported = false, note = "服务器未返回有效的 HLS 清单")
        val lines = normalized.lineSequence().take(4097).map { it.trim() }.toList()
        if (lines.size > 4096 || lines.any { it.length > 4096 })
            return Summary("UNKNOWN", supported = false, note = "HLS 清单超过解析上限")
        val variants = mutableListOf<Variant>()
        val audioTracks = mutableListOf<AudioTrack>()
        val segments = linkedSetOf<String>()
        var pending: Map<String, String>? = null
        var master = false
        var media = false
        var standardEncryption = false
        var protected = false
        val unsupportedEncryption = linkedSetOf<String>()
        var unsupported = !complete
        var total = 0.0
        var durations = 0
        var mediaUris = 0
        var ended = false
        var pendingSegment = false
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:") -> {
                    // Player-supported encryption is distinct from DRM or an unimplemented key format.
                    // Browser only classifies the declaration; it never requests a key.
                    val attrs = attributes(line.substringAfter(':'))
                    val method = attrs["METHOD"]
                    val identity = attrs["KEYFORMAT"].let { it == null || it == "identity" }
                    when {
                        method == "NONE" && identity -> Unit
                        method == "AES-128" && identity -> standardEncryption = true
                        else -> {
                            protected = true
                            unsupportedEncryption += when (method) {
                                "SAMPLE-AES", "SAMPLE-AES-CTR" -> "METHOD=$method"
                                "AES-128", "NONE" -> "METHOD=$method"
                                else -> "未知或缺失的 METHOD"
                            }
                            if (!identity) unsupportedEncryption += "非 identity KEYFORMAT"
                        }
                    }
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    master = true
                    pending = attributes(line.substringAfter(':'))
                }
                line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") || line.startsWith("#EXT-X-DEFINE:") -> {
                    master = true
                    unsupported = true // Variable substitution / I-frame-only source is not reconstructed.
                }
                line.startsWith("#EXT-X-MEDIA:") -> {
                    master = true
                    val attrs = attributes(line.substringAfter(':'))
                    if (attrs["TYPE"] == "AUDIO") {
                        val group = identifier(attrs["GROUP-ID"])
                        val name = label(attrs["NAME"])
                        val raw = attrs["URI"]
                        val uri = resolve(baseUrl, raw)
                        if (group == null || name == null || audioTracks.size >= MAX_AUDIO_TRACKS ||
                            (raw != null && (uri == null || uri == baseUrl.substringBefore('#')))) unsupported = true
                        else audioTracks += AudioTrack(group, name, uri, label(attrs["LANGUAGE"]),
                            attrs["DEFAULT"] == "YES")
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val raw = attributes(line.substringAfter(':'))["URI"]
                    resolve(baseUrl, raw)?.let { if (segments.size < MAX_SEGMENTS) segments += it }
                }
                line.startsWith("#EXTINF:") -> {
                    media = true
                    if (pendingSegment) unsupported = true
                    pendingSegment = true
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
                        else if (url == baseUrl.substringBefore('#')) unsupported = true
                        else {
                            val audioGroup = identifier(attrs["AUDIO"])
                            if (attrs.containsKey("AUDIO") && audioGroup == null) unsupported = true
                            variants += Variant(url,
                                attrs["RESOLUTION"]?.takeIf { Regex("[1-9][0-9]{0,4}x[1-9][0-9]{0,4}").matches(it) },
                                attrs["BANDWIDTH"]?.toLongOrNull()?.takeIf { it > 0 },
                                label(attrs["NAME"]), audioGroup, label(attrs["CODECS"]))
                        }
                        pending = null
                    } else if (url != null) {
                        if (!pendingSegment) unsupported = true
                        pendingSegment = false
                        mediaUris++
                        if (segments.size < MAX_SEGMENTS) segments += url
                    } else unsupported = true
                }
            }
        }
        if (pending != null || pendingSegment || (!master && !media) || (master && variants.isEmpty()) ||
            (media && mediaUris == 0) || (master && media)) unsupported = true
        // A referenced group must exist; do not claim a complete presentation with a lost audio track.
        if (variants.any { variant -> variant.audioGroupId?.let { group -> audioTracks.none { it.groupId == group } } == true })
            unsupported = true
        if (audioTracks.groupBy { it.groupId to it.name }.any { it.value.size > 1 }) unsupported = true
        val type = if (master) "MASTER" else if (media) "MEDIA" else "UNKNOWN"
        return Summary(type, variants.distinct(), segments,
            if (type == "MEDIA" && complete && ended && durations > 0 && !unsupported) total else null,
            protected, !unsupported,
            when {
                protected -> "HLS 清单声明 ${unsupportedEncryption.joinToString("、")}；当前播放器未接入此加密方式或密钥格式，请在网页播放"
                standardEncryption -> "HLS 声明标准 AES-128 加密；可交给播放器试播，当前不支持下载或合并"
                !complete -> "清单超过读取上限，尚不能确认完整内容或保护状态"
                unsupported -> "识别为 HLS，但存在未支持或不完整的清单特性"
                type == "MASTER" -> "HLS 主清单；清晰度与音轨来自清单标注，实际播放尚未验证"
                ended -> "HLS 媒体清单；未下载分片，尚未验证完整播放"
                else -> "HLS 直播媒体清单；内容会随时间变化，未下载分片"
            }, audioTracks.distinct(),
            if (type == "MEDIA" && complete && !unsupported) mediaUris else null,
            if (type == "MEDIA" && complete && !unsupported) !ended else null, standardEncryption)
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
            note = if (protected) "MPD 清单包含 ContentProtection 保护声明；当前播放器未接入所需解密或授权上下文，请在网页播放"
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

    private fun label(value: String?): String? = value?.filter { it >= ' ' && it != '\u007f' }
        ?.trim()?.take(160)?.takeIf { it.isNotEmpty() }

    private fun identifier(value: String?): String? = value?.takeIf {
        it.isNotBlank() && it.length <= 160 && it.all { char -> char >= ' ' && char != '\u007f' }
    }

    private fun resolve(base: String, relative: String?): String? = try {
        if (relative.isNullOrBlank() || relative.contains("{$")) null
        else MediaSniffer.safeHttpUrl(URI(base).resolve(relative).toASCIIString())
    } catch (_: Exception) { null }
}
