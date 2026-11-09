package dev.omniflow.omniflow

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** One user-initiated handoff. No service, proxy, background retry, credential export or task ownership. */
object BrowserMediaHandoffSender {
    enum class LaunchStatus { STARTED, NOT_INSTALLED, INCOMPATIBLE, NOT_VERIFIED, INVALID_REQUEST, BLOCKED, BUSY }
    data class LaunchResult(val status: LaunchStatus, val requestId: String?, val message: String)
    enum class ReceiptStatus { ACCEPTED, REUSED, REJECTED, UNKNOWN_RESULT }
    data class ReceiptResult(val status: ReceiptStatus, val taskId: String?, val message: String)
    enum class ExternalResult { STARTED_CHOOSER, NO_HANDLER, NOT_CONFIRMED, NOT_VERIFIED, INVALID_URL, BLOCKED }

    @Suppress("DEPRECATION")
    fun launch(activity: Activity, request: BrowserMediaHandoffContract.Request, requestCode: Int,
               verified: Boolean): LaunchResult {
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
            return LaunchResult(LaunchStatus.NOT_INSTALLED, null, "尚未安装 OmniFlow Media，可选择外部播放器或复制可公开分享的链接")
        } catch (_: SecurityException) {
            return LaunchResult(LaunchStatus.BLOCKED, null, "系统不允许查询 Media 入口")
        }
        val intent = Intent(BrowserMediaHandoffContract.ACTION)
            .setPackage(BrowserMediaHandoffContract.TARGET_PACKAGE)
            .addCategory(Intent.CATEGORY_DEFAULT)
        val entries = try {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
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
        if (receipt.status != "rejected" && resultCode != Activity.RESULT_OK) return unknown()
        return when (receipt.status) {
            "accepted" -> ReceiptResult(ReceiptStatus.ACCEPTED, receipt.taskId,
                "Media 已接受任务；这不代表下载已完成。可关闭 Browser，任务由 Media 负责")
            "reused" -> ReceiptResult(ReceiptStatus.REUSED, receipt.taskId,
                "Media 已复用已有任务或资源；请在 Media 查看实际状态")
            else -> ReceiptResult(ReceiptStatus.REJECTED, null, rejectionMessage(receipt.reason))
        }
    }

    private fun unknown() = ReceiptResult(ReceiptStatus.UNKNOWN_RESULT, null,
        "未收到可验证的 Media 回执，任务状态未知；请先查看 Media，不要重复提交")

    fun rejectionMessage(reason: String?): String = when (reason) {
        "unsupported_version" -> "Media 不支持 V1 交接协议，请更新 Media"
        "unsupported_operation" -> "当前 Media 尚不支持此操作"
        "unsupported_media" -> "当前 Media 暂不支持此媒体类型"
        "invalid_request" -> "Media 拒绝了请求格式，未接受任务"
        "permission_denied" -> "Media 所需权限未获准，请在 Media 检查权限"
        "needs_login_context" -> "资源需要网页登录上下文，请留在网页播放；Browser 未导出登录凭据"
        "protected_content" -> "此内容受到保护，不能下载或导出保护密钥"
        "link_expired" -> "媒体链接已失效，请在原网页重新播放并发现资源"
        "user_cancelled" -> "已取消 Media 操作"
        "busy" -> "Media 当前繁忙，未接受本次任务"
        "storage_unavailable" -> "Media 的保存位置不可用，请先在 Media 检查存储"
        else -> "Media 拒绝或暂时无法处理本次请求"
    }

    /** Explicit user selection only; MIME match is discovery, not a guarantee of player support. */
    @Suppress("DEPRECATION")
    fun launchExternalPlayer(activity: Activity, request: BrowserMediaHandoffContract.Request,
                             verified: Boolean, userConfirmed: Boolean): ExternalResult {
        if (!userConfirmed) return ExternalResult.NOT_CONFIRMED
        if (!verified) return ExternalResult.NOT_VERIFIED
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

    fun copyPublicLink(context: Context, uri: String, verified: Boolean, requiresContext: Boolean,
                       userConfirmedPublic: Boolean): Boolean {
        if (!BrowserMediaHandoffContract.mayCopyPublicLink(uri, verified, requiresContext, userConfirmedPublic)) return false
        return try {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("媒体链接", uri))
            true
        } catch (_: RuntimeException) { false }
    }
}
