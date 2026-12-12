package dev.omniflow.actions

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.drawable.toDrawable
import java.text.DateFormat
import java.util.Date

/** A single native dialog at a time, with an independently scrollable list and fixed controls. */
internal class Panel(private val host: MainActivity, title: String) {
    val dialog = ComponentDialog(host)
    private val root = host.line()
    private val content = host.line()
    private val buttons = host.line(false)
    private val error = host.label("", 14, Ink.warning, viewId = R.id.status_line)
    var onDismiss: (() -> Unit)? = null

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setTitle(title)
        root.background = host.shape(Ink.white, 20)
        val header = root.put(host.line(false).apply {
            setPaddingRelative(host.dp(18), host.dp(10), host.dp(9), host.dp(8))
        })
        header.grow(host.label(title,19,Ink.black,true).apply { heading() })
        header.put(host.iconButton(R.drawable.ic_close, "关闭窗口") { close() }, host.dp(48),host.dp(48))
        root.rule()
        content.apply {
            id = R.id.dialog_body
            pad(16, 12)
        }
        val scroll = ScrollView(host).apply {
            addView(content, FrameLayout.LayoutParams(FILL, NATURAL))
            isSaveEnabled = false
        }
        root.put(scroll, height = NATURAL, weight = 1f)
        error.apply {
            visibility = View.GONE
            pad(16, 8)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        }
        root.put(error)
        buttons.apply { pad(14,12); visibility = View.GONE }
        root.put(buttons)
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        // Only the foremost window receives Back. A cancelled gesture keeps consent on screen.
        dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (host.popup === dialog && dialog.isShowing) dialog.cancel()
            }
        })
        dialog.setOnDismissListener {
            if (host.popup === dialog) host.popup = null
            onDismiss?.invoke()
        }
    }

    fun show() {
        host.popup = dialog
        dialog.show()
        val screen = host.resources.configuration.screenWidthDp
        val width = if (screen > 0) host.dp((screen - 24).coerceIn(240, 520)) else NATURAL
        dialog.window?.setLayout(width, NATURAL)
    }

    fun close() {
        dialog.dismiss()
        if (host.popup === dialog) host.popup = null
    }

    fun note(copy: String, warning: Boolean = false) {
        content.put(host.label(copy,14,if (warning) Ink.warning else Ink.muted).apply {
            setLineSpacing(host.dp(3).toFloat(),1f)
        }, top = 3, bottom = 9)
    }
    fun section(copy: String) {
        content.put(host.label(copy,15,Ink.green,true).apply { heading() }, top = 12, bottom = 4)
    }
    fun payload(copy: String) {
        content.put(host.label(copy,15).apply {
            background = host.shape(Ink.fog,12)
            pad(13)
            setLineSpacing(host.dp(3).toFloat(),1f)
        }, top = 3, bottom = 10)
    }
    fun field(title: String, hint: String, value: String): EditText {
        content.put(host.label(title,14,Ink.black,true).apply { labelFor = R.id.dialog_field }, bottom = 8)
        return content.put(host.field(title, hint, false).apply {
            id = R.id.dialog_field
            setText(value)
            setSelection(value.length)
        }, bottom = 8)
    }

    fun option(title: String, text: String, marker: String, extra: (() -> Unit)? = null, click: () -> Unit) {
        val row = content.put(host.line(false), top = 3)
        val block = host.line().apply {
            minimumHeight = host.dp(52)
            gravity = Gravity.CENTER_VERTICAL
            background = host.interactive(Color.TRANSPARENT, 10)
            pad(8, 10)
            isClickable = true
            isFocusable = true
            tag = marker
            contentDescription = "$title。$text"
            setOnClickListener { host.safely(click) }
        }
        block.put(host.label(title,16,Ink.black,true))
        block.put(host.label(text,13,Ink.muted),top = 3)
        row.grow(block)
        if (extra == null) {
            row.put(host.picture(R.drawable.ic_right),host.dp(17),host.dp(17),right = 4)
        } else {
            row.put(host.iconButton(R.drawable.ic_more, "管理$title") { host.safely(extra) }.apply {
                tag = "edit-$marker"
            },host.dp(48),host.dp(48))
        }
        content.rule()
    }

    fun command(title: String, marker: String, style: Tone = Tone.OUTLINE,
                viewId: Int = View.NO_ID, click: () -> Unit) {
        content.put(host.action(title,viewId,style) { host.safely(click) }.apply { tag = marker },top = 7)
    }

    fun confirm(title: String, buttonId: Int = R.id.dialog_ok, danger: Boolean = false, click: () -> Unit) {
        buttons.visibility = View.VISIBLE
        buttons.put(host.action(host.getString(R.string.cancel), R.id.dialog_cancel,Tone.OUTLINE) { close() },
            width = 0, weight = 0.8f, right = 5)
        buttons.put(host.action(title,buttonId,if (danger) Tone.DELETE else Tone.MAIN) {
            if (dialog.isShowing && host.popup === dialog) host.safely(click)
        },width = 0,weight = 1.2f,left = 5)
    }

    fun record(title: String, text: String) {
        content.put(host.label(title,15,Ink.black,true), top = 11)
        content.put(host.label(text,13,Ink.muted), top = 5, bottom = 11)
        content.rule()
    }
}

