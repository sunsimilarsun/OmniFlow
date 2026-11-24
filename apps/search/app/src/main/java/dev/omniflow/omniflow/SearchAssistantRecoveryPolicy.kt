package dev.omniflow.omniflow

/** Presentation decisions from observed state; never treats a role or an unknown read as a grant. */
internal object SearchAssistantRecoveryPolicy {
    data class Guidance(val kind: String, val title: String, val message: String,
                        val reselectionSteps: String = "")

    fun describe(state: SearchAssistantAccess.State?): Guidance = when {
        state == null -> Guidance("checking", "正在检查助手状态", "正在读取系统选择、语音服务匹配和快捷方式读取资格。")
        state.roleQueryFailed || state.voiceQueryFailed -> Guidance("unknown", "助手状态暂未确认",
            "系统状态查询失败，请刷新重试；目前不能判断是否需要重新选择。")
        state.needsReselection -> Guidance("reselect", "助手已选择，系统服务尚未切换",
            when {
                state.hostGranted -> "当前已有快捷方式读取资格；系统语音服务仍未与 Search 匹配。"
                state.hostStatus == "host_permission_required" -> "系统已记录你选择 Search，但语音服务尚未切换，快捷入口读取资格尚未生效。请在系统设置中重新选择。"
                else -> "系统已记录你选择 Search，但语音服务尚未切换；快捷方式读取资格暂未确认。可在系统设置中重新选择，再检查读取资格。"
            },
            "1. 打开系统助手设置，先选择“无”或原来的助手。\n" +
                "2. 再选择“OmniFlow Search”。\n" +
                "3. 返回此页，自动检查系统语音服务匹配和快捷方式读取资格；快捷入口会重新读取。")
        state.hostGranted -> Guidance("ready", "快捷方式读取已可用",
            if (state.voiceActive) "系统语音服务已匹配，且已获得快捷方式读取资格。"
            else "系统已授予快捷方式读取资格。")
        state.hostStatus in setOf("query_failed", "service_unavailable", "user_locked") ->
            Guidance("unknown", "快捷方式读取资格暂未确认", "系统服务当前无法完成检查，请解锁设备后刷新重试。")
        state.hostStatus == "unsupported" -> Guidance("unsupported", "此系统不支持系统快捷方式读取",
            "默认助手选择可以保留；其他公开或已保存入口仍可使用。")
        state.voiceActive -> Guidance("waiting_host", "语音服务已匹配，读取资格尚未获得",
            "系统语音服务已与 Search 匹配；快捷方式读取资格仍需系统另行授予，返回后会继续检查。")
        else -> Guidance("not_selected", "尚未选择 Search 为助手", "普通搜索仍可使用；可通过系统页面选择默认助手。")
    }
}
