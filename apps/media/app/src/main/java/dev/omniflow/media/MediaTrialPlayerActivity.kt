package dev.omniflow.media

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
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
import androidx.media3.common.MimeTypes
import dev.omniflow.omniflow.MediaAutoCache
import dev.omniflow.omniflow.MediaAutoSave
import dev.omniflow.omniflow.MediaUiErrors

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
    private lateinit var cacheStatus: TextView
    private lateinit var cacheToggle: Button
    private lateinit var save: Button
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val startedCaches = mutableSetOf<String>()
    private var saveOnly = false
    private val refresh = object : Runnable { override fun run() { renderCache(); ui.postDelayed(this, 750) } }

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
            owner?.let { when (it.state.phase) {
                MediaTrialPlaybackState.Phase.IDLE -> it.begin()
                MediaTrialPlaybackState.Phase.PAUSED -> it.resume()
                else -> it.pause()
            } }
        } }
        copy = Button(this).apply { text = "复制链接"; setOnClickListener { copyCurrentLink() } }
        external = Button(this).apply { text = "其他播放器"; setOnClickListener { openExternally() } }
        cacheStatus = TextView(this).apply { textSize = 14f; setTextColor(Color.LTGRAY); setPadding(0, dp(6), 0, dp(6)) }
        cacheToggle = Button(this).apply { text = "暂停缓存"; setOnClickListener {
            val id = currentId() ?: return@setOnClickListener
            runCatching { if (MediaAutoCache.snapshot(this@MediaTrialPlayerActivity, id).state == "FAILED") startCache(force = true)
                else if (MediaAutoCache.snapshot(this@MediaTrialPlayerActivity, id).paused)
                MediaAutoCache.resume(this@MediaTrialPlayerActivity, id) else MediaAutoCache.pause(this@MediaTrialPlayerActivity, id)
            }.onFailure { Toast.makeText(this@MediaTrialPlayerActivity, MediaUiErrors.describe(it), Toast.LENGTH_LONG).show() }
            renderCache()
        } }
        save = Button(this).apply { text = "保存"; setOnClickListener { requestSave() } }
        root.addView(title)
        root.addView(status)
        root.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(cacheStatus)
        root.addView(LinearLayout(this).apply {
            addView(cacheToggle, LinearLayout.LayoutParams(0, -2, 1f))
            addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        })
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
            status.text = "播放会话已结束，请返回网页重新选择资源；已开始的缓存和保存任务保留。"
            toggle.isEnabled = false
            copy.isEnabled = false
            external.isEnabled = false
            cacheToggle.isEnabled = false; save.isEnabled = false
            return
        }
        owner = MediaTrialPlayerOwner(this, request, ::render, engineFactory ?: defaultEngineFactory())
        saveOnly = request.operation == "save"
        if (saveOnly) { render(); requestSave() } else owner?.begin()
        renderCache()
    }

    private fun render() {
        val current = owner ?: return
        playerView.player = current.player
        title.text = current.candidate.title ?: "网页媒体"
        status.text = if (saveOnly && current.state.phase == MediaTrialPlaybackState.Phase.IDLE) "已安排缓存与保存，点击播放可边看边存" else current.message()
        val phase = current.state.phase
        status.setTextColor(if (phase == MediaTrialPlaybackState.Phase.FAILED) Color.rgb(255, 190, 150) else Color.LTGRAY)
        status.textSize = if (phase == MediaTrialPlaybackState.Phase.FAILED) 18f else 15f
        toggle.text = if (phase == MediaTrialPlaybackState.Phase.IDLE) "播放" else if (phase == MediaTrialPlaybackState.Phase.PAUSED) "继续播放" else "暂停"
        toggle.isEnabled = phase in setOf(MediaTrialPlaybackState.Phase.IDLE, MediaTrialPlaybackState.Phase.PAUSED, MediaTrialPlaybackState.Phase.PLAYING,
            MediaTrialPlaybackState.Phase.PREPARING)
        if (phase == MediaTrialPlaybackState.Phase.PLAYING) startCache()
        renderCache()
        if (phase == MediaTrialPlaybackState.Phase.PLAYING || phase == MediaTrialPlaybackState.Phase.PREPARING)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun currentId(): String? = owner?.candidate?.let { MediaAutoCache.identity(it.uri, it.requestContext?.headers.orEmpty()) }
    private fun startCache(force: Boolean = false): String? {
        val candidate = owner?.candidate ?: return null
        val id = currentId() ?: return null
        if (startedCaches.add(id) || force) {
            val kind = when(MediaTrialContentType.mimeType(candidate.uri, candidate.mimeType)) {
                MimeTypes.APPLICATION_M3U8 -> "HLS"; MimeTypes.APPLICATION_MPD -> "DASH"
                else -> if (candidate.mimeType?.startsWith("audio/") == true) "AUDIO" else "VIDEO"
            }
            MediaAutoCache.start(this, candidate.uri, kind, candidate.requestContext?.headers.orEmpty(), candidate.title ?: "网页媒体", retry = force)
        }
        return id
    }
    private fun requestSave() {
        val previous = currentId()
        val id = startCache(force = previous != null && MediaAutoCache.snapshot(this, previous).state == "FAILED") ?: return
        runCatching {
            if (MediaAutoSave.snapshot(this, id)?.failed == true) MediaAutoSave.retry(this, id)
            else MediaAutoSave.request(this, id, owner?.candidate?.title ?: "网页媒体")
            MediaAutoSave.ensureDestination(this)
        }.onFailure { Toast.makeText(this, "保存请求未能登记，请重试", Toast.LENGTH_LONG).show() }
        renderCache()
    }
    private fun renderCache() {
        val id = currentId() ?: return
        if (!this::cacheStatus.isInitialized) return
        val snapshot = MediaAutoCache.snapshot(this, id)
        val saved = MediaAutoSave.snapshot(this, id)
        val progress = snapshot.percent?.let { getString(R.string.media_cache_progress, snapshot.message, it.toInt()) }
            ?: snapshot.message
        cacheStatus.text = saved?.let { getString(R.string.media_cache_and_save, progress, it.message) } ?: progress
        cacheToggle.isEnabled = snapshot.canPause
        cacheToggle.text = if (snapshot.state == "FAILED") "重试缓存" else if (snapshot.paused) "继续缓存" else "暂停缓存"
        save.text = if (saved?.failed == true) "重试保存" else if (saved == null) "保存" else "查看保存状态"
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
        val chooser = runCatching { MediaTrialExternalPlayer.chooser(this, candidate) }.getOrNull()
        if (chooser == null) {
            Toast.makeText(this, "未找到其他播放器，可复制链接后手动打开", Toast.LENGTH_LONG).show()
            return
        }
        runCatching { startActivity(chooser) }.onFailure {
            Toast.makeText(this, "未能打开其他播放器，可复制链接后手动打开", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() { super.onStart(); ui.removeCallbacks(refresh); ui.post(refresh) }
    override fun onResume() { super.onResume(); MediaAutoSave.recover(this, foreground = true); MediaAutoCache.recover(this) }
    override fun onStop() { ui.removeCallbacks(refresh); owner?.pause(); super.onStop() }
    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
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
