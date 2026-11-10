package dev.omniflow.media

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/** The Intent contains only an opaque, one-use in-memory token. Process death requires reopening the webpage. */
@OptIn(UnstableApi::class)
class MediaTrialPlayerActivity : Activity() {
    private var owner: MediaTrialPlayerOwner? = null
    private var session: String? = null
    private lateinit var playerView: PlayerView
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var toggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = intent.getStringExtra(EXTRA_SESSION)
        val request = session?.let { MediaTrialSessionStore.claim(it) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(15, 24, 29))
            isSaveFromParentEnabled = false
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(dp(16), insets.systemWindowInsetTop, dp(16), insets.systemWindowInsetBottom)
                insets
            }
        }
        title = TextView(this).apply { textSize = 20f; setTextColor(Color.WHITE); setPadding(0, dp(16), 0, dp(8)); maxLines = 3 }
        status = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY); setPadding(0, dp(8), 0, dp(12)) }
        playerView = PlayerView(this).apply { isSaveEnabled = false; setShowNextButton(false); setShowPreviousButton(false) }
        toggle = Button(this).apply { text = "暂停"; setOnClickListener {
            owner?.let { if (it.state.phase == MediaTrialPlaybackState.Phase.PAUSED) it.resume() else it.pause() }
        } }
        root.addView(title)
        root.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(status)
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(toggle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(this@MediaTrialPlayerActivity).apply { text = "返回网页"; setOnClickListener { finish() } },
                LinearLayout.LayoutParams(0, -2, 1f))
        })
        setContentView(root)
        if (request == null) {
            title.text = "试播会话已结束"
            status.text = "访问上下文不会保存到设备；请返回网页重新选择资源。"
            toggle.isEnabled = false
            return
        }
        owner = MediaTrialPlayerOwner(this, request, ::render, engineFactory ?: defaultEngineFactory())
        owner?.begin()
    }

    private fun render() {
        val current = owner ?: return
        playerView.player = current.player
        title.text = current.candidate.title ?: "网页媒体"
        status.text = current.message()
        val phase = current.state.phase
        toggle.text = if (phase == MediaTrialPlaybackState.Phase.PAUSED) "继续播放" else "暂停"
        toggle.isEnabled = phase in setOf(MediaTrialPlaybackState.Phase.PAUSED, MediaTrialPlaybackState.Phase.PLAYING,
            MediaTrialPlaybackState.Phase.PREPARING)
        if (phase == MediaTrialPlaybackState.Phase.PLAYING || phase == MediaTrialPlaybackState.Phase.PREPARING)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() { owner?.pause(); super.onStop() }
    override fun onDestroy() {
        playerView.player = null
        owner?.close(); owner = null
        session?.let(MediaTrialSessionStore::release)
        super.onDestroy()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    companion object {
        const val EXTRA_SESSION = "dev.omniflow.media.extra.TRIAL_SESSION"
        internal var engineFactory: MediaTrialPlayerOwner.EngineFactory? = null
        private fun defaultEngineFactory() = MediaTrialPlayerOwner.defaultEngineFactory()
    }
}
