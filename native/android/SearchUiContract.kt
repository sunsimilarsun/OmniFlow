package dev.omniflow.omniflow

/** v0.12 preferences. No Android, IO, permissions, or demo/sample identities. */
enum class OmniThemeMode(val wire: String) {
    LIGHT("light"), AUTO("auto"), DARK("dark");
    fun isDark(systemDark: Boolean) = this == DARK || this == AUTO && systemDark
    companion object {
        fun parse(value: String): OmniThemeMode = values().firstOrNull { it.wire == value }
            ?: throw IllegalArgumentException("无效外观模式")
    }
}

data class SearchScopes(
    val apps: Boolean = true, val contacts: Boolean = true, val calendar: Boolean = true,
    val content: Boolean = true, val memos: Boolean = true, val todos: Boolean = true,
) {
    fun allows(kind: String) = when (kind) {
        "app", "shortcut", "configured_shortcut", "setting" -> apps
        "calculator" -> true
        "contact" -> contacts
        "calendar" -> calendar
        "content" -> content
        "memo" -> memos
        "todo" -> todos
        else -> false
    }
}

data class SearchUiPreferences(
    val theme: OmniThemeMode = OmniThemeMode.AUTO,
    val defaultRuleId: String? = null,
    val scopes: SearchScopes = SearchScopes(),
    val sourceIcons: Map<String, String> = emptyMap(),
    val showSourceLabels: Boolean = true,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "schemaVersion" to 1, "theme" to theme.wire, "defaultRuleId" to defaultRuleId,
        "scopes" to mapOf("apps" to scopes.apps, "contacts" to scopes.contacts,
            "calendar" to scopes.calendar, "content" to scopes.content,
            "memos" to scopes.memos, "todos" to scopes.todos), "sourceIcons" to sourceIcons.toMap(),
        "showSourceLabels" to showSourceLabels,
    )
    companion object {
        val iconNames = setOf("app", "globe", "search", "compass", "bookmark", "chat", "grid", "rss", "zap")
        fun parse(raw: Map<*, *>): SearchUiPreferences {
            require(raw["schemaVersion"] == 1) { "不支持的搜索外观版本" }
            require(raw.keys.all { it in setOf("schemaVersion", "theme", "defaultRuleId", "scopes", "sourceIcons", "showSourceLabels") })
            val labelSetting = raw["showSourceLabels"]
            require(!raw.containsKey("showSourceLabels") || labelSetting is Boolean) {
                "来源名称偏好格式必须是布尔值"
            }
            val rawTheme = raw["theme"]
            require(rawTheme is String) { "缺少外观模式" }
            val theme = OmniThemeMode.parse(rawTheme)
            val rawId = raw["defaultRuleId"]
            require(rawId == null || rawId is String && rawId.isNotBlank() && rawId.length <= 200)
            val scopes = raw["scopes"] as? Map<*, *>
                ?: throw IllegalArgumentException("搜索范围格式无效")
            require(scopes.keys.all {
                it in setOf("apps", "contacts", "calendar", "content", "memos", "todos")
            })
            fun flag(k: String): Boolean {
                val value = scopes[k]
                require(value is Boolean) { "搜索范围必须为布尔值" }; return value
            }
            // Old schema-v1 preferences lack these additive scopes. Preserve user data,
            // and enable only the new sources whose backing providers are available.
            fun newFlag(k: String): Boolean = if (scopes.containsKey(k)) flag(k) else true
            val icons = raw["sourceIcons"] as? Map<*, *>
                ?: throw IllegalArgumentException("来源图标格式无效")
            require(icons.size <= 200)
            val checked = icons.entries.associate { (key, value) ->
                require(key is String && key.isNotBlank() && key.length <= 200)
                require(value is String && SourceIconSpec.parse(value) != null) { "无效来源图标" }
                key to value
            }
            return SearchUiPreferences(theme, rawId as? String,
                SearchScopes(flag("apps"), flag("contacts"), flag("calendar"),
                    newFlag("content"), newFlag("memos"), if (scopes.containsKey("todos")) flag("todos") else true),
                checked, labelSetting as? Boolean ?: true)
        }
    }
}

