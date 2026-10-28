package dev.omniflow.omniflow

import androidx.annotation.Keep
import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Only constructed for an explicit Flutter workspace. No Router startup IO. */
@Keep
internal class RouterAiDraftBridge(
    context: Context,
    messenger: BinaryMessenger,
    private val autoRegister: Boolean = true
) : WorkspaceFeatureBridge {
    private val app = context.applicationContext
    private val channel = MethodChannel(messenger, "dev.omniflow/router_ai_drafts.v1")
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "omniflow-router-ai-drafts").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    init { if (autoRegister) channel.setMethodCallHandler(::handle) }

    override fun dispatch(call: MethodCall, result: MethodChannel.Result) = handle(call, result)

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) { result.error("BRIDGE_DETACHED", "AI 草稿工作区已关闭", null); return }
        if (call.method !in setOf("createRouterAiDraft", "readRouterAiDraft", "listRouterAiDrafts", "writeRouterAiDraft")) {
            result.notImplemented(); return
        }
        val args = call.arguments as? Map<*, *> ?: emptyMap<Any, Any>()
        try { worker.execute {
            val outcome = runCatching {
                val store = RouterAiDraftStore(app)
                fun text(name: String) = args[name] as? String ?: throw RouterAiDraftFailure("INVALID_DRAFT_INPUT")
                when (call.method) {
                    "createRouterAiDraft" -> store.create(text("rawInput"), args["supersedesRequestId"] as? String).toWire()
                    "readRouterAiDraft" -> store.read(text("requestId"))?.toWire()
                    "listRouterAiDrafts" -> store.list().map { it.toWire() }
                    else -> {
                        val revision = args["expectedRevision"]
                        if (revision !is Int && revision !is Long) throw RouterAiDraftFailure("INVALID_DRAFT_INPUT")
                        store.transition(text("requestId"), (revision as Number).toLong(), text("state"),
                            args["failureCode"] as? String, args["deliveredMessageId"] as? String).toWire()
                    }
                }
            }
            main.post {
                if (closed) return@post
                outcome.onSuccess { result.success(it) }.onFailure {
                    result.error((it as? RouterAiDraftFailure)?.code ?: "DRAFT_STORAGE_UNAVAILABLE",
                        "AI 草稿操作未确认完成；保留原文并核对状态后重试", null)
                }
            }
        } } catch (_: RejectedExecutionException) { result.error("BRIDGE_DETACHED", "AI 草稿工作区已关闭", null) }
    }

    override fun close() {
        closed = true
        if (autoRegister) channel.setMethodCallHandler(null)
        worker.shutdown()
    }
}
