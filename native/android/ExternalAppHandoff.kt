package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.util.Locale

/**
 * Explicit, one-shot Android interoperability; not a module loader.
 * Never exports browser cookies, Authorization headers, internal download
 * identifiers, private files or an implicit service privilege.
 */
internal object ExternalAppHandoff {
    private fun httpUri(url: String): Uri? {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http") ||
            uri.host.isNullOrBlank() || !uri.userInfo.isNullOrEmpty()) return null
        return uri
    }

    fun offerMediaPlayback(activity: Activity, url: String, kind: String) {
        val uri = httpUri(url)
        if (uri == null) {
            showError(activity, "仅支持向第三方播放器发送有效 HTTP/HTTPS 链接")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("使用第三方播放器")
            .setMessage("将完整媒体链接交给你选择的外部 App（例如 MX Player）。" +
                "链接可能包含临时签名；不会附带当前网页的 Cookie、登录凭据或请求头。" +
                "第三方 App 不一定支持此格式，也无法直接复用 OmniFlow 私有离线缓存。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择 App") { _, _ ->
                val mime = if (kind.lowercase(Locale.ROOT).let {
                        it.contains("audio") || it.contains("mp3") ||
                            it.contains("m4a") || it.contains("flac")
                    }) "audio/*" else "video/*"
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    // Media players need not advertise BROWSABLE; ACTION_VIEW
                    // with a media MIME type allows a wider compatible set.
                }
                launchChooser(activity, view, "选择外部播放器")
            }.show()
    }

    /** External browser may display the URL; Reader extraction is not guaranteed. */
    fun offerWebOpen(activity: Activity, url: String) {
        val uri = httpUri(url)
        if (uri == null) { showError(activity, "不是可打开的 HTTP/HTTPS 网页"); return }
        AlertDialog.Builder(activity)
            .setTitle("使用第三方浏览器")
            .setMessage("OmniFlow Browser 未启用。可以选择外部浏览器打开网页；" +
                "外部浏览器不保证提供 OmniFlow 阅读模式。完整网址将交给所选 App。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择 App") { _, _ ->
                launchChooser(activity,
                    Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE),
                    "选择浏览器")
            }.show()
    }

    /** Sharing a link does not mean an external app downloaded it. */
    fun offerMediaLink(activity: Activity, url: String) {
        if (httpUri(url) == null) { showError(activity, "不能分享无效媒体链接"); return }
        AlertDialog.Builder(activity)
            .setTitle("交给其他应用")
            .setMessage("没有可用的 OmniFlow 下载能力。可以把完整媒体链接分享给其他应用，" +
                "由你决定是否保存；此操作不会生成 OmniFlow 下载记录。")
            .setNegativeButton("取消", null)
            .setPositiveButton("选择 App") { _, _ ->
                launchChooser(activity, Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                }, "分享媒体链接")
            }.show()
    }

    private fun launchChooser(activity: Activity, target: Intent, title: String) {
        try {
            activity.startActivity(Intent.createChooser(target, title))
        } catch (_: ActivityNotFoundException) {
            showError(activity, "没有找到可接收此内容的应用")
        } catch (_: SecurityException) {
            showError(activity, "系统拒绝向第三方应用发送此内容")
        }
    }

    private fun showError(activity: Activity, message: String) =
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
