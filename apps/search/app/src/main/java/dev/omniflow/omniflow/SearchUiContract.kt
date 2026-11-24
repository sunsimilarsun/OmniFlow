package dev.omniflow.omniflow

internal object SearchRuleLimits {
    const val COUNT = 1024
    const val BYTES = 2 * 1024 * 1024
    const val APPEARANCE_BYTES = 512 * 1024
}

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
    val apps: Boolean = true, val contacts: Boolean = false, val calendar: Boolean = false,
    val content: Boolean = false, val memos: Boolean = false, val todos: Boolean = false,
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
        val iconNames = setOf("app", "globe", "search", "compass", "bookmark", "chat", "grid", "rss", "zap", "google", "bing", "bilibili", "zhihu")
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
            fun newFlag(k: String): Boolean = if (scopes.containsKey(k)) flag(k) else false
            val icons = raw["sourceIcons"] as? Map<*, *>
                ?: throw IllegalArgumentException("来源图标格式无效")
            require(icons.size <= SearchRuleLimits.COUNT)
            val checked = icons.entries.associate { (key, value) ->
                require(key is String && key.isNotBlank() && key.length <= 200)
                require(value is String && SourceIconSpec.parse(value) != null) { "无效来源图标" }
                key to value
            }
            return SearchUiPreferences(theme, rawId as? String,
                SearchScopes(flag("apps"), flag("contacts"), flag("calendar"),
                    newFlag("content"), newFlag("memos"), if (scopes.containsKey("todos")) flag("todos") else false),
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
            if (value.startsWith("asset:")) return value.removePrefix("asset:")
                .takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                ?.let { SourceIconSpec("asset", resource = it) }
            if (value.startsWith("text:")) return SearchIconTextSpec.parse(value)
                ?.let { SourceIconSpec("text", resource = value) }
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

/** Portable, bounded text icon. The full Unicode string is retained; never truncate an emoji. */
data class SearchIconTextSpec(
    val text: String,
    val foreground: Int = -1,
    val background: Int = 0xff4466aa.toInt(),
    val shape: String = "round",
    val scale: Int = 68
) {
    init {
        require(text.isNotBlank() && text.length <= 64 &&
            text.toByteArray(Charsets.UTF_8).size <= 128) { "图标文字过长或为空，请减少完整文字或表情" }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            require(!c.isISOControl() && c !in '\u202a'..'\u202e' && c !in '\u2066'..'\u2069') {
                "图标文字不能包含控制字符"
            }
            if (c.isHighSurrogate()) {
                require(i + 1 < text.length && text[i + 1].isLowSurrogate()) { "图标文字含不完整字符" }
                i += 2
            } else {
                require(!c.isLowSurrogate()) { "图标文字含不完整字符" }; i++
            }
        }
        require(shape in setOf("none", "square", "round", "circle") && scale in 25..90 &&
            foreground ushr 24 != 0) { "图标样式无效" }
    }
    fun encode(): String = "text:v1." + hexColor(foreground) + "." + hexColor(background) +
        "." + shape + "." + scale + "." +
        text.toByteArray(Charsets.UTF_8).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    companion object {
        private fun hexColor(value: Int) = (value.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
        fun parse(value: String): SearchIconTextSpec? = runCatching {
            require(value.startsWith("text:") && value.length <= 335)
            val parts = value.removePrefix("text:").split('.')
            require(parts.size == 6 && parts[0] == "v1")
            fun color(raw: String): Int {
                require(raw.length == 8 && raw.all { it in '0'..'9' || it in 'a'..'f' })
                return raw.toLong(16).toInt()
            }
            val raw = parts[5]
            require(raw.length in 2..256 && raw.length % 2 == 0 &&
                raw.all { it in '0'..'9' || it in 'a'..'f' })
            val bytes = ByteArray(raw.length / 2) { raw.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            SearchIconTextSpec(text, color(parts[1]), color(parts[2]), parts[3], parts[4].toInt())
                .also { require(it.encode() == value) }
        }.getOrNull()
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

