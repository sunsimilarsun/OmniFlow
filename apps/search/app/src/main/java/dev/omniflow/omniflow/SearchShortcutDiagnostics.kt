package dev.omniflow.omniflow

import android.os.Build
import java.text.DateFormat
import java.util.Date

/** Diagnostics describe observations, not guessed app support or an authorization grant. */
internal object SearchShortcutDiagnostics {
    data class Local(val key: String, val status: String, val matched: Int? = null, val eligible: Int? = null)
    data class Report(val owner: String, val system: NativeShortcutSearch.Snapshot,
                      val statics: NativeStaticShortcuts.Scan, val locals: List<Local>,
                      val startedAt: Long = System.currentTimeMillis())

    fun systemSummary(value: NativeShortcutSearch.Snapshot): String {
        val d = value.diagnostics
        return when (value.status) {
            "pending" -> "系统快捷方式：正在读取"
            "disabled" -> "系统快捷方式：应用搜索已关闭，未查询"
            "hidden" -> "系统快捷方式：此应用入口已隐藏，未查询"
            "host_permission_required", "permission_denied", "permission_required" ->
                when {
                    d.failureStage == "permission_after_query" -> "系统快捷方式：查询后资格复查未通过，未载入结果"
                    d.failureStage == "fallback_permission" -> "系统快捷方式：扩展查询被拒，降级前资格复查未通过"
                    d.failureStage == "query" || d.failureStage == "fallback_query" -> "系统快捷方式当前不可读取：系统拒绝本次查询，结果未知"
                    d.hostPermission == "denied" -> "系统快捷方式当前不可读取：未获实际读取资格，尚未查询"
                    d.hostPermission == "unknown" -> "系统快捷方式当前不可读取：资格检查未成功，结果未知"
                    else -> "系统快捷方式当前不可读取：系统拒绝本次查询，结果未知"
                }
            "timeout" -> "系统快捷方式：读取超时，结果未知"
            "busy" -> "系统快捷方式：读取繁忙，本次未取得结果"
            "unsupported" -> "系统快捷方式：此 Android 版本不支持，未查询"
            "service_unavailable" -> "系统快捷方式：服务当前不可用，未取得结果"
            "query_failed" -> "系统快捷方式：读取失败，结果未知"
            else -> when {
                d.response == "null" -> "系统快捷方式：系统返回 null，未提供清单"
                d.response != "list" -> "系统快捷方式：尚无查询结果"
                value.returnedCount == 0 -> "系统快捷方式：本次查询返回 0 项"
                value.usableCount == 0 -> "系统快捷方式：返回 ${value.returnedCount} 项，过滤后无可用项"
                else -> "系统快捷方式：返回 ${value.returnedCount} 项，载入 ${value.entries.size} 项"
            }
        }
    }

    fun systemResponse(value: NativeShortcutSearch.Snapshot): String = when (value.diagnostics.response) {
        "list" -> if (value.status in setOf("available", "empty") && value.diagnostics.failureStage == null)
            "系统返回 ${value.returnedCount}；有效去重 ${value.usableCount}；载入 ${value.entries.size}"
            else "系统原始返回 ${value.returnedCount}；有效项尚未核验；未载入"
        "null" -> "系统返回 null，未提供快捷方式清单，不等同返回空列表"
        else -> "尚未取得查询响应；系统返回数量未知"
    }

    fun systemDetails(value: NativeShortcutSearch.Snapshot): String = buildString {
        val d = value.diagnostics
        appendLine(systemSummary(value))
        appendLine("系统状态：${value.status}；实际资格：${d.hostPermission}")
        appendLine(systemResponse(value))
        when (d.response) {
            "list" -> if (value.status in setOf("available", "empty") && d.failureStage == null) {
                appendLine("排除：其他包 ${d.otherPackageCount}，已禁用 ${d.disabledCount}，无效 ${d.invalidCount}，重复 ${d.duplicateCount}")
            }
        }
        appendLine("当前用户资料序号：${d.profileSerial ?: "未知"}；系统语音服务匹配：${d.activeAssistant?.let { if (it) "是" else "否" } ?: "未知"}")
        appendLine("查询标志：${value.queryFlags}；使用缓存：${if (d.cacheHit) "是（已复查资格）" else "否"}")
        d.failureStage?.let { appendLine("停止阶段：$it") }
        value.fallbackReason?.let { appendLine(clean(it)) }
        if (value.truncated) appendLine("系统有效项超过本次上限，载入并非全量")
    }.trimEnd()

