package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ProgressBar
import dev.omniflow.omniflow.content.ContentDatabase
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.ContentRepository
import dev.omniflow.omniflow.content.ContentShareCandidate
import dev.omniflow.omniflow.content.ContentSharePayload
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Separate opt-in Sharesheet target: never boots Router, Flutter, WebView or AI.
 * Only commits after confirmation and after a Room transaction returns its receipt.
 * Does not request attachment URI permissions or read arbitrary external files.
 */
class ContentShareActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-share-save").apply { isDaemon = true }
    }
    private lateinit var writeKey: String
    private var submitted = false
    private var busy = false
    private var busyDialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        writeKey = state?.getString(KEY) ?: "share." + UUID.randomUUID().toString()
        submitted = state?.getBoolean(SUBMITTED) ?: false

        // This entry is text-only. A STREAM, content URI or non-text MIME
        // must be rejected rather than accidentally captured with unsafe access.
        val request = intent
        if (request?.action != Intent.ACTION_SEND ||
            request.type != "text/plain" ||
            request.hasExtra(Intent.EXTRA_STREAM)) {
            showUnsupported("仅支持明确分享的文字或 HTTP(S) 链接，不接收文件附件。")
            return
        }
        val candidate = try {
            ContentSharePayload.parse(request.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        } catch (_: ContentRejected) {
            showUnsupported("分享文本为空、格式不受支持或超过保存大小限制。")
            return
        }
        if (submitted) {
            showRecovery(candidate)
        } else {
            showConfirmation(candidate)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY, writeKey)
        outState.putBoolean(SUBMITTED, submitted)
        super.onSaveInstanceState(outState)
    }

    private fun showUnsupported(message: String) {
        AlertDialog.Builder(this).setTitle("无法保存分享")
            .setMessage(message).setPositiveButton("关闭") { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }

    private fun showConfirmation(candidate: ContentShareCandidate) {
        val summary = if (candidate.source == null) "保存为笔记（包含分享文本）"
            else "保存为网页链接（未提取网页正文）"
        val preview = candidate.title.take(200)
        AlertDialog.Builder(this).setTitle("保存到 OmniFlow 内容库")
            .setMessage(summary + "\n\n" + preview + "\n\n确认后才会写入本地数据库。")
            .setNegativeButton("取消") { _, _ -> finish() }
            .setPositiveButton("确认保存") { _, _ -> write(candidate) }
            .setOnCancelListener { finish() }.show()
    }

    private fun showRecovery(candidate: ContentShareCandidate) {
        AlertDialog.Builder(this).setTitle("核对上次保存")
            .setMessage("上次操作可能已提交。先核对数据库回执，不会重复创建内容。")
            .setNegativeButton("关闭") { _, _ -> finish() }
            .setNeutralButton("按原请求重试") { _, _ -> write(candidate) }
            .setPositiveButton("查询回执") { _, _ -> checkReceipt(candidate) }
            .show()
    }

    private fun startWork(operation: () -> Map<String, Any?>?, onMissing: () -> Unit) {
        if (busy) return
        busy = true
        busyDialog = AlertDialog.Builder(this).setTitle("正在核对本地内容库")
            .setView(ProgressBar(this)).setCancelable(false).show()
        executor.execute {
            val outcome = try { operation() to null }
                catch (e: ContentRejected) { null to e.code }
                catch (_: Exception) { null to "DATABASE_UNAVAILABLE" }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busyDialog?.dismiss()
                busyDialog = null
                busy = false
                val record = outcome.first
                if (record != null) {
                    showCommitted(record)
                } else if (outcome.second == null) {
                    onMissing()
                } else {
                    // Never log or display shared text, signed URLs, SQL or stack traces.
                    AlertDialog.Builder(this).setTitle("保存尚未确认")
                        .setMessage("数据库返回 " + outcome.second + "。可用原请求键查询或重试。")
                        .setNegativeButton("关闭") { _, _ -> finish() }
                        .setPositiveButton("核对与重试") { _, _ -> showRecoveryFromError() }
                        .show()
                }
            }
        }
    }

    private fun showRecoveryFromError() {
        val candidate = try {
            ContentSharePayload.parse(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
        } catch (_: ContentRejected) {
            finish()
            return
        }
        showRecovery(candidate)
    }

    private fun write(candidate: ContentShareCandidate) {
        submitted = true
        startWork({
            val payload = mutableMapOf<String, Any?>("content" to candidate.content)
            if (candidate.source != null) payload["source"] = candidate.source
            ContentRepository(ContentDatabase.instance(applicationContext))
                .execute("create", payload, writeKey)
        }, { showRecovery(candidate) })
    }

    private fun checkReceipt(candidate: ContentShareCandidate) {
        startWork({
            val response = ContentRepository(ContentDatabase.instance(applicationContext))
                .execute("receipt", mapOf("idempotencyKey" to writeKey))
            if (response["found"] != true || response["method"] != "create") null
            else (response["result"] as? Map<*, *>)?.let { value ->
                if (value.keys.all { it is String }) {
                    @Suppress("UNCHECKED_CAST")
                    value as Map<String, Any?>
                } else null
            }
        }, { showRecovery(candidate) })
    }

    private fun showCommitted(receipt: Map<String, Any?>) {
        val id = receipt["itemId"] as? String
        val revision = (receipt["revision"] as? Number)?.toLong()
        if (id == null || revision == null || revision < 1) {
            showUnsupported("内容回执格式不兼容；请通过内容库核对保存状态。")
            return
        }
        val message = if (receipt["sourceDuplicate"] == true) "已找到该链接在内容库中的记录。"
            else "内容已保存至本地数据库。"
        AlertDialog.Builder(this).setTitle("保存回执已确认")
            .setMessage(message + "\n记录：" + id + "\n版本：" + revision)
            .setNegativeButton("完成") { _, _ -> finish() }
            .setPositiveButton("打开内容库入口") { _, _ ->
                startActivity(Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_DESTINATION, WorkspaceDestination.SETTINGS.wireValue)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                finish()
            }.setOnCancelListener { finish() }.show()
    }

    override fun onDestroy() {
        busyDialog?.dismiss()
        // Let an already-started transaction finish; the receipt remains durable.
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val KEY = "shareWriteKey"
        private const val SUBMITTED = "shareSubmitted"
    }
}
