package dev.omniflow.omniflow

/**
 * Small, side-effect-free catalog. Core Router, settings and storage do not
 * appear here: they must remain available when every optional module is off.
 *
 * Installed means compiled into this APK, not a downloadable split. A module
 * becomes switchable only after all of its entry points and lifecycle paths
 * have been guarded.
 */
internal data class ModuleDefinition(
    val id: String,
    val title: String,
    val summary: String,
    val capabilities: Set<String>,
    val canDisable: Boolean = false
) {
    fun toWire(enabled: Boolean): Map<String, Any> = mapOf(
        "id" to id,
        "title" to title,
        "summary" to summary,
        "capabilities" to capabilities.sorted(),
        "installed" to true,
        "delivery" to "built_in",
        "canDisable" to canDisable,
        "enabled" to enabled
    )
}

internal object ModuleCatalog {
    const val BROWSER = "browser"

    val modules: List<ModuleDefinition> = listOf(
        ModuleDefinition(BROWSER, "浏览器", "网页浏览、正文阅读和网页脚本",
            setOf("web.open", "web.reader", "web.sniff"), canDisable = true),
        ModuleDefinition("media", "媒体", "播放器与离线下载", setOf("media.play", "media.download", "media.saved")),
        ModuleDefinition("rss", "RSS 与信息卡片", "订阅、阅读与信息卡片",
            setOf("feeds.read", "feeds.open_article", "cards.view")),
        ModuleDefinition("notes", "文件笔记", "Markdown 笔记与文件检索",
            setOf("notes.edit", "notes.save", "notes.read", "notes.search")),
        ModuleDefinition("todo", "待办提醒", "任务清单与本机提醒",
            setOf("tasks.manage", "tasks.create")),
        ModuleDefinition("ai", "AI", "API 对话与受控动作", setOf("ai.chat", "ai.summarize", "ai.extract_tasks")),
        ModuleDefinition("home", "桌面", "启动器、Widgets 与主页卡片",
            setOf("home.launch", "home.cards")),
        ModuleDefinition("actions", "动作中心", "可审阅的确定性动作",
            setOf("actions.review", "actions.execute"))
    )
    private val byId = modules.associateBy { it.id }

    fun find(id: String?): ModuleDefinition? = byId[id]

    fun sanitizedDisabled(disabled: Set<String>): Set<String> =
        disabled.filterTo(mutableSetOf()) { byId[it]?.canDisable == true }

    fun isEnabled(id: String, disabled: Set<String>): Boolean {
        val definition = byId[id] ?: return false
        return !definition.canDisable || id !in disabled
    }

    fun hasCapability(capability: String, disabled: Set<String>): Boolean =
        modules.any { capability in it.capabilities && isEnabled(it.id, disabled) }

    /**
     * Only fully wired modules can be disabled. No implicit installation,
     * data deletion, fallback to another module or legacy migration.
     */
    fun change(disabled: Set<String>, id: String?, enabled: Boolean?): Set<String> {
        val definition = find(id) ?: throw IllegalArgumentException("UNKNOWN_MODULE")
        require(definition.canDisable) { "MODULE_NOT_SWITCHABLE" }
        require(enabled != null) { "INVALID_MODULE_STATE" }
        val next = sanitizedDisabled(disabled).toMutableSet()
        if (enabled) next.remove(definition.id) else next.add(definition.id)
        return next
    }
}
