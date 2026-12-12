package dev.omniflow.omniflow

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Core13's real native UI delegate. No Flutter AOT, WebView HTML bridge,
 * manifest Activity or privileged module-private API is loaded from the ZIP.
 * This screen is the only controller of the encrypted native ZIP history.
 */
internal class AiZipScreen(host: ModuleHostActivity, private val route: String) : HostedModuleScreen(host) {
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omniflow-ai-zip").apply { isDaemon = true }
    }
    private val history by lazy { AiZipHistory(host.applicationContext) }
    private val vault by lazy { AiZipCredentialVault(host.applicationContext) }
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var snapshot: JSONObject? = null
    private var draftText = ""
    private var draftContext = ""
    private var composer: EditText? = null
    private var contextEditor: EditText? = null
    private var liveReply: TextView? = null
    private var streamText = ""
    private var notice: String? = null
    private var sending = false
    @Volatile private var closed = false
    @Volatile private var transport: AiZipTransport? = null
    private var pendingRouterId: String? = null
    private var pendingFreshSend = false

    override fun onCreate(state: Bundle?) {
        root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(8))
        }
        status = TextView(host).apply { textSize = 13f; setPadding(0, dp(8), 0, dp(8)) }
        val navigation = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        for ((name, target) in listOf("对话" to "chat", "历史" to "history", "设置" to "settings")) {
            navigation.addView(button(name) {
                if (route != target) host.startActivity(ModuleHostActivity.intentFor(host, "ai", target))
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        root.addView(navigation)
        root.addView(status)
        val scrolling = ScrollView(host).apply { isFillViewport = true }
        body = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        scrolling.addView(body)
        root.addView(scrolling, LinearLayout.LayoutParams(-1, 0, 1f))
        host.setContentView(root)

        // No ordinary draft or selected reference is copied into an Android
        // saved-state Bundle. Router can restore its own approved journal.
        acceptLaunch(host.intent, state == null)
        refresh()
    }

    override fun onNewIntent(intent: Intent) {
        // A new MainActivity one-shot envelope may be delivered while alive.
        // The original requestId is checked against the durable history ledger.
        acceptLaunch(intent, true)
        refresh()
    }

    override fun onSaveInstanceState(state: Bundle) {
        captureEditor()
        // No message/reference/API Key or transient permission in saved state.
    }

    override fun onBackPressed() {
        transport?.cancel()
        host.finish()
    }

    override fun onDestroy() {
        closed = true
        transport?.cancel()
        io.shutdownNow()
    }

    private fun acceptLaunch(intent: Intent?, fresh: Boolean) {
        if (route != "chat") return
        val raw = intent?.getStringExtra(ModuleHostActivity.EXTRA_WORKSPACE_LAUNCH) ?: return
        try {
            val launch = JSONObject(raw)
            if (launch.optInt("schemaVersion") != 1 || launch.optString("destination") != "ai_handoff") return
            val text = launch.optString("aiInput", "")
            val id = launch.optString("aiRequestId", "")
            if (text.isNotBlank() && text.length <= 16000 && !text.contains('\u0000')) {
                draftText = text
                // onNewIntent may arrive while the old editor exists. Update it
                // before an asynchronous refresh can read its stale contents.
                composer?.setText(text)
                draftContext = ""
                contextEditor?.setText("")
                pendingRouterId = id.takeIf { it.matches(Regex("router-ai-[0-9a-f-]{36}")) }
                // Permission belongs to one in-process navigation, never its restoration.
                pendingFreshSend = fresh && pendingRouterId != null &&
                    launch.optBoolean("aiAutoSendAllowed", false) &&
                    AiZipFreshNavigationGrant.take(pendingRouterId!!, text)
            }
        } catch (_: Exception) { /* Navigation never becomes a send permit. */ }
    }

    private fun dp(value: Int): Int = (value * host.resources.displayMetrics.density + 0.5f).toInt()

    private fun button(text: String, click: () -> Unit): Button =
        Button(host).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { click() }
        }

    private fun label(text: String, size: Float = 15f): TextView =
        TextView(host).apply {
            this.text = text
            textSize = size
            setPadding(dp(4), dp(7), dp(4), dp(7))
            setTextIsSelectable(true)
        }

    private fun input(hint: String, initial: String, multiline: Boolean = false,
                      password: Boolean = false): EditText =
        EditText(host).apply {
            this.hint = hint
            setText(initial)
            textSize = 15f
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) { minLines = 2; maxLines = 6 }
            if (password) isSaveEnabled = false
        }

    private fun controls(vararg views: View) {
        val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        for (view in views) row.addView(view, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(row)
    }

    private fun captureEditor() {
        if (route == "chat") {
            composer?.let { draftText = it.text.toString() }
            contextEditor?.let { draftContext = it.text.toString() }
        }
    }

    private fun post(action: () -> Unit) {
        host.runOnUiThread(Runnable { if (!closed && !host.isFinishing && !host.isDestroyed) action() })
    }

    private fun work(action: () -> Unit, success: (() -> Unit)? = null,
                     finished: (() -> Unit)? = null) {
        try {
            io.execute {
                try {
                    action()
                    if (success != null) post(success)
                }
                catch (error: AiZipFailure) {
                    post { notice = error.code; status.text = error.code }
                }
                catch (_: Exception) {
                    post {
                        notice = "AI_STORAGE_OR_REQUEST_FAILED（未自动重发）"
                        status.text = notice
                    }
                } finally {
                    // Only foreground network calls need this unconditional
                    // release; ordinary save-success callbacks must not lie.
                    if (finished != null) post(finished)
                }
            }
        } catch (_: RejectedExecutionException) {
            status.text = "AI_PAGE_CLOSED"
        }
    }

    private fun refresh(after: (() -> Unit)? = null) {
        work({
            val current = history.snapshot()
            post {
                captureEditor()
                snapshot = current
                render()
                after?.invoke()
            }
        })
    }

    private fun render() {
        body.removeAllViews()
        liveReply = null
        val data = snapshot ?: return
        status.text = notice ?: if (sending) "正在请求模型（可停止）" else "AI ZIP · 本地加密历史 · 不自动执行设备动作"
        when (route) {
            "chat" -> renderChat(data)
            "history" -> renderHistory(data)
            "settings" -> renderSettings(data)
            else -> status.text = "UNSUPPORTED_AI_ROUTE"
        }
    }

    private fun selected(data: JSONObject): JSONObject? {
        val id = data.optString("activeConversationId", "")
        return data.getJSONArray("conversations").objects().firstOrNull { it.getString("id") == id }
    }

    private fun renderChat(data: JSONObject) {
        val current = selected(data)
        controls(
            button("新建会话") {
                if (sending) return@button
                work({ history.newConversation() }, { draftText = ""; draftContext = ""; refresh() })
            },
            button("切换历史") { host.startActivity(ModuleHostActivity.intentFor(host, "ai", "history")) }
        )
        if (current == null) body.addView(label("开始一段新对话"))
        else {
            body.addView(label(current.getString("title"), 18f))
            for (message in current.getJSONArray("messages").objects()) {
                val user = message.getString("role") == "user"
                val persistedState = message.optString("state", "")
                // After process recovery an unfinished stream is merely
                // an unknown local receipt, never a resumable remote stream.
                val state = if (persistedState == "streaming" && !sending)
                    "interrupted / deliveryUnknown" else persistedState
                val content = message.getString("content")
                val prefix = if (user) "你" else "AI"
                body.addView(label(prefix + (if (state == "complete") "" else " · " + state) +
                    "\n" + content.ifEmpty { if (!user) "（等待响应或状态未确认）" else "" }))
                controls(button("复制") { copy(content) },
                    button(if (user) "查看请求" else "复制回复") {
                        if (user) status.text = "请求 ID：" + message.optString("requestId", "无")
                        else copy(content)
                    })
                if (!user && state == "streaming") liveReply = body.getChildAt(body.childCount - 2) as TextView
            }
        }
        if (streamText.isNotEmpty()) liveReply?.text = "AI · streaming\n" + streamText

        composer = input("输入消息（手动点击发送）", draftText, multiline = true).also { body.addView(it) }
        contextEditor = input("可选：粘贴你明确选定的参考资料，不会自动读取笔记", draftContext,
            multiline = true).also { body.addView(it) }
        controls(button("发送") {
            if (sending) return@button
            captureEditor()
            beginSend(draftText, pendingRouterId, draftContext)
        }, button("停止生成") {
            transport?.cancel()
            status.text = "已请求停止；网络结果可能不确定，不会自动重发"
        })
        controls(button("明确重试上一条") { askRetry() },
            button("打开 Notes") { openOptional("notes", "library") })
        controls(button("打开 Actions 审阅") { openOptional("actions", "review") },
            button("说明") {
                AlertDialog.Builder(host).setMessage(
                    "Notes 读取和 Actions 建议提交仍待 Core 的类型化能力协议。\n" +
                    "这里只能打开已安装模块；不会传送笔记内容、发起设备动作或声称动作已执行。"
                ).setPositiveButton("确定", null).show()
            })
        if (pendingFreshSend) {
            // Consume the UI bit once. A restored Activity never regains it.
            pendingFreshSend = false
            val text = draftText
            val id = pendingRouterId
            if (id != null && text.isNotBlank() && !sending) {
                post { if (!closed && !sending) beginSend(text, id, draftContext) }
            }
        }
    }

    private fun renderHistory(data: JSONObject) {
        body.addView(label("所有会话（仅保存在本机，不含 API Key）", 18f))
        val all = data.getJSONArray("conversations")
        for (conversation in all.objects()) {
            val id = conversation.getString("id")
            body.addView(label(conversation.getString("title") + " · " +
                conversation.getJSONArray("messages").length() + " 条消息"))
            controls(button("查看") {
                if (sending) return@button
                work({ history.select(id) }, {
                    host.startActivity(ModuleHostActivity.intentFor(host, "ai", "chat"))
                })
            }, button("删除") {
                AlertDialog.Builder(host).setTitle("删除会话？")
                    .setMessage("同步删除本地消息、参考资料和回复。保留不含正文的请求墓碑以防旧请求重放。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ ->
                        transport?.cancel()
                        work({ history.deleteConversation(id) }, { refresh() })
                    }.show()
            })
        }
        if (all.length() == 0) body.addView(label("暂无聊天记录"))
    }

    private fun renderSettings(data: JSONObject) {
        val settings = data.getJSONObject("settings")
        val base = input("HTTPS API 地址", settings.getString("baseUrl"))
        val model = input("模型名称", settings.getString("model"))
        val temperature = input("temperature", settings.getDouble("temperature").toString())
        val tokens = input("max_tokens", settings.getInt("maxTokens").toString())
        val timeout = input("超时（秒）", settings.getInt("timeoutSeconds").toString())
        val key = input("新 API Key（留空表示不更改）", "", password = true)
        listOf(
            "API Base URL" to base, "模型" to model, "温度" to temperature,
            "最大输出 tokens" to tokens, "超时" to timeout, "安全凭据" to key
        ).forEach { (name, editor) -> body.addView(label(name)); body.addView(editor) }
        body.addView(label("密钥仅按 HTTPS 来源隔离保存在 Android Keystore 加密文件内；" +
            "普通备份不包含密钥。更换来源必须单独配置。"))
        controls(button("保存设置") {
            val secret = key.text.toString()
            work({
                val next = JSONObject()
                    .put("baseUrl", base.text.toString().trim())
                    .put("model", model.text.toString().trim())
                    .put("temperature", temperature.text.toString().toDouble())
                    .put("maxTokens", tokens.text.toString().toInt())
                    .put("timeoutSeconds", timeout.text.toString().toInt())
                val config = AiZipEndpoint.fromSettings(next)
                if (secret.isNotBlank()) vault.write(config.origin, secret)
                history.saveSettings(next)
            }, { status.text = "配置已保存；需要返回聊天页才会发起模型请求" })
        }, button("删除当前来源 Key") {
            AlertDialog.Builder(host).setMessage("删除此 HTTPS 来源的 API Key？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    work({
                        val cfg = AiZipEndpoint.fromSettings(settings)
                        vault.write(cfg.origin, null)
                    }, { status.text = "已删除此来源凭据" })
                }.show()
        })
        body.addView(button("隐私清理：删除全部聊天及 API Key") {
            AlertDialog.Builder(host).setTitle("彻底清理 AI 数据？")
                .setMessage("删除所有本地会话、引用和部分回复，并删除所有 HTTPS 来源的 API Key。" +
                    "仅保留不含消息正文的请求 ID 墓碑，防止旧请求被误重发；操作不可撤销。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认清理") { _, _ ->
                    transport?.cancel()
                    work({
                        history.clearAllConversations()
                        vault.clearAll()
                    }, { notice = "聊天、引用和所有 API Key 已清理"; refresh() })
                }.show()
        })
        body.addView(button("测试连接（真实请求，可能产生费用）") {
            if (sending) return@button
            val current = try { AiZipEndpoint.fromSettings(settings) }
                catch (_: Exception) { status.text = "请先保存有效设置"; return@button }
            sending = true
            val call = AiZipTransport()
            transport = call
            status.text = "正在测试真实 HTTPS 连接"
            work({
                try {
                    val secret = vault.read(current.origin) ?: throw AiZipFailure("KEY_MISSING")
                    call.complete(current, secret,
                        JSONArray().put(JSONObject().put("role", "user").put("content", "Reply OK")),
                        {}, maxTokensOverride = 1)
                    post { status.text = "连接测试成功（真实模型响应）" }
                } catch (failure: AiZipTransportFailure) {
                    post { status.text = "连接测试失败：" + failure.code }
                }
            }, finished = {
                transport = null
                sending = false
            })
        })
    }

    private fun openOptional(module: String, target: String) {
        if (!ModuleBuildProfile.isInstalled(host, module) || !ModulePreferences.isEnabled(host, module)) {
            status.text = module + " 未安装或已停用；普通 AI 聊天不受影响"
            return
        }
        try {
            host.startActivity(ModuleHostActivity.intentFor(host, module, target))
            status.text = "仅打开模块页面，未向其提交建议或执行动作"
        } catch (_: Exception) { status.text = "MODULE_UNAVAILABLE" }
    }

    private fun askRetry() {
        if (sending) return
        val conversationId = snapshot?.let { selected(it)?.getString("id") } ?: return
        AlertDialog.Builder(host).setTitle("重新尝试？")
            .setMessage("上一次网络请求可能已送达服务商。此次会创建新 attemptId，" +
                "不会重复插入用户消息，可能产生额外 API 费用。")
            .setNegativeButton("取消", null)
            .setPositiveButton("明确重试") { _, _ -> beginRetry(conversationId) }.show()
    }

    private fun beginSend(raw: String, routerId: String?, reference: String) {
        if (sending || raw.isBlank() || raw.length > 16000 || reference.length > 12000) {
            status.text = "请输入有效内容（正文≤16000、引用≤12000字）"; return
        }
        notice = null
        sending = true
        val call = AiZipTransport()
        transport = call
        render()
        work({
            val current = history.snapshot()
            val cfg = AiZipEndpoint.fromSettings(current.getJSONObject("settings"))
            val secret = vault.read(cfg.origin) ?: throw AiZipFailure("KEY_MISSING")
            if (call !== transport) return@work
            // Editing a Router draft retires the original one-shot identity.
            // Only its exact persisted immutable text may claim the Router ID.
            val boundRouter = routerId?.takeIf {
                RouterAiDraftStore(host.applicationContext).read(it)?.rawInput == raw
            }
            val reservation = history.reservation(raw, boundRouter, reference)
            if (!reservation.shouldDispatch) {
                post { notice = "找到已有本地请求回执；不会再次发送" }
                return@work
            }
            if (boundRouter != null) acknowledgeRouter(boundRouter, reservation.userId)
            post {
                draftText = ""
                draftContext = ""
                composer?.setText("")
                contextEditor?.setText("")
                pendingRouterId = null
                streamText = ""
            }
            performCompletion(call, reservation, cfg, secret)
        }, finished = { sending = false; transport = null; refresh() })
    }

    private fun beginRetry(conversationId: String) {
        if (sending) return
        notice = null
        sending = true
        val call = AiZipTransport()
        transport = call
        render()
        work({
            val current = history.snapshot()
            val cfg = AiZipEndpoint.fromSettings(current.getJSONObject("settings"))
            val secret = vault.read(cfg.origin) ?: throw AiZipFailure("KEY_MISSING")
            val reservation = history.retry(conversationId)
            performCompletion(call, reservation, cfg, secret)
        }, finished = { sending = false; transport = null; refresh() })
    }

    private fun acknowledgeRouter(requestId: String, userId: String) {
        try {
            val store = RouterAiDraftStore(host.applicationContext)
            val initial = store.read(requestId) ?: return
            if (initial.state != "pending") return
            val reserved = store.transition(requestId, initial.revision, "dispatchReserved")
            store.transition(requestId, reserved.revision, "acknowledged", deliveredMessageId = userId)
        } catch (_: Exception) {
            // History's durable receipt remains authoritative. A draft storage
            // failure must not auto-replay a possibly submitted network request.
        }
    }

    private fun performCompletion(call: AiZipTransport, reservation: AiZipReservation,
                                  config: AiZipConfig, secret: String) {
        var partial = ""
        var lastCheckpoint = System.nanoTime()
        try {
            val prompt = history.prompt(reservation)
            val response = call.complete(config, secret, prompt, { content ->
                partial = content
                post {
                    streamText = content
                    liveReply?.text = "AI · streaming\n" + content
                }
                val time = System.nanoTime()
                if (time - lastCheckpoint >= 1_000_000_000L) {
                    history.finish(reservation, content, "streaming", "deliveryUnknown")
                    lastCheckpoint = time
                }
            })
            history.finish(reservation, response, "complete", "complete")
            post { notice = "完成；回执已保存"; status.text = notice }
        } catch (failure: AiZipTransportFailure) {
            val cancelled = failure.code == "CANCELLED"
            history.finish(reservation, partial, if (cancelled) "interrupted" else "failed",
                if (cancelled) "cancelled" else "deliveryUnknown")
            post { notice = "生成未确认：" + failure.code + "；不会自动重试"; status.text = notice }
        } catch (_: Exception) {
            // Keep the persisted deliveryUnknown reservation on uncertain storage
            // or network outcomes. Never make a missing receipt a retry permit.
            post { notice = "回执或网络状态不确定，请核查历史；不会自动重试"; status.text = notice }
        }
    }

    private fun copy(text: String) {
        val clipboard = host.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AI 消息", text))
        status.text = "已复制消息（系统剪贴板可能被其他应用读取）"
    }
}
