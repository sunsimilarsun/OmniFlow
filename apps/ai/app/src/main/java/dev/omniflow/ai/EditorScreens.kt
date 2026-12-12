package dev.omniflow.ai

import android.app.AlertDialog
import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

internal fun MainActivity.showTemplateEdit(editor: TemplateEdit): Unit = with(ui) {
    start(Screen.TEMPLATE_EDIT, editor.value)
    templateEdit = editor
    val isNew = editor.original.revision == 0L
    put(content, title(if (isNew) "新建模板" else "编辑模板"))
    put(content, subtitle("用 {{变量名}} 标记要填写的位置，同名变量只需填一次。"), 6)
    val name = form(content, "模板名称", "name", editor.value.title, "例如：读书笔记") {
        editor.value = editor.value.copy(title = it)
        clearNotice()
    }
    val detail = subtitle("")
    fun describe(pattern: String) {
        if (pattern.isBlank()) {
            detail.text = "也可保存无需填写变量的固定提示词。"
            detail.setTextColor(Palette.muted)
            return
        }
        try {
            val names = Pattern.parse(pattern).names
            detail.text = if (names.isEmpty()) "固定文本，无需填写变量。" else "变量  ·  " + names.joinToString("、")
            detail.setTextColor(Palette.forest)
        } catch (e: Problem) {
            detail.text = e.messageForUser
            detail.setTextColor(Palette.warning)
        }
    }
    val body = form(content, "提示词正文", "body", editor.value.pattern, "请用{{语气}}概括以下材料。\n\n{{材料}}", 7) {
        editor.value = editor.value.copy(pattern = it)
        describe(it)
        clearNotice()
    }
    val tools = put(content, row(), 9)
    put(tools, button("add_variable", "＋ 插入变量", Tone.SOFT) { insertVariable(body) })
    put(tools, label("最多 20 个变量", 13, Palette.muted), space = 12)
    put(content, detail, 12)
    describe(editor.value.pattern)
    message(content, "模板只保存正文和占位符。编辑模板不会修改已有草稿或历史。输入 \\{{ 可保留字面双括号。")
    put(footer, button("cancel_edit", "取消") { goBack() }, weight = 1f)
    put(footer, button("save_template", "保存模板", Tone.MAIN) {
        val value = editor.value
        try {
            value.validateForSave()
            request(task = { it.save(value) }, failure = { notifyUser(it, true) }) { saved ->
                if (value == editor.value) {
                    showTemplate(saved)
                    notifyUser("模板已保存在本机。")
                } else {
                    val retained = editor.value.copy(revision = saved.revision)
                    showTemplateEdit(TemplateEdit(saved, retained))
                    notifyUser("又有新的修改，请核对后再次保存。")
                }
            }
        } catch (e: Problem) {
            val field = if (e.field == Document.TITLE) name else body
            field.requestFocus()
            field.error = e.messageForUser
            notifyUser(e.messageForUser, true)
        }
    }, space = 10, weight = 1.45f)
    Unit
}

private fun MainActivity.insertVariable(target: EditText): Unit = with(ui) {
    val container = column().apply { padded(this, 22, 8) }
    val input = form(container, "变量名", "variable_name", "", "例如：材料") {}
    val prompt = AlertDialog.Builder(this@insertVariable)
        .setTitle("插入变量").setView(container)
        .setNegativeButton("取消", null).setPositiveButton("插入", null).create()
    present(prompt)
    input.requestFocus()
    prompt.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val name = input.text.toString().trim()
        if (!Pattern.validName(name)) {
            input.error = "请输入 1 至 32 个字，可用中英文、数字或下划线。"
            return@setOnClickListener
        }
        val start = target.selectionStart.takeIf { it >= 0 } ?: target.text.length
        val end = target.selectionEnd.takeIf { it >= 0 } ?: start
        val token = "{{$name}}"
        target.text.replace(minOf(start, end), maxOf(start, end), token)
        target.setSelection(minOf(start, end) + token.length)
        prompt.dismiss()
        target.requestFocus()
    }
}

