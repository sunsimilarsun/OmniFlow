package dev.omniflow.omniflow

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ProgressBar
import dev.omniflow.omniflow.content.ContentRejected
import dev.omniflow.omniflow.content.DocumentsFailure
import dev.omniflow.omniflow.content.DocumentsWorkspace
import dev.omniflow.omniflow.content.FreshNoteCapture
import dev.omniflow.omniflow.content.ContentShareCandidate
import dev.omniflow.omniflow.content.ContentSharePayload
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Separate opt-in Sharesheet target: never boots Router, Flutter, WebView or AI.
 * Only creates a new file-authoritative Note after explicit confirmation.
 * Never writes old B05 Room; recovery reuses the exact id and timestamp.
 * Does not request attachment URI permissions or read arbitrary external files.
 */
class ContentShareActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-share-save").apply { isDaemon = true }
    }
    private lateinit var writeKey: String
    private var shareCreatedAt = 0L
    private var submitted = false
    private var busy = false
    private var busyDialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        writeKey = state?.getString(KEY) ?: "share." + UUID.randomUUID().toString()
        shareCreatedAt = state?.getLong(CREATED_AT) ?: System.currentTimeMillis()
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
        outState.putLong(CREATED_AT, shareCreatedAt)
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
        AlertDialog.Builder(this).setTitle("保存到新 Markdown 文件笔记")
            .setMessage(summary + "\n\n" + preview +
                "\n\n保存至已授权的 OmniFlow 文件夹，不创建旧数据库记录。")
            .setNegativeButton("取消") { _, _ -> finish() }
            .setPositiveButton("确认保存") { _, _ -> write(candidate) }
            .setOnCancelListener { finish() }.show()
    }

    private fun showRecovery(candidate: ContentShareCandidate) {
        AlertDialog.Builder(this).setTitle("核对上次保存")
            .setMessage("上次文件写入可能已提交。按相同身份检查 Notes/Fresh；不会回退旧数据库。")
            .setNegativeButton("关闭") { _, _ -> finish() }
            .setNeutralButton("按原请求重试") { _, _ -> write(candidate) }
            .setPositiveButton("查询回执") { _, _ -> checkReceipt(candidate) }
            .show()
    }

    private fun startWork(operation: () -> Map<String, Any?>?, onMissing: () -> Unit) {
        if (busy) return
        busy = true
        busyDialog = AlertDialog.Builder(this).setTitle("正在核对文件笔记")
            .setView(ProgressBar(this)).setCancelable(false).show()
        executor.execute {
            val outcome = try { operation() to null }
                catch (e: DocumentsFailure) { null to e.code }
                catch (_: Exception) { null to "PROVIDER_UNAVAILABLE" }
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
                        .setMessage("文件工作区返回 " + outcome.second +
                            "。请确认文件夹授权并核对同一条笔记，旧数据库未写入。")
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

    private fun itemId(): String = writeKey.removePrefix("share.")

    private fun body(candidate: ContentShareCandidate): String {
        val url = candidate.content["originUrl"] as? String
        return if (url != null) FreshNoteCapture.webBody(url, null)
            else candidate.content["body"] as? String
                ?: throw DocumentsFailure("INVALID_SHARE")
    }

    private fun write(candidate: ContentShareCandidate) {
        submitted = true
        startWork({
            FreshNoteCapture.save(applicationContext, itemId(), shareCreatedAt,
                candidate.title, body(candidate))
        }, { showRecovery(candidate) })
    }

    private fun checkReceipt(candidate: ContentShareCandidate) {
        startWork({
            val result = try { DocumentsWorkspace(applicationContext).readPrimaryNote(itemId()) }
                catch (error: DocumentsFailure) {
                    if (error.code == "PRIMARY_NOTE_MISSING") return@startWork null
                    throw error
                }
            if (result["state"] != "file_primary" || result["authority"] != "file" ||
                result["itemId"] != itemId() ||
                result["title"] != candidate.title || result["body"] != body(candidate) ||
                ((result["metadata"] as? Map<*, *>)?.get("createdAt") as? Number)
                    ?.toLong() != shareCreatedAt) {
                throw DocumentsFailure("PRIMARY_CAPTURE_RECEIPT_CONFLICT")
            }
            result
        }, { showRecovery(candidate) })
    }

    private fun showCommitted(receipt: Map<String, Any?>) {
        val id = receipt["itemId"] as? String
        val revision = (receipt["revision"] as? Number)?.toLong()
        if (id == null || revision == null || revision < 1 ||
            receipt["authority"] != "file") {
            showUnsupported("文件回执格式不兼容；请通过文件笔记核对保存状态。")
            return
        }
        val message = "文件笔记已核对：Notes/Fresh；旧数据库未写入。"
        AlertDialog.Builder(this).setTitle("保存回执已确认")
            .setMessage(message + "\n记录：" + id + "\n版本：" + revision)
            .setNegativeButton("完成") { _, _ -> finish() }
            .setPositiveButton("打开备忘录入口") { _, _ ->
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
        private const val CREATED_AT = "shareCreatedAt"
    }
}