internal fun MainActivity.panel(title: String, block: Panel.() -> Unit) {
    hideKeyboard()
    popup?.dismiss()
    popup = null
    val panel = Panel(this, title)
    panel.block()
    panel.show()
}

internal fun MainActivity.operationPicker(index: Int? = null) {
    panel(if (index == null) "添加步骤" else "更换步骤") {
        note("步骤从上到下依次处理本页文字，无需额外权限。")
        Operation.entries.forEach { op ->
            option(op.title, op.help, "add-${op.key}") {
                if (op == Operation.KEEP) keywordDialog(index)
                else {
                    close()
                    setStep(index, Step(op, enabled = index?.let { workspace.editor.steps[it].enabled } ?: true))
                }
            }
        }
    }
}

private fun MainActivity.setStep(index: Int?, step: Step) {
    val next = workspace.editor.steps.toMutableList()
    if (index == null) next.add(step) else next[index] = step
    workspace.setSteps(next)
    render(keepPosition = true)
}

private fun MainActivity.keywordDialog(index: Int?) {
    val previous = index?.let { workspace.editor.steps[it] }
    panel("按关键词筛选") {
        val field = field("关键词", "例如：待办", previous?.keyword.orEmpty())
        note("按普通文字匹配，忽略大小写。关键词最多 ${TextFlow.MAX_KEYWORD} 个字符。")
        confirm("确定") {
            val step = Step(Operation.KEEP, field.text.toString().trim(), previous?.enabled ?: true)
            TextFlow.validate(listOf(step), requireEnabled = false)
            close()
            setStep(index, step)
        }
    }
}

internal fun MainActivity.stepMenu(index: Int) {
    val steps = workspace.editor.steps
    val item = steps[index]
    panel("第 ${index + 1} 步 · ${item.operation.title}") {
        note(item.detail)
        if (item.operation == Operation.KEEP) command("编辑关键词", "edit-keyword") { keywordDialog(index) }
        fun move(delta: Int) {
            val next = steps.toMutableList()
            next.add(index + delta,next.removeAt(index))
            close()
            workspace.setSteps(next)
            render(true)
        }
        if (index > 0) command("上移一步", "move-up") { move(-1) }
        if (index < steps.lastIndex) command("下移一步", "move-down") { move(1) }
        command("更换步骤", "replace-step") { operationPicker(index) }
        command("移除步骤", "remove-step", Tone.DELETE) {
            close()
            workspace.setSteps(steps.filterIndexed { i,_ -> i != index })
            render(true)
        }
    }
}

private fun String.copyTitle(): String {
    val trimmed = take(TextFlow.MAX_NAME - 3).dropLastWhile { it.isHighSurrogate() }
    return "$trimmed 副本"
}
private fun Preset.detail(): String = steps.joinToString(" → ") {
    if (it.enabled) it.operation.title else "${it.operation.title}（停用）"
}

internal fun MainActivity.saveDialog(saveAs: Boolean = false) {
    val model = workspace.editor
    val existing = model.savedId.takeUnless { saveAs }
    panel(if (existing == null) "保存流程" else "更新流程") {
        val initial = if (saveAs) model.name.copyTitle() else model.name
        val title = field("流程名称", "给流程取个名字", initial)
        note("只在此应用中保存步骤、启用状态和筛选关键词，不保存原文或结果。")
        if (model.steps.any { it.keyword.isNotEmpty() }) {
            note("流程中含筛选词，请避免保存敏感信息。", true)
        }
        if (existing != null) command("另存为新流程","save-as",Tone.SOFT,R.id.dialog_extra) {
            saveDialog(saveAs = true)
        }
        confirm(if (existing == null) "保存" else "确认更新") {
            val saved = book.save(Preset(title.text.toString(),model.steps),existing,model.savedVersion)
            workspace.markSaved(saved.id,saved.version,saved.preset.name)
            close()
            render()
            announce("已保存「${saved.preset.name}」。可从流程库再次使用。")
        }
    }
}

