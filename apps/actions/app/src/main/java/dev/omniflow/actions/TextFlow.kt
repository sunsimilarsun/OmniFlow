package dev.omniflow.actions

import java.net.URI
import java.util.UUID

/**
 * An ordered, finite set of local transformations. Both the editor and the
 * durable template decoder use this registry. No interpreter or user regex.
 */
enum class Operation(val key: String, val title: String, val help: String) {
    TRIM("trim", "修剪首尾空白", "去掉每行两端的空格和制表符"),
    COMPACT("compact", "合并连续空格", "把行内连续空白变成一个空格"),
    NON_EMPTY("nonempty", "移除空行", "删除只含空白的行"),
    UNIQUE("unique", "去除重复行", "保留第一次出现的行，区分大小写"),
    LIST_MARKS("marks", "移除列表标记", "去掉行首的序号、项目符号和复选框"),
    LINKS("links", "提取网址", "保留 HTTP 或 HTTPS 网址，每行一条"),
    EMAILS("emails", "提取邮箱", "提取常用英文邮箱地址，每行一条"),
    KEEP("keep", "按关键词筛选", "保留包含指定文字的行，忽略大小写");

    companion object {
        fun fromKey(value: String) = entries.firstOrNull { it.key == value }
    }
}

data class Step(val operation: Operation, val keyword: String = "", val enabled: Boolean = true) {
    val detail: String get() = if (operation == Operation.KEEP) "包含「$keyword」的行" else operation.help
}

data class Preset(val name: String, val steps: List<Step>)

object Presets {
    val tidy = Preset("整理文本", listOf(Step(Operation.TRIM), Step(Operation.NON_EMPTY), Step(Operation.UNIQUE)))
    val choices = listOf(
        tidy,
        Preset("提取网址", listOf(Step(Operation.LINKS), Step(Operation.UNIQUE))),
        Preset("提取邮箱", listOf(Step(Operation.EMAILS), Step(Operation.UNIQUE))),
        Preset("整理清单", listOf(Step(Operation.TRIM), Step(Operation.LIST_MARKS),
            Step(Operation.NON_EMPTY), Step(Operation.UNIQUE))),
        Preset("筛选待办", listOf(Step(Operation.KEEP, "待办"), Step(Operation.TRIM), Step(Operation.UNIQUE)))
    )
    const val SAMPLE = "  清晨，白鹭走过浅滩。  \n\n清晨，白鹭走过浅滩。\n  待办：整理观察记录\n资料：https://example.org/wetland\n联系：bird@example.org"
}

data class Stage(val ordinal: Int, val step: Step, val before: Int, val after: Int, val changed: Boolean)
data class Transformation(val result: String, val stages: List<Stage>)
class InvalidFlow(val reason: String) : IllegalArgumentException(reason)

object TextFlow {
    const val MAX_TEXT = 16_000
    const val MAX_STEPS = 8
    const val MAX_KEYWORD = 64
    const val MAX_NAME = 30
    const val MAX_SAVED = 40

    private val spaces = Regex("[\\p{Zs}\\t]+")
    private val markers = Regex("""^\s*(?:(?:(?:[-*+•·▪◦]|\d{1,4}[.)])[ \t]+|\d{1,4}、[ \t]*)(?:(?:\[[ xX]\]|[☐☑✓])[ \t]*)?|(?:\[[ xX]\]|[☐☑✓])[ \t]*)""")
    private val urls = Regex("""(?i)(?<![a-z0-9])https?://[^\s\p{Z}\p{Cc}<>"‘’“”《》「」【】、。，；：！？（）]+""")
    private val emails = Regex(
        """(?i)(?<![a-z0-9._%+\-])([a-z0-9._%+\-]{1,64})@([a-z0-9\-]{1,63}(?:\.[a-z0-9\-]{1,63}){1,20})(?![a-z0-9_\-]|\.[a-z0-9])"""
    )
    private val closing = mapOf(')' to '(', ']' to '[', '}' to '{')
    private val endings = setOf('.', ',', ';', ':', '!', '?', '\'')
    private val breaks = setOf('\r', '\n', '\u0000', '\u2028', '\u2029')