    fun staticSummary(value: NativeStaticShortcuts.Scan): String {
        val d = value.diagnostics
        return when (d.status) {
            "pending" -> "静态声明：正在读取"
            "not_started", "disabled", "hidden" -> "静态声明：未查询"
            "busy" -> "静态声明：读取繁忙，本次未取得结果"
            "timeout" -> "静态声明：读取超时，结果未知"
            "query_failed", "failed" -> "静态声明：读取失败，结果未知"
            else -> when {
                d.resourceFailures > 0 -> "静态声明：${d.resourceFailures} 个元数据或资源读取失败"
                d.returnedActivities == 0 -> "静态声明：本次未查到可见启动组件"
                value.visibleLaunchers == 0 -> "静态声明：启动组件均被过滤，未读取声明"
                value.metadataFiles == 0 -> "静态声明：可见启动组件未提供快捷方式元数据"
                d.declaredCount == 0 -> "静态声明：已读取的文件中没有快捷方式声明"
                value.candidates.none { it.runnable } -> "静态声明：已读 ${d.declaredCount} 条，暂无可公开执行的入口"
                else -> "静态声明：已读 ${d.declaredCount} 条，可公开执行 ${value.candidates.count { it.runnable }} 项"
            }
        }
    }

    fun summary(data: SearchAppShortcuts.Data): String {
        val report = data.diagnostics
        val heading = if (data.rows.isNotEmpty()) "共 ${data.rows.size} 个入口"
            else if (data.standardPending) "正在读取此应用的快捷入口…"
            else "本次未读取到可用快捷入口"
        if (report == null) return (listOf(heading) + data.warnings).joinToString("\n")
        return listOfNotNull(heading, systemSummary(report.system), staticSummary(report.statics),
            if (report.locals.any { it.status != "completed" }) "部分本地来源未读取完整，详见读取诊断" else null,
            if (data.truncated) "达到读取上限，当前结果可能不完整" else null).joinToString("\n")
    }

    /** Only the selected package's metadata/counts; never a URI, Intent extra or search query. */
    fun text(owner: String, data: SearchAppShortcuts.Data?, loadProblem: String? = null): String = buildString {
        appendLine("Search 快捷入口读取诊断 v1")
        appendLine("目标应用：${clean(owner)}；Android API ${Build.VERSION.SDK_INT}")
        val report = data?.diagnostics
        loadProblem?.let { appendLine("本次加载：$it；未完成的来源数量未知") }
        if (report == null) {
            appendLine("尚无分来源快照；不能将未读取当成零项")
        } else {
            appendLine("开始时间：${DateFormat.getDateTimeInstance().format(Date(report.startedAt))}")
            appendLine("合并后显示：${data.rows.size} 项；标准来源仍待完成：${data.standardPending}")
            appendLine()
            appendLine(systemDetails(report.system))
            appendLine()
            val scan = report.statics
            val d = scan.diagnostics
            appendLine(staticSummary(scan))
            appendLine("静态状态：${d.status}")
            if (d.status == "completed") {
                appendLine("启动组件：返回 ${d.returnedActivities}，过滤 ${d.skippedActivities}，可读 ${scan.visibleLaunchers}")
                appendLine("元数据缺失 ${d.missingMetadata}；尝试读取文件 ${scan.metadataFiles}；资源失败 ${d.resourceFailures}")
                appendLine("已处理声明 ${d.declaredCount}；解析拒绝 ${d.rejectedDefinitions}；重复 ${d.duplicateCount}")
                appendLine("去重候选 ${scan.candidates.size}；受限 ${d.restrictedCount}；可执行 ${scan.candidates.count { it.runnable }}")
                if (scan.truncated) appendLine("静态扫描达到上限，计数仅包含已处理范围")
                d.restrictions.take(12).forEach {
                    appendLine("受限：${clean(it.label)} [${clean(it.id)}]：${reason(it.type)}")
                }
                appendLine("重复与受限可能重叠；静态直接启动权限与系统快捷方式权限不同")
            }
            appendLine()
            appendLine("本地补充来源（仅当前应用，跨来源合并前计数）")
            if (report.locals.isEmpty()) appendLine("本地来源未读取")
            report.locals.forEach { local ->
                appendLine("${localName(local.key)}：" + when (local.status) {
                    "read_failed" -> "读取失败，数量未知，原数据保留"
                    "blocked" -> "匹配 ${local.matched ?: "未知"}，规则库未读成功，暂不合并候选"
                    else -> "匹配 ${local.matched ?: "未知"}，可参与合并 ${local.eligible ?: "未知"}"
                })
            }
            appendLine("导入项与已保存/停用规则重合时不重复加入；上述计数不能直接相加为菜单总数")
        }
        append("范围：仅当前用户资料；读取诊断不启动目标应用。桌面可见不证明本次系统查询已返回。")
    }

    private fun clean(value: String) = value.filterNot { Character.isISOControl(it) }.take(160)
    private fun localName(key: String) = when (key) {
        "system_saved" -> "系统收藏"
        "static_saved" -> "静态收藏"
        "picked" -> "应用创建器保存"
        "configured" -> "手动/目录规则"
        "imported" -> "导入候选"
        else -> clean(key)
    }
    private fun reason(type: String) = when (type) {
        "target_not_exported" -> "目标组件未公开"
        "permission_required" -> "缺少目标要求的权限"
        "target_disabled" -> "目标应用或组件已停用"
        "ambiguous_target" -> "无法确定唯一目标"
        "invalid_definition" -> "声明不符合可执行规则"
        "duplicate_id" -> "声明 ID 重复"
        else -> "目标无法按普通权限确认（${clean(type)}）"
    }
}
