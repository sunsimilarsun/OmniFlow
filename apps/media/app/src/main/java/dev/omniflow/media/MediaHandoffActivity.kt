package dev.omniflow.media

import android.app.Activity
import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import dev.omniflow.omniflow.MediaMainActivity
import dev.omniflow.omniflow.MediaOfflineDownloads
import dev.omniflow.omniflow.MediaPlayerActivity
import dev.omniflow.omniflow.MediaTransferException
import dev.omniflow.omniflow.MediaUiErrors
import dev.omniflow.omniflow.MediaPlaylistStore
import dev.omniflow.omniflow.MediaDownloadSelectionUi
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Only exported media entry. External JSON never becomes an arbitrary Intent or a service command. */
@OptIn(UnstableApi::class)
class MediaHandoffActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private val buttons = mutableListOf<Button>()
    private class OperationState {
        var host = WeakReference<MediaHandoffActivity>(null)
        var busy = false
        var notificationPending = false
        var submitted = false
        var selecting = false
        var recreatedPreparation = false
        var finished = false
        var message = "正在处理外部请求…"
        var receipt: MediaHandoffContract.Receipt? = null
        var pendingUi: ((MediaHandoffActivity) -> Unit)? = null
    }
    private var operation = OperationState()
    private var busy: Boolean
        get() = operation.busy
        set(value) { operation.busy = value }
    private var structured = false
    private var callerScope = "unattributed"
    private var request: MediaHandoffContract.Request? = null
    private var recoveredUnknown = false
    // Keep API 33 classes out of fields inspected on Android 24–32.
    private var backCallback: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MediaTrialHandoff.handle(this)) return
        @Suppress("DEPRECATION")
        val retained = lastNonConfigurationInstance as? OperationState
        operation = retained ?: OperationState()
        operation.host = WeakReference(this)
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { handleBackNavigation() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        // Android supplies callingPackage only for a real result relationship. Referrer,
        // action name, JSON fields and an alleged package extra confer no trust.
        callerScope = callingPackage?.take(256) ?: "unattributed"
        structured = savedInstanceState?.getBoolean("structured") ?: false
        val parsed = savedInstanceState?.getString("selectedRequest")?.let(MediaHandoffContract::parse) ?: parseIntent()
        request = parsed.request
        recoveredUnknown = retained == null && savedInstanceState?.getBoolean("busy") == true
        render(parsed)
        operation.receipt?.let { finishWith(it); return }
        if (busy) { buttons.forEach { it.isEnabled = false }; status.text = operation.message }
        val pending = operation.pendingUi
        operation.pendingUi = null
        pending?.invoke(this)
    }

    private fun parseIntent(): MediaHandoffContract.Parsed { return try {
        val incoming = intent ?: return MediaHandoffContract.Parsed(null, MediaHandoffContract.Reason.INVALID_REQUEST)
        if (incoming.action == MediaHandoffContract.ACTION) {
            structured = true
            MediaHandoffContract.parse(incoming.getStringExtra(MediaHandoffContract.EXTRA_REQUEST))
        } else {
            val raw = when (incoming.action) {
                Intent.ACTION_VIEW -> incoming.dataString
                Intent.ACTION_SEND -> {
                    @Suppress("DEPRECATION")
                    val stream = incoming.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
                    when (stream) {
                        null -> incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
                        is Uri -> stream.toString()
                        else -> null
                    }
                }
                else -> null
            }
            val generated = MediaHandoffContract.Request(
                UUID.randomUUID().toString(), MediaHandoffContract.Operation.PLAY,
                raw, mimeType = incoming.type?.takeIf { it != "text/plain" }
            )
            MediaHandoffContract.parse(generated.toJson())
        }
    } catch (_: Exception) { MediaHandoffContract.Parsed(null, MediaHandoffContract.Reason.INVALID_REQUEST) } }

    private fun render(parsed: MediaHandoffContract.Parsed) {
        buttons.clear()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24)); setBackgroundColor(Color.rgb(15, 24, 29))
        }
        root.addView(TextView(this).apply {
            text = "OmniFlow Media"; textSize = 26f; setTextColor(Color.WHITE)
        })
        status = TextView(this).apply { textSize = 16f; setTextColor(Color.rgb(208, 224, 232)); setPadding(0, dp(18), 0, dp(22)) }
        root.addView(status)
        if (parsed.request == null) {
            status.text = "${displayReason(parsed.reason)}\n支持直接 HTTP(S) 媒体链接及已授权的 content URI。"
            root.addView(button("关闭") { finishWith(MediaHandoffContract.Receipt(parsed.requestId, "rejected", reason = parsed.reason)) })
        } else {
            val accepted = parsed.request
            status.text = (if (recoveredUnknown) "上次请求结果尚未确认。请查看下载列表，或使用原请求核对；不会自动重复提交。\n" else "") +
                "来源：${accepted.sourceLabel()}\n请选择是否接受这个外部请求。" +
                if (accepted.isContent) "\n文件访问依赖 Android 授权；没有持久授权时，重启后需重新选择。" else ""
            if (structured || recoveredUnknown || accepted.isContent || accepted.operation == MediaHandoffContract.Operation.OPEN_LIBRARY) {
                root.addView(button(if (recoveredUnknown) "使用原请求核对" else label(accepted.operation)) { confirm(accepted) })
            } else {
                listOf(MediaHandoffContract.Operation.PLAY, MediaHandoffContract.Operation.DOWNLOAD,
                    MediaHandoffContract.Operation.PLAY_AND_SAVE).forEach { op ->
                    root.addView(button(label(op)) { confirm(accepted.copy(operation = op)) })
                }
            }
            root.addView(button("取消") {
                handleBackNavigation()
            })
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })
    }

    private fun label(op: MediaHandoffContract.Operation) = when (op) {
        MediaHandoffContract.Operation.PLAY -> "接受并播放（临时缓存）"
        MediaHandoffContract.Operation.DOWNLOAD -> "接受并下载（持久保存）"
        MediaHandoffContract.Operation.PLAY_AND_SAVE -> "接受并边下边播"
        MediaHandoffContract.Operation.OPEN_LIBRARY -> "打开媒体库"
    }

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; setTextColor(Color.WHITE); isAllCaps = false
        background = GradientDrawable().apply {
            setColor(Color.argb(90, 98, 138, 154)); cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.argb(80, 220, 240, 246))
        }
        layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) }
        setOnClickListener { action() }; buttons.add(this)
    }

    private fun confirm(selected: MediaHandoffContract.Request) {
        if (busy) return
        busy = true; request = selected; buttons.forEach { it.isEnabled = false }
        recoveredUnknown = false
        if (selected.operation.persistent && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            operation.notificationPending = true
            operation.message = "请确认通知权限；拒绝后仍可在下载列表查看任务。"
            status.text = operation.message
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
            return
        }
        beginConfirmed(selected)
    }

    private fun beginConfirmed(selected: MediaHandoffContract.Request) {
        operation.notificationPending = false
        operation.message = "正在检查授权并保存请求记录…"
        status.text = operation.message
        val app = applicationContext
        io.execute {
            val permissionError = if (selected.isContent) validateContent(selected) else null
            if (permissionError != null) {
                main.post { finishWith(rejected(selected, permissionError)) }; return@execute
            }
            val ledger = MediaReceiptStore.get(app)
            val claim = runCatching { ledger.begin(callerScope, selected) }
            main.post {
                if (operation.finished) {
                    (claim.getOrNull() as? MediaRequestLedger.Claim.New)?.let {
                        ledger.abandon(callerScope, selected.requestId, it)
                    }
                    return@post
                }
                withHost { host ->
                    if (claim.isFailure) { host.finishWith(host.rejected(selected, MediaHandoffContract.Reason.STORAGE_ERROR)); return@withHost }
                    when (val result = claim.getOrThrow()) {
                        MediaRequestLedger.Claim.Conflict -> host.finishWith(host.rejected(selected, MediaHandoffContract.Reason.IDEMPOTENCY_CONFLICT))
                        MediaRequestLedger.Claim.Busy -> host.finishWith(host.rejected(selected, MediaHandoffContract.Reason.REQUEST_IN_PROGRESS))
                        is MediaRequestLedger.Claim.Replay -> host.finishWith(result.receipt)
                        is MediaRequestLedger.Claim.New -> host.execute(selected, ledger, result)
                    }
                }
            }
        }
    }

    /** A JSON content URI is not a grant. Open only after the user confirms and Android verifies access. */
    private fun validateContent(selected: MediaHandoffContract.Request): String? {
        return try {
            val uri = Uri.parse(selected.uri)
            if (checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                return MediaHandoffContract.Reason.URI_PERMISSION_REQUIRED
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { } ?: return MediaHandoffContract.Reason.URI_PERMISSION_REQUIRED
            if (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            null
        } catch (_: Exception) { MediaHandoffContract.Reason.URI_PERMISSION_REQUIRED }
    }

    private fun execute(selected: MediaHandoffContract.Request, ledger: MediaRequestLedger, claim: MediaRequestLedger.Claim.New) {
        if (!selected.operation.persistent) {
            val launched = runCatching { launch(selected, false, false) }.isSuccess
            if (launched) commitReceipt(selected, ledger, claim, MediaHandoffContract.Receipt(selected.requestId, "accepted"), false)
            else { ledger.abandon(callerScope, selected.requestId, claim); finishWith(rejected(selected, MediaHandoffContract.Reason.PLAYBACK_UNAVAILABLE)) }
            return
        }
        operation.message = "正在准备保存任务与可用轨道…\n确认保存记录后将继续操作。"
        status.text = operation.message
        val app = applicationContext
        val handled = AtomicBoolean()
        operation.selecting = true
        val onPrepared: (Result<MediaOfflineDownloads.AddResult>) -> Unit = prepared@ { result ->
            if (!handled.compareAndSet(false, true)) return@prepared
            operation.selecting = false
            val outcome = result.getOrNull()
            if ((result.exceptionOrNull() as? MediaTransferException)?.reason == MediaHandoffContract.Reason.REFRESH_REQUIRED &&
                MediaOfflineDownloads.status(app, selected.uri!!, selected.headers) != null) {
                commitReceipt(selected, ledger, claim, MediaHandoffContract.Receipt(selected.requestId, "reused",
                    MediaOfflineDownloads.stableId(selected.uri, selected.headers), MediaHandoffContract.Reason.REFRESH_REQUIRED), true)
                return@prepared
            }
            if (outcome == null || outcome in setOf(MediaOfflineDownloads.AddResult.BUSY, MediaOfflineDownloads.AddResult.THROTTLED)) {
                ledger.abandon(callerScope, selected.requestId, claim)
                if ((result.exceptionOrNull() as? MediaTransferException)?.reason == "SELECTION_CANCELLED") {
                    if (operation.recreatedPreparation && !operation.submitted) {
                        operation.recreatedPreparation = false; busy = false
                        withHost { host -> host.render(MediaHandoffContract.Parsed(selected, null, selected.requestId)) }
                    } else finishWith(rejected(selected, MediaHandoffContract.Reason.USER_CANCELLED))
                    return@prepared
                }
                val reason = when (outcome) {
                    MediaOfflineDownloads.AddResult.BUSY -> MediaHandoffContract.Reason.BUSY
                    MediaOfflineDownloads.AddResult.THROTTLED -> MediaHandoffContract.Reason.THROTTLED
                    else -> safeFailureReason(result.exceptionOrNull())
                }
                main.post { finishWith(rejected(selected, reason)) }
                return@prepared
            }
            val reason = when (outcome) {
                MediaOfflineDownloads.AddResult.PAUSED -> MediaHandoffContract.Reason.TASK_PAUSED
                MediaOfflineDownloads.AddResult.FAILED -> MediaHandoffContract.Reason.TASK_FAILED
                else -> null
            }
            val receipt = MediaHandoffContract.Receipt(selected.requestId,
                if (outcome == MediaOfflineDownloads.AddResult.STARTED) "accepted" else "reused",
                MediaOfflineDownloads.stableId(selected.uri!!, selected.headers), reason)
            commitReceipt(selected, ledger, claim, receipt, true, outcome == MediaOfflineDownloads.AddResult.ALREADY_COMPLETE)
        }
        try {
            val item = checkNotNull(MediaPlaylistStore.item(selected.uri!!, selected.kind(), selected.title ?: selected.sourceLabel(), selected.headers))
            MediaDownloadSelectionUi.enqueue(this, item,
                requireConcurrent = selected.operation == MediaHandoffContract.Operation.PLAY_AND_SAVE,
                onSubmitted = { operation.submitted = true; operation.selecting = false }, callback = onPrepared)
        } catch (_: Exception) {
            // A synchronous engine failure does not prove that no durable work was queued.
            // Do not crash or return a false cancellation; retrying the same request reconciles it.
            onPrepared(Result.failure(MediaTransferException("PERSISTENCE_PENDING")))
        }
    }

    private fun commitReceipt(selected: MediaHandoffContract.Request, ledger: MediaRequestLedger,
                              claim: MediaRequestLedger.Claim.New, receipt: MediaHandoffContract.Receipt,
                              launchAfter: Boolean, complete: Boolean = false) {
        val scope = callerScope
        io.execute {
            val committed = runCatching { ledger.complete(scope, selected, claim, receipt) }.isSuccess
            if (!committed) ledger.abandon(scope, selected.requestId, claim)
            main.post {
                if (!committed) { finishWith(rejected(selected, MediaHandoffContract.Reason.RESULT_UNKNOWN)); return@post }
                if (operation.finished) return@post
                withHost { host ->
                    if (launchAfter) host.finishSavedRequest(receipt) { host.launchSavedRequest(selected, receipt, complete) }
                    else host.finishWith(receipt)
                }
            }
        }
    }

    internal fun launchSavedRequest(selected: MediaHandoffContract.Request, receipt: MediaHandoffContract.Receipt,
                                    complete: Boolean) {
        if (receipt.reason in setOf(MediaHandoffContract.Reason.REFRESH_REQUIRED, MediaHandoffContract.Reason.TASK_FAILED)) {
            android.widget.Toast.makeText(this, MediaUiErrors.describe(MediaTransferException("REFRESH_REQUIRED")),
                android.widget.Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MediaMainActivity::class.java).putExtra(MediaMainActivity.EXTRA_SECTION, "downloads"))
        } else launch(selected, true, complete)
    }

    /** Saving has already committed: a UI launch failure must not undo acceptance or invite a duplicate save. */
    internal fun finishSavedRequest(receipt: MediaHandoffContract.Receipt, launch: () -> Unit) {
        val failed = runCatching(launch).isFailure
        if (failed) android.widget.Toast.makeText(this,
            "任务已保存，但播放或任务页面未能打开；请到 Media 下载列表查看，无需重复提交。",
            android.widget.Toast.LENGTH_LONG).show()
        finishWith(if (failed && receipt.reason == null)
            receipt.copy(reason = MediaHandoffContract.Reason.PLAYBACK_UNAVAILABLE) else receipt)
    }

    private fun launch(selected: MediaHandoffContract.Request, saved: Boolean, complete: Boolean) {
        if (selected.operation == MediaHandoffContract.Operation.OPEN_LIBRARY || selected.operation == MediaHandoffContract.Operation.DOWNLOAD) {
            startActivity(Intent(this, MediaMainActivity::class.java).putExtra(MediaMainActivity.EXTRA_SECTION,
                if (selected.operation == MediaHandoffContract.Operation.DOWNLOAD) "downloads" else "library"))
        } else {
            val next = Intent(this, MediaPlayerActivity::class.java)
                .putExtra(MediaPlayerActivity.EXTRA_URL, selected.uri)
                .putExtra(MediaPlayerActivity.EXTRA_KIND, selected.kind())
                .putExtra(MediaPlayerActivity.EXTRA_TITLE, selected.title ?: selected.sourceLabel())
                .putExtra(MediaPlayerActivity.EXTRA_REFERER, selected.headers["Referer"].orEmpty())
                .putExtra(MediaPlayerActivity.EXTRA_USER_AGENT, selected.headers["User-Agent"].orEmpty())
                .putExtra(MediaPlayerActivity.EXTRA_USE_OFFLINE, saved)
                .putExtra(MediaPlayerActivity.EXTRA_CACHE_ONLY, complete)
            if (selected.isContent) {
                val uri = Uri.parse(selected.uri)
                next.data = uri; next.clipData = ClipData.newRawUri("media", uri)
                next.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(next)
        }
    }

    private fun safeFailureReason(error: Throwable?): String {
        // Only explicitly recognized fixed codes may leave the engine. Never show raw exceptions.
        val reason = (error as? MediaTransferException)?.reason ?: return MediaHandoffContract.Reason.PREPARE_FAILED
        if (reason in setOf("PERSISTENCE_PENDING", "PERSISTENCE_FAILED")) return MediaHandoffContract.Reason.RESULT_UNKNOWN
        val allowed = setOf(MediaHandoffContract.Reason.NOT_VOD, MediaHandoffContract.Reason.AUTH_REFRESH_REQUIRED,
            MediaHandoffContract.Reason.LOW_SPACE, "CONTENT_CHANGED", "RANGE_UNSUPPORTED", "RANGE_NOT_SATISFIABLE",
            "OFFLINE_INCOMPLETE", "DRM_UNSUPPORTED", "TRACKS_UNAVAILABLE", "PREPARE_TIMEOUT",
            "BACKGROUND_START_RESTRICTED", "STORAGE_ERROR", "HTTP_ERROR", "UNVERIFIABLE_RESUME",
            "INVALID_CONTENT_RANGE", "HTTP_ENCODING_UNSUPPORTED", "NETWORK_ERROR", "NETWORK_TIMEOUT", "WAITING_WIFI",
            "EMPTY_RESOURCE", MediaHandoffContract.Reason.UNSUPPORTED_URI) +
            setOf("REFRESH_REQUIRED", "ENCRYPTION_UNSUPPORTED", "AES128_MANIFEST_INVALID",
                "AES128_LAYOUT_UNSUPPORTED", "AES128_KEY_INVALID", "AES128_LIMIT_EXCEEDED")
        return reason.takeIf { it in allowed } ?: MediaHandoffContract.Reason.PREPARE_FAILED
    }
    private fun rejected(request: MediaHandoffContract.Request, reason: String) =
        MediaHandoffContract.Receipt(request.requestId, "rejected", reason = reason)
    private fun finishWith(receipt: MediaHandoffContract.Receipt) {
        operation.receipt = receipt
        withHost { it.finishReceipt(receipt) }
    }
    private fun withHost(action: (MediaHandoffActivity) -> Unit) {
        if (operation.finished) return
        val host = operation.host.get()
        if (host == null || host.isDestroyed || host.isFinishing) operation.pendingUi = action
        else action(host)
    }
    private fun finishReceipt(receipt: MediaHandoffContract.Receipt) {
        if (isFinishing || isDestroyed) return
        operation.finished = true
        val encoded = receipt.toJson()
        setResult(if (receipt.status == "rejected") RESULT_CANCELED else RESULT_OK,
            Intent().putExtra(MediaHandoffContract.EXTRA_REQUEST, encoded)
                .putExtra(MediaHandoffContract.EXTRA_RECEIPT, encoded))
        if (receipt.status == "rejected") android.widget.Toast.makeText(this, displayReason(receipt.reason), android.widget.Toast.LENGTH_LONG).show()
        finish()
    }
    private fun displayReason(reason: String?): String = when (reason) {
        MediaHandoffContract.Reason.INVALID_REQUEST, MediaHandoffContract.Reason.REQUEST_TOO_LARGE -> "媒体请求格式无效或过大，未执行操作"
        MediaHandoffContract.Reason.UNSUPPORTED_VERSION -> "请更新发送方与 Media，以使用双方支持的交接版本"
        MediaHandoffContract.Reason.UNSUPPORTED_URI -> "不支持这个媒体地址，请提供直接 HTTP(S) 链接或重新选择本地文件"
        MediaHandoffContract.Reason.UNSUPPORTED_OPERATION -> "当前尚不支持这个操作；本地文件可直接播放"
        MediaHandoffContract.Reason.CONTEXT_UNSUPPORTED -> "这个链接需要尚不支持的访问上下文；可以回到原网页播放"
        MediaHandoffContract.Reason.URI_PERMISSION_REQUIRED -> "文件访问权限不可用，请通过系统文件选择器重新授权"
        MediaHandoffContract.Reason.IDEMPOTENCY_CONFLICT -> "同一个请求编号对应不同内容，请由发送方重新发起这次操作"
        MediaHandoffContract.Reason.REQUEST_IN_PROGRESS -> "这个请求仍在处理中，请稍后到 Media 查看"
        MediaHandoffContract.Reason.RESULT_UNKNOWN -> "任务可能已接受，但结果尚未确认；请先查看下载列表，避免重复提交"
        MediaHandoffContract.Reason.USER_CANCELLED -> "已取消媒体操作"
        MediaHandoffContract.Reason.PLAYBACK_UNAVAILABLE -> "暂时无法打开播放器，请从 Media 主页重试"
        "EMPTY_RESOURCE" -> "源站返回了空媒体内容，本次未创建保存任务"
        else -> MediaUiErrors.describe(MediaTransferException(reason.orEmpty()))
    }
    // API 24–32 compatibility only; modern gestures use the registered callback.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Compatibility callback for Android 12L and earlier")
    override fun onBackPressed() = handleBackNavigation()
    private fun handleBackNavigation() {
        if (busy || recoveredUnknown) {
            // Do not call it cancelled after durable enqueue may have occurred.
            finishWith(MediaHandoffContract.Receipt(request?.requestId.orEmpty(), "rejected", reason = MediaHandoffContract.Reason.RESULT_UNKNOWN))
        } else finishWith(MediaHandoffContract.Receipt(request?.requestId.orEmpty(), "rejected", reason = MediaHandoffContract.Reason.USER_CANCELLED))
    }
    override fun onDestroy() {
        operation.recreatedPreparation = isChangingConfigurations && operation.selecting && !operation.submitted
        if (operation.host.get() === this) operation.host.clear()
        MediaDownloadSelectionUi.cancel(this)
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it as android.window.OnBackInvokedCallback)
        }
        backCallback = null
        super.onDestroy()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFICATIONS || !operation.notificationPending || operation.finished) return
        val selected = request ?: return
        operation.notificationPending = false
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED)
            android.widget.Toast.makeText(this, "通知权限未开启；请在下载列表查看任务，后台执行仍受系统限制", android.widget.Toast.LENGTH_LONG).show()
        beginConfirmed(selected)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        request?.let { outState.putString("selectedRequest", it.toJson()) }
        outState.putBoolean("structured", structured)
        outState.putBoolean("busy", busy || recoveredUnknown)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Retains only the in-process handoff state across configuration changes")
    override fun onRetainNonConfigurationInstance(): Any = operation
    companion object {
        private const val NOTIFICATIONS = 6301
        private val io = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "media-handoff-receipts").apply { isDaemon = true } }
    }
}
