package dev.omniflow.actions

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract

data class ActionTarget(val packageName: String, val label: String)
data class ActionExecution(val status: RunStatus, val receipt: String, val detail: String)

/**
 * Only fixed Android platform handoffs. Notes, Todo and OmniFlow Browser are
 * intentionally NOT called directly: M00 must supply their trusted Core ports.
 * No arbitrary class/component/intent URI/script or AI output is accepted.
 */
class ActionsZipExecutor(private val context: Context) {
    private fun template(kind: ActionKind): Intent? = when (kind) {
        ActionKind.COPY_TEXT -> null
        ActionKind.OPEN_APP -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        ActionKind.OPEN_URL_EXTERNAL -> Intent(Intent.ACTION_VIEW,
            Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        ActionKind.ALARM -> Intent(AlarmClock.ACTION_SET_ALARM)
        ActionKind.CALENDAR_DRAFT -> Intent(Intent.ACTION_INSERT,
            CalendarContract.Events.CONTENT_URI)
    }

    @Suppress("DEPRECATION")
    fun targets(kind: ActionKind): List<ActionTarget> {
        val intent = template(kind) ?: return emptyList()
        val pm = context.packageManager
        // Launcher activities normally do NOT declare CATEGORY_DEFAULT.
        // MATCH_DEFAULT_ONLY would hide valid installed launchers.
        val flags = if (kind == ActionKind.OPEN_APP) 0 else PackageManager.MATCH_DEFAULT_ONLY
        val options = if (Build.VERSION.SDK_INT >= 33)
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        else pm.queryIntentActivities(intent, flags)
        return options.mapNotNull { info ->
            val name = info.activityInfo?.packageName ?: return@mapNotNull null
            if (name == context.packageName) return@mapNotNull null
            val label = try { info.loadLabel(pm).toString().take(100) }
                catch (_: Exception) { name }
            ActionTarget(name, label)
        }.distinctBy { it.packageName }.sortedBy { it.label }
    }

    fun targetLabel(draft: ActionDraft): String? {
        if (draft.kind == ActionKind.COPY_TEXT) return null
        val target = draft.args["package"]
        return targets(draft.kind).firstOrNull { it.packageName == target }?.label
    }

    /** Validate before reserve and again after reserve, immediately before the effect. */
    fun preflight(draft: ActionDraft) {
        ActionsZipPolicy.validate(draft)
        val target = draft.args["package"] ?: return
        if (targets(draft.kind).none { it.packageName == target })
            throw ActionRejected("NO_TARGET", "指定应用未安装、未授权可见或已不能处理此动作")
        if (draft.kind == ActionKind.OPEN_APP &&
            context.packageManager.getLaunchIntentForPackage(target) == null)
            throw ActionRejected("NO_TARGET", "指定应用没有可启动页面")
    }

    /** Call strictly after a durable one-shot reservation has succeeded. */
    fun executeAfterReserve(draft: ActionDraft): ActionExecution {
        try {
            preflight(draft)
            val a = draft.args
            if (draft.kind == ActionKind.COPY_TEXT) {
                val manager = context.getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager
                    ?: return ActionExecution(RunStatus.FAILED, "CLIPBOARD_UNAVAILABLE",
                        "系统没有提供剪贴板服务")
                manager.setPrimaryClip(ClipData.newPlainText("OmniFlow", a.getValue("text")))
                return ActionExecution(RunStatus.CONFIRMED, "CLIPBOARD_WRITE_RETURNED",
                    "系统剪贴板写入调用已返回，无远端业务保存")
            }
            val target = a.getValue("package")
            val intent = when (draft.kind) {
                ActionKind.OPEN_APP -> context.packageManager
                    .getLaunchIntentForPackage(target)
                    ?: throw ActionRejected("NO_TARGET", "目标应用启动页已经失效")
                ActionKind.OPEN_URL_EXTERNAL -> Intent(Intent.ACTION_VIEW,
                    Uri.parse(a.getValue("url"))).addCategory(Intent.CATEGORY_BROWSABLE)
                ActionKind.ALARM -> Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, a.getValue("hour").toInt())
                    putExtra(AlarmClock.EXTRA_MINUTES, a.getValue("minute").toInt())
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                ActionKind.CALENDAR_DRAFT -> Intent(Intent.ACTION_INSERT,
                    CalendarContract.Events.CONTENT_URI).apply {
                    val start = a.getValue("startUtcMs").toLong()
                    val duration = a.getValue("durationMinutes").toLong()
                    putExtra(CalendarContract.Events.TITLE, a.getValue("title"))
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + duration * 60000)
                    a["location"]?.let {
                        putExtra(CalendarContract.Events.EVENT_LOCATION, it)
                    }
                }
                ActionKind.COPY_TEXT -> throw IllegalStateException("already handled")
            }
            intent.setPackage(target)
            // A handler can disappear after preflight; never silently use another app.
            context.startActivity(intent)
            return ActionExecution(RunStatus.LAUNCHED_EXTERNAL, "ACTIVITY_START_RETURNED",
                "仅确认 Android 已接受交接；目标应用内是否完成仍未知")
        } catch (error: ActionRejected) {
            return ActionExecution(RunStatus.FAILED, error.code, error.message ?: "参数拒绝")
        } catch (_: ActivityNotFoundException) {
            return ActionExecution(RunStatus.FAILED, "NO_HANDLER", "目标应用在交接前已不可用")
        } catch (_: SecurityException) {
            return ActionExecution(RunStatus.FAILED, "PERMISSION_DENIED", "系统拒绝目标应用或权限")
        } catch (_: Exception) {
            // Anything unclassified after the reservation is uncertain.
            return ActionExecution(RunStatus.UNKNOWN, "LAUNCH_UNCERTAIN",
                "无法确定目标是否收到操作；禁止自动重试")
        }
    }
}
