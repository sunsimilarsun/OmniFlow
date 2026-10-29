package dev.omniflow.omniflow

import androidx.annotation.Keep
import android.Manifest
import android.app.Activity
import android.os.Build
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Created only for the explicitly launched Flutter workspace, never Router/Home first draw. */
@Keep
internal class TodoBridge(
    private val activity: Activity,
    messenger: BinaryMessenger,
    private val autoRegister: Boolean = true
) : WorkspaceFeatureBridge {
    private val app = activity.applicationContext
    private val channel = MethodChannel(messenger, "dev.omniflow/todos.v1")
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "omniflow-todo-file").apply { isDaemon = true }
    }
    @Volatile private var closed = false

    init { if (autoRegister) channel.setMethodCallHandler(::handle) }

    override fun dispatch(call: MethodCall, result: MethodChannel.Result) = handle(call, result)

    override fun onPermissionResult(requestCode: Int) = onNotificationPermissionResult(requestCode)
    // Scheduling is secondary to the committed task mutation. A scheduler error
    // must never turn a verified file commit into a false save failure.
    private fun rearm(id: String) { runCatching { TodoReminders.reconcile(app, id) } }
    private fun resync() { runCatching { TodoReminders.reconcileAll(app) } }
    private fun dismiss(id: String) { runCatching { TodoReminders.dismiss(app, id) } }
    private fun cancel(id: String) { runCatching { TodoReminders.cancel(app, id) } }
    private fun input(call: MethodCall): Map<String, Any?> {
        val raw = call.arguments as? Map<*, *> ?: throw TodoRejected("INVALID_ARGUMENTS")
        if (raw.keys.any { it !is String }) throw TodoRejected("INVALID_ARGUMENTS")
        return raw.entries.associate { it.key as String to it.value }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) { result.error("BRIDGE_CLOSED", "待办工作区已关闭", null); return }
        if (call.method == "requestExactPermission") {
            try {
                TodoReminders.openExactAlarmSettings(activity)
                result.success(TodoReminders.status(app))
            } catch (_: Exception) {
                result.error("SETTINGS_UNAVAILABLE", "系统精确闹钟设置无法打开", null)
            }
            return
        }
        val args = try { input(call) } catch (e: TodoRejected) {
            result.error(e.code, "待办参数无效", null); return
        }
        if (call.method == "requestNotificationPermission") {
            if (!TodoReminders.optedIn(app)) {
                result.error("NOT_OPTED_IN", "请先主动启用待办提醒", null); return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    TodoReminders.NOTIFICATION_REQUEST)
            }
            result.success(TodoReminders.status(app)); return
        }
        if (call.method !in setOf(
            "status", "setReminders", "list", "get", "lists", "create", "edit",
            "complete", "delete", "batch", "postpone", "createList", "deleteList", "snooze",
            "exportJson", "restoreJson", "recoverCorruptJson"
        )) { result.notImplemented(); return }
        try {
            worker.execute {
                val out = try {
                    val store = TodoStore.get(app)
                    val data: Any? = when (call.method) {
                        "status" -> {
                            // Permission may have changed while settings were open.
                            resync()
                            TodoReminders.status(app)
                        }
                        "setReminders" -> {
                            val enable = args["enabled"] as? Boolean
                                ?: throw TodoRejected("INVALID_ENABLED")
                            TodoReminders.setOptedIn(app, enable)
                            TodoReminders.status(app)
                        }
                        "list" -> store.listItems(
                            args["filter"] as? String ?: "pending",
                            args["search"] as? String ?: "",
                            args["listId"] as? String,
                            ((args["limit"] as? Number)?.toInt() ?: 250).coerceIn(1, 1000)
                        )
                        "get" -> store.getItem(TodoStore.validId(args["id"]))
                        "lists" -> store.lists()
                        "exportJson" -> mapOf(
                            "json" to store.exportJson(),
                            "revision" to store.snapshot().source.revision
                        )
                        "restoreJson" -> store.restoreJson(
                            args["json"] as? String ?: throw TodoRejected("INVALID_JSON"),
                            args["expectedRevision"] as? String ?: throw TodoRejected("INVALID_REVISION"),
                            args["confirmed"] == true
                        ).also { resync() }
                        "recoverCorruptJson" -> store.recoverCorruptJson(
                            args["json"] as? String ?: throw TodoRejected("INVALID_JSON"),
                            args["confirmed"] == true
                        ).also { resync() }
                        "create" -> store.create(args).also {
                            rearm(TodoStore.validId(args["id"]))
                        }
                        "edit" -> store.edit(args).also {
                            dismiss(TodoStore.validId(args["id"]))
                            rearm(TodoStore.validId(args["id"]))
                        }
                        "complete" -> store.complete(args).also { updated ->
                            dismiss(TodoStore.validId(args["id"]))
                            rearm(TodoStore.validId(args["id"]))
                            (updated["nextId"] as? String)?.let { rearm(it) }
                        }
                        "delete" -> store.delete(args).also {
                            // Children orphaning changes their revision. Re-arm all pending.
                            cancel(TodoStore.validId(args["id"]))
                            dismiss(TodoStore.validId(args["id"]))
                            resync()
                        }
                        "batch" -> store.batch(args).also { output ->
                            (output["affectedIds"] as? List<*>)?.forEach {
                                cancel(it as String)
                                dismiss(it)
                            }
                            resync()
                        }
                        "postpone" -> store.postpone(args).also {
                            dismiss(TodoStore.validId(args["id"]))
                            rearm(TodoStore.validId(args["id"]))
                        }
                        "createList" -> store.createList(args)
                        "deleteList" -> store.deleteList(args).also { resync() }
                        "snooze" -> store.snooze(args).also {
                            dismiss(TodoStore.validId(args["id"]))
                            rearm(TodoStore.validId(args["id"]))
                        }
                        else -> throw TodoRejected("UNSUPPORTED_METHOD")
                    }
                    if (call.method in setOf("list", "get", "lists", "status"))
                        runCatching { TodoHomeProjectionPublisher.publishTodos(app, store) }
                    Pair(data, null)
                } catch (e: TodoRejected) { Pair(null, e.code) }
                catch (_: Exception) { Pair(null, "TASK_FILE_UNAVAILABLE") }
                main.post {
                    if (!closed) {
                        if (out.second == null) result.success(out.first)
                        else result.error(out.second!!, "待办操作失败，请刷新核对状态", null)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            result.error("BRIDGE_CLOSED", "待办工作区已关闭", null)
        }
    }

    fun onNotificationPermissionResult(requestCode: Int) {
        if (requestCode != TodoReminders.NOTIFICATION_REQUEST || closed) return
        try { worker.execute { runCatching { TodoReminders.reconcileAll(app) } } }
        catch (_: RejectedExecutionException) { /* detached */ }
    }

    override fun close() {
        closed = true
        if (autoRegister) channel.setMethodCallHandler(null)
        // In-flight AtomicFile commits survive detachment. Reopen and read to recover.
        worker.shutdown()
    }
}
