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
        val standardEncryption: Boolean = false,
        /** Complete, bounded VOD syntax only; Media must validate keys, actual segments and offline support. */
        val aes128SaveEligible: Boolean = false,
        /** A partial HLS response can be read once in full by an explicit save, never used as proof. */
        val needsFullReadForSave: Boolean = false
    )

    const val MAX_VARIANTS = 24
    const val MAX_AUDIO_TRACKS = 24
    const val MAX_SEGMENTS = 256
    const val MAX_SAVE_SEGMENTS = 20_000
    const val MAX_SAVE_KEYS = 256
    const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    const val MAX_MANIFEST_LINES = 65_536
    const val MAX_LINE_LENGTH = 4096

    fun parseHls(baseUrl: String, text: String, complete: Boolean): Summary {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES)
            return Summary("UNKNOWN", supported = false, note = "HLS 清单超过 2 MiB 保存读取上限")
        val normalized = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (normalized.lineSequence().firstOrNull()?.trim() != "#EXTM3U")
            return Summary("UNKNOWN", supported = false, note = "服务器未返回有效的 HLS 清单")
        val lines = normalized.lineSequence().take(MAX_MANIFEST_LINES + 1).map { it.trim() }.toList()
        if (lines.size > MAX_MANIFEST_LINES || lines.any { it.length > MAX_LINE_LENGTH })
            return Summary("UNKNOWN", supported = false, note = "HLS 清单超过解析上限")
        // An incomplete response may end inside any tag or URI. Only terminated lines
        // are evidence until a complete response confirms the final line itself.
        val completeSampleLines = if (!complete && !text.endsWith('\n') && !text.endsWith('\r')) lines.dropLast(1) else lines
        val variants = mutableListOf<Variant>()
        val audioTracks = mutableListOf<AudioTrack>()
        val segments = linkedSetOf<String>()
        var pending: Map<String, String>? = null
        var master = false
        var media = false
        var standardEncryption = false
        var protected = false
        val unsupportedEncryption = linkedSetOf<String>()
        var unsupported = false
        var total = 0.0
        var durations = 0
        var mediaUris = 0
        var ended = false
        var pendingSegment = false
        for (line in completeSampleLines) {
            when {
                line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:") -> {
                    // Player-supported encryption is distinct from DRM or an unimplemented key format.
                    // Browser only classifies the declaration; it never requests a key.
                    val attrs = encryptionAttributes(line.substringAfter(':'))
                    if (attrs == null) { unsupported = true; continue }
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
        val prefixUnsupported = unsupported
        unsupported = unsupported || !complete
        if (pending != null || pendingSegment || (!master && !media) || (master && variants.isEmpty()) ||
            (media && mediaUris == 0) || (master && media)) unsupported = true
        // A referenced group must exist; do not claim a complete presentation with a lost audio track.
        if (variants.any { variant -> variant.audioGroupId?.let { group -> audioTracks.none { it.groupId == group } } == true })
            unsupported = true
        if (audioTracks.groupBy { it.groupId to it.name }.any { it.value.size > 1 }) unsupported = true
        val type = if (master) "MASTER" else if (media) "MEDIA" else "UNKNOWN"
        val partialKnownIssue = if (complete) null else when {
            prefixUnsupported || (master && media) -> "清单存在已知未支持的特性"
            completeSampleLines.any { it.startsWith("#EXT-X-DEFINE:") || it.startsWith("#EXT-X-I-FRAME-STREAM-INF:") } ->
                "清单声明当前未支持的特性"
            completeSampleLines.count { it.startsWith("#EXT-X-STREAM-INF:") } > MAX_VARIANTS -> "清晰度数量超出支持范围"
            standardEncryption && type != "MEDIA" -> "主清单尚未完成全部子清单检查"
            standardEncryption && mediaUris > MAX_SAVE_SEGMENTS -> "分片数量超出支持范围"
            standardEncryption -> aes128SaveIssue(baseUrl, completeSampleLines, maxOf(mediaUris, 1))
            else -> null
        }
        val needsFullRead = !complete && !protected && partialKnownIssue == null
        val aesIssue = if (!standardEncryption) null else when {
            !complete -> partialKnownIssue ?: "清单未完整读取"
            unsupported -> "清单存在未支持或不完整的特性"
            type != "MEDIA" -> "主清单尚未完成全部子清单检查"
            !ended -> "直播清单没有完整结束边界"
            mediaUris !in 1..MAX_SAVE_SEGMENTS || total <= 0 -> "分片数量或时长超出支持范围"
            else -> aes128SaveIssue(baseUrl, lines, mediaUris)
        }
        val aesSaveEligible = standardEncryption && !protected && aesIssue == null
        return Summary(type, variants.distinct(), segments,
            if (type == "MEDIA" && complete && ended && durations > 0 && !unsupported) total else null,
            protected, !unsupported,
            when {
                protected -> "HLS 清单声明 ${unsupportedEncryption.joinToString("、")}；当前播放器未接入此加密方式或密钥格式，请在网页播放"
                needsFullRead -> "已识别 HLS 清单，保存时继续读取完整内容"
                aesSaveEligible -> "HLS 标准 AES-128 点播清单；可向配套新版 Media 申请保存，密钥与完整媒体由 Media 检查"
                standardEncryption -> "HLS 标准 AES-128；$aesIssue，当前仅支持播放"
                unsupported -> "识别为 HLS，但存在未支持或不完整的清单特性"
                type == "MASTER" -> "HLS 主清单；清晰度与音轨来自清单标注，实际播放尚未验证"
                ended -> "HLS 媒体清单；未下载分片，尚未验证完整播放"
                else -> "HLS 直播媒体清单；内容会随时间变化，未下载分片"
            }, audioTracks.distinct(),
            if (type == "MEDIA" && complete && !unsupported) mediaUris else null,
            if (type == "MEDIA" && complete && !unsupported) !ended else null, standardEncryption, aesSaveEligible,
            needsFullReadForSave = needsFullRead)
    }

    /** No key/segment fetch: this is deliberately narrower than Media3's playback parser. */
    private fun aes128SaveIssue(base: String, lines: List<String>, segmentCount: Int): String? {
        var sequence = 0L
        var sequenceSeen = false
        var segmentsSeen = 0
        var ended = false
        var activeKey: String? = null
        val usedKeys = linkedSetOf<String>()
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-SESSION-KEY:") -> return "会话密钥清单尚不支持保存"
                line.startsWith("#EXT-X-MAP:") -> return "加密初始化分片尚不支持保存"
                line.startsWith("#EXT-X-BYTERANGE:") -> return "加密字节范围分片尚不支持保存"
                line.startsWith("#EXT-X-PART") || line.startsWith("#EXT-X-PRELOAD-HINT:") ||
                    line.startsWith("#EXT-X-SERVER-CONTROL:") || line.startsWith("#EXT-X-SKIP:") ||
                    line.startsWith("#EXT-X-RENDITION-REPORT:") -> return "低延迟 HLS 尚不支持保存"
                line.startsWith("#EXT-X-DISCONTINUITY") || line == "#EXT-X-GAP" ||
                    line == "#EXT-X-I-FRAMES-ONLY" -> return "清单包含间断、缺失或独立帧分片"
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    if (sequenceSeen || segmentsSeen > 0) return "媒体序号重复或位置无效"
                    sequenceSeen = true
                    sequence = line.substringAfter(':').toLongOrNull()?.takeIf { it >= 0 }
                        ?: return "媒体序号超出支持范围"
                }
                line == "#EXT-X-ENDLIST" -> {
                    if (ended) return "清单结束标记重复"
                    ended = true
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    if (ended) return "清单结束后仍有媒体声明"
                    val raw = line.substringAfter(':')
                    val attrs = encryptionAttributes(raw) ?: return "密钥声明格式无效"
                    if (Regex("(?:^|,)(?:METHOD|IV)=\"").containsMatchIn(raw) ||
                        listOf("KEYFORMAT", "KEYFORMATVERSIONS").any { name ->
                            name in attrs && !Regex("(?:^|,)$name=\"").containsMatchIn(raw)
                        }) return "密钥属性格式无效"
                    if (attrs.keys.any { it !in setOf("METHOD", "URI", "IV", "KEYFORMAT", "KEYFORMATVERSIONS") })
                        return "密钥声明含未支持的属性"
                    if (attrs["METHOD"] == "NONE") {
                        if (attrs.size != 1) return "未加密声明包含多余密钥属性"
                        activeKey = null
                        continue
                    }
                    if (attrs["METHOD"] != "AES-128" || attrs["KEYFORMAT"].let { it != null && it != "identity" } ||
                        attrs["KEYFORMATVERSIONS"].let { it != null && it != "1" }) return "密钥方式或格式版本未受支持"
                    val key = attrs["URI"] ?: return "密钥声明缺少地址"
                    if (key.isBlank()) return "密钥声明缺少地址"
                    if (!Regex("(?:^|,)URI=\"").containsMatchIn(raw)) return "密钥地址必须为引号字符串"
                    val uri = runCatching { URI(base).resolve(key) }.getOrNull()
                        ?: return "密钥地址无效"
                    if (MediaSniffer.httpUri(uri.toASCIIString()) == null || uri.rawFragment != null ||
                        (base.startsWith("https://", true) && !uri.scheme.equals("https", true)))
                        return "密钥地址不符合 HTTP(S) 保存范围"
                    activeKey = uri.toASCIIString()
                    attrs["IV"]?.let {
                        if (!Regex("0[xX][0-9a-fA-F]{1,32}").matches(it)) return "加密初始向量不是有效的 128 位数值"
                    }
                }
                line.startsWith("#EXTINF:") && ended -> return "清单结束后仍有媒体分片"
                line.isNotBlank() && !line.startsWith('#') -> {
                    if (ended) return "清单结束后仍有媒体分片"
                    segmentsSeen++
                    val uri = runCatching { URI(base).resolve(line) }.getOrNull()
                        ?: return "媒体分片地址无效"
                    if (MediaSniffer.httpUri(uri.toASCIIString()) == null || uri.rawFragment != null ||
                        (base.startsWith("https://", true) && !uri.scheme.equals("https", true)))
                        return "媒体分片地址不符合 HTTP(S) 保存范围"
                    activeKey?.let { usedKeys += it }
                    if (usedKeys.size > MAX_SAVE_KEYS) return "实际使用的不同密钥超过保存上限"
                }
            }
        }
        if (sequence > Long.MAX_VALUE - (segmentCount - 1)) return "媒体序号超出支持范围"
        return null
    }

    /** Reject duplicate attributes or skipped syntax instead of accepting a later METHOD over an earlier one. */
    private fun encryptionAttributes(value: String): Map<String, String>? {
        if (value.isEmpty() || value.endsWith(',')) return null
        val pattern = Regex("([A-Z0-9-]+)=(\"[^\"\\r\\n]*\"|[A-Za-z0-9.-]+)(?:,|$)")
        val result = linkedMapOf<String, String>()
        var offset = 0
        while (offset < value.length) {
            val match = pattern.find(value, offset)?.takeIf { it.range.first == offset } ?: return null
            if (result.put(match.groupValues[1], match.groupValues[2].removeSurrounding("\"")) != null) return null
            offset = match.range.last + 1
        }
        return result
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
