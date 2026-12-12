package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.text.InputFilter
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import java.util.concurrent.Executors

/** Standalone entry. No Browser, Core, WebView, or second player is initialized. */
@OptIn(UnstableApi::class)
class MediaMainActivity : Activity() {
    companion object {
        const val EXTRA_SECTION = "dev.omniflow.media.ui.SECTION"
        private const val OPEN_DOCUMENT = 6101
        private const val NOTIFICATIONS = 6102
    }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-media-library").apply { isDaemon = true }
    }
    private lateinit var content: LinearLayout
    private var section = "player"
    private lateinit var entry: MediaEntryState
    private lateinit var libraryState: MediaLibraryState
    private var libraryPanel: MediaLibraryPanel? = null
    private var resumed = false
    private val entryObserver: () -> Unit = { if (!isDestroyed && !isFinishing) consumeSaveResult() }
    private var generation = 0
    private val palette by lazy { MediaPalette.current(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        val entryAt = android.os.SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        window.statusBarColor = palette.screen
        window.navigationBarColor = palette.screen
        @Suppress("DEPRECATION")
        val lightBars = if (palette.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            (if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = lightBars
        section = savedInstanceState?.getString("section") ?: intent?.getStringExtra(EXTRA_SECTION) ?: "player"
        @Suppress("DEPRECATION")
        val retained = lastNonConfigurationInstance as? Pair<*, *>
        entry = retained?.first as? MediaEntryState ?: MediaEntryState.restore(savedInstanceState)
        libraryState = retained?.second as? MediaLibraryState ?: MediaLibraryState.restore(savedInstanceState)
        entry.observer = entryObserver
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(palette.screen, palette.wash))
            setPadding(dp(14), dp(8), dp(14), 0)
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(label("OmniFlow Media", 23f), LinearLayout.LayoutParams(0, dp(60), 1f))
        heading.addView(button("设置") { showSettings() }, LinearLayout.LayoutParams(dp(68), dp(44)))
        root.addView(heading)
        val navigation = LinearLayout(this)
        listOf("播放器" to "player", "下载" to "downloads", "媒体库" to "library").forEach { (name, key) ->
            navigation.addView(button(name) { showSection(key) }, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginEnd = dp(6)
            })
        }
        root.addView(navigation)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, dp(24))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.post {
            android.util.Log.i("OmniFlowMediaPerf", "entry_layout_ms=" + (android.os.SystemClock.elapsedRealtime() - entryAt))
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                view.setPadding(dp(14) + bars.left, dp(8) + bars.top, dp(14) + bars.right, bars.bottom)
                insets
            }
            root.requestApplyInsets()
        }
        showSection(section)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::content.isInitialized && section == "library") libraryPanel?.reload()
        consumeSaveResult()
    }

    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() { resumed = false; super.onStop() }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", section)
        entry.save(outState); libraryState.save(outState)
        super.onSaveInstanceState(outState)
    }

    private fun showSection(next: String) {
        generation++
        libraryPanel?.close(); libraryPanel = null
        section = if (next in setOf("player", "downloads", "library")) next else "player"
        content.removeAllViews()
        when (section) {
            "library" -> showLibrary()
            "downloads" -> {
                content.addView(label("持久下载", 22f))
                content.addView(note("保存任务由 Media 自己持有。关闭播放页不会取消下载；冷启动后可在列表点击「恢复未暂停任务」，用户暂停和仅 Wi-Fi 设置保持有效。"))
                content.addView(button("打开下载列表") {
                    startActivity(Intent(this, MediaDownloadsActivity::class.java))
                })
                content.addView(button("新建下载") { showSection("player") })
            }
            else -> showPlayerEntry()
        }
    }

    private fun showPlayerEntry() {
        content.addView(label("播放你的媒体", 25f))
        val samples = "$packageName.samples"
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            packageManager.resolveContentProvider(samples, 0)?.packageName == packageName) {
            content.addView(button("试听内置合成音频 · 2 首") {
                val tracks = listOf("valley.wav" to "山谷晨雾", "coast.wav" to "潮汐来信")
                MediaPlaylistUi.play(this, tracks.map { (file, title) ->
                    checkNotNull(MediaPlaylistStore.item("content://$samples/$file", "AUDIO", title, emptyMap()))
                })
            })
        }
        content.addView(note("粘贴媒体直链，或从系统文件选择器打开视频和音频。"))
        val input = EditText(this).apply {
            contentDescription = "媒体链接"
            hint = "HTTP(S) MP4 / HLS / DASH / 音频 URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(palette.text); setHintTextColor(palette.muted)
            setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(8192))
            setText(entry.url)
            addTextChangedListener(textChanged { entry.url = it })
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = MediaNativeUi.glassBackground(this@MediaMainActivity, palette, 18, false)
        }
        content.addView(input, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(12) })
        val kindLabels = arrayOf("自动（按链接扩展名）", "HLS 点播 / 直播", "DASH", "音频", "渐进式视频")
        val kindValues = listOf(null, "HLS", "DASH", "AUDIO", "VIDEO")
        val formatButton = label("格式：${kindLabels[kindValues.indexOf(entry.kind).coerceAtLeast(0)]}", 13f).apply {
            setPadding(dp(10), dp(10), dp(10), dp(14)); isFocusable = true
        }
        formatButton.setOnClickListener {
            AlertDialog.Builder(this).setTitle("媒体传输类型")
                .setSingleChoiceItems(kindLabels, kindValues.indexOf(entry.kind).coerceAtLeast(0)) { dialog, index ->
                    entry.kind = kindValues[index]; formatButton.text = "格式：${kindLabels[index]}"; dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        content.addView(formatButton)
        content.addView(note("链接没有扩展名时可指定 HLS / DASH；容器与内部编码仍由引擎和设备支持情况决定。直播可播放，未实现直播录制。"))
        val uaInput = EditText(this).apply {
            hint = "User-Agent（可选）"; contentDescription = "自定义 User-Agent"
            setTextColor(palette.text); setHintTextColor(palette.muted); setSingleLine(true)
            filters = arrayOf(InputFilter.LengthFilter(384)); setText(entry.userAgent)
            isEnabled = entry.customUserAgent
            addTextChangedListener(textChanged { entry.userAgent = it })
        }
        content.addView(Switch(this).apply {
            text = "使用自定义 User-Agent"; setTextColor(palette.text); isChecked = entry.customUserAgent
            setOnCheckedChangeListener { _, enabled -> entry.customUserAgent = enabled; uaInput.isEnabled = enabled }
        })
        content.addView(uaInput)
        content.addView(note("默认留空使用播放引擎。更改 User-Agent 后会新建独立任务，原下载保留；这不能修复或绕过缓存内容版本校验。"))
        fun chosen(): MediaPlaylistStore.Item? {
            return runCatching { entry.chosen() }.getOrElse { toast(it.message ?: "媒体输入不可用"); null }
        }
        content.addView(button("仅播放") { chosen()?.let { launchPlayer(it) } })
        content.addView(note("允许临时缓存，不承诺保留完整媒体。"))
        content.addView(button("仅下载") { chosen()?.let { requestDownload(it, false) } })
        content.addView(note("建立持久保存任务，不自动播放。"))
        content.addView(button("边下边播") { chosen()?.let { requestDownload(it, true) } })
        content.addView(note("保存记录确认后开始播放，播放按需读取同一缓存；最终完整内容进入已保存。"))
        content.addView(button("打开本地视频 / 音频") { openDocument() })
        content.addView(button("永久歌单") { MediaPlaylistUi.showLibrary(this) })
        showPendingRequest()
        MediaPlaybackRuntime.currentItem()?.let { item ->
            content.addView(button("继续当前会话 · ${item.displayTitle()}") {
                startActivity(Intent(this, MediaPlayerActivity::class.java)
                    .putExtra(MediaPlayerActivity.EXTRA_RESUME_SESSION, true))
            })
        }
    }

    private fun requestDownload(item: MediaPlaylistStore.Item, play: Boolean) {
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        val pending = entry.request(item, play, needsPermission)
        if (pending == null) { toast("已有待处理保存请求，请继续该请求或查看下载任务"); return }
        if (needsPermission) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
        } else save(pending.token)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFICATIONS) return
        if (isDestroyed) return
        val pending = entry.permissionReturned() ?: return
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED)
            toast("通知栏权限未开启；任务仍受系统前台服务限制，可在下载列表查看")
        save(pending.token)
    }

    private fun save(token: String) {
        val pending = entry.begin(token) ?: return
        val retainedState = entry
        toast("正在准备媒体；如有多个轨道，请选择保存内容")
        MediaDownloadSelectionUi.enqueue(this, pending.item, requireConcurrent = pending.play,
            onSubmitted = { retainedState.submitted(token) }) { outcome -> retainedState.complete(token, outcome) }
    }

    private fun consumeSaveResult() {
        if (!::entry.isInitialized || !resumed) return
        val completed = entry.takeCompletion() ?: run {
            if (::content.isInitialized && section == "player" && entry.pending?.phase == MediaEntryState.Phase.READY) {
                content.removeAllViews(); showPlayerEntry()
            }
            return
        }
        val (pending, outcome) = completed
        val item = pending.item
        outcome.onSuccess { result ->
            when (result) {
                MediaOfflineDownloads.AddResult.STARTED,
                MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING,
                MediaOfflineDownloads.AddResult.ALREADY_COMPLETE -> {
                    toast(if (result == MediaOfflineDownloads.AddResult.STARTED) "保存任务已写入" else "已复用原任务或已保存媒体")
                    if (pending.play) launchPlayer(item, offline = true,
                        strict = result == MediaOfflineDownloads.AddResult.ALREADY_COMPLETE)
                    else startActivity(Intent(this, MediaDownloadsActivity::class.java))
                }
                MediaOfflineDownloads.AddResult.PAUSED -> toast("原任务已暂停，请在下载列表明确继续")
                MediaOfflineDownloads.AddResult.FAILED -> toast("原任务失败，请在下载列表检查原因并重试")
                MediaOfflineDownloads.AddResult.BUSY -> toast("资源正在删除或更新，稍后重试")
                MediaOfflineDownloads.AddResult.THROTTLED -> toast("已有保存请求处理中，稍后重试")
            }
        }.onFailure { toast(MediaUiErrors.describe(it)) }
    }

    private fun showPendingRequest() {
        val pending = entry.pending ?: return
        content.addView(note(when (pending.phase) {
            MediaEntryState.Phase.PERMISSION -> "正在等待通知授权结果。请求已保留，返回后可继续。"
            MediaEntryState.Phase.READY -> "先前的保存请求尚未提交，可以继续选择。"
            MediaEntryState.Phase.CHOOSING -> "正在准备或选择保存轨道…"
            MediaEntryState.Phase.SUBMITTED, MediaEntryState.Phase.COMPLETE -> "保存请求已提交，正在确认结果…"
            MediaEntryState.Phase.REVIEW -> "上次保存请求的结果待确认。请先查看下载任务，避免重复提交。"
        }))
        if (pending.phase in setOf(MediaEntryState.Phase.READY, MediaEntryState.Phase.PERMISSION)) {
            content.addView(button("继续待处理保存请求") {
                if (pending.phase == MediaEntryState.Phase.PERMISSION) entry.permissionReturned()
                save(pending.token)
            })
        }
        content.addView(button("查看下载任务") { startActivity(Intent(this, MediaDownloadsActivity::class.java)) })
        if (pending.phase in setOf(MediaEntryState.Phase.READY, MediaEntryState.Phase.PERMISSION, MediaEntryState.Phase.REVIEW)) {
            content.addView(button("清除待处理提示（不删除下载）") {
                entry.discardUnsubmitted(); content.removeAllViews(); showPlayerEntry()
            })
        }
    }

    private fun openDocument() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }, OPEN_DOCUMENT)
    }

    @Deprecated("Activity result kept dependency-free")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != OPEN_DOCUMENT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (MediaLocalSourcePolicy.contentUri(uri.toString()) == null) { toast("文件选择器未返回可授权的 content URI"); return }
        if (data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 &&
            data.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        io.execute {
            val result = runCatching {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { } ?: error("UNREADABLE")
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.take(160) else null
                }.orEmpty().ifBlank { "本地媒体" }
                val mime = contentResolver.getType(uri).orEmpty()
                MediaPlaylistStore.item(uri.toString(), if (mime.startsWith("audio/")) "AUDIO" else "VIDEO", name, emptyMap())
                    ?: error("INVALID_URI")
            }
            main.post {
                if (isDestroyed || isFinishing) return@post
                result.onSuccess { item ->
                    MediaPlaybackHistoryStore.record(this, item, 0, -1, force = true)
                    launchPlayer(item)
                }.onFailure { toast("文件没有可用读取权限或已被移走，请重新选择") }
            }
        }
    }

    private fun launchPlayer(item: MediaPlaylistStore.Item, offline: Boolean = false, strict: Boolean = false) {
        startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
            putExtra(MediaPlayerActivity.EXTRA_URL, item.url)
            if (offline || strict) putExtra(MediaPlayerActivity.EXTRA_RESOURCE_ID, item.id)
            putExtra(MediaPlayerActivity.EXTRA_KIND, item.kind)
            putExtra(MediaPlayerActivity.EXTRA_TITLE, item.displayTitle())
            putExtra(MediaPlayerActivity.EXTRA_REFERER, item.referer)
            putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, item.userAgent)
            putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, offline)
            putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, strict)
            if (item.isLocal()) { data = Uri.parse(item.url); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        })
    }

    private fun showLibrary() {
        libraryPanel = MediaLibraryPanel(this, libraryState, ::launchPlayer, ::openDocument).also { content.addView(it) }
    }
    private fun showSettings() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8))
            setBackgroundColor(palette.panel)
        }
        val wifi = Switch(this).apply {
            text = "持久下载仅使用非计费 Wi-Fi"
            setTextColor(palette.text)
            isChecked = MediaOfflineDownloads.wifiOnly(this@MediaMainActivity)
            setOnCheckedChangeListener { _, enabled ->
                MediaOfflineDownloads.initialize(this@MediaMainActivity) { result ->
                    if (isDestroyed) return@initialize
                    if (result.isFailure) { toast("存储初始化失败，网络设置未改变"); return@initialize }
                    runCatching { MediaOfflineDownloads.setWifiOnly(this@MediaMainActivity, enabled) }
                        .onFailure { toast("网络条件未能保存，请重试") }
                }
            }
        }
        panel.addView(wifi)
        panel.addView(note("暂停下载不禁止播放器按需联网。Wi-Fi 设置约束持久下载；播放是否联网由你选择的播放模式决定。"))
        panel.addView(button("清理临时播放缓存") {
            io.execute {
                val result = runCatching { MediaOfflineDownloads.clearTemporaryCache(applicationContext) }
                main.post {
                    if (isDestroyed) return@post
                    result.onSuccess { toast("已清理临时数据 ${MediaDownloadPresentation.humanBytes(it)}；保存任务保持独立") }
                        .onFailure { toast("临时缓存正在使用或暂不可清理") }
                }
            }
        })
        panel.addView(note("已保存媒体在下载列表单独删除。强行停止后系统不会继续任务；再次打开后可按原网络条件继续。HLS/DASH 点播保存完成后可在下载列表合并导出 MP4；使用已存视频和音轨，不转码、不含字幕。请保持 Media 打开直到导出完成。"))
        AlertDialog.Builder(this).setTitle("Media 设置").setView(panel).setPositiveButton("完成", null).show()
    }

    private fun dp(value: Int) = MediaNativeUi.dp(this, value)
    private fun label(value: String, size: Float = 15f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(palette.text); gravity = Gravity.CENTER_VERTICAL
    }
    private fun note(value: String) = label(value, 13f).apply {
        setTextColor(palette.secondary); setPadding(dp(4), dp(8), dp(4), dp(16))
    }
    private fun button(value: String, action: () -> Unit) = label(value, 14f).apply {
        setPadding(dp(13), dp(12), dp(13), dp(12)); minimumHeight = dp(48)
        background = MediaNativeUi.glassBackground(this@MediaMainActivity, palette, 15, false)
        isFocusable = true; setOnClickListener { action() }
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun textChanged(changed: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed(s?.toString().orEmpty()) }
        override fun afterTextChanged(s: Editable?) = Unit
    }
    @Deprecated("Retains only entry state and an in-flight result, never the old Activity")
    override fun onRetainNonConfigurationInstance(): Any = entry to libraryState

    override fun onDestroy() {
        if (::entry.isInitialized && entry.observer === entryObserver) entry.observer = null
        MediaDownloadSelectionUi.cancel(this)
        libraryPanel?.close(); libraryPanel = null
        generation++; main.removeCallbacksAndMessages(null); io.shutdownNow(); super.onDestroy()
    }
}
