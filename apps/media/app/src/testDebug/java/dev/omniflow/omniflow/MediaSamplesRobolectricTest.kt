package dev.omniflow.omniflow

import android.content.ComponentName
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.session.MediaSessionService
import dev.omniflow.media.R
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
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
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h740dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MediaSamplesRobolectricTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val authority get() = "${app.packageName}.samples"
    private val base get() = "content://$authority/"

    @Test @Config(sdk = [24, 35])
    fun privateReadOnlyProviderAcceptsJustTheTwoApkUris() {
        val info = requireNotNull(app.packageManager.resolveContentProvider(authority, 0))
        assertFalse(info.exported)
        assertFalse(info.grantUriPermissions)
        val resolver = app.contentResolver
        for ((name, raw) in listOf("valley.wav" to R.raw.valley, "coast.wav" to R.raw.coast)) {
            val uri = Uri.parse(base + name)
            assertEquals("audio/wav", resolver.getType(uri))
            val source = app.resources.openRawResource(raw).use { it.readBytes() }
            val result = requireNotNull(resolver.openAssetFileDescriptor(uri, "r")).use {
                it.createInputStream().use { input -> input.readBytes() }
            }
            assertArrayEquals(source, result)
            assertThrows(FileNotFoundException::class.java) { resolver.openAssetFileDescriptor(uri, "rw") }
        }
        for (bad in listOf("other.wav", "valley.wav?q", "valley.wav#x", "../coast.wav", "%76alley.wav")) {
            val uri = Uri.parse(base + bad)
            assertNull(resolver.getType(uri))
            assertThrows(FileNotFoundException::class.java) { resolver.openAssetFileDescriptor(uri, "r") }
        }
    }

    @Test fun launcherToServicePlaysSeeksAdvancesAndStops() = checkPlayback(stopFromUi = true)

    // Robolectric 4.14.1's default shadow calls AudioFormat.getFrameSizeInBytes(),
    // absent on API 24. Keep its real byte counter, write listener and release logic.
    @Implements(value = AudioTrack::class, maxSdk = 24)
    class Api24PcmTrack : ShadowAudioTrack() {
        @Implementation
        override fun getPlaybackHeadPosition(): Int {
            val track = ReflectionHelpers.getField<AudioTrack>(this, "audioTrack")
            check(track.audioFormat == AudioFormat.ENCODING_PCM_16BIT && track.channelCount > 0)
            return ReflectionHelpers.getField<Int>(this, "numBytesReceived") / (2 * track.channelCount)
        }
    }

    @Test @Config(sdk = [24], shadows = [Api24PcmTrack::class])
    fun minimumSdkLauncherPlaybackWithPcm16FrameSize() = checkPlayback(stopFromUi = true)

    @Test fun serviceDestructionReleasesAudioWhilePlaying() = checkPlayback(stopFromUi = false)

    private fun checkPlayback(stopFromUi: Boolean) {
        val entry = Robolectric.buildActivity(MediaMainActivity::class.java).setup()
        val launch = try {
            val button = views(entry.get().window.decorView).filterIsInstance<TextView>()
                .single { it.text == "试听内置合成音频 · 2 首" }
            assertTrue(button.isFocusable && button.performClick())
            val activity = shadowOf(entry.get())
            await("player launch") { activity.peekNextStartedActivity() != null }
            activity.nextStartedActivity
        } finally {
            entry.pause().stop().destroy()
        }
        assertEquals(ComponentName(app, MediaPlayerActivity::class.java), launch.component)
        assertEquals(base + "valley.wav", launch.getStringExtra(MediaPlayerActivity.EXTRA_URL))
        val token = launch.getStringExtra(MediaPlayerActivity.EXTRA_PLAYLIST_TOKEN)
        val queue = requireNotNull(MediaPlaylistStore.load(app, token))
        assertEquals(listOf(base + "valley.wav", base + "coast.wav"), queue.map { it.url })
        assertTrue(queue.all { it.isAudio() && it.isLocal() && it.headers().isEmpty() })

        val service = Robolectric.buildService(MediaPlaybackService::class.java).create()
        val component = ComponentName(app, MediaPlaybackService::class.java)
        val binding = Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(component)
        shadowOf(app).setComponentNameAndServiceForBindService(component,
            checkNotNull(service.get().onBind(binding)))
        val owner = ReflectionHelpers.getField<PlaybackSessionOwner>(service.get(), "owner")
        val tracks = linkedSetOf<AudioTrack>()
        val expected = listOf(R.raw.valley, R.raw.coast).map { raw ->
            // The first 20 ms receive a Media3 fade. Match the rest of the first 100 ms.
            app.resources.openRawResource(raw).use { it.readBytes().copyOfRange(44 + 882, 44 + 4410) }
        }
        assertTrue(expected.all { data -> data.any { it.toInt() != 0 } })
        val heard = mutableSetOf<Int>()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track, bytes, _ ->
            synchronized(tracks) {
                tracks.add(ReflectionHelpers.getField(track, "audioTrack"))
                if (bytes.size >= 4410 && heard.size < 2) {
                    val sample = bytes.copyOfRange(882, 4410)
                    expected.forEachIndexed { i, data -> if (data.contentEquals(sample)) heard.add(i) }
                }
            }
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        val player = Robolectric.buildActivity(MediaPlayerActivity::class.java, launch)
        var visible = false
        try {
            player.setup()
            visible = true
            fun control(label: String) = views(player.get().window.decorView).single { it.contentDescription == label }
            fun click(label: String) {
                val view = control(label)
                assertTrue(label, view.isEnabled && view.performClick())
            }
            fun playing(i: Int) = owner.selection?.id == queue[i].id && owner.snapshot().playing &&
                synchronized(tracks) { heard.contains(i) }
            await("first WAV and full queue") {
                playing(0) && MediaPlaybackRuntime.currentPlaylist() == queue && control("下一首音频").isEnabled
            }
            assertEquals(12_000L, owner.snapshot().durationMs)
            click("暂停音频")
            await("pause") { !owner.snapshot().wantsPlay && !owner.snapshot().playing }
            val bar = control("音频播放进度") as SeekBar
            assertTrue(bar.width > bar.paddingLeft + bar.paddingRight)
            fun touch(action: Int, time: Long, fraction: Float) {
                val x = bar.paddingLeft + fraction * (bar.width - bar.paddingLeft - bar.paddingRight)
                val event = MotionEvent.obtain(0, time, action, x, bar.height / 2f, 0)
                try { assertTrue(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 0, .10f)
            touch(MotionEvent.ACTION_MOVE, 20, .20f)
            touch(MotionEvent.ACTION_UP, 50, .25f)
            await("touch seek while paused") { owner.snapshot().positionMs in 2_900L..3_100L }
            assertFalse(owner.snapshot().wantsPlay)
            val args = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 500f)
            }
            assertTrue(bar.performAccessibilityAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
            await("seek while paused") { owner.snapshot().positionMs == 6_000L }
            assertFalse(owner.snapshot().wantsPlay)
            click("播放音频")
            await("resume") { owner.snapshot().playing }
            click("下一首音频")
            await("second WAV") { playing(1) && control("上一首音频").isEnabled }
            assertEquals(16_000L, owner.snapshot().durationMs)
            player.pause().stop()
            visible = false
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("The service owns background audio", owner.snapshot().wantsPlay)
            player.restart().start().resume()
            visible = true
            queue.forEach { assertNull("No download task for a sample", MediaOfflineDownloads.task(app, it.id)) }
            if (stopFromUi) {
                click("音频详情与下载")
                val dialog = ShadowDialog.getLatestDialog()
                assertTrue(views(requireNotNull(dialog.window).decorView).filterIsInstance<TextView>()
                    .single { it.text == "停止播放会话" }.performClick())
                await("explicit stop") { player.get().isFinishing && owner.selection == null }
                assertFalse(owner.snapshot().wantsPlay)
                assertTrue(MediaPlaybackRuntime.currentPlaylist().isEmpty())
                assertEquals(0, owner.player.mediaItemCount)
            } else {
                assertTrue(owner.snapshot().playing)
            }
        } finally {
            if (visible) player.pause().stop()
            player.destroy()
            service.destroy()
            ShadowAudioTrack.removeAudioDataListener(listener)
        }
        assertNull(MediaPlaybackRuntime.currentState())
        await("release every AudioTrack") {
            synchronized(tracks) { tracks.isNotEmpty() && tracks.all { it.state == AudioTrack.STATE_UNINITIALIZED } }
        }
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        val main = shadowOf(Looper.getMainLooper())
        while (System.nanoTime() < deadline) {
            main.idleFor(10, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(5)
        }
        fail("$label, state=${MediaPlaybackRuntime.currentState()?.ui}")
    }
}
