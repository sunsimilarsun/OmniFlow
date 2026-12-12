package dev.omniflow.browser.testreceiver

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omniflow.omniflow.BrowserMediaHandoffContract
import org.json.JSONObject

/** Protocol-only fixture. It never plays, downloads, saves, proxies or authenticates a resource. */
class TestReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 48, 24, 32)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        fun note(text: String) { column.addView(TextView(this).apply { this.text = text; textSize = 18f }) }
        fun action(label: String, run: () -> Unit) {
            column.addView(Button(this).apply { text = label; setOnClickListener { run() } })
        }
        note("TEST RECEIVER\n仅测试协议回执，不是 OmniFlow Media。\n不会创建真实播放或下载任务。\n")
        if (intent?.action != BrowserMediaHandoffContract.ACTION) {
            note("请从 Browser 的媒体候选操作进入。此测试包与真实 Media 使用同一包名，只能在隔离测试设备安装。")
            return
        }
        val raw = try { intent.getStringExtra(BrowserMediaHandoffContract.EXTRA_REQUEST) }
            catch (_: RuntimeException) { null }
        val request = try { BrowserMediaHandoffContract.decodeRequest(raw ?: "") }
            catch (failure: BrowserMediaHandoffContract.InvalidRequest) {
                val id = try { JSONObject(raw ?: "").optString("requestId") }
                    catch (_: Exception) { "invalid-fixture-request" }
                val safeId = id.takeIf { Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}").matches(it) }
                    ?: "invalid-fixture-request"
                note("生产 codec 拒绝了请求：${failure.reasonCode}")
                action("返回 rejected") { reply(safeId, "rejected", reason = failure.reasonCode.uppercase(java.util.Locale.ROOT)) }
                return
            }
        note("请求 ID：${request.requestId}\n操作：${request.operation}\n仅显示非敏感摘要；不显示 URL 查询或请求头值。\n")
        action("返回 accepted（测试回执）") { reply(request.requestId, "accepted", "fixture-task-001") }
        action("返回 reused（测试回执）") { reply(request.requestId, "reused", "fixture-task-001") }
        action("返回 rejected / unavailable") { reply(request.requestId, "rejected", reason = "unavailable") }
        action("返回 rejected / UNSUPPORTED_VERSION") { reply(request.requestId, "rejected", reason = "UNSUPPORTED_VERSION") }
        action("返回 rejected / CONTEXT_UNSUPPORTED") { reply(request.requestId, "rejected", reason = "CONTEXT_UNSUPPORTED") }
        action("返回 rejected / RESULT_UNKNOWN：应保留等待标记") { reply(request.requestId, "rejected", reason = "RESULT_UNKNOWN") }
        action("返回 rejected / REQUEST_IN_PROGRESS：应保留等待标记") { reply(request.requestId, "rejected", reason = "REQUEST_IN_PROGRESS") }
        action("返回 rejected / WAITING_WIFI：尚未加入队列") { reply(request.requestId, "rejected", reason = "WAITING_WIFI") }
        action("返回 reused / TASK_PAUSED：不自动继续") { reply(request.requestId, "reused", "fixture-task-001", "TASK_PAUSED") }
        action("返回 reused / TASK_FAILED：到 Media 检查") { reply(request.requestId, "reused", "fixture-task-001", "TASK_FAILED") }
        action("测试错误 ID：应显示状态未知") { reply("wrong-request-id", "accepted", "fixture-task-001") }
        action("测试损坏回执：应显示状态未知") {
            setResult(RESULT_OK, Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST, "not-json"))
            finish()
        }
        action("不返回回执：应显示状态未知") { setResult(RESULT_CANCELED); finish() }
    }

    private fun reply(requestId: String, status: String, taskId: String? = null, reason: String? = null) {
        val json = JSONObject().put("requestId", requestId).put("status", status)
            .put("taskId", taskId ?: JSONObject.NULL).put("reason", reason ?: JSONObject.NULL).toString()
        setResult(if (status == "rejected") RESULT_CANCELED else RESULT_OK,
            Intent().putExtra(BrowserMediaHandoffContract.EXTRA_REQUEST, json))
        finish()
    }
}
