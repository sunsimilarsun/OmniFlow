package dev.omniflow.omniflow

import android.os.Bundle
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class MediaLibraryModelTest {
    private fun rows() = (0 until 137).map { index ->
        val item = checkNotNull(MediaPlaylistStore.item("https://media.invalid/$index", if (index % 2 == 0) "AUDIO" else "VIDEO",
            "Track ${index.toString().padStart(3, '0')}", emptyMap()))
        MediaLibraryRow(item, index.toLong(), "")
    }

    @Test fun allPagesIncludeOldRecordsAndSearchRunsBeforePagination() {
        val rows = rows(); val state = MediaLibraryState()
        val first = MediaLibraryModel.page(rows, state)
        assertEquals(137, first.total); assertEquals(6, first.pages)
        val ids = (0 until first.pages).flatMap { page ->
            state.page = page; MediaLibraryModel.page(rows, state).items.map { it.id }
        }
        assertEquals(137, ids.size); assertEquals(137, ids.distinct().size)
        state.query = "Track 002"; state.page = 99
        val found = MediaLibraryModel.page(rows, state)
        assertEquals(listOf(rows[2]), found.items); assertEquals(0, found.index)
    }

    @Test fun typeAndSortWorkAcrossPagesAndStateSurvivesRecreation() {
        val rows = rows(); val state = MediaLibraryState().apply { type = "audio"; sort = "oldest"; page = 1; selected.add(rows[4].id) }
        val restored = MediaLibraryState.restore(Bundle().also(state::save))
        val page = MediaLibraryModel.page(rows, restored)
        assertEquals(69, page.total); assertEquals(rows[50], page.items.first())
        assertTrue(page.items.all { it.item.isAudio() }); assertEquals(state.selected, restored.selected)
        restored.sort = "title"; restored.page = 0
        assertEquals(rows[0], MediaLibraryModel.page(rows.reversed(), restored).items.first())
        restored.selected.add(rows[2].id)
        assertEquals(listOf(rows[2], rows[4]), MediaLibraryModel.ordered(rows.reversed(), restored)
            .filter { it.id in restored.selected })
    }

    @Test fun downloadStateFilterDoesNotConfuseWaitingPausedAndCompletedTasks() {
        val rows = rows().take(3).mapIndexed { index, row ->
            val state = listOf(Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_COMPLETED)[index]
            val request = DownloadRequest.Builder(row.id, Uri.parse(row.item.url)).build()
            row.copy(download = Download(request, state, 0, 0, 100, if (state == Download.STATE_STOPPED) 1 else 0, 0))
        }
        val state = MediaLibraryState().apply { status = "paused" }
        assertEquals(listOf(rows[1]), MediaLibraryModel.page(rows, state).items)
        state.status = "waiting"
        assertEquals(listOf(rows[0]), MediaLibraryModel.page(rows, state).items)
        state.status = "complete"
        assertEquals(listOf(rows[2]), MediaLibraryModel.page(rows, state).items)
    }
}
