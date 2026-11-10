package dev.omniflow.media

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
    private lateinit var copy: Button
    private lateinit var external: Button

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
        copy = Button(this).apply { text = "复制链接"; setOnClickListener { copyCurrentLink() } }
        external = Button(this).apply { text = "其他播放器"; setOnClickListener { openExternally() } }
        root.addView(title)
        root.addView(status)
        root.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(toggle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Button(this@MediaTrialPlayerActivity).apply { text = "返回网页"; setOnClickListener { finish() } },
                LinearLayout.LayoutParams(0, -2, 1f))
        })
        root.addView(LinearLayout(this).apply {
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            addView(external, LinearLayout.LayoutParams(0, -2, 1f))
        })
        setContentView(root)
        if (request == null) {
            title.text = "试播会话已结束"
            status.text = "访问上下文不会保存到设备；请返回网页重新选择资源。"
            toggle.isEnabled = false
            copy.isEnabled = false
            external.isEnabled = false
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
        status.setTextColor(if (phase == MediaTrialPlaybackState.Phase.FAILED) Color.rgb(255, 190, 150) else Color.LTGRAY)
        status.textSize = if (phase == MediaTrialPlaybackState.Phase.FAILED) 18f else 15f
        toggle.text = if (phase == MediaTrialPlaybackState.Phase.PAUSED) "继续播放" else "暂停"
        toggle.isEnabled = phase in setOf(MediaTrialPlaybackState.Phase.PAUSED, MediaTrialPlaybackState.Phase.PLAYING,
            MediaTrialPlaybackState.Phase.PREPARING)
        if (phase == MediaTrialPlaybackState.Phase.PLAYING || phase == MediaTrialPlaybackState.Phase.PREPARING)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    internal fun copyCurrentLink(): Boolean {
        val uri = owner?.candidate?.uri ?: return false
        return runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java) ?: error("Clipboard unavailable")
            val clip = ClipData.newPlainText("播放链接", uri)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            clipboard.setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "播放链接已复制", Toast.LENGTH_SHORT).show()
            true
        }.getOrElse { Toast.makeText(this, "复制失败，请返回网页重试", Toast.LENGTH_LONG).show(); false }
    }

    private fun openExternally() {
        val candidate = owner?.candidate ?: return
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(candidate.uri),
            MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType) ?: "video/*")
        runCatching { startActivity(Intent.createChooser(intent, "选择播放器")) }.onFailure {
            Toast.makeText(this, "未能打开其他播放器，可复制链接后手动打开", Toast.LENGTH_LONG).show()
        }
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
