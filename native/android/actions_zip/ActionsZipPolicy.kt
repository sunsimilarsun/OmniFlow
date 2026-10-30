package dev.omniflow.actions

import java.net.URI
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** No AI, shell, arbitrary Intent or cross-module writer is part of this registry. */
enum class ActionKind(val title: String, val category: String) {
    COPY_TEXT("复制文本", "本地"),
    OPEN_APP("打开指定应用", "外部应用"),
    OPEN_URL_EXTERNAL("用外部应用打开网址", "外部应用"),
    ALARM("打开闹钟设置", "系统"),
    CALENDAR_DRAFT("打开日历草稿", "系统")
}

data class ActionDraft(
    val id: String,
    val kind: ActionKind,
    val label: String,
    val args: Map<String, String>,
    val revision: Int = 1
)

class ActionRejected(val code: String, message: String) : IllegalArgumentException(message)

/** Pure, fail-closed validation. All parameters are typed again immediately before dispatch. */
object ActionsZipPolicy {
    private val packageName = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
    private val uuid = Regex("""[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}""")
    private val plain = Regex("""[\p{Cntrl}]""")
    private const val MAX_FUTURE_MS = 2L * 366 * 24 * 3600 * 1000

    fun newId(): String = UUID.randomUUID().toString()
    fun validId(id: String): Boolean = uuid.matches(id)
    fun requireId(id: String) {
        if (!validId(id)) throw ActionRejected("INVALID_ID", "执行身份无效")
    }

    private fun requireText(value: String?, name: String, max: Int): String {
        if (value.isNullOrBlank() || value.length > max || value.any {
                it == '\u0000' || (it.isISOControl() && it != '\n' && it != '\t')
            }) throw ActionRejected("INVALID_ARGUMENTS", "$name 不能为空、含控制字符或超出长度限制")
        return value
    }

    private fun number(value: String?, name: String, min: Long, max: Long): Long {
        val parsed = value?.takeIf { it.matches(Regex("""[0-9]{1,16}""")) }?.toLongOrNull()
        if (parsed == null || parsed !in min..max)
            throw ActionRejected("INVALID_ARGUMENTS", "$name 超出范围")
        return parsed
    }

    fun validate(draft: ActionDraft, nowMs: Long = System.currentTimeMillis()) {
        requireId(draft.id)
        if (draft.revision !in 1..1000000) throw ActionRejected("INVALID_REVISION", "草稿版本无效")
        requireText(draft.label, "名称", 80)
        val required: Set<String>
        val optional: Set<String>
        when (draft.kind) {
            ActionKind.COPY_TEXT -> {
                required = setOf("text"); optional = emptySet()
                requireText(draft.args["text"], "文本", 10000)
            }
            ActionKind.OPEN_APP -> {
                required = setOf("package"); optional = emptySet()
            }
            ActionKind.OPEN_URL_EXTERNAL -> {
                required = setOf("package", "url"); optional = emptySet()
                val value = requireText(draft.args["url"], "网址", 2048)
                val parsed = try { URI(value) } catch (_: Exception) { null }
                if (parsed == null || !parsed.isAbsolute ||
                    parsed.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http") ||
                    parsed.host.isNullOrEmpty() || parsed.userInfo != null ||
                    parsed.rawFragment != null || value.contains('\\') ||
                    parsed.port !in -1..65535
                ) throw ActionRejected("INVALID_URL", "仅支持无凭据的 HTTP(S) 网址")
            }
            ActionKind.ALARM -> {
                required = setOf("package", "hour", "minute"); optional = emptySet()
                val hour = number(draft.args["hour"], "小时", 0, 23).toInt()
                val minute = number(draft.args["minute"], "分钟", 0, 59).toInt()
                val local = Calendar.getInstance().apply { timeInMillis = nowMs }
                val current = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE)
                if (hour * 60 + minute <= current)
                    throw ActionRejected("STALE_PLAN", "只能设置设备当地时间今天尚未到来的闹钟")
            }
            ActionKind.CALENDAR_DRAFT -> {
                required = setOf("package", "title", "startUtcMs", "durationMinutes")
                optional = setOf("location")
                requireText(draft.args["title"], "标题", 120)
                draft.args["location"]?.takeIf { it.isNotEmpty() }?.let {
                    requireText(it, "地点", 200)
                }
                val start = number(draft.args["startUtcMs"], "日程时间", 1, Long.MAX_VALUE)
                number(draft.args["durationMinutes"], "持续分钟", 5, 720)
                if (start <= nowMs || start - nowMs > MAX_FUTURE_MS)
                    throw ActionRejected("STALE_PLAN", "日程必须在未来两年以内")
            }
        }
        val actual = draft.args.keys
        if (!actual.containsAll(required) || !((required + optional).containsAll(actual)) ||
            draft.args.size > 8) throw ActionRejected("INVALID_ARGUMENTS", "动作参数字段不在白名单中")
        if ("package" in required) {
            val target = draft.args["package"]
            if (target == null || !packageName.matches(target) ||
                target == "dev.omniflow.omniflow")
                throw ActionRejected("INVALID_TARGET", "必须选择可验证的外部目标应用")
        }
    }

    /** A fingerprint binds exactly the reviewed revision, arguments and target. */
    fun fingerprint(draft: ActionDraft): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update((bytes.size.toString() + ":").toByteArray(Charsets.US_ASCII))
            digest.update(bytes)
        }
        feed(draft.id); feed(draft.revision.toString()); feed(draft.kind.name)
        feed(draft.label)
        draft.args.toSortedMap().forEach { (key, value) -> feed(key); feed(value) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun preview(draft: ActionDraft, targetLabel: String?): String {
        val target = draft.args["package"]
        val details = draft.args.toSortedMap().entries.joinToString("\n") { (key, value) ->
            if (key == "text") "text：$value" else "$key：$value"
        }
        return listOf(
            "动作：${draft.kind.title}",
            "分类：${draft.kind.category}",
            if (target == null) "目标：本地剪贴板" else "目标：${targetLabel ?: target}（$target）",
            details,
            "执行前将再次校验参数与目标。外部交接不等于业务保存完成。",
            "确认后不可自动撤销；失败或结果未知不会自动重放。"
        ).joinToString("\n")
    }
}
