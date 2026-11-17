package dev.omniflow.omniflow

/** Presentation keys only; never store a target, permission, Intent or executable action. */
internal object SearchButtonIconPolicy {
    val controls = linkedMapOf(
        "button:clear" to "清空输入", "button:menu" to "搜索菜单",
        "button:manage" to "来源管理", "button:ai" to "AI 交接（能力可用时显示）"
    )
    val categories = linkedMapOf(
        "category:all" to "全部", "category:app" to "应用", "category:shortcut" to "快捷方式",
        "category:contact" to "联系人", "category:calendar" to "日程", "category:setting" to "设置"
    )
    val targets: Map<String, String> = controls + categories
    /** Trusted native defaults, not additions to the persisted user-selectable icon schema. */
    fun defaultGlyph(key: String): String? = when (key) {
        "button:clear" -> "close"
        "button:menu" -> "more"
        "button:manage" -> "settings"
        "button:ai" -> "sparkle"
        else -> null // Category labels remain text-only until explicitly customized.
    }
    // Read old presentation keys without showing removed controls or discarding user settings.
    private val acceptedKeys = targets.keys + setOf("button:assistant", "button:root")
    fun validate(icons: Map<String, String>): Map<String, String> {
        require(icons.size <= acceptedKeys.size && icons.keys.all { it in acceptedKeys }) { "按钮图标身份无效，原设置未改动" }
        icons.values.forEach { value ->
            val spec = SourceIconSpec.parse(value) ?: error("图标格式无效")
            // A button is not an app target; automatic icon-pack mappings have no meaning here.
            require(spec.kind != "pack" || spec.resource != null) { "请选择图标包中的具体图标" }
        }
        return icons.toMap()
    }
    fun changed(current: Map<String, String>, key: String, expected: String?, value: String?): Map<String, String> {
        require(key in targets) { "按钮已不存在" }
        require(current[key] == expected) { "图标已在另一页面改变，请刷新后重试" }
        return validate(current.toMutableMap().apply { if (value == null) remove(key) else put(key, value) })
    }
}
