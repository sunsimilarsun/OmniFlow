package dev.omniflow.omniflow

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/** One native search implementation; this compatibility channel only transports its results. */
class SystemSearchBridge(private val activity: Activity) {
    companion object {
        fun supports(method: String): Boolean = method == "searchLocalContent" ||
            method == "requestLocalPermission" || method == "openLocalResult"
    }
    private val requestCode = 3047
    private var pendingPermission: MethodChannel.Result? = null
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { command ->
            Thread(command, "omniflow-local-search").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }
    private data class Request(val id: Long, val reply: MethodChannel.Result,
                               val cancellation: CancellationSignal = CancellationSignal(),
                               var delayed: Runnable? = null, var task: Future<*>? = null)
    private var sequence = 0L
    private var pendingSearch: Request? = null
    private var delivered = emptyMap<String, NativeLocalSearch.Item>()
    @Volatile private var closed = false

    private fun cancelSearch(code: String, message: String) {
        val request = pendingSearch ?: return
        pendingSearch = null
        request.delayed?.let(main::removeCallbacks)
        request.cancellation.cancel()
        request.task?.cancel(true)
        worker.purge()
        request.reply.error(code, message, null)
    }

    fun close() {
        closed = true
        cancelSearch("HOST_CLOSED", "本机搜索工作区已关闭")
        worker.shutdownNow()
        delivered = emptyMap()
        pendingPermission?.error("HOST_CLOSED", "本机搜索工作区已关闭", null)
        pendingPermission = null
    }

    fun handle(call: MethodCall, result: MethodChannel.Result): Boolean {
        if (!supports(call.method)) return false
        if (closed) { result.error("HOST_CLOSED", "工作区已关闭", null); return true }
        when (call.method) {
            "searchLocalContent" -> {
                val query = (call.argument<String>("query") ?: "").trim()
                cancelSearch("SEARCH_CANCELLED", "已被新的搜索替代")
                delivered = emptyMap()
                val request = Request(++sequence, result)
                pendingSearch = request
                val dispatch = Runnable {
                    if (pendingSearch !== request || closed) return@Runnable
                    try {
                        request.task = worker.submit {
                            val outcome = runCatching {
                                request.cancellation.throwIfCanceled()
                                val scopes = OmniUiPreferences.read(activity.applicationContext).scopes
                                NativeLocalSearch.search(activity.applicationContext, query,
                                    request.cancellation, scopes)
                            }
                            main.post {
                                if (pendingSearch !== request) return@post
                                pendingSearch = null
                                if (closed || activity.isFinishing || activity.isDestroyed) {
                                    result.error("HOST_CLOSED", "工作区已关闭", null)
                                } else outcome.onSuccess { native ->
                                    // The existing Dart LocalItemKind contract has only
                                    // these three variants. Native Router uses the full
                                    // result directly; hidden variants receive no token.
                                    delivered = native.items.filter {
                                        it.kind in setOf("app", "contact", "calendar")
                                    }.mapIndexed { index, item ->
                                        "${request.id}:$index" to item
                                    }.toMap()
                                    result.success(toWire(native, delivered))
                                }.onFailure {
                                    result.error("LOCAL_SEARCH_FAILED", "本机搜索暂不可用，请重试", null)
                                }
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        if (pendingSearch === request) {
                            pendingSearch = null
                            result.error("SEARCH_BUSY", "上一次搜索尚未结束，请稍后重试", null)
                        }
                    }
                }
                request.delayed = dispatch
                // Collapse typing bursts before touching package or personal providers.
                main.postDelayed(dispatch, 180L)
            }
            "requestLocalPermission" -> {
                val permission = when (call.argument<String>("kind")) {
                    "contact" -> Manifest.permission.READ_CONTACTS
                    "calendar" -> Manifest.permission.READ_CALENDAR
                    else -> { result.error("INVALID_PERMISSION", "仅支持联系人和日历授权；系统快捷方式不是普通运行时权限", null); return true }
                }
                if (granted(permission)) result.success(true)
                else if (pendingPermission != null) result.error("REQUEST_PENDING", "已有授权请求等待处理", null)
                else {
                    pendingPermission = result
                    try { activity.requestPermissions(arrayOf(permission), requestCode) }
                    catch (_: RuntimeException) {
                        pendingPermission = null
                        result.error("PERMISSION_UNAVAILABLE", "系统暂不能显示授权页面", null)
                    }
                }
            }
            "openLocalResult" -> {
                val token = call.argument<String>("resultId")
                val item = if (token != null) delivered[token] else delivered.values.firstOrNull {
                    // Old channel clients send these three identity fields.
                    it.kind in setOf("app", "contact", "calendar") &&
                        it.kind == call.argument<String>("kind") &&
                        it.packageName == call.argument<String>("packageName") &&
                        it.id == call.argument<Number>("id")?.toLong()
                }
                if (item == null) result.error("RESULT_STALE", "搜索结果已更新，请重新选择", null)
                else NativeLocalSearch.openAsync(activity, item) { outcome ->
                    outcome.onSuccess { result.success(null) }
                        .onFailure { result.error("NO_HANDLER", "此结果暂不能打开，请检查权限或入口配置", null) }
                }
            }
        }
        return true
    }

    private fun toWire(native: NativeLocalSearch.Result, items: Map<String, NativeLocalSearch.Item>): Map<String, Any> =
        mapOf("items" to items.map { (token, item) -> buildMap<String, Any> {
            put("resultId", token); put("kind", item.kind); put("title", item.title); put("subtitle", item.subtitle)
            item.packageName?.let { put("packageName", it) }
            item.componentName?.let { put("componentName", it) }
            item.id?.let { put("id", it) }
            item.todoId?.let { put("todoId", it) }
            item.shortcutId?.let { put("shortcutId", it) }
            item.settingId?.let { put("settingId", it) }
            item.routeRuleId?.let { put("routeRuleId", it) }
            item.copyText?.let { put("copyText", it) }
        } }, "contactsGranted" to native.contactsGranted, "calendarGranted" to native.calendarGranted,
            "appsDiscovered" to native.appsDiscovered, "appsEnabled" to native.appsEnabled,
            "appDiscoveryStatus" to native.appDiscoveryStatus, "shortcutStatus" to native.shortcutStatus,
            "shortcutsDiscovered" to native.shortcutsDiscovered, "contactsStatus" to native.contactsStatus,
            "calendarStatus" to native.calendarStatus, "todoStatus" to native.todoStatus,
            "contentIndexStatus" to native.contentIndexStatus,
            "configuredShortcutsStatus" to native.configuredShortcutsStatus)

    fun onPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray): Boolean {
        if (code != requestCode) return false
        val callback = pendingPermission
        pendingPermission = null
        callback?.success(grants.isNotEmpty() && grants[0] == PackageManager.PERMISSION_GRANTED)
        return true
    }
    private fun granted(permission: String) =
        activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