    fun cleanName(name: String): String {
        val value = name.trim()
        if (value.isBlank() || value.length > MAX_NAME || value.any { it in breaks || it.isISOControl() })
            throw InvalidFlow("请输入 1 至 $MAX_NAME 个字符的单行名称。")
        return value
    }

    fun validate(steps: List<Step>, requireEnabled: Boolean = true) {
        if (steps.isEmpty() || steps.size > MAX_STEPS) throw InvalidFlow("请添加 1 至 $MAX_STEPS 个步骤。")
        if (requireEnabled && steps.none { it.enabled }) throw InvalidFlow("请至少勾选一个步骤。")
        steps.forEach { step ->
            if (step.operation == Operation.KEEP) {
                if (step.keyword.isBlank() || step.keyword.length > MAX_KEYWORD ||
                    step.keyword.any { it in breaks || it.isISOControl() })
                    throw InvalidFlow("请输入 1 至 $MAX_KEYWORD 个字符的单行关键词。")
            } else if (step.keyword.isNotEmpty()) {
                throw InvalidFlow("当前步骤不接受关键词。")
            }
        }
    }

    fun inputError(text: String): String? = when {
        text.length > MAX_TEXT -> "原文超过 $MAX_TEXT 个字符，请缩短后重试。"
        '\u0000' in text -> "原文含有无法处理的空字符，请删除后重试。"
        text.isBlank() -> "请先输入或粘贴文字。"
        else -> null
    }

    fun run(input: String, steps: List<Step>): Transformation {
        inputError(input)?.let { throw InvalidFlow(it) }
        validate(steps)
        var value = input
        val trace = mutableListOf<Stage>()
        steps.forEachIndexed { index, step ->
            if (!step.enabled) return@forEachIndexed
            val before = value
            value = process(before, step)
            if (value.isBlank()) throw InvalidFlow("第 ${index + 1} 步「${step.operation.title}」没有可用结果。请调整步骤，原文未改动。")
            if (value.length > MAX_TEXT) throw InvalidFlow("处理后的文字过长，原文未改动。")
            trace += Stage(index + 1, step, before.length, value.length, before != value)
        }
        return Transformation(value, trace)
    }

    private fun process(text: String, step: Step): String = when (step.operation) {
        Operation.TRIM -> text.lineSequence().joinToString("\n") { it.trim() }
        Operation.COMPACT -> spaces.replace(text, " ")
        Operation.NON_EMPTY -> text.lineSequence().filterNot { it.isBlank() }.joinToString("\n")
        Operation.UNIQUE -> text.lineSequence().distinct().joinToString("\n")
        Operation.LIST_MARKS -> text.lineSequence().joinToString("\n") { markers.replaceFirst(it, "") }
        Operation.KEEP -> text.lineSequence().filter { it.contains(step.keyword, ignoreCase = true) }.joinToString("\n")
        Operation.LINKS -> urls.findAll(text).mapNotNull { link(it.value) }.joinToString("\n")
        Operation.EMAILS -> emails.findAll(text).mapNotNull { match ->
            val account = match.groupValues[1]
            val host = match.groupValues[2]
            val suffix = host.substringAfterLast('.')
            if (account.startsWith('.') || account.endsWith('.') || ".." in account ||
                host.length > 253 || match.value.length > 254 || suffix.length !in 2..63 ||
                !suffix.all { it.isLetter() } || host.split('.').any { it.startsWith('-') || it.endsWith('-') }) null
            else match.value
        }.joinToString("\n")
    }

    // URI is a parser only. Preserve literal content and balanced parentheses, never visit it.
    private fun link(raw: String): String? {
        var end = raw.length
        val excess = closing.mapValues { (close, open) -> raw.count { it == close } - raw.count { it == open } }.toMutableMap()
        while (end > 0) {
            val char = raw[end - 1]
            if (char in endings) end--
            else if ((excess[char] ?: 0) > 0) {
                excess[char] = excess.getValue(char) - 1
                end--
            } else break
        }
        val value = raw.substring(0, end)
        val parsed = try { URI(value) } catch (_: java.net.URISyntaxException) { return null }
        return value.takeIf { !parsed.host.isNullOrBlank() && parsed.rawUserInfo == null && parsed.port in -1..65535 }
    }
}

