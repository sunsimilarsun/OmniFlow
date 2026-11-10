package dev.omniflow.omniflow

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import java.util.Locale

@OptIn(UnstableApi::class)
internal data class MediaLibraryRow(
    val item: MediaPlaylistStore.Item,
    val updatedAt: Long,
    val detail: String,
    val download: Download? = null,
    val positionMs: Long = 0,
) {
    val id: String get() = download?.request?.id ?: item.id
    val state: String get() = when (download?.state) {
        Download.STATE_DOWNLOADING -> "downloading"
        Download.STATE_QUEUED, Download.STATE_RESTARTING -> "waiting"
        Download.STATE_STOPPED -> "paused"
        Download.STATE_FAILED -> "failed"
        Download.STATE_COMPLETED -> "complete"
        Download.STATE_REMOVING -> "removing"
        else -> "history"
    }
}

internal class MediaLibraryState {
    var tab = "recent"
    var query = ""
    var type = "all"
    var status = "all"
    var sort = "newest"
    var page = 0
    val selected = linkedSetOf<String>()

    fun save(bundle: Bundle) {
        bundle.putString("library.tab", tab); bundle.putString("library.query", query)
        bundle.putString("library.type", type); bundle.putString("library.status", status)
        bundle.putString("library.sort", sort); bundle.putInt("library.page", page)
        bundle.putStringArrayList("library.selected", ArrayList(selected.take(500)))
    }

    companion object {
        fun restore(bundle: Bundle?): MediaLibraryState = MediaLibraryState().apply {
            if (bundle == null) return@apply
            tab = bundle.getString("library.tab")?.takeIf { it in setOf("recent", "local", "tasks", "saved") } ?: "recent"
            query = bundle.getString("library.query").orEmpty().take(256)
            type = bundle.getString("library.type")?.takeIf { it in setOf("all", "audio", "video") } ?: "all"
            status = bundle.getString("library.status")?.takeIf { it in setOf("all", "downloading", "waiting", "paused", "failed", "complete", "removing") } ?: "all"
            sort = bundle.getString("library.sort")?.takeIf { it in setOf("newest", "oldest", "title", "size") } ?: "newest"
            page = bundle.getInt("library.page").coerceAtLeast(0)
            selected.addAll(bundle.getStringArrayList("library.selected").orEmpty().take(500))
        }
    }
}

@OptIn(UnstableApi::class)
internal object MediaLibraryModel {
    const val PAGE_SIZE = 25
    data class Page(val items: List<MediaLibraryRow>, val total: Int, val index: Int, val pages: Int)

    fun ordered(rows: List<MediaLibraryRow>, state: MediaLibraryState): List<MediaLibraryRow> {
        val query = state.query.trim().lowercase(Locale.ROOT)
        val filtered = rows.filter { row ->
            (query.isEmpty() || listOf(row.item.displayTitle(), row.item.originLabel(), row.item.kind)
                .any { it.lowercase(Locale.ROOT).contains(query) }) &&
                (state.type == "all" || (state.type == "audio") == row.item.isAudio()) &&
                (state.status == "all" || row.state == state.status)
        }
        val comparator = when (state.sort) {
            "oldest" -> compareBy<MediaLibraryRow> { it.updatedAt }
            "title" -> compareBy { it.item.displayTitle().lowercase(Locale.ROOT) }
            "size" -> compareByDescending { it.download?.bytesDownloaded ?: 0 }
            else -> compareByDescending { it.updatedAt }
        }.thenBy { it.id }
        return filtered.sortedWith(comparator)
    }

    fun page(rows: List<MediaLibraryRow>, state: MediaLibraryState): Page {
        val sorted = ordered(rows, state)
        val count = ((sorted.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
        val index = state.page.coerceIn(0, count - 1)
        return Page(sorted.drop(index * PAGE_SIZE).take(PAGE_SIZE), sorted.size, index, count)
    }
}
