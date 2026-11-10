package dev.omniflow.media

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.media3.ui.PlayerView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Use the actual ExoPlayer and PlayerView together, not the fake engine of state-machine tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class MediaTrialRealActivityTest {
    @After fun clear() { MediaTrialPlayerActivity.engineFactory = null; MediaTrialSessionStore.clearForTests() }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun realPlayerViewAttachesDefaultEngineAndPausesWithoutStartingAnotherCandidate() {
        val app = RuntimeEnvironment.getApplication()
        val request = MediaTrialPlaybackContract.prepare("https://page.example/", listOf(
            MediaTrialPlaybackContract.Candidate("http://127.0.0.1:9/one.mp4"),
            MediaTrialPlaybackContract.Candidate("http://127.0.0.1:9/two.mp4")))
        val token = MediaTrialSessionStore.offer(request)!!
        val intent = Intent(app, MediaTrialPlayerActivity::class.java).putExtra(MediaTrialPlayerActivity.EXTRA_SESSION, token)
        val controller = Robolectric.buildActivity(MediaTrialPlayerActivity::class.java, intent).create().start().resume()
        try {
            val views = descendants(controller.get().window.decorView)
            val playerView = views.filterIsInstance<PlayerView>().single()
            assertNotNull(views.filterIsInstance<TextView>().joinToString { it.text }, playerView.player)
            val pause = views.filterIsInstance<Button>().single { it.text == "暂停" }
            pause.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertNull(playerView.player)
            assertTrue(views.filterIsInstance<TextView>().any { it.text.toString().contains("候选 1/2 · 已暂停") })
        } finally { controller.pause().stop().destroy() }
    }
}
