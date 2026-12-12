package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.util.AtomicFile
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, shadows = [MediaSavedAtomicFileShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaSavedPlaylistRobolectricTest {
    private lateinit var context: Context
    @Before fun isolatedStorage() {
        val app: Context = RuntimeEnvironment.getApplication()
        val directory = File(app.cacheDir, "saved-lists-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
        }
    }
    private fun item(name: String) = checkNotNull(MediaPlaylistStore.item("https://media.invalid/$name.mp3?token=$name", "AUDIO", name,
        mapOf("User-Agent" to "Playlist-Test/1", "Referer" to "https://media.invalid/")))

    @Test fun permanentPlaylistPreservesOrderFullResourceIdentityAndHeadersBeyondSnapshotLifetime() {
        val first = item("first"); val second = item("second")
        val saved = MediaSavedPlaylistStore.save(context, "长期歌单", listOf(second, first))
        val path = File(context.noBackupFilesDir, "media_saved_playlists_v1.json")
        assertTrue(path.isFile)
        assertTrue(path.setLastModified(1))
        val restored = MediaSavedPlaylistStore.list(context).single()
        assertEquals(saved, restored)
        assertEquals(listOf(second, first), restored.items)
        assertEquals(first.headers(), restored.items[1].headers())
        assertTrue(restored.items[1].url.endsWith("?token=first"))
    }

    @Test fun localMediaRemainsCapabilityUriAndIsNotReplacedByAFilePath() {
        val local = checkNotNull(MediaPlaylistStore.item("content://media.provider/audio/7", "AUDIO", "本地音乐", emptyMap()))
        MediaSavedPlaylistStore.save(context, "本地", listOf(local))
        assertEquals(local, MediaSavedPlaylistStore.list(context).single().items.single())
        assertTrue(runCatching { MediaSavedPlaylistStore.save(context, "坏路径", listOf(local.copy(url = "file:///private/music.mp3"))) }.isFailure)
        assertEquals(1, MediaSavedPlaylistStore.list(context).size)
    }

    @Test fun overflowOrInvalidHeaderCannotPartiallyOverwriteExistingPlaylist() {
        val saved = MediaSavedPlaylistStore.save(context, "原始", listOf(item("first")))
        val path = File(context.noBackupFilesDir, "media_saved_playlists_v1.json")
        val before = path.readBytes()
        assertTrue(runCatching { MediaSavedPlaylistStore.save(context, "过多", (0..MediaPlaylistStore.MAX_ITEMS).map { item("$it") }, saved.id) }.isFailure)
        assertArrayEquals(before, path.readBytes())
        assertTrue(runCatching { MediaSavedPlaylistStore.save(context, "坏上下文", listOf(item("first").copy(userAgent = "bad\nheader")), saved.id) }.isFailure)
        assertArrayEquals(before, path.readBytes())
    }

    @Test fun corruptStoreIsPreservedAndAppendDeduplicatesWithoutReorderingExistingItems() {
        val a = item("a"); val b = item("b"); val c = item("c")
        val saved = MediaSavedPlaylistStore.save(context, "合并", listOf(b, a))
        assertEquals(listOf(b, a, c), MediaSavedPlaylistStore.append(context, saved.id, listOf(a, c)).items)
        val path = File(context.noBackupFilesDir, "media_saved_playlists_v1.json")
        path.writeText("broken journal")
        assertTrue(runCatching { MediaSavedPlaylistStore.save(context, "不能覆盖", listOf(c)) }.isFailure)
        assertEquals("broken journal", path.readText())
    }

    @Test fun orderedLaunchSnapshotDoesNotMoveSelectedFirstOrSilentlyTruncate() {
        val a = item("a"); val b = item("b")
        val token = MediaPlaylistStore.publishOrdered(context, listOf(b, a))
        assertEquals(listOf(b, a), MediaPlaylistStore.load(context, token))
        assertTrue(runCatching { MediaPlaylistStore.publishOrdered(context, (0..40).map { item("$it") }) }.isFailure)
    }

    @Test fun liveQueueRemainsEditableWhenLaunchSnapshotExpiresButCannotRestoreAnotherSession() {
        val a = item("a"); val b = item("b"); val c = item("c")
        val expiredToken = "0123456789abcdef0123456789abcdef"
        val directory = File(context.cacheDir, "omniflow_player_lists_v1").apply { mkdirs() }
        File(directory, "$expiredToken.json").writeText(org.json.JSONObject().put("version", 1)
            .put("createdAt", 1L).put("items", org.json.JSONArray().put(a.json()).put(b.json())).toString())
        assertNull(MediaPlaylistStore.load(context, expiredToken))
        MediaPlaybackRuntime.publish("long-listen", 7, a, PlayerUiSnapshot(positionMs = 7_200_000), false,
            false, expiredToken, playlistItems = listOf(b, a))
        try {
            val live = checkNotNull(MediaPlaylistUi.loadQueue(context, expiredToken, a.id))
            assertEquals(listOf(b, a), live)
            val nextToken = MediaPlaylistStore.publishOrdered(context, live + c)
            assertEquals(listOf(b, a, c), MediaPlaylistStore.load(context, nextToken))
            assertNull(MediaPlaylistUi.loadQueue(context, expiredToken, c.id))
            assertNull(MediaPlaylistUi.loadQueue(context, "f".repeat(32), a.id))
        } finally { MediaPlaybackRuntime.clear("long-listen") }
        assertNull(MediaPlaylistUi.loadQueue(context, expiredToken, a.id))
    }

    @Test fun renamePreservesConcurrentAppendAndOldEditorCannotOverwriteLatestPlaylist() {
        val a = item("a"); val b = item("b")
        val original = MediaSavedPlaylistStore.save(context, "原名", listOf(a))
        MediaSavedPlaylistStore.append(context, original.id, listOf(b))
        val renamed = MediaSavedPlaylistStore.rename(context, original.id, "新名")
        assertEquals(listOf(a, b), renamed.items)
        assertTrue(runCatching { MediaSavedPlaylistStore.edit(context, original, listOf(a)) }.isFailure)
        assertEquals(renamed, MediaSavedPlaylistStore.list(context).single())
        assertEquals(listOf(b, a), MediaSavedPlaylistStore.edit(context, renamed, listOf(b, a)).items)
    }

    @Test fun queueEditorReordersAndRemovesOnlyNonPlayingRowsBeforeExplicitApply() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val a = item("a"); val b = item("b"); val c = item("c")
        var applied: List<MediaPlaylistStore.Item>? = null
        try {
            MediaPlaylistUi.editItems(activity, "队列", listOf(a, b, c), a.id) { applied = it }
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            fun buttons(text: String) = descendants(dialog.window!!.decorView).filterIsInstance<Button>().filter { it.text.toString() == text }
            assertFalse(buttons("移除")[0].isEnabled)
            buttons("上移")[1].performClick()
            buttons("移除")[2].performClick()
            assertNull(applied)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(listOf(b, a), applied)
        } finally { controller.pause().stop().destroy() }
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}

/** Android rename replaces its destination; Windows File.renameTo does not. */
@Implements(AtomicFile::class)
class MediaSavedAtomicFileShadow {
    companion object {
        @JvmStatic @Implementation
        fun rename(source: File, target: File) {
            // Shadow only the host filesystem primitive. AtomicFile's write,
            // sync, recovery and production readback verification still run.
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
