package dev.omniflow.omniflow

/**
 * Small, side-effect-free catalog. Core Router, settings and storage do not
 * appear here: they must remain available when every optional module is off.
 *
 * Installed means built into the base or registered by the signed ZIP installer (reverified before execution). A module
 * becomes switchable only after all of its entry points and lifecycle paths
 * have been guarded.
 */
data class ModuleDefinition(
    val id: String,
    val title: String,
    val summary: String,
    val capabilities: Set<String>,
    val canDisable: Boolean = false
) {
    fun toWire(enabled: Boolean, installed: Boolean = true,
               delivery: String = if (installed) "built_in" else "not_installed",
               switchable: Boolean = canDisable): Map<String, Any> = mapOf(
        "id" to id,
        "title" to title,
        "summary" to summary,
        "capabilities" to capabilities.sorted(),
        "capabilityApiVersion" to ModuleCapabilityProtocolV1.VERSION,
        "installed" to installed,
        "delivery" to delivery,
        "canDisable" to switchable,
        "enabled" to enabled
    )
}

object ModuleCatalog {
    const val BROWSER = "browser"

    val modules: List<ModuleDefinition> = listOf(
        ModuleDefinition(BROWSER, "浏览器", "网页浏览、正文阅读和网页脚本",
            setOf("web.open", "web.reader", "media.sniff"), canDisable = true),
        ModuleDefinition("media", "媒体", "播放器与离线下载", setOf("media.play", "media.download", "media.library", "media.saved_candidates")),
        ModuleDefinition("rss", "RSS 与信息卡片", "订阅、阅读与信息卡片",
            setOf("feeds.read", "cards.view")),
        ModuleDefinition("notes", "文件笔记", "Markdown 笔记与文件检索",
            setOf("notes.edit", "notes.search")),
        ModuleDefinition("todo", "待办提醒", "任务清单与本机提醒",
            setOf("tasks.manage", "tasks.remind")),
        ModuleDefinition("ai", "AI", "API 对话与受控动作", setOf("ai.chat", "ai.process")),
        ModuleDefinition("home", "桌面", "启动器、Widgets 与主页卡片",
            setOf("home.launch", "widgets.host")),
        ModuleDefinition("actions", "动作中心", "可审阅的确定性动作",
            setOf("actions.review"))
    )
    private val byId = modules.associateBy { it.id }
    val builtInSwitchableIds: Set<String> = modules.filter { it.canDisable }.mapTo(linkedSetOf()) { it.id }

    fun find(id: String?): ModuleDefinition? = byId[id]

    fun sanitizedDisabled(disabled: Set<String>, switchableIds: Set<String> = builtInSwitchableIds): Set<String> =
        disabled.filterTo(mutableSetOf()) { it in byId && it in switchableIds }

    fun isEnabled(id: String, disabled: Set<String>, switchableIds: Set<String> = builtInSwitchableIds): Boolean {
        if (id !in byId) return false
        return id !in switchableIds || id !in disabled
    }

    fun hasCapability(capability: String, disabled: Set<String>): Boolean =
        modules.any { capability in it.capabilities && isEnabled(it.id, disabled) }

    /**
     * Only fully wired modules can be disabled. No implicit installation,
     * data deletion, fallback to another module or legacy migration.
     */
    fun change(disabled: Set<String>, id: String?, enabled: Boolean?,
               switchableIds: Set<String> = builtInSwitchableIds): Set<String> {
        val definition = find(id) ?: throw IllegalArgumentException("UNKNOWN_MODULE")
        require(definition.id in switchableIds) { "MODULE_NOT_SWITCHABLE" }
        require(enabled != null) { "INVALID_MODULE_STATE" }
        val next = sanitizedDisabled(disabled, switchableIds).toMutableSet()
        if (enabled) next.remove(definition.id) else next.add(definition.id)
        return next
    }
}