internal fun MainActivity.showLibrary(): Unit = safely {
    val saved = book.list()
    panel("流程库") {
        note("载入流程只更换处理步骤，保留当前原文。可用底栏撤销。")
        command("新建空白流程","new-flow",Tone.SOFT,R.id.fresh_flow) {
            close()
            workspace.load(Preset("自定义流程",emptyList()))
            render()
        }
        session.recoverable?.let { removed ->
            command("恢复上次删除的「${removed.preset.name}」","restore",Tone.OUTLINE,R.id.restore_flow) {
                book.save(removed.preset)
                session.recoverable = null
                showLibrary()
            }
        }
        if (saved.isNotEmpty()) {
            section("我的流程")
            saved.forEach { flow ->
                option(flow.preset.name,flow.preset.detail(),"custom-${flow.id}",extra = { manage(flow) }) {
                    close()
                    workspace.load(flow.preset,flow.id,flow.version)
                    render()
                }
            }
        }
        section("内置流程")
        Presets.choices.forEachIndexed { index, flow ->
            option(flow.name,flow.detail(),"preset-$index") {
                close()
                workspace.load(flow)
                render()
            }
        }
    }
}

private fun MainActivity.manage(flow: SavedFlow) {
    panel("管理流程") {
        section(flow.preset.name)
        note(flow.preset.detail())
        command("载入并编辑","edit-flow",Tone.SOFT) {
            close()
            workspace.load(flow.preset,flow.id,flow.version)
            render()
        }
        command("重命名","rename-flow") { renameOrCopy(flow,true) }
        command("创建副本","copy-flow") { renameOrCopy(flow,false) }
        command("删除流程","delete-flow",Tone.DELETE) {
            panel("删除这份流程？") {
                note("将删除「${flow.preset.name}」，不影响本页文字。本次会话可在流程库恢复最近一次删除。")
                confirm("确认删除",danger = true) {
                    book.remove(flow)
                    session.recoverable = flow
                    workspace.releaseTemplate(flow.id)
                    close()
                    render()
                    announce("流程已删除。可在流程库恢复最近一次删除。")
                }
            }
        }
    }
}

private fun MainActivity.renameOrCopy(flow: SavedFlow, rename: Boolean) {
    panel(if (rename) "重命名" else "创建副本") {
        val name = field("流程名称","请输入流程名称",if (rename) flow.preset.name else flow.preset.name.copyTitle())
        confirm("保存") {
            val result = book.save(flow.preset.copy(name=name.text.toString()),flow.id.takeIf { rename },flow.version)
            val editor = workspace.editor
            if (rename && editor.savedId == result.id && editor.savedVersion == flow.version) {
                workspace.renameSaved(result.version, result.preset.name)
                render()
            }
            showLibrary()
        }
    }
}

internal fun MainActivity.shareDialog(value: Review) {
    val approval = workspace.requestShare(value) ?: return
    panel("分享这段文字？") {
        note("仅把下方纯文本交给系统，由你选择一个应用。外部发送无法在 Actions 中撤销。")
        payload(value.output.result)
        note("本应用无法确认对方是否收到或保存。",true)
        onDismiss = { workspace.discardApproval(approval) }
        confirm(getString(R.string.confirm_share), R.id.share_confirm) {
            if (foreground && !isFinishing && !isDestroyed) {
                val message = TextHandoff.confirm(this@shareDialog, workspace, book, approval)
                close()
                announce(message)
            } else {
                workspace.discardApproval(approval)
                close()
            }
        }
    }
}

internal fun MainActivity.showHistory(): Unit = safely {
    val records = book.history()
    panel(getString(R.string.history)) {
        note("最近 50 条，仅记录操作、时间和状态。不会保存原文、结果、关键词或分享目标。")
        if (records.isEmpty()) section(getString(R.string.empty_history))
        else {
            val format = DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
            records.forEach { entry ->
                val steps = entry.operations.joinToString(" → ") { it.title }
                val suffix = if (steps.isEmpty()) "" else "\n$steps"
                record(entry.kind.title,format.format(Date(entry.time)) + suffix)
            }
            command("清空记录","clear-history",Tone.DELETE,R.id.log_clear) {
                panel("清空本地记录？") {
                    note("清空后无法恢复。已保存的流程和本次编辑不受影响。")
                    confirm("清空记录",danger = true) {
                        book.clearHistory()
                        close()
                        announce("已清空本地记录。")
                    }
                }
            }
        }
    }
}
