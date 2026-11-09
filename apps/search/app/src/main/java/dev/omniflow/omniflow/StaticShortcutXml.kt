package dev.omniflow.omniflow

/** Streaming metadata parser shared by Android resources and JVM XML fixture tests.
 * Resource resolution / typed <extra> values are delegated to the platform adapter.
 */
internal object StaticShortcutXml {
    enum class Event { START, END, OTHER, FINISH }
    interface Cursor {
        val event: Event
        val depth: Int
        val name: String
        fun next(): Event
        fun text(attribute: String): String?
        fun literal(attribute: String): String?
        fun boolean(attribute: String, default: Boolean): Boolean
        fun resource(attribute: String): Int
        fun extra(): Pair<String, StaticShortcutPolicy.Value>
    }
    data class Result(val definitions: List<StaticShortcutPolicy.Definition>, val rejected: Int,
                      val truncated: Boolean, val notes: List<String>,
                      val declaredCount: Int = definitions.size + rejected, val duplicateCount: Int = 0)

    fun parse(cursor: Cursor, cancelled: () -> Unit = {}): Result {
        val definitions = mutableListOf<StaticShortcutPolicy.Definition>()
        val seen = hashSetOf<String>()
        val notes = mutableListOf<String>()
        var events = 0
        var rejected = 0
        var duplicates = 0
        var truncated = false
        fun advance(): Event {
            cancelled()
            check(++events <= StaticShortcutPolicy.MAX_XML_EVENTS) { "快捷方式 XML 超过事件上限" }
            val next = cursor.next()
            check(cursor.depth <= 32) { "快捷方式 XML 嵌套过深" }
            return next
        }
        fun skip() {
            val depth = cursor.depth
            while (advance() != Event.FINISH) if (cursor.event == Event.END && cursor.depth == depth) return
            error("快捷方式 XML 意外结束")
        }
        fun readIntent(): StaticShortcutPolicy.IntentSpec {
            val start = cursor.depth
            val action = cursor.text("action").orEmpty()
            val pkg = cursor.text("targetPackage")
            val cls = cursor.text("targetClass")
            val data = cursor.text("data")
            val mime = cursor.text("mimeType")
            val categories = mutableListOf<String>()
            val extras = linkedMapOf<String, StaticShortcutPolicy.Value>()
            while (advance() != Event.FINISH) {
                if (cursor.event == Event.END && cursor.depth == start)
                    return StaticShortcutPolicy.IntentSpec(action, pkg, cls, data, mime, categories, extras)
                if (cursor.event != Event.START) continue
                check(cursor.depth == start + 1) { "无效的 Intent 子元素层级" }
                when (cursor.name) {
                    "category" -> {
                        check(categories.size < 16) { "Intent 分类过多" }
                        categories += cursor.text("name").orEmpty(); skip()
                    }
                    "extra" -> {
                        check(extras.size < StaticShortcutPolicy.MAX_EXTRAS) { "Intent 参数过多" }
                        val (key, value) = cursor.extra()
                        check(!extras.containsKey(key)) { "重复 Intent 参数名" }
                        extras[key] = value; skip()
                    }
                    else -> error("不支持的 Intent 子元素：${cursor.name}")
                }
            }
            error("Intent XML 意外结束")
        }
        fun readShortcut(): StaticShortcutPolicy.Definition {
            val depth = cursor.depth
            // shortcutId is a literal in the Android contract, not a localized resource.
            val id = cursor.literal("shortcutId").orEmpty()
            val label = cursor.text("shortcutShortLabel").orEmpty()
            val longLabel = cursor.text("shortcutLongLabel")
            val enabled = cursor.boolean("enabled", true)
            val icon = cursor.resource("icon")
            val intents = mutableListOf<StaticShortcutPolicy.IntentSpec>()
            while (advance() != Event.FINISH) {
                if (cursor.event == Event.END && cursor.depth == depth)
                    return StaticShortcutPolicy.Definition(id, label, longLabel, enabled, icon, intents)
                if (cursor.event != Event.START) continue
                check(cursor.depth == depth + 1) { "无效的快捷方式子元素层级" }
                if (cursor.name == "intent") {
                    check(intents.size < StaticShortcutPolicy.MAX_INTENTS) { "Intent 栈超过安全上限" }
                    intents += readIntent()
                } else skip() // shortcut categories/capabilities do not modify the Intent stack.
            }
            error("快捷方式 XML 意外结束")
        }
        while (cursor.event != Event.START) {
            if (advance() == Event.FINISH) return Result(emptyList(), 0, false, emptyList())
        }
        check(cursor.name == "shortcuts" && cursor.depth == 1) { "根元素不是 shortcuts" }
        var count = 0
        while (advance() != Event.FINISH) {
            if (cursor.event == Event.END && cursor.depth == 1) break
            if (cursor.event != Event.START) continue
            check(cursor.depth == 2) { "无效的快捷方式根层级" }
            if (cursor.name != "shortcut") { skip(); continue }
            if (count >= StaticShortcutPolicy.MAX_FILE_ROWS) { truncated = true; break }
            count++
            val shortcutDepth = cursor.depth
            try {
                val value = readShortcut()
                check(StaticShortcutPolicy.validText(value.id, 1024) &&
                    StaticShortcutPolicy.validText(value.label, 200)) { "快捷方式 ID 或名称无效" }
                if (!seen.add(value.id)) { duplicates++; error("声明文件中存在重复快捷方式 ID") }
                definitions += value
            } catch (error: IllegalArgumentException) {
                rejected++
                if (notes.size < 6) notes += error.message.orEmpty().take(160)
                // Attribute adapters report malformed rows as IllegalArgumentException.
                while (!(cursor.event == Event.END && cursor.depth == shortcutDepth)) {
                    if (advance() == Event.FINISH) throw error
                }
            } catch (error: IllegalStateException) {
                rejected++
                if (notes.size < 6) notes += error.message.orEmpty().take(160)
                // A budget violation terminates this file instead of an unbounded recovery loop.
                if (events >= StaticShortcutPolicy.MAX_XML_EVENTS || cursor.depth > 32) {
                    truncated = true; break
                }
                while (!(cursor.event == Event.END && cursor.depth == shortcutDepth)) {
                    if (advance() == Event.FINISH) throw error
                }
            }
        }
        return Result(definitions, rejected, truncated, notes, count, duplicates)
    }
}
