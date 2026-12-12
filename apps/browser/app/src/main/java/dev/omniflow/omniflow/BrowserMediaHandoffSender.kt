package dev.omniflow.omniflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle

/** User-initiated handoffs. V1 saving stays credential-free; V2 trial context is sent only to same-signed Media. */
object BrowserMediaHandoffSender {
    const val IDENTITY_AES128_CAPABILITY = "dev.omniflow.media.capability.IDENTITY_AES128_HLS_VOD"
    const val EXTENDED_AES128_CAPABILITY = "dev.omniflow.media.capability.EXTENDED_AES128_HLS_VOD"
    const val PLAY_CACHE_EXPORT_CAPABILITY = "dev.omniflow.media.capability.PLAY_CACHE_EXPORT"
    const val PAGE_RESOURCE_QUEUE_CAPABILITY = "dev.omniflow.media.capability.PAGE_RESOURCE_QUEUE"
    enum class LaunchStatus { STARTED, NOT_INSTALLED, INCOMPATIBLE, NOT_VERIFIED, INVALID_REQUEST, BLOCKED, BUSY }
    data class LaunchResult(val status: LaunchStatus, val requestId: String?, val message: String)
    enum class ReceiptStatus { ACCEPTED, REUSED, REJECTED, UNKNOWN_RESULT }
    data class ReceiptResult(val status: ReceiptStatus, val taskId: String?, val message: String,
        val needsTaskAttention: Boolean = false)
    enum class ExternalResult { STARTED_CHOOSER, NO_HANDLER, NOT_CONFIRMED, NOT_VERIFIED, INVALID_URL, BLOCKED }

