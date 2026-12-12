package dev.omniflow.ai

import android.view.View
import android.widget.TextView

internal fun MainActivity.showPreview(doc: Document): Unit = with(ui) {
    val expanded = try {
        doc.render()
    } catch (error: Problem) {
        showDraft(DraftEdit(doc))
        notifyUser(error.messageForUser, true)
        return@with
    }
    start(Screen.PREVIEW, doc)
    put(content, title("展开预览"))
    put(content, subtitle("仅在本机替换变量。下方是提示词原文，未调用模型。"), 6)
    outputCard(doc, expanded)
    put(content, button("return_edit", "返回继续编辑", Tone.QUIET) { showDraft(DraftEdit(doc)) }, 10)
    put(footer, button("export_preview", "导出 TXT") { export(doc, Format.PREVIEW) }, weight = 1f)
    put(footer, button("archive", "保存到历史", Tone.MAIN) {
        request({ it.archive(doc.id, doc.revision, expanded) }) { saved ->
            showHistory(saved)
            notifyUser("已保存到展开历史。同一版草稿只保留一条。")
        }
    }, weight = 1.4f, space = 10)
    Unit
}

internal fun MainActivity.showHistory(doc: Document): Unit = with(ui) {
    start(Screen.HISTORY, doc)
    put(content, title("历史快照"))
    put(content, subtitle(localTime(doc.updated) + "  ·  离线展开，无模型调用"), 6)
    outputCard(doc, doc.expanded)
    val details = column()
    details.visibility = View.GONE
    put(content, button("trace", "查看当时的正文与变量", Tone.LINE) {
        details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        content.findViewWithTag<TextView>("trace").text =
            if (details.visibility == View.VISIBLE) "收起原文与变量" else "查看当时的正文与变量"
    }, 15)
    put(content, details)
    val raw = put(details, card(), 10)
    put(raw, title("当时的正文", 16))
    put(raw, label(doc.pattern).apply {
        tag = "source_pattern"
        setTextIsSelectable(true)
    }, 8)
    doc.inputs.forEach { (key, value) ->
        put(raw, label(key, 14, Palette.forest, true), 14)
        put(raw, label(value).apply { setTextIsSelectable(true) }, 5)
    }
    put(raw, label("文本 SHA-256", 13, Palette.muted), 16)
    put(raw, label(doc.digest, 12, Palette.muted).apply { setTextIsSelectable(true) }, 3)
    put(content, button("delete_history", "删除这条历史", Tone.WARN) { confirmRemoval(doc) }, 10)
    put(footer, button("export_history", "导出 TXT") { export(doc, Format.HISTORY) }, weight = 1f)
    put(footer, button("reuse", "用作新草稿", Tone.MAIN) {
        val next = doc.asDraft()
        request({ it.save(next) }) { draft ->
            currentTab = Kind.DRAFT
            search = ""
            showDraft(DraftEdit(draft))
            notifyUser("已新建独立草稿，原快照不会改变。")
        }
    }, weight = 1.4f, space = 10)
    Unit
}

private fun MainActivity.outputCard(doc: Document, text: String): Unit = with(ui) {
    val panel = put(content, card(), 17)
    put(panel, title(doc.title, 19))
    val description = if (doc.originId.isEmpty()) "自由书写" else
        doc.originTitle + "  ·  模板版本 " + doc.originRevision
    val count = text.codePointCount(0, text.length)
    put(panel, label(description + "  ·  " + count + " 字符", 13, Palette.muted), 6)
    put(panel, View(this@outputCard).apply { setBackgroundColor(Palette.edge) }, top = 15, height = 1)
    put(panel, label(text, 16).apply {
        tag = "output"
        setTextIsSelectable(true)
    }, 14)
    Unit
}
