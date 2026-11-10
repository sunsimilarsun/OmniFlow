package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/** Labels describe observed metadata, never infer a resolution or a complete download. */
internal object BrowserMediaPresentation {
    fun title(candidate: MediaSniffer.Candidate): String = candidate.title
        .takeUnless { it == candidate.pageUrl || it.trim().startsWith("https://", true) ||
            it.trim().startsWith("http://", true) }.orEmpty().ifBlank {
        runCatching { URI(candidate.url).path.substringAfterLast('/').takeIf { it.isNotBlank() } }
            .getOrNull() ?: "未命名媒体"
    }.replace(Regex("[\\p{Cntrl}]"), " ").take(120)

    fun quality(resolution: String): String {
        val parts = resolution.lowercase(Locale.ROOT).split('x')
        val width = parts.getOrNull(0)?.toIntOrNull()
        val height = parts.getOrNull(1)?.toIntOrNull()
        return if (width != null && height != null && width > 0 && height > 0)
            "${minOf(width, height)}p ($resolution)" else resolution.take(40)
    }

    fun metadata(candidate: MediaSniffer.Candidate): String = buildList {
        add(candidate.kind)
        val qualities = candidate.variants.mapNotNull { it.resolution }.distinct()
        if (qualities.isNotEmpty()) add(qualities.take(4).joinToString(" / ", transform = ::quality) +
            if (qualities.size > 4) " 等 ${qualities.size} 种清晰度" else "")
        else add(candidate.resolution?.let(::quality) ?: "清晰度未知")
        if (candidate.audioTracks.isNotEmpty()) add("${candidate.audioTracks.size} 个音轨")
        candidate.segmentCount?.let { add("$it 个分片") }
        candidate.durationSeconds?.takeIf { it.isFinite() && it >= 0 }?.let {
            val seconds = it.toLong()
            add("%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60))
        }
        if (candidate.isLive == true) add("直播")
    }.joinToString(" · ")

    fun row(candidate: MediaSniffer.Candidate): String =
        title(candidate) + "\n" + metadata(candidate) + "\n" + candidate.status.label

    fun groupStatus(children: List<MediaSniffer.Candidate>): String {
        if (children.isEmpty()) return ""
        val verified = children.count { it.status == MediaSniffer.Status.VERIFIED }
        val pending = children.count { it.status == MediaSniffer.Status.UNVERIFIED }
        val failed = children.size - verified - pending
        return "子清单核验：$verified/${children.size} 通过" +
            (if (pending > 0) " · $pending 待核验" else "") +
            (if (failed > 0) " · $failed 未通过" else "")
    }
}
