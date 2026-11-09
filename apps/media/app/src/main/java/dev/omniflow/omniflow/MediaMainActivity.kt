package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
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
import java.util.concurrent.Future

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
    private var libraryTab = "recent"
    private var kindOverride: String? = null
    private var generation = 0
    private var pendingDownload: Pair<MediaPlaylistStore.Item, Boolean>? = null
    private var submitting = false
    private var resumed = false
    private data class PlayerLaunch(val item: MediaPlaylistStore.Item, val offline: Boolean, val strict: Boolean)
    private var pendingPlayerLaunch: PlayerLaunch? = null
    private var pendingDownloadNavigation = false
    private var documentRead: Future<*>? = null
    private var documentCancellation: CancellationSignal? = null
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
        libraryTab = savedInstanceState?.getString("libraryTab") ?: "recent"
        kindOverride = savedInstanceState?.getString("kindOverride")?.takeIf { it in setOf("HLS", "DASH", "AUDIO", "VIDEO") }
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
        // Consume the pending destination before dispatching. A later return to
        // Main must not launch a second, superseded completion from the background.
        val pendingPlayer = pendingPlayerLaunch
        val pendingDownloads = pendingDownloadNavigation
        pendingPlayerLaunch = null
        pendingDownloadNavigation = false
        pendingPlayer?.let { pending ->
            launchPlayer(pending.item, pending.offline, pending.strict)
            return
        }
        if (pendingDownloads) {
            openDownloads()
            return
        }
        if (::content.isInitialized && section == "library") showLibrary(libraryTab)
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", section)
        outState.putString("libraryTab", libraryTab)
        outState.putString("kindOverride", kindOverride)
        super.onSaveInstanceState(outState)
    }

    private fun showSection(next: String) {
        generation++
        section = if (next in setOf("player", "downloads", "library")) next else "player"
        content.removeAllViews()
        when (section) {
            "library" -> showLibrary(libraryTab)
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
        content.addView(note("粘贴媒体直链，或从系统文件选择器打开视频和音频。"))
        val input = EditText(this).apply {
            hint = "HTTP(S) MP4 / HLS / DASH / 音频 URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(palette.text); setHintTextColor(palette.muted)
            setSingleLine(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = MediaNativeUi.glassBackground(this@MediaMainActivity, palette, 18, false)
        }
        content.addView(input, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(12) })
        val kindLabels = arrayOf("自动（按链接扩展名）", "HLS 点播 / 直播", "DASH", "音频", "渐进式视频")
        val kindValues = listOf(null, "HLS", "DASH", "AUDIO", "VIDEO")
        val formatButton = label("格式：${kindLabels[kindValues.indexOf(kindOverride).coerceAtLeast(0)]}", 13f).apply {
            setPadding(dp(10), dp(10), dp(10), dp(14)); isFocusable = true
        }
        formatButton.setOnClickListener {
            AlertDialog.Builder(this).setTitle("媒体传输类型")
                .setSingleChoiceItems(kindLabels, kindValues.indexOf(kindOverride).coerceAtLeast(0)) { dialog, index ->
                    kindOverride = kindValues[index]; formatButton.text = "格式：${kindLabels[index]}"; dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        content.addView(formatButton)
        content.addView(note("链接没有扩展名时可指定 HLS / DASH；容器与内部编码仍由引擎和设备支持情况决定。直播可播放，未实现直播录制。"))
        fun chosen(): MediaPlaylistStore.Item? {
            val safe = MediaSourcePolicy.safeHttpUrl(input.text.toString().trim())
            if (safe == null) { toast("请输入有效的 HTTP/HTTPS 媒体 URL"); return null }
            return MediaPlaylistStore.item(safe, kindOverride ?: MediaSourcePolicy.detectKind(safe) ?: "VIDEO",
                Uri.parse(safe).host.orEmpty(), emptyMap())
        }
        content.addView(button("仅播放") { chosen()?.let { launchPlayer(it) } })
        content.addView(note("允许临时缓存，不承诺保留完整媒体。"))
        content.addView(button("仅下载") { chosen()?.let { requestDownload(it, false) } })
        content.addView(note("建立持久保存任务，不自动播放。"))
        content.addView(button("边下边播") { chosen()?.let { requestDownload(it, true) } })
        content.addView(note("保存记录确认后开始播放，播放按需读取同一缓存；最终完整内容进入已保存。"))
        content.addView(button("打开本地视频 / 音频") { openDocument() })
        MediaPlaybackRuntime.currentItem()?.let { item ->
            content.addView(button("继续当前会话 · ${item.displayTitle()}") {
                startActivity(Intent(this, MediaPlayerActivity::class.java)
                    .putExtra(MediaPlayerActivity.EXTRA_RESUME_SESSION, true))
            })
        }
    }

    private fun requestDownload(item: MediaPlaylistStore.Item, play: Boolean) {
        if (submitting || pendingDownload != null) return
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = item to play
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
        } else save(item, play)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFICATIONS) return
        val pending = pendingDownload ?: return
        pendingDownload = null
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED)
            toast("通知栏权限未开启；任务仍受系统前台服务限制，可在下载列表查看")
        save(pending.first, pending.second)
    }

    private fun save(item: MediaPlaylistStore.Item, play: Boolean) {
        if (submitting) return
        submitting = true
        toast("正在准备媒体并持久保存任务…")
        MediaOfflineDownloads.enqueuePrepared(this, item.url, item.kind, item.headers(), requireConcurrent = play) { outcome ->
            submitting = false
            if (isDestroyed || isFinishing) return@enqueuePrepared
            outcome.onSuccess { result ->
                when (result) {
                    MediaOfflineDownloads.AddResult.STARTED,
                    MediaOfflineDownloads.AddResult.ALREADY_DOWNLOADING,
                    MediaOfflineDownloads.AddResult.ALREADY_COMPLETE -> {
                        toast(if (result == MediaOfflineDownloads.AddResult.STARTED) "保存任务已写入" else "已复用原任务或已保存媒体")
                        if (play) launchPlayer(item, offline = true,
                            strict = result == MediaOfflineDownloads.AddResult.ALREADY_COMPLETE)
                        else openDownloads()
                    }
                    MediaOfflineDownloads.AddResult.PAUSED -> toast("原任务已暂停，请在下载列表明确继续")
                    MediaOfflineDownloads.AddResult.FAILED -> toast("原任务失败，请在下载列表检查原因并重试")
                    MediaOfflineDownloads.AddResult.BUSY -> toast("资源正在删除或更新，稍后重试")
                    MediaOfflineDownloads.AddResult.THROTTLED -> toast("已有保存请求处理中，稍后重试")
                }
            }.onFailure { toast(MediaUiErrors.describe(it)) }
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
        val flags = data.flags
        documentRead?.cancel(true)
        documentCancellation?.cancel()
        val cancellation = CancellationSignal().also { documentCancellation = it }
        val app = applicationContext
        documentRead = io.submit {
            val result = runCatching {
                val item = MediaLocalDocumentReader.read(app, uri, flags, cancellation)
                // Opening a document is not a seek to zero. Persist metadata on
                // this worker while preserving an existing playback position.
                runCatching { MediaPlaybackHistoryStore.rememberOpenedDocument(app, item) }
                cancellation.throwIfCanceled()
                item
            }
            if (cancellation.isCanceled) return@submit
            main.post {
                if (isDestroyed || isFinishing || documentCancellation !== cancellation) return@post
                documentRead = null
                documentCancellation = null
                result.onSuccess { item ->
                    launchPlayer(item)
                }.onFailure { toast("文件没有可用读取权限或已被移走，请重新选择") }
            }
        }
    }

    private fun launchPlayer(item: MediaPlaylistStore.Item, offline: Boolean = false, strict: Boolean = false) {
        pendingDownloadNavigation = false
        if (!resumed) {
            pendingPlayerLaunch = PlayerLaunch(item, offline, strict)
            return
        }
        pendingPlayerLaunch = null
        startActivity(Intent(this, MediaPlayerActivity::class.java).apply {
            putExtra(MediaPlayerActivity.EXTRA_URL, item.url)
            putExtra(MediaPlayerActivity.EXTRA_KIND, item.kind)
            putExtra(MediaPlayerActivity.EXTRA_TITLE, item.displayTitle())
            putExtra(MediaPlayerActivity.EXTRA_REFERER, item.referer)
            putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, item.userAgent)
            putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, offline)
            putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, strict)
            if (item.isLocal()) { data = Uri.parse(item.url); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        })
    }

    private fun openDownloads() {
        pendingPlayerLaunch = null
        if (!resumed) { pendingDownloadNavigation = true; return }
        pendingDownloadNavigation = false
        startActivity(Intent(this, MediaDownloadsActivity::class.java))
    }

    private fun showLibrary(tab: String) {
        generation++
        libraryTab = if (tab in setOf("recent", "active", "saved", "local")) tab else "recent"
        content.removeAllViews()
        content.addView(label("媒体库", 24f))
        val categories = LinearLayout(this)
        listOf("最近" to "recent", "下载中" to "active", "已保存" to "saved", "本地文件" to "local").forEach { (name, key) ->
            categories.addView(button(if (key == libraryTab) "· $name" else name) { showLibrary(key) },
                LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        }
        content.addView(categories)
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(rows)
        rows.addView(note("正在读取记录…"))
        val ticket = generation
        if (libraryTab in setOf("recent", "local")) {
            val localOnly = libraryTab == "local"
            io.execute {
                val entries = MediaPlaybackHistoryStore.recent(applicationContext).filter { !localOnly || it.item.isLocal() }
                main.post {
                    if (isDestroyed || isFinishing || ticket != generation) return@post
                    rows.removeAllViews()
                    if (entries.isEmpty()) rows.addView(note(if (localOnly) "尚未选择本地文件。" else "暂无播放记录。"))
                    if (localOnly) rows.addView(button("选择本地媒体") { openDocument() })
                    entries.forEach { entry ->
                        rows.addView(button(entry.item.displayTitle()) { launchPlayer(entry.item) })
                        rows.addView(note("${entry.item.originLabel()} · 上次 ${PlaybackMath.time(entry.positionMs)}" +
                            if (entry.item.isLocal() && !entry.persistedGrant) " · 临时权限，重新打开可能需要再次选择" else ""))
                        rows.addView(button("移除这条记录") {
                            MediaPlaybackHistoryStore.forget(this, entry.item.id) {
                                if (!isDestroyed && !isFinishing && section == "library" && ticket == generation)
                                    showLibrary(libraryTab)
                            }
                        })
                    }
                }
            }
        } else {
            val savedOnly = libraryTab == "saved"
            MediaOfflineDownloads.initialize(this) { initialized ->
                if (isDestroyed || isFinishing || ticket != generation) return@initialize
                if (initialized.isFailure) { rows.removeAllViews(); rows.addView(note("保存缓存暂不可用")); return@initialize }
                val source = runCatching { MediaOfflineDownloads.listSource(this) }.getOrElse {
                    rows.removeAllViews(); rows.addView(note("保存记录暂不可读")); return@initialize
                }
                io.execute {
                    val result = runCatching {
                        MediaOfflineDownloads.scanList(source).filter { (it.state == Download.STATE_COMPLETED) == savedOnly }
                            .map { it to MediaOfflineDownloads.requestHeaders(applicationContext, it.request.id) }
                    }
                    main.post {
                        if (isDestroyed || isFinishing || ticket != generation) return@post
                        rows.removeAllViews()
                        result.onSuccess { entries ->
                            if (entries.isEmpty()) rows.addView(note(if (savedOnly) "暂无已保存媒体。" else "暂无未完成下载。"))
                            entries.forEach { (task, headers) ->
                                val url = task.request.uri.toString()
                                val item = MediaPlaylistStore.item(url, task.request.data.toString(Charsets.UTF_8)
                                    .ifBlank { MediaSourcePolicy.detectKind(url) ?: "VIDEO" }, Uri.parse(url).host.orEmpty(), headers)
                                    ?: return@forEach
                                rows.addView(button(item.displayTitle()) { launchPlayer(item, offline = true, strict = savedOnly) })
                                rows.addView(note(MediaDownloadPresentation.stateLabel(task.state) + " · " +
                                    MediaDownloadPresentation.humanBytes(task.bytesDownloaded)))
                            }
                            rows.addView(button("管理下载与导出") { startActivity(Intent(this, MediaDownloadsActivity::class.java)) })
                        }.onFailure { rows.addView(note("无法读取保存记录，请稍后重试")) }
                    }
                }
            }
        }
    }

    private fun showSettings() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8))
            setBackgroundColor(palette.panel)
        }
        val wifi = Switch(this).apply {
            text = "持久下载仅使用非计费 Wi-Fi"
            setTextColor(palette.text)
            isEnabled = false
        }
        panel.addView(wifi)
        val app = applicationContext
        io.execute {
            val stored = runCatching { MediaOfflineDownloads.wifiOnly(app) }
            main.post {
                if (isDestroyed || isFinishing) return@post
                stored.onSuccess { enabled ->
                    wifi.isChecked = enabled
                    wifi.isEnabled = true
                    wifi.setOnCheckedChangeListener { _, selected ->
                        wifi.isEnabled = false
                        MediaOfflineDownloads.setWifiOnlyAsync(app, selected) { result ->
                            if (isDestroyed || isFinishing) return@setWifiOnlyAsync
                            wifi.isEnabled = true
                            result.onFailure { toast("网络条件未能保存，请重试") }
                        }
                    }
                }.onFailure { toast("网络设置暂不可读，请稍后重试") }
            }
        }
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
        panel.addView(note("已保存媒体在下载列表单独删除。强行停止后系统不会继续任务；再次打开后可按原网络条件继续。HLS/DASH 已保存代表 App 内离线播放，未实现合并成 MP4 导出。"))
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
    override fun onDestroy() {
        resumed = false
        generation++
        documentRead?.cancel(true)
        documentCancellation?.cancel()
        documentRead = null
        documentCancellation = null
        pendingPlayerLaunch = null
        pendingDownloadNavigation = false
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }
}

/** Worker-only SAF access; optional provider metadata cannot veto a readable file. */
internal object MediaLocalDocumentReader {
    fun read(context: Context, uri: Uri, grantFlags: Int, cancellation: CancellationSignal): MediaPlaylistStore.Item {
        require(MediaLocalSourcePolicy.contentUri(uri.toString()) != null)
        val resolver = context.applicationContext.contentResolver
        cancellation.throwIfCanceled()
        if (grantFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0 &&
            grantFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) {
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        resolver.openAssetFileDescriptor(uri, "r", cancellation)?.use { } ?: error("UNREADABLE")
        cancellation.throwIfCanceled()
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancellation)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column)?.take(160) else null
            }
        }.getOrNull().orEmpty().ifBlank { "本地媒体" }
        cancellation.throwIfCanceled()
        val mime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
        cancellation.throwIfCanceled()
        return MediaPlaylistStore.item(uri.toString(), if (mime.startsWith("audio/")) "AUDIO" else "VIDEO", name, emptyMap())
            ?: error("INVALID_URI")
    }
}