data class Editor(
    val raw: String = "",
    val steps: List<Step> = Presets.tidy.steps,
    val name: String = Presets.tidy.name,
    val savedId: String? = null,
    val savedVersion: Long = 0,
    val modified: Boolean = false,
    val sample: Boolean = false
)

data class Review(val id: String, val revision: Long, val source: Editor, val output: Transformation)
class ShareApproval internal constructor(val nonce: String, val review: Review)

/** In-memory session. Nothing here is serialised into the template database. */
class Workspace {
    private val undoStack = ArrayDeque<Editor>()
    private val redoStack = ArrayDeque<Editor>()
    private var typing = false
    private var revision = 0L
    private var approval: ShareApproval? = null
    var editor = Editor()
        private set
    var review: Review? = null
        private set
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun type(value: String) {
        if (value == editor.raw) return
        if (!typing) push(undoStack, editor)
        typing = true
        redoStack.clear()
        setEditor(editor.copy(raw = value, sample = false))
    }

    fun replaceInput(value: String, sample: Boolean = false) = edit(editor.copy(raw = value, sample = sample))
    fun setSteps(value: List<Step>) {
        if (value.isNotEmpty()) TextFlow.validate(value, requireEnabled = false)
        edit(editor.copy(steps = value.toList(), modified = true))
    }
    fun load(preset: Preset, id: String? = null, version: Long = 0L) =
        edit(editor.copy(name = preset.name, steps = preset.steps.toList(), savedId = id, savedVersion = version, modified = false))

    fun markSaved(id: String, version: Long, name: String) {
        typing = false
        setEditor(editor.copy(savedId = id, savedVersion = version, name = name, modified = false))
    }

    fun renameSaved(version: Long, name: String) {
        typing = false
        setEditor(editor.copy(savedVersion = version, name = name))
    }

    fun releaseTemplate(id: String) {
        if (editor.savedId == id) setEditor(editor.copy(savedId = null, savedVersion = 0, modified = true))
    }

    fun undo(): Boolean = move(undoStack, redoStack)
    fun redo(): Boolean = move(redoStack, undoStack)

    fun preview(): Review {
        cancel()
        val result = TextFlow.run(editor.raw, editor.steps)
        return Review(UUID.randomUUID().toString(), revision, editor, result).also { review = it }
    }

    fun cancel() {
        typing = false
        approval = null
        review = null
    }

    private fun current(value: Review) = value === review && value.revision == revision && value.source == editor
    fun apply(value: Review): Boolean {
        if (!current(value) || value.output.result == editor.raw) return false
        edit(editor.copy(raw = value.output.result))
        return true
    }

    fun requestShare(value: Review): ShareApproval? {
        if (!current(value)) return null
        return ShareApproval(UUID.randomUUID().toString(), value).also { approval = it }
    }

    fun discardApproval(value: ShareApproval? = null) {
        if (value == null || value === approval) approval = null
    }
    fun consumeShare(value: ShareApproval): String? {
        if (approval !== value || !current(value.review)) return null
        approval = null
        return value.review.output.result
    }

    private fun move(from: ArrayDeque<Editor>, to: ArrayDeque<Editor>): Boolean {
        if (from.isEmpty()) return false
        typing = false
        push(to, editor)
        setEditor(from.removeLast())
        return true
    }
    private fun edit(next: Editor) {
        typing = false
        if (next == editor) return
        push(undoStack, editor)
        redoStack.clear()
        setEditor(next)
    }
    private fun setEditor(next: Editor) {
        revision++
        review = null
        approval = null
        editor = next
    }
    private fun push(stack: ArrayDeque<Editor>, state: Editor) {
        while (stack.size >= 20) stack.removeFirst()
        stack.addLast(state)
    }
}
