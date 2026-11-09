package dev.omniflow.omniflow

import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual AtomicFile persistence and recovery; no process-death or provider-grant claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class MediaHistoryRecoveryRobolectricTest {
    @Test fun openingTheSameDocumentRefreshesMetadataWithoutResettingPosition() {
        val app: Context = RuntimeEnvironment.getApplication()
        val original = item("content://media-history/document/position", "Before rename")
        MediaPlaybackHistoryStore.record(app, original, 42_500, 120_000, force = true)
        flushHistory(app)

        val renamed = item(original.url, "After rename")
        val saved = onWorker {
            MediaPlaybackHistoryStore.rememberOpenedDocument(app, renamed)
            MediaPlaybackHistoryStore.recent(app).single { it.item.id == original.id }
        }
        assertEquals("After rename", saved.item.title)
        assertEquals(42_500L, saved.positionMs)
        assertEquals(120_000L, saved.durationMs)
        assertEquals(42_500L, onWorker { MediaPlaybackHistoryStore.position(app, original.id) })
        assertFalse(saved.persistedGrant)
    }

    @Test fun historyRecoversBackupWhenTheBaseFileIsAbsent() {
        val app: Context = RuntimeEnvironment.getApplication()
        val selected = item("content://media-history/document/backup", "Recoverable")
        val file = File(app.noBackupFilesDir, "media_playback_history_v1.json")
        val backup = File(file.path + ".bak")
        val record = selected.json().put("positionMs", 31_000).put("durationMs", 90_000)
            .put("updatedAt", System.currentTimeMillis()).put("persistedGrant", false)
        onWorker {
            file.delete()
            backup.writeText(JSONObject().put("version", 1)
                .put("items", JSONArray().put(record)).toString())
        }

        val recovered = onWorker { MediaPlaybackHistoryStore.recent(app) }.single()
        assertEquals(selected.id, recovered.item.id)
        assertEquals(31_000L, recovered.positionMs)
        assertTrue(file.isFile)
        assertFalse(backup.exists())
    }

    @Test fun playlistRecoversBackupAndStillRejectsOversizedSnapshots() {
        val app: Context = RuntimeEnvironment.getApplication()
        val selected = item("content://media-history/document/playlist", "Queue item")
        val token = UUID.randomUUID().toString().replace("-", "")
        val directory = File(app.cacheDir, "omniflow_player_lists_v1")
        val file = File(directory, "$token.json")
        val backup = File(file.path + ".bak")
        onWorker {
            check(directory.isDirectory || directory.mkdirs())
            backup.writeText(JSONObject().put("version", 1).put("createdAt", System.currentTimeMillis())
                .put("items", JSONArray().put(selected.json())).toString())
        }

        assertEquals(listOf(selected), onWorker { MediaPlaylistStore.load(app, token) })
        assertTrue(file.isFile)
        assertFalse(backup.exists())

        val oversized = UUID.randomUUID().toString().replace("-", "")
        onWorker { File(directory, "$oversized.json.bak").writeBytes(ByteArray(96 * 1024 + 1) { 32 }) }
        assertNull(onWorker { MediaPlaylistStore.load(app, oversized) })
    }

    private fun item(uri: String, title: String) = checkNotNull(
        MediaPlaylistStore.item(uri, "VIDEO", title, emptyMap()))

    private fun flushHistory(context: Context) {
        // The existing public write queue serializes this no-op removal behind
        // record(); wait for its actual completion instead of guessing a sleep.
        var finished = false
        MediaPlaybackHistoryStore.forget(context, "absent-" + UUID.randomUUID()) { finished = true }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!finished && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("history writer completed", finished)
    }

    private fun <T> onWorker(action: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        return try { executor.submit<T> { action() }.get(5, TimeUnit.SECONDS) }
        finally { executor.shutdownNow() }
    }
}
