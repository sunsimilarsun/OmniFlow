package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/** Labels describe observed metadata, never infer a resolution or a complete download. */
internal object BrowserMediaPresentation {
    fun statusLabel(candidate: MediaSniffer.Candidate): String =
        if (isPageEntry(candidate)) "文件入口 · 打开后识别播放地址"
        else if (candidate.needsFullReadForSave && !candidate.playbackBlocked && candidate.status != MediaSniffer.Status.PROTECTED)
            "已识别清单 · 保存时读取完整内容" else candidate.status.label
    fun title(candidate: MediaSniffer.Candidate): String = candidate.title
        .takeUnless { it == candidate.pageUrl || it.trim().startsWith("https://", true) ||
            it.trim().startsWith("http://", true) || it.trim().startsWith("blob:", true) }.orEmpty().ifBlank {
        if (isWebAddress(candidate)) "网页播放器" else
            runCatching { URI(candidate.url).path.substringAfterLast('/').takeIf { it.isNotBlank() } }
                .getOrNull() ?: "未命名媒体"
    }.replace(Regex("[\\p{Cntrl}]"), " ").take(120)

    private fun isWebAddress(candidate: MediaSniffer.Candidate): Boolean =
        candidate.kind == "WEB" || candidate.url.startsWith("blob:", true)

    fun isWebEntry(candidate: MediaSniffer.Candidate): Boolean = isWebAddress(candidate)

    fun isPageEntry(candidate: MediaSniffer.Candidate): Boolean = candidate.kind == "PAGE"

    data class Sections(val primary: List<MediaSniffer.Candidate>, val webEntries: List<MediaSniffer.Candidate>)

    /** An internal player is an auxiliary page entry, never proof that another URL is the same video. */
    fun sections(candidates: List<MediaSniffer.Candidate>): Sections {
        val ordered = orderedCandidates(candidates)
        val playable = ordered.filter { !isWebAddress(it) && it.canTryPlayback }
        val auxiliary = ordered.filter { entry -> isWebAddress(entry) && playable.any {
            it.pageUrl == entry.pageUrl && it.pageGeneration == entry.pageGeneration
        } }
        val auxiliaryIds = auxiliary.map { it.id }.toSet()
        return Sections(ordered.filter { it.id !in auxiliaryIds }, auxiliary)
    }

    /** Count media display rows; keep the indicator useful when only page-player entries exist. */
    fun badgeCount(candidates: List<MediaSniffer.Candidate>): Int =
        candidates.count { !isWebAddress(it) }.takeIf { it > 0 } ?: candidates.size

    fun webEntryRow(candidate: MediaSniffer.Candidate): String =
        "网页播放入口 · " + title(candidate) + "\n" +
            if (candidate.status == MediaSniffer.Status.PROTECTED) "请使用网页播放，点击查看说明"
            else "查看网页入口与继续检测选项"

    /** Reorder only; never merge an internal player address with a different media candidate. */
    fun orderedCandidates(candidates: List<MediaSniffer.Candidate>): List<MediaSniffer.Candidate> =
        candidates.sortedBy { candidate -> when {
            candidate.canDownload -> 0
            candidate.canTryPlayback -> 1
            isWebAddress(candidate) -> 3
            else -> 2
        } }

    fun hasPlaybackAlternative(candidate: MediaSniffer.Candidate, candidates: List<MediaSniffer.Candidate>): Boolean =
        !isPageEntry(candidate) && candidate.status == MediaSniffer.Status.WEB_ONLY && candidate.pageUrl.isNotBlank() && candidates.any {
            it.id != candidate.id && it.canTryPlayback && it.pageUrl == candidate.pageUrl &&
                it.pageGeneration == candidate.pageGeneration
        }

    private fun kindLabel(candidate: MediaSniffer.Candidate): String = when {
        isPageEntry(candidate) -> "音视频文件入口"
        isWebAddress(candidate) -> "网页播放器"
        candidate.isAudioTrack -> "音轨清单"
        candidate.kind == "VIDEO" -> "视频"
        candidate.kind == "AUDIO" -> "音频"
        candidate.kind == "HLS" -> "HLS 播放清单"
        candidate.kind == "DASH" -> "DASH 播放清单"
        candidate.kind == "MEDIA" -> "待识别媒体"
        else -> candidate.kind.take(40)
    }

    fun quality(resolution: String): String {
        val parts = resolution.lowercase(Locale.ROOT).split('x')
        val width = parts.getOrNull(0)?.toIntOrNull()
        val height = parts.getOrNull(1)?.toIntOrNull()
        return if (width != null && height != null && width > 0 && height > 0)
            "${minOf(width, height)}p ($resolution)" else resolution.take(40)
    }

    fun metadata(candidate: MediaSniffer.Candidate): String = buildList {
        add(kindLabel(candidate))
        val qualities = candidate.variants.mapNotNull { it.resolution }.distinct()
        if (qualities.isNotEmpty()) add(qualities.take(4).joinToString(" / ", transform = ::quality) +
            if (qualities.size > 4) " 等 ${qualities.size} 种清晰度" else "")
        else if (candidate.resolution != null) add(quality(candidate.resolution))
        else if (!isWebAddress(candidate) && !isPageEntry(candidate) && candidate.kind != "AUDIO" && !candidate.isAudioTrack) add("清晰度未知")
        if (candidate.audioTracks.isNotEmpty()) add("${candidate.audioTracks.size} 个音轨")
        candidate.segmentCount?.let { add("$it 个分片") }
        candidate.durationSeconds?.takeIf { it.isFinite() && it >= 0 }?.let {
            val seconds = it.toLong()
            add("%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60))
        }
        if (candidate.isLive == true) add("直播")
        if (candidate.observationCount > 1) add("${candidate.observationCount} 处来源")
    }.joinToString(" · ")

    fun row(candidate: MediaSniffer.Candidate, hasPlaybackAlternative: Boolean = false): String =
        title(candidate) + "\n" + metadata(candidate) +
            if (isPageEntry(candidate)) "\n打开预览后识别实际播放地址"
            else if (candidate.status == MediaSniffer.Status.WEB_ONLY) {
                if (hasPlaybackAlternative) "\n已找到本页可播放资源，点击播放"
                else "\n此地址不能直接交接；播放后可继续检查动态资源"
            } else when {
                candidate.status == MediaSniffer.Status.PROTECTED -> "\n请使用网页播放，详情可查看原因"
                candidate.canTryPlayback && candidate.status == MediaSniffer.Status.EXPIRED -> "\n链接可能过期，点击重试"
                candidate.canTryPlayback -> "\n点击播放"
                else -> "\n暂不能播放，详情可查看原因"
            }

    fun groupStatus(children: List<MediaSniffer.Candidate>): String {
        if (children.isEmpty()) return ""
        val verified = children.count { it.status == MediaSniffer.Status.VERIFIED }
        val pending = children.count { it.status == MediaSniffer.Status.UNVERIFIED || it.needsFullReadForSave }
        val failed = children.size - verified - pending
        return "子清单核验：$verified/${children.size} 通过" +
            (if (pending > 0) " · $pending 待核验" else "") +
            (if (failed > 0) " · $failed 未通过" else "")
    }
}
