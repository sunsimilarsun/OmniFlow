package dev.omniflow.omniflow

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35], qualifiers = "zh-rCN-w360dp-h740dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class MediaSeekControlsRobolectricTest {
    private enum class Input { KEYBOARD, ACCESSIBILITY, TOUCH }

    @Test fun audioKeyboardSeek() = checkBar(true, Input.KEYBOARD)
    @Test fun videoKeyboardSeek() = checkBar(false, Input.KEYBOARD)
    @Test fun audioAccessibilitySeek() = checkBar(true, Input.ACCESSIBILITY)
    @Test fun videoAccessibilitySeek() = checkBar(false, Input.ACCESSIBILITY)
    @Test fun audioDragCommitsOnceAndRefreshDoesNotSeek() = checkBar(true, Input.TOUCH)
    @Test fun videoDragCommitsOnceAndRefreshDoesNotSeek() = checkBar(false, Input.TOUCH)

    private fun checkBar(audio: Boolean, input: Input) {
        val life = Robolectric.buildActivity(MediaMainActivity::class.java).setup()
        try {
            val targets = mutableListOf<Int>()
            val panel = MediaPlayerPanel(life.get(), {}, { targets += it })
            val kind = if (audio) "AUDIO" else "VIDEO"
            panel.setItem(requireNotNull(MediaPlaylistStore.item("content://fixture/item", kind, kind, emptyMap())))
            val state = PlayerUiSnapshot(positionMs = 2_000, durationMs = 10_000, seekable = true)
            panel.render(state)
            val label = if (audio) "音频播放进度" else "播放进度"
            val bar = all(panel).filterIsInstance<SeekBar>().single { it.contentDescription == label }
            val exact = View.MeasureSpec.EXACTLY
            bar.measure(View.MeasureSpec.makeMeasureSpec(300, exact), View.MeasureSpec.makeMeasureSpec(48, exact))
            bar.layout(0, 0, 300, 48)
            assertTrue(bar.isEnabled)
            assertEquals(200, bar.progress)
            assertTrue("UI refresh must be silent", targets.isEmpty())
            if (input == Input.KEYBOARD) {
                val right = KeyEvent.KEYCODE_DPAD_RIGHT
                assertTrue(bar.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
                assertEquals("Keyboard seek must reach the playback callback", listOf(bar.progress), targets)
            } else if (input == Input.ACCESSIBILITY) {
                val args = Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 750f)
                }
                assertTrue(bar.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args))
                assertEquals("Accessibility seek must reach the playback callback", listOf(750), targets)
            } else {
                fun touch(action: Int, ms: Long, fraction: Float) {
                    val x = bar.paddingLeft + (bar.width - bar.paddingLeft - bar.paddingRight) * fraction
                    val event = MotionEvent.obtain(0, ms, action, x, bar.height / 2f, 0)
                    try { assertTrue(bar.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, 0, .1f)
                touch(MotionEvent.ACTION_MOVE, 20, .4f)
                assertTrue(targets.isEmpty())
                touch(MotionEvent.ACTION_UP, 60, .5f)
                assertEquals(listOf(500), targets)
            }
            targets.clear()
            panel.render(state.copy(positionMs = 4_000, preparing = true))
            assertFalse(bar.isEnabled)
            assertTrue(targets.isEmpty())
        } finally {
            life.pause().stop().destroy()
        }
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
}
