package dev.omniflow.omniflow

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [MediaSavedAtomicFileShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaHistoryPersistenceTest {
    private lateinit var context: Context
    private val base get() = File(context.noBackupFilesDir, "media_playback_history_v1.json")
    private val delta get() = File(context.noBackupFilesDir, "media_playback_history_delta_v1.json")
    @Before fun isolatedStorage() {
        val app: Context = RuntimeEnvironment.getApplication()
        val directory = File(app.cacheDir, "history-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getApplicationContext(): Context = this
        }
    }
    private fun item(index: Int) = checkNotNull(MediaPlaylistStore.item("https://media.invalid/$index.mp3", "AUDIO", "Track $index", emptyMap()))
    private fun row(index: Int) = item(index).json().put("positionMs", 1000L + index).put("durationMs", 100000L).put("updatedAt", index)
    private fun seed(count: Int) { base.writeText(JSONObject().put("version", 1).put("items", JSONArray().apply {
        (0 until count).forEach { put(row(it)) }
    }).toString()) }
    private fun drain(ids: Set<String> = emptySet()): Result<Int> {
        val result = AtomicReference<Result<Int>?>(null)
        MediaPlaybackHistoryStore.forgetMany(context, ids) { result.set(it) }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (result.get() == null && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        return checkNotNull(result.get()) { "History writer did not complete" }
    }

    @Test fun oldHistoryBeyondOneHundredSurvivesPositionWritesWithoutRewritingTheLargeIndex() {
        seed(137)
        val original = base.readBytes()
        assertEquals(137, MediaPlaybackHistoryStore.all(context).size)
        assertEquals(100, MediaPlaybackHistoryStore.recent(context).size)
        assertEquals(1002L, MediaPlaybackHistoryStore.position(context, item(2).id))
        MediaPlaybackHistoryStore.record(context, item(136), 7000, 100000, force = true)
        assertTrue(drain().isSuccess)
        assertArrayEquals(original, base.readBytes())
        assertEquals(1, JSONObject(delta.readText()).getJSONArray("items").length())
        assertEquals(7000L, MediaPlaybackHistoryStore.position(context, item(136).id))
        MediaPlaybackHistoryStore.record(context, item(136), 9000, 100000, force = true)
        assertTrue(drain().isSuccess)
        assertArrayEquals(original, base.readBytes())
        assertEquals(137, MediaPlaybackHistoryStore.all(context).size)
        assertEquals(9000L, MediaPlaybackHistoryStore.position(context, item(136).id))
    }

    @Test fun batchRemovalAndCrashReplayDoNotResurrectRemovedHistory() {
        seed(137)
        val removed = (0 until 65).map { item(it).id }.toSet()
        // A durable delta left after a successful base compaction is safe to replay.
        val replay = JSONObject().put("version", 1).put("items", JSONArray()).put("removed", JSONArray(removed.toList())).toString()
        assertEquals(65, drain(removed).getOrThrow())
        assertEquals(72, MediaPlaybackHistoryStore.all(context).size)
        delta.writeText(replay)
        assertEquals(72, MediaPlaybackHistoryStore.all(context).size)
        assertFalse(MediaPlaybackHistoryStore.all(context).any { it.item.id in removed })
        MediaPlaybackHistoryStore.record(context, item(136), 8800, 100000, force = true)
        assertTrue(drain().isSuccess)
        assertEquals(72, MediaPlaybackHistoryStore.all(context).size)
    }

    @Test fun malformedExternalChangeInvalidatesCacheAndCannotBeOverwrittenByRecordingOrDeletion() {
        seed(137); assertEquals(137, MediaPlaybackHistoryStore.all(context).size)
        base.writeText("corrupt original history")
        MediaPlaybackHistoryStore.record(context, item(1), 8000, 100000, force = true)
        assertTrue(drain(setOf(item(2).id)).isFailure)
        assertEquals("corrupt original history", base.readText())
        assertFalse(delta.exists())
        assertTrue(runCatching { MediaPlaybackHistoryStore.all(context) }.isFailure)
    }

    @Test fun damagedDeltaIsPreservedRatherThanHidingItWithAnEmptyHistory() {
        seed(3); assertEquals(3, MediaPlaybackHistoryStore.all(context).size)
        delta.writeText("bad delta")
        val original = base.readBytes()
        assertTrue(drain(setOf(item(1).id)).isFailure)
        assertEquals("bad delta", delta.readText()); assertArrayEquals(original, base.readBytes())
    }
}