    /** No preflight media fetch: the explicit, same-signed receiver owns bounded trial playback. */
    @Suppress("DEPRECATION")
    fun launchTrial(activity: Activity, request: BrowserTrialPlaybackContract.Request, requestCode: Int): LaunchResult {
        if (activity.isFinishing || activity.isDestroyed)
            return LaunchResult(LaunchStatus.BLOCKED, null, "当前页面已关闭，请重新选择媒体")
        var encoded = try { BrowserTrialPlaybackContract.encode(request) } catch (_: IllegalArgumentException) {
            return LaunchResult(LaunchStatus.INVALID_REQUEST, null, "试播请求或上下文超出支持范围，请减少候选或留在网页播放")
        }
        val pm = activity.packageManager
        val target = BrowserMediaHandoffContract.TARGET_PACKAGE
        try {
            if (!pm.getApplicationInfo(target, 0).enabled)
                return LaunchResult(LaunchStatus.BLOCKED, null, "OmniFlow Media 已停用，请先在系统中启用")
            if (pm.checkSignatures(activity.packageName, target) != PackageManager.SIGNATURE_MATCH)
                return LaunchResult(LaunchStatus.BLOCKED, null, "Media 与 Browser 签名不一致，未发送网页播放上下文；请安装配套版本")
        } catch (_: PackageManager.NameNotFoundException) {
            return LaunchResult(LaunchStatus.NOT_INSTALLED, null, "请安装配套新版 OmniFlow Media，以使用直接试播和自动切换候选")
        } catch (_: RuntimeException) {
            return LaunchResult(LaunchStatus.BLOCKED, null, "无法确认 Media 身份，未发送网页播放上下文")
        }
        val intent = Intent(BrowserMediaHandoffContract.ACTION).setPackage(target).addCategory(Intent.CATEGORY_DEFAULT)
        val entries = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_META_DATA).mapNotNull { it.activityInfo }
                .filter { it.packageName == target && it.exported && it.enabled && it.applicationInfo.enabled }
                .distinctBy { it.name }
        } catch (_: RuntimeException) {
            return LaunchResult(LaunchStatus.BLOCKED, null, "无法读取 Media 接收入口，请稍后重试")
        }
        if (entries.size != 1)
            return LaunchResult(LaunchStatus.INCOMPATIBLE, null, "Media 未提供唯一兼容入口，请安装配套新版 Media")
        val autoCache = entries.single().metaData?.get(PLAY_CACHE_EXPORT_CAPABILITY) == 1
        val pageQueue = entries.single().metaData?.get(PAGE_RESOURCE_QUEUE_CAPABILITY) == 1
        val directoryOmitted = request.version == BrowserTrialPlaybackContract.PAGE_VERSION && !pageQueue
        if (directoryOmitted) encoded = try {
            BrowserTrialPlaybackContract.encode(BrowserTrialPlaybackContract.withoutPageResources(request))
        } catch (_: IllegalArgumentException) {
            return LaunchResult(LaunchStatus.INVALID_REQUEST, null, "当前资源超出旧版 Media 交接范围，请升级配套 Media")
        }
        if (request.operation == "save" && !autoCache)
            return LaunchResult(LaunchStatus.INCOMPATIBLE, null, "自动缓存并保存为视频文件需要配套 Media 0.5.0 或更新版，请先升级 Media")
        intent.component = ComponentName(entries.single().packageName, entries.single().name)
        intent.putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST, encoded)
        return try {
            activity.startActivityForResult(intent, requestCode)
            LaunchResult(LaunchStatus.STARTED, request.requestId, (when {
                request.operation == "save" -> "已交给 Media 安排保存，缓存完成后自动生成文件"
                autoCache -> "已打开 Media，播放时自动缓存完整视频"
                else -> "已打开 Media 播放；升级配套 Media 后可自动完整缓存和保存"
            }) + if (directoryOmitted) "；当前 Media 仅接收所选资源，升级后可查看本页资源列表" else "")
        } catch (_: ActivityNotFoundException) {
            LaunchResult(LaunchStatus.NOT_INSTALLED, null, "Media 已卸载或接收入口发生变化")
        } catch (_: RuntimeException) {
            LaunchResult(LaunchStatus.BLOCKED, null, "无法启动 Media 试播，请稍后重试")
        }
    }

    fun receiveTrial(resultCode: Int, data: Intent?, expectedRequestId: String, operation: String = "play"): ReceiptResult {
        val raw = try { data?.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST) } catch (_: RuntimeException) { null }
        val receipt = try {
            raw?.let { BrowserMediaHandoffContract.decodeReceipt(it, expectedRequestId) }
        } catch (_: IllegalArgumentException) { null }
        if (receipt == null) return ReceiptResult(ReceiptStatus.UNKNOWN_RESULT, null,
            if (operation == "save") "未确认保存请求是否交接，请先在 Media 查看保存状态" else "未收到 Media 播放回执，请先查看播放器状态")
        val state = BrowserMediaHandoffContract.receiptState(receipt, resultCode == Activity.RESULT_OK)
        val message = when (state) {
            BrowserMediaHandoffContract.ReceiptState.ACCEPTED -> if (operation == "save")
                "保存请求已交给 Media；缓存与文件保存进度请在 Media 查看" else "Media 已接收播放请求；实际播放结果以播放器为准"
            BrowserMediaHandoffContract.ReceiptState.REUSED -> if (operation == "save")
                "Media 已接收重复保存请求，请查看原任务状态" else "Media 已复用本次播放，请查看播放器状态"
            BrowserMediaHandoffContract.ReceiptState.UNKNOWN_RESULT -> if (operation == "save")
                "保存请求交接状态尚未确认，请先在 Media 查看" else "Media 播放状态尚未确认，请先查看播放器"
            BrowserMediaHandoffContract.ReceiptState.REJECTED -> when (receipt.reason) {
                "unsupported_version", "unsupported_operation" -> "当前 Media 不支持 V2 直接试播，请安装配套新版 Media"
                "context_unsupported", "needs_login_context" -> "Media 无法接收本次播放上下文，请返回网页播放"
                "protected_content", "drm_unsupported" -> "此资源需要当前试播播放器未支持的保护授权，请返回网页播放"
                else -> BrowserMediaHandoffContract.rejectionMessage(receipt.reason)
            }
        }
        return ReceiptResult(ReceiptStatus.valueOf(state.name),
            receipt.taskId.takeIf { state in setOf(BrowserMediaHandoffContract.ReceiptState.ACCEPTED,
                BrowserMediaHandoffContract.ReceiptState.REUSED) }, message)
    }

    @Suppress("DEPRECATION")
    fun launch(activity: Activity, request: BrowserMediaHandoffContract.Request, requestCode: Int,
               verified: Boolean, requiresIdentityAes128: Boolean = false): LaunchResult {
        if (activity.isFinishing || activity.isDestroyed)
            return LaunchResult(LaunchStatus.BLOCKED, null, "当前页面已关闭，请重新选择媒体")
        if (request.operation != "open_library" && !verified)
            return LaunchResult(LaunchStatus.NOT_VERIFIED, null, "请先验证资源；仅网页内可播或受保护内容不能交给独立播放器")
        val encoded = try { BrowserMediaHandoffContract.encode(request) } catch (_: IllegalArgumentException) {
            return LaunchResult(LaunchStatus.INVALID_REQUEST, null, "媒体请求格式无效，未启动任务")
        }
        val pm = activity.packageManager
        try {
            val application = pm.getApplicationInfo(BrowserMediaHandoffContract.TARGET_PACKAGE, 0)
            if (!application.enabled)
                return LaunchResult(LaunchStatus.BLOCKED, null, "OmniFlow Media 已停用，请先在系统中启用")
        } catch (_: PackageManager.NameNotFoundException) {
            return LaunchResult(LaunchStatus.NOT_INSTALLED, null, "尚未安装 OmniFlow Media，可选择外部播放器或复制播放链接")
        } catch (_: SecurityException) {
            return LaunchResult(LaunchStatus.BLOCKED, null, "系统不允许查询 Media 入口")
        }
        val intent = Intent(BrowserMediaHandoffContract.ACTION)
            .setPackage(BrowserMediaHandoffContract.TARGET_PACKAGE)
            .addCategory(Intent.CATEGORY_DEFAULT)
        val entries = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_META_DATA)
                .mapNotNull { it.activityInfo }
                .filter { it.packageName == BrowserMediaHandoffContract.TARGET_PACKAGE &&
                    it.exported && it.enabled && it.applicationInfo.enabled }
                .distinctBy { it.name }
        } catch (_: RuntimeException) {
            return LaunchResult(LaunchStatus.BLOCKED, null, "无法读取 Media 接收入口，请稍后重试")
        }
        if (entries.size != 1)
            return LaunchResult(LaunchStatus.INCOMPATIBLE, null,
                if (entries.isEmpty()) "当前 Media 未提供兼容的独立 V1 接收入口，请更新 Media"
                else "Media 存在多个接收入口，无法安全确定目标，请更新 Media")
        if (requiresIdentityAes128) {
            val supported = try {
                request.operation in setOf("download", "play_and_save") &&
                    pm.checkSignatures(activity.packageName, BrowserMediaHandoffContract.TARGET_PACKAGE) == PackageManager.SIGNATURE_MATCH &&
                    entries.single().metaData?.get(IDENTITY_AES128_CAPABILITY) == 1 &&
                    entries.single().metaData?.get(EXTENDED_AES128_CAPABILITY) == 1
            } catch (_: RuntimeException) { false }
            if (!supported) return LaunchResult(LaunchStatus.INCOMPATIBLE, null,
                "标准 AES-128 保存需要同签名的配套 Media 0.4.4 或更新版；当前版本未声明此能力，本次未发送保存请求")
        }
        intent.component = ComponentName(entries.single().packageName, entries.single().name)
        intent.putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST, encoded)
        return try {
            activity.startActivityForResult(intent, requestCode)
            LaunchResult(LaunchStatus.STARTED, request.requestId, "已打开 Media 接收入口；等待任务回执")
        } catch (_: ActivityNotFoundException) {
            LaunchResult(LaunchStatus.NOT_INSTALLED, null, "Media 已卸载或接收入口发生变化")
        } catch (_: SecurityException) {
            LaunchResult(LaunchStatus.BLOCKED, null, "系统或 Media 拒绝接收请求，未确认任务已创建")
        } catch (_: RuntimeException) {
            LaunchResult(LaunchStatus.BLOCKED, null, "无法发送媒体请求，未确认任务已创建")
        }
    }

    /** Match the saved request ID; launch success or an empty Activity result is never acceptance. */
    fun receive(resultCode: Int, data: Intent?, expectedRequestId: String): ReceiptResult {
        val raw = try { data?.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST) }
            catch (_: RuntimeException) { null }
        if (raw == null) return unknown()
        val receipt = try { BrowserMediaHandoffContract.decodeReceipt(raw, expectedRequestId) }
            catch (_: IllegalArgumentException) { return unknown() }
        val state = BrowserMediaHandoffContract.receiptState(receipt, resultCode == Activity.RESULT_OK)
        return ReceiptResult(ReceiptStatus.valueOf(state.name),
            receipt.taskId.takeIf { state in setOf(BrowserMediaHandoffContract.ReceiptState.ACCEPTED,
                BrowserMediaHandoffContract.ReceiptState.REUSED) },
            BrowserMediaHandoffContract.receiptMessage(receipt, state),
            needsTaskAttention = receipt.reason == "playback_unavailable" &&
                state in setOf(BrowserMediaHandoffContract.ReceiptState.ACCEPTED, BrowserMediaHandoffContract.ReceiptState.REUSED))
    }

    private fun unknown() = ReceiptResult(ReceiptStatus.UNKNOWN_RESULT, null,
        "未收到可验证的 Media 回执，任务状态未知；请先查看 Media，不要重复提交")

    fun rejectionMessage(reason: String?): String = BrowserMediaHandoffContract.rejectionMessage(reason)

    /** Explicit user selection only; playback eligibility is independent of download verification. */
    @Suppress("DEPRECATION")
    fun launchExternalPlayer(activity: Activity, request: BrowserMediaHandoffContract.Request,
                             playbackAllowed: Boolean, userConfirmed: Boolean): ExternalResult {
        if (!userConfirmed) return ExternalResult.NOT_CONFIRMED
        if (!playbackAllowed) return ExternalResult.NOT_VERIFIED
        val url = request.uri ?: return ExternalResult.INVALID_URL
        if (!BrowserMediaHandoffContract.validHttpUri(url)) return ExternalResult.INVALID_URL
        val mime = request.mimeType ?: "video/*"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(url), mime)
            .addCategory(Intent.CATEGORY_DEFAULT)
        fun handlers(intent: Intent): List<ComponentName> = activity.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo }
            .filter { it.enabled && it.exported && it.applicationInfo.enabled &&
                it.packageName != activity.packageName && it.packageName != BrowserMediaHandoffContract.TARGET_PACKAGE }
            .map { ComponentName(it.packageName, it.name) }.distinct()
        return try {
            var targets = handlers(view)
            if (targets.isEmpty() && mime in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml")) {
                view.setDataAndType(Uri.parse(url), "video/*")
                targets = handlers(view)
            }
            if (targets.isEmpty()) return ExternalResult.NO_HANDLER
            val explicit = targets.map { Intent(view).setComponent(it) }
            val chooser = Intent.createChooser(explicit.first(), "选择播放器（格式与认证支持因应用而异）")
            if (explicit.size > 1) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, explicit.drop(1).toTypedArray())
            // Only URL and MIME: never headers, Cookie, Authorization, page URL, files or private state.
            activity.startActivity(chooser)
            ExternalResult.STARTED_CHOOSER
        } catch (_: ActivityNotFoundException) { ExternalResult.NO_HANDLER }
        catch (_: SecurityException) { ExternalResult.BLOCKED }
        catch (_: RuntimeException) { ExternalResult.BLOCKED }
    }

    /** Copy the exact observed URL only; playback/download checks do not establish clipboard eligibility. */
    fun copyMediaLink(context: Context, uri: String): Boolean {
        if (!BrowserMediaHandoffContract.validHttpUri(uri)) return false
        return try {
            val clip = ClipData.newPlainText("播放链接", uri)
            if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
                // A signed URL can be sensitive even without an obvious query parameter.
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(clip)
            true
        } catch (_: RuntimeException) { false }
    }
}