internal fun MainActivity.showDraft(editor: DraftEdit): Unit = with(ui) {
    start(Screen.DRAFT, editor.value)
    draftEdit = editor
    val head = put(content, row())
    put(head, title(if (editor.value.originId.isEmpty()) "编辑草稿" else "填写变量", 22), weight = 1f)
    saving = put(head, label(editor.savedDescription, 12, Palette.forest).apply {
        tag = "save_state"
    }, space = 6)
    if (editor.value.originTitle.isNotEmpty()) {
        put(content, subtitle("来自 " + editor.value.originTitle + "  ·  版本 " + editor.value.originRevision), 4)
    }
    val name = form(content, "草稿标题", "name", editor.value.title, "未命名草稿") {
        edited(editor, editor.value.copy(title = it))
    }
    val toggle = put(content, button("toggle_body", "", Tone.LINE) { toggleBody(editor) }, 14)
    val patternBox = put(content, column())
    val fields = column()
    val note = subtitle("")
    val active = mutableMapOf<String, EditText>()
    var knownNames: List<String>? = null
    var knownUnused: List<String>? = null

    fun updateFields() {
        val names = try {
            val result = Pattern.parse(editor.value.pattern).names
            note.text = when {
                result.isEmpty() -> "固定文本，可直接预览。"
                else -> "共 " + result.size + " 个变量。这里的内容只用于本机替换。"
            }
            note.setTextColor(Palette.muted)
            result
        } catch (e: Problem) {
            note.text = if (editor.value.pattern.isEmpty()) "可直接写文字，也可以插入 {{变量名}}。" else e.messageForUser
            note.setTextColor(if (editor.value.pattern.isEmpty()) Palette.muted else Palette.warning)
            emptyList()
        }
        val unused = editor.value.inputs.keys.filter { it !in names }
        if (knownNames == names && knownUnused == unused) return
        knownNames = names
        knownUnused = unused
        fields.removeAllViews()
        active.clear()
        for (key in names) {
            val large = key in listOf("材料", "原文", "记录", "正文", "内容")
            val widget = form(fields, key, "var_" + key, editor.value.inputs[key].orEmpty(),
                "填写" + key, if (large) 5 else 2) { value ->
                val next = editor.value.inputs.toMutableMap()
                if (value.isEmpty()) next.remove(key) else next[key] = value
                edited(editor, editor.value.copy(inputs = next))
            }
            active[key] = widget
        }
        if (unused.isNotEmpty()) {
            message(fields, "下列变量已从正文移除，值仍在草稿中。展开和历史会排除它们，导出草稿会保留。", true)
            for (key in unused) {
                val original = put(fields, card(), 9)
                put(original, label(key, 14, Palette.muted, true))
                put(original, label(editor.value.inputs.getValue(key)).apply { setTextIsSelectable(true) }, 6)
            }
            put(fields, button("drop_unused", "移除未引用的值", Tone.WARN) {
                ask("移除未引用的值？", unused.joinToString("、") + " 的内容将从草稿删除。", "确认移除") {
                    edited(editor, editor.value.copy(inputs = editor.value.inputs.filterKeys { it in names }))
                    knownUnused = null
                    updateFields()
                }
            }, 10)
        }
    }

    val body = form(patternBox, "提示词正文", "body", editor.value.pattern,
        "写下你的提示词，或插入变量。", 5, 12) {
        edited(editor, editor.value.copy(pattern = it))
        updateFields()
    }
    put(patternBox, button("add_variable", "＋ 插入变量", Tone.SOFT) { insertVariable(body) }, 9)
    toggle.text = if (editor.bodyOpen) "收起提示词正文  ↑" else "查看或编辑提示词正文  ↓"
    patternBox.visibility = if (editor.bodyOpen) View.VISIBLE else View.GONE
    put(content, note, 12)
    put(content, fields)
    updateFields()
    put(content, button("export_draft", "导出草稿和全部变量 · JSON") {
        saveDraft(editor) { export(it, Format.DRAFT) }
    }, 19)
    put(content, button("delete_draft", "删除这份草稿", Tone.WARN) { deleteDraft(editor) }, 10)

    fun report(error: Problem) {
        val widget = when (error.field) {
            Document.TITLE -> name
            Document.BODY -> body
            else -> active[error.field]
        }
        if (widget === body) {
            editor.bodyOpen = true
            patternBox.visibility = View.VISIBLE
            toggle.text = "收起提示词正文  ↑"
        }
        widget?.requestFocus()
        widget?.error = error.messageForUser
        notifyUser(error.messageForUser, true)
    }
    put(footer, button("save_draft", "保存草稿") {
        saveDraft(editor) { library(Kind.DRAFT, "", message = "草稿已保存。") }
    }, weight = 1f)
    put(footer, button("preview", "预览展开", Tone.MAIN) {
        try {
            val value = editor.value
            value.copy(title = value.title.ifBlank { "未命名草稿" }).validateForSave()
            value.render()
            saveDraft(editor) { showPreview(it) }
        } catch (error: Problem) {
            report(error)
        }
    }, space = 10, weight = 1.35f)
    if (editor.dirty) scheduleRestored(editor)
    Unit
}

private fun MainActivity.toggleBody(editor: DraftEdit) {
    val body = content.findViewWithTag<EditText>("body") ?: return
    val parent = body.parent as LinearLayout
    editor.bodyOpen = !editor.bodyOpen
    parent.visibility = if (editor.bodyOpen) View.VISIBLE else View.GONE
    content.findViewWithTag<TextView>("toggle_body").text =
        if (editor.bodyOpen) "收起提示词正文  ↑" else "查看或编辑提示词正文  ↓"
    if (!editor.bodyOpen) hideKeyboard()
}