/** Schema-v1 keeps its String map and the existing preferences JVM constructor. */
data class SourceIconSpec(val kind: String, val packageName: String? = null,
                          val resource: String? = null) {
    companion object {
        private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val resourcePattern = Regex("[a-z][a-z0-9_]{0,127}")
        fun validPackage(value: String) = value.length <= 200 && packagePattern.matches(value)
        fun validResource(value: String) = resourcePattern.matches(value)
        fun parse(value: String?): SourceIconSpec? {
            if (value == null || value.length > 335) return null
            if (value in SearchUiPreferences.iconNames) return SourceIconSpec("glyph", resource = value)
            val parts = value.split(':')
            if (parts.size !in 2..3 || !validPackage(parts[1])) return null
            return when {
                parts[0] == "app" && parts.size == 2 -> SourceIconSpec("app", parts[1])
                parts[0] == "pack" && parts.size == 2 -> SourceIconSpec("pack", parts[1])
                parts[0] == "pack" && parts.size == 3 && validResource(parts[2]) ->
                    SourceIconSpec("pack", parts[1], parts[2])
                else -> null
            }
        }
    }
}

/** Temporary selection never mutates the saved default. Removed/disabled default
 * is displayed as unavailable, not silently replaced on execution. */
object SearchSelectionPolicy {
    fun initial(defaultId: String?, legacyId: String?, enabledIds: List<String>): String? {
        if (defaultId != null) return defaultId // keep invalid configured target explicit
        return legacyId?.takeIf { it in enabledIds } ?: enabledIds.firstOrNull()
    }
    fun selected(id: String?, enabledIds: List<String>): String? =
        id?.takeIf { it in enabledIds }
}

/** Coordinates are all dp, except in native Insets adapter (converted there).
 * The host is already resized by IME: do not add keyboard height a second time. */
/** Visual geometry only: source selection and accessibility stay independent. */
object SourceDockPresentation {
    fun showTopName(showLabels:Boolean, screenWidthDp:Int):Boolean =
        showLabels && screenWidthDp>=400
    fun dockHeightDp(showLabels:Boolean):Int = if(showLabels)79 else 65
}
object SearchLayoutPolicy {
    const val BAR_HEIGHT_DP = 60
    const val BAR_RADIUS_DP = 20
    const val RESULT_RADIUS_DP = 18
    const val RESULT_GAP_DP = 10
    const val SOURCE_HEIGHT_DP = 79
    const val TOUCH_DP = 48
    fun consumesTap(dx: Float, dy: Float, slop: Float): Boolean =
        slop >= 0 && dx * dx + dy * dy <= slop * slop
}

data class BrowserUiState(
    val search: Boolean = false, val menu: Boolean = false, val chromeHidden: Boolean = false,
) {
    fun openSearch(allActions: Boolean) = copy(search = true, menu = allActions, chromeHidden = false)
    fun closeSearch() = BrowserUiState()
    fun toggleMenu() = copy(menu = !menu, chromeHidden = false)
    fun back(): BrowserUiState? = when {
        menu -> copy(menu = false)
        search -> closeSearch()
        else -> null // web history owns the next Back
    }
    fun scrolled(delta: Int, atTop: Boolean): BrowserUiState = when {
        search || menu -> this
        atTop || delta <= -13 -> copy(chromeHidden = false)
        delta >= 18 -> copy(chromeHidden = true)
        else -> this
    }
}

data class BrowserGestureSettings(
    val distanceDp: Int = 64, val edgeDp: Int = 80,
    val down: String = "refresh", val right: String = "prev",
    val left: String = "next", val up: String = "search",
) {
    init {
        require(distanceDp in 45..110 && edgeDp in 60..110)
        require(listOf(down,right,left,up).all { it in actions })
    }
    fun action(direction: String) = when(direction){"down"->down;"right"->right;"left"->left;"up"->up;else->"none"}
    companion object {val actions=setOf("refresh","prev","next","search","reader","media","tabs","none")}
}
object BrowserGesturePolicy {
    fun classify(dx:Float,dy:Float,footer:Boolean,atTop:Boolean,left:Boolean,right:Boolean,
                 webSafe:Boolean,settings:BrowserGestureSettings): String? {
        val distance=settings.distanceDp
        if(footer)return if(dy<=-distance&&-dy>kotlin.math.abs(dx)*1.25)"up" else null
        if(!webSafe)return null
        if(kotlin.math.abs(dx)>=distance&&kotlin.math.abs(dx)>kotlin.math.abs(dy)*1.4){
            if(dx>0&&left)return "right"
            if(dx<0&&right)return "left"
        }
        if(dy>=distance&&dy>kotlin.math.abs(dx)*1.35&&atTop)return "down"
        return null
    }
}
