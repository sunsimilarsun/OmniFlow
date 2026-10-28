package dev.omniflow.omniflow.content

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Flutter channel is attached only when the explicit workspace Flutter engine exists.
 * Navigation mailboxes and last-wins handling NEVER mediate durable content writes.
 * A lost UI reply is resolved with receipt(idempotencyKey) on a new Activity.
 */
internal class ContentBridge(
    private val context: Context,
    messenger: BinaryMessenger
) {
    private val channel = MethodChannel(messenger, CHANNEL)
    // Attached only to explicit Flutter workspace; no Router/Home startup work.
    private val documentsBridge = DocumentsWorkspaceBridge(context, messenger)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { action ->
        Thread(action, "omniflow-content-db").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    private val requestIdPattern = Regex("[A-Za-z0-9._:-]{1,96}")

    init {
        channel.setMethodCallHandler(::handle)
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) {
            result.error("BRIDGE_DETACHED", "内容工作区已关闭", null)
            return
        }
        val args = try {
            named(call.arguments as? Map<*, *> ?: throw ContentRejected("INVALID_INPUT"))
        } catch (_: ContentRejected) {
            result.error("INVALID_INPUT", "请求参数无效", null)
            return
        }
        if (args["protocolVersion"] != VERSION) {
            result.error("UNSUPPORTED_PROTOCOL", "内容协议版本不匹配", null)
            return
        }
        val requestId = args["requestId"] as? String
        if (requestId == null || !requestIdPattern.matches(requestId)) {
            result.error("INVALID_INPUT", "请求编号无效", null)
            return
        }
        if (call.method == "capabilities") {
            result.success(envelope(requestId, mapOf(
                "protocolVersion" to VERSION, "schemaVersion" to ContentDatabase.SCHEMA_VERSION,
                "database" to "retired", "persistence" to "none",
                "searchScope" to "retired",
                "searchScopes" to emptyList<String>(),
                "legacyDataRetired" to true,
                "methods" to emptyList<String>()
            )))
            return // Does not open the database or create a worker thread.
        }
        val method = call.method
        // The old B05/Room channel must not remain a backdoor to discarded
        // records, even through stale Flutter widgets or external callbacks.
        if (LegacyDataBoundary.retiredContentMethod(method)) {
            result.error("LEGACY_DATA_RETIRED",
                "旧业务内容入口已退出；请使用全新文件笔记",
                mapOf("requestId" to requestId))
            return
        }
        if (method !in METHODS) {
            result.notImplemented()
            return
        }
        val payload = args.filterKeys {
            it != "protocolVersion" && it != "requestId" && it != "idempotencyKey"
        }
        val key = args["idempotencyKey"] as? String
        if (args.containsKey("idempotencyKey") && key == null ||
            ContentRepository.isWrite(method) && key == null) {
            result.error("INVALID_IDEMPOTENCY_KEY", "写请求必须提供有效幂等键", mapOf("requestId" to requestId))
            return
        }
        try {
            executor.execute {
                val outcome = try {
                    val repo = ContentRepository(ContentDatabase.instance(context))
                    Pair(repo.execute(method, payload, key), null)
                } catch (e: ContentRejected) {
                    Pair(null, e.code)
                } catch (_: Exception) {
                    // Do not leak body, signed URL, SQL, stack trace, credentials or local path.
                    Pair(null, "DATABASE_UNAVAILABLE")
                }
                main.post {
                    // After detach a persisted receipt still survives; never send to a dead view.
                    if (!closed) {
                        if (outcome.second == null) {
                            result.success(envelope(requestId, outcome.first!!))
                        } else {
                            result.error(outcome.second!!, "内容操作失败", mapOf("requestId" to requestId))
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            result.error("BRIDGE_DETACHED", "内容工作区已关闭", mapOf("requestId" to requestId))
        }
    }

    fun close() {
        closed = true
        channel.setMethodCallHandler(null)
        documentsBridge.close()
        // In-flight writes may finish, with their receipts durable; do not interrupt them.
        executor.shutdown()
    }

    private fun envelope(requestId: String, data: Map<String, Any?>): Map<String, Any?> =
        mapOf("protocolVersion" to VERSION, "requestId" to requestId, "data" to data)

    companion object {
        const val VERSION = 1
        const val CHANNEL = "dev.omniflow/content.v1"
        private val METHODS = setOf(
            "get", "list", "create", "update", "setFlags", "setNoteArchived",
            "delete", "linkSource", "relate", "receipt", "search"
        )
    }
}
