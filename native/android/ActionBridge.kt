package dev.omniflow.omniflow

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CalendarContract
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import java.util.concurrent.Executors

/**
 * Explicit Flutter workspace only. No initialization in Router/Home.
 * Validation and route-store I/O occur on a dedicated worker; startActivity
 * and clipboard writes run on main. A handoff is never reported as completion.
 */
internal class ActionBridge(
    private val activity: MainActivity,
    messenger: BinaryMessenger,
    private val autoRegister: Boolean = true
) : WorkspaceFeatureBridge {
    private val channel = MethodChannel(messenger, "dev.omniflow/actions.v1")
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "omniflow-action-prepare").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    private val preferences by lazy {
        activity.getSharedPreferences("omniflow_action_once_v1", Context.MODE_PRIVATE)
    }
    private data class Prepared(
        val kind: String, val intent: Intent? = null,
        val route: NativeRouteStore.Resolved? = null,
        val copied: String? = null
    )
    private enum class Reservation { RESERVED, CONSUMED, FAILED }
    private class Invalid(val reason: String, val code: String = "INVALID_INPUT")
        : IllegalArgumentException(reason)

    init {
        if (autoRegister) channel.setMethodCallHandler(::handle)
    }

    override fun dispatch(call: MethodCall, result: MethodChannel.Result) = handle(call, result)

    override fun close() {
        closed = true
        if (autoRegister) channel.setMethodCallHandler(null)
        executor.shutdown()
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        if (closed) { result.error("BRIDGE_DETACHED", "动作工作区已关闭", null); return }
        when (call.method) {
            "takeCommand" -> result.success(activity.takeActionCommand())
            "takeContext" -> result.success(activity.takeActionContext())
            "listTargets" -> {
                val actionId = (call.arguments as? Map<*, *>)?.get("actionId") as? String
                if (actionId == null || !ActionRequestPolicy.allowedNativeAction(actionId)) {
                    result.error("INVALID_INPUT", "动作目标类型无效", null)
                    return
                }
                executor.execute {
                    val targets = runCatching { listTargets(actionId) }
                    main.post {
                        if (!closed) targets.onSuccess { result.success(it) }.onFailure {
                            val error = it as? Invalid
                            result.error(error?.code ?: "TARGET_LIST_FAILED",
                                error?.reason ?: "无法读取动作目标", null)
                        }
                    }
                }
            }
            "listApps" -> {
                executor.execute {
                    val apps = runCatching { activity.listLaunchableApps() }
                    main.post {
                        if (!closed) apps.onSuccess { result.success(it) }.onFailure {
                            result.error("APP_LIST_FAILED", "无法获取已安装应用", null)
                        }
                    }
                }
            }
            "dispatch" -> {
                val args = call.arguments as? Map<*, *>
                val planId = args?.get("planId") as? String
                val revision = args?.get("revision") as? Int
                val signature = args?.get("signature") as? String
                val id = args?.get("actionId") as? String
                val values = args?.get("arguments") as? Map<*, *>
                if (planId == null || revision == null ||
                    !ActionRequestPolicy.validPlan(planId, revision) ||
                    signature == null || signature.isEmpty() || signature.length > 80000 ||
                    !ActionRequestPolicy.allowedNativeAction(id) ||
                    values == null || values.keys.any { it !is String }) {
                    result.error("INVALID_INPUT", "动作信封不合法", null)
                    return
                }
                executor.execute {
                    val prepared = runCatching { prepare(id!!, values) }
                    val failure = prepared.exceptionOrNull()
                    if (failure != null) {
                        main.post {
                            if (closed) return@post
                            if (failure is Invalid) {
                                result.error(failure.code, failure.reason, null)
                            } else {
                                result.error("INVALID_INPUT", "动作准备失败", null)
                            }
                        }
                        return@execute
                    }
                    // Durable one-shot reservation happens off the UI thread and
                    // strictly before any external side effect.
                    when (reserve(planId, revision)) {
                        Reservation.CONSUMED -> {
                            main.post {
                                if (!closed) result.error(
                                    "ALREADY_CONSUMED",
                                    "该计划可能已经执行，禁止重复发送",
                                    null
                                )
                            }
                            return@execute
                        }
                        Reservation.FAILED -> {
                            main.post {
                                if (!closed) result.error(
                                    "RESERVATION_FAILED",
                                    "无法持久化一次性执行预留，动作未执行",
                                    null
                                )
                            }
                            return@execute
                        }
                        Reservation.RESERVED -> Unit
                    }
                    val action = prepared.getOrThrow()
                    main.post {
                        if (closed) return@post
                        try {
                            val status = dispatch(action)
                            result.success(mapOf("status" to status))
                        } catch (_: ActivityNotFoundException) {
                            result.error("NO_HANDLER", "设备没有可处理此动作的应用", null)
                        } catch (_: SecurityException) {
                            result.error("SECURITY", "系统拒绝了目标交接", null)
                        } catch (_: Exception) {
                            // One-shot reservation already committed. A generic
                            // launch error cannot prove the external effect never
                            // occurred; do not encourage another execution.
                            result.error("LAUNCH_UNCERTAIN",
                                "交接回执不确定；不会自动重试", null)
                        }
                    }
                }
            }
            else -> result.notImplemented()
        }
    }

    private fun string(args: Map<*, *>, key: String, max: Int): String {
        val value = (args[key] as? String)?.trim()
            ?: throw Invalid("缺少参数：" + key)
        if (value.isEmpty() || value.length > max ||
            value.any { it.code < 32 && it != '\n' && it != '\t' }) {
            throw Invalid("参数不符合限制：" + key)
        }
        return value
    }
    private fun int(args: Map<*, *>, key: String, min: Int, max: Int): Int {
        val value = args[key] as? Int ?: throw Invalid("缺少数字：" + key)
        if (value !in min..max) throw Invalid("数值超出范围：" + key)
        return value
    }
    private fun exact(args: Map<*, *>, vararg expected: String) {
        if (args.keys.toSet() != expected.toSet()) throw Invalid("动作参数字段不匹配")
    }

    private fun exactWithOptional(
        args: Map<*, *>, required: Set<String>, optional: Set<String>
    ) {
        val keys = args.keys.filterIsInstance<String>().toSet()
        if (keys.size != args.keys.size || !keys.containsAll(required) ||
            keys.any { it !in required && it !in optional }) {
            throw Invalid("动作参数字段不匹配")
        }
    }

    private fun query(intent: Intent): List<android.content.pm.ResolveInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            activity.packageManager.queryIntentActivities(
                intent, PackageManager.ResolveInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            activity.packageManager.queryIntentActivities(intent, 0)
        }

    private fun listTargets(id: String): List<Map<String, String>> {
        val intent = when (id) {
            "calendar_draft" -> Intent(Intent.ACTION_INSERT).apply {
                setDataAndType(
                    CalendarContract.Events.CONTENT_URI,
                    "vnd.android.cursor.dir/event"
                )
            }
            else -> throw Invalid("该动作没有可枚举的外部目标")
        }
        val unique = linkedMapOf<String, String>()
        for (entry in query(intent)) {
            val packageName = entry.activityInfo?.packageName ?: continue
            if (packageName == activity.packageName) continue
            val label = entry.loadLabel(activity.packageManager)?.toString()
                ?.takeIf { it.isNotBlank() } ?: packageName
            unique.putIfAbsent(packageName, label)
        }
        return unique.entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.value })
            .map { mapOf("label" to it.value, "packageName" to it.key) }
    }

    private fun prepare(id: String, a: Map<*, *>): Prepared = when (id) {
        "open_app" -> {
            exact(a, "packageName")
            val packageName = string(a, "packageName", 180)
            val apps = activity.listLaunchableApps()
            if (apps.none { it["packageName"] == packageName }) {
                throw Invalid("指定应用不可用，不自动更换", "NO_TARGET")
            }
            val intent = activity.packageManager.getLaunchIntentForPackage(packageName)
                ?: throw Invalid("指定应用不可启动", "NO_TARGET")
            Prepared(id, intent = intent)
        }
        "search" -> {
            exact(
                a,
                "sourceId", "query", "sourceName", "sourceAlias",
                "sourceUrlTemplate", "sourceMode", "sourceActionType",
                "sourcePackageName", "sourceTargetClass"
            )
            val sourceId = string(a, "sourceId", 120)
            val query = string(a, "query", 2000)
            val expectedName = string(a, "sourceName", 120)
            val expectedAlias = (a["sourceAlias"] as? String)
                ?: throw Invalid("搜索来源别名参数缺失")
            val expectedTemplate = (a["sourceUrlTemplate"] as? String)
                ?: throw Invalid("搜索来源 URL 参数缺失")
            val expectedMode = string(a, "sourceMode", 40)
            val expectedType = string(a, "sourceActionType", 40)
            val expectedPackage = (a["sourcePackageName"] as? String)
                ?: throw Invalid("搜索来源目标包参数缺失")
            val expectedClass = (a["sourceTargetClass"] as? String)
                ?: throw Invalid("搜索来源 Activity 参数缺失")
            if (expectedAlias.length > 120 || expectedTemplate.length > 32_768 ||
                expectedPackage.length > 180 || expectedClass.length > 300) {
                throw Invalid("搜索来源配置超出限制")
            }
            val rules = NativeRouteStore.loadCached(activity.applicationContext)
            val rule = rules.singleOrNull { it.id == sourceId && it.enabled &&
                it.actionType == "url" }
                ?: throw Invalid("搜索来源不存在或不可用", "NO_TARGET")
            if (rule.name != expectedName ||
                rule.alias != expectedAlias ||
                rule.urlTemplate != expectedTemplate ||
                rule.mode != expectedMode ||
                rule.actionType != expectedType ||
                (rule.packageName ?: "") != expectedPackage ||
                (rule.targetClass ?: "") != expectedClass) {
                throw Invalid("搜索来源配置已变化，请重新预览确认", "STALE_PLAN")
            }
            // honorAlias=false binds exactly the selected configured rule.
            val route = NativeRouteStore.resolve(query, rule, rules, false)
            if (route.rule.id != sourceId) throw Invalid("搜索来源变化", "NO_TARGET")
            Prepared(id, route = route)
        }
        "alarm" -> {
            exact(a, "hour", "minute")
            val hour = int(a, "hour", 0, 23)
            val minute = int(a, "minute", 0, 59)
            val now = java.util.Calendar.getInstance()
            if (!ActionRequestPolicy.alarmTimeIsFutureToday(hour, minute,
                    now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE))) {
                throw Invalid("当前时区下该闹钟时间已过，不推测为明天")
            }
            // Android API expresses only time of day, not a requested date.
            Prepared(id, intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            })
        }
        "calendar_draft" -> {
            exactWithOptional(
                a,
                setOf("title", "startMillis", "endMillis", "targetPackage"),
                setOf("location")
            )
            val title = string(a, "title", 160)
            val targetPackage = string(a, "targetPackage", 180)
            val location = (a["location"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            if (location != null && (location.length > 500 ||
                    location.any { it.code < 32 && it != '\n' && it != '\t' })) {
                throw Invalid("日程地点参数无效")
            }
            val start = (a["startMillis"] as? Number)?.toLong()
                ?: throw Invalid("日程开始时间缺失")
            val end = (a["endMillis"] as? Number)?.toLong()
                ?: throw Invalid("日程结束时间缺失")
            if (start <= System.currentTimeMillis() || end <= start ||
                end - start > 86_400_000L) {
                throw Invalid("日程时间无效或已过期")
            }
            val intent = Intent(Intent.ACTION_INSERT).apply {
                setDataAndType(
                    CalendarContract.Events.CONTENT_URI,
                    "vnd.android.cursor.dir/event"
                )
                setPackage(targetPackage)
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                if (location != null) {
                    putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                }
            }
            if (query(intent).none { it.activityInfo?.packageName == targetPackage }) {
                throw Invalid("指定日历应用已不可用，不自动更换", "NO_TARGET")
            }
            Prepared(id, intent = intent)
        }
        "copy_text" -> {
            exact(a, "text")
            Prepared(id, copied = string(a, "text", 10000))
        }
        else -> throw Invalid("不允许的动作")
    }

    /** Synchronously reserve before any external effect; process death => unknown,
     * not automatic replay. Bounded opaque IDs, no user contents in this store. */
    @Synchronized
    private fun reserve(id: String, revision: Int): Reservation {
        val token = id + ":" + revision
        val current = try {
            JSONArray(preferences.getString("consumed", "[]"))
        } catch (_: Exception) {
            return Reservation.FAILED
        }
        for (i in 0 until current.length()) {
            if (current.optString(i) == token) return Reservation.CONSUMED
        }
        val next = JSONArray()
        // Keep the newest 199 tokens plus this one. Never save user contents.
        val start = (current.length() - 199).coerceAtLeast(0)
        for (i in start until current.length()) next.put(current.optString(i))
        next.put(token)
        return if (preferences.edit()
                .putString("consumed", next.toString()).commit()) {
            Reservation.RESERVED
        } else {
            Reservation.FAILED
        }
    }

    private fun dispatch(prepared: Prepared): String {
        when (prepared.kind) {
            "copy_text" -> {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("OmniFlow", prepared.copied!!))
                return "completed"
            }
            "search" -> {
                NativeRouteDispatch.execute(activity, prepared.route!!) { url ->
                    val normalized = BrowserUrlPolicy.normalize(url)
                    if (normalized == null || normalized == BrowserUrlPolicy.BLANK) {
                        throw Invalid("不支持的内置浏览器 URL")
                    }
                    activity.startActivity(Intent(activity, BrowserActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(normalized)
                        putExtra(BrowserActivity.EXTRA_URL, normalized)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                            Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    })
                }
                return "launched_external"
            }
            else -> {
                activity.startActivity(prepared.intent!!)
                return "launched_external"
            }
        }
    }
}
