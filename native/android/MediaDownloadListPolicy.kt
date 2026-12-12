package dev.omniflow.omniflow

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import java.util.Locale

@OptIn(UnstableApi::class)
internal object MediaDownloadListPolicy {
    data class Query(val text: String = "", val state: String = "all", val sort: String = "recent", val page: Int = 0, val pageSize: Int = 30)
    data class Page(val items: List<Download>, val total: Int, val index: Int, val pages: Int)
    val states = listOf("all" to "全部", "active" to "下载中", "paused" to "已暂停", "failed" to "失败", "saved" to "已保存")
    val sorts = listOf("recent" to "最近更新", "oldest" to "最早更新", "name" to "名称", "size" to "已保存大小")
    fun page(source: List<Download>, query: Query, titles: Map<String, String> = emptyMap()): Page {
        val text = query.text.trim().lowercase(Locale.ROOT)
        val matches = source.distinctBy { it.request.id }.filter { item ->
            val stateMatches = when (query.state) {
                "active" -> item.state in setOf(Download.STATE_DOWNLOADING, Download.STATE_QUEUED, Download.STATE_RESTARTING)
                "paused" -> item.state == Download.STATE_STOPPED
                "failed" -> item.state == Download.STATE_FAILED
                "saved" -> item.state == Download.STATE_COMPLETED
                else -> true
            }
            stateMatches && (text.isEmpty() || titles[item.request.id].orEmpty().lowercase(Locale.ROOT).contains(text) || item.request.uri.toString().lowercase(Locale.ROOT).contains(text) ||
                item.request.data.toString(Charsets.UTF_8).lowercase(Locale.ROOT).contains(text))
        }
        val comparator = when (query.sort) {
            "oldest" -> compareBy<Download> { it.updateTimeMs }
            "name" -> compareBy<Download> { displayName(it, titles[it.request.id]).lowercase(Locale.ROOT) }
            "size" -> compareByDescending<Download> { it.bytesDownloaded }
            else -> compareByDescending<Download> { it.updateTimeMs }
        }.thenBy { it.request.id }
        val sorted = matches.sortedWith(comparator)
        val size = query.pageSize.coerceIn(1, 100)
        val pages = ((sorted.size + size - 1) / size).coerceAtLeast(1)
        val index = query.page.coerceIn(0, pages - 1)
        return Page(sorted.drop(index * size).take(size), sorted.size, index, pages)
    }
    fun displayName(item: Download, title: String? = null): String = title?.takeIf { it.isNotBlank() } ?: listOfNotNull(item.request.uri.host,
        item.request.uri.lastPathSegment?.takeIf { it.isNotBlank() }?.take(100)).joinToString(" · ")

    fun exportFilename(title: String, id: String, extension: String): String {
        val base = title.replace(Regex("[\\p{Cc}\\p{Cf}/\\\\:*?\"<>|]"), "_").trim(' ', '.').take(64).trim(' ', '.')
        val reserved = base.substringBefore('.').uppercase(Locale.ROOT) in setOf("CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "LPT1", "LPT2", "LPT3")
        return (if (base.isBlank()) "OmniFlow_${id.take(8)}" else if (reserved) "OmniFlow_$base" else base) + ".$extension"
    }
}
