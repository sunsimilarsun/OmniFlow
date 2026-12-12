package dev.omniflow.ai

import android.app.AlertDialog
import android.graphics.Color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun localTime(stamp: Long): String =
    SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.SIMPLIFIED_CHINESE).format(Date(stamp))

private val Kind.shortTitle: String get() = when (this) {
    Kind.TEMPLATE -> "模板"
    Kind.DRAFT -> "草稿"
    Kind.HISTORY -> "历史"
}

internal fun MainActivity.open(doc: Document) {
    when (doc.kind) {
        Kind.TEMPLATE -> showTemplate(doc)
        Kind.DRAFT -> showDraft(DraftEdit(doc))
        Kind.HISTORY -> showHistory(doc)
    }
}

internal fun MainActivity.library(
    kind: Kind = currentTab,
    term: String = if (kind == currentTab) search else "",
    size: Int = if (kind == currentTab && term == search) limit else 24,
    message: String? = null,
) {
    request(
        task = { db ->
            val items = db.list(kind, term, size)
            val recent = if (kind == Kind.TEMPLATE && term.isEmpty()) {
                db.list(Kind.DRAFT, limit = 1).items.firstOrNull()
            } else null
            items to recent
        },
        failure = { error ->
            start(Screen.LIBRARY)
            ui.put(content, ui.title("无法读取本机内容"))
            ui.message(content, error, warning = true)
            ui.put(footer, ui.button("retry", "重试", Tone.MAIN) { library(kind, term, size) }, weight = 1f)
        },
    ) { (pageData, recent) ->
        currentTab = kind
        search = term
        limit = size
        renderLibrary(pageData, recent)
        if (message != null) notifyUser(message)
    }
}

private fun MainActivity.renderLibrary(data: Page, recent: Item?): Unit = with(ui) {
    start(Screen.LIBRARY)
    val bar = put(content, row())
    val heading = when (currentTab) {
        Kind.TEMPLATE -> "提示词模板"
        Kind.DRAFT -> "我的草稿"
        Kind.HISTORY -> "展开历史"
    }
    put(bar, title(heading, if (compact) 22 else 25), weight = 1f)
    when (currentTab) {
        Kind.TEMPLATE -> put(bar, button("new_template", "＋ 新建模板", Tone.MAIN) {
            showTemplateEdit(TemplateEdit(Document(Kind.TEMPLATE)))
        }, space = 7)
        Kind.DRAFT -> put(bar, button("new_draft", "＋ 空白草稿", Tone.MAIN) {
            showDraft(DraftEdit(Document(Kind.DRAFT)))
        }, space = 7)
        Kind.HISTORY -> if (data.total > 0L && search.isEmpty()) {
            put(bar, button("clear_history", "清空历史", Tone.QUIET) { confirmHistoryClear() })
        }
    }
    val hint = when (currentTab) {
        Kind.TEMPLATE -> "在本机填入变量，预览提示词。未接入模型。"
        Kind.DRAFT -> "可随时续写。修改模板不会改动旧草稿。"
        Kind.HISTORY -> "这里只保留你主动保存的提示词快照。"
    }
    put(content, subtitle(hint), 6)
    if (recent != null) {
        val recentRow = put(content, row(), 15)
        interactive(recentRow, "resume", Palette.sage) {
            request({ it.get(recent.id) }) { open(it) }
        }
        padded(recentRow, 15, 12)
        val col = put(recentRow, column(), weight = 1f)
        put(col, label("继续编辑", 13, Palette.forest))
        put(col, label(recent.title, 16, Palette.ink, true).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, 2)
        put(recentRow, label("›", 24, Palette.forest), space = 8)
        recentRow.contentDescription = "继续编辑 " + recent.title
    }
    if (currentTab == Kind.TEMPLATE) {
        val filtered = Presets.templates.filter { it.title.contains(search, ignoreCase = true) }
        if (filtered.isNotEmpty()) {
            put(content, title("常用模板", 17), 20)
            for (group in filtered.chunked(2)) {
                val cards = put(content, row(), 11)
                for ((offset, doc) in group.withIndex()) {
                    val index = Presets.templates.indexOf(doc)
                    val card = put(cards, column(), space = if (offset == 0) 0 else 12, weight = 1f)
                    interactive(card, "preset_$index", Color.WHITE, Palette.edge, 16) { showTemplate(doc) }
                    card.clipToOutline = true
                    val vars = Pattern.parse(doc.pattern).names
                    card.contentDescription = doc.title + "，变量 " + vars.joinToString("、") + "，查看模板"
                    put(card, Landscape(this@renderLibrary, index), height = if (compact) 58 else 72)
                    val below = put(card, column()).apply { padded(this, 13, 10) }
                    put(below, label(doc.title, 16, Palette.ink, true))
                    put(below, label(vars.joinToString(" · "), 13, Palette.muted), 2)
                }
                if (group.size == 1) spacer(cards)
            }
        }
    }
    val tools = put(content, row(), 14)
    val name = if (currentTab == Kind.TEMPLATE) "我的模板" else currentTab.shortTitle + "列表"
    put(tools, title(name + "  " + data.total, 17), weight = 1f)
    put(tools, button("find", "查找", Tone.QUIET) { findByTitle() }, space = 8)
    if (search.isNotEmpty()) {
        put(content, button("reset_search", "清除筛选  ·  " + search, Tone.SOFT) {
            library(currentTab, "")
        }, 4)
    }
    if (data.items.isEmpty()) {
        val text = when {
            search.isNotEmpty() -> "没有匹配的记录。换个标题关键词再试。"
            currentTab == Kind.TEMPLATE -> "从右上角新建，或复制一份常用模板。"
            currentTab == Kind.DRAFT -> "点「空白草稿」自由书写，或去模板页选择一个起点。"
            else -> "还没有历史。先在草稿中预览，再点「保存到历史」。"
        }
        val empty = put(content, card(), 7)
        put(empty, subtitle(text))
        if (currentTab != Kind.TEMPLATE && search.isEmpty()) {
            put(empty, button("go_templates", "查看模板", Tone.SOFT) { library(Kind.TEMPLATE) }, 12)
        }
    } else {
        for (item in data.items) {
            val line = put(content, row(), 9)
            interactive(line, "entry_" + item.id, Color.WHITE, Palette.edge) {
                request({ it.get(item.id) }) { open(it) }
            }
            padded(line, 15, 13)
            val copy = put(line, column(), weight = 1f)
            put(copy, label(item.title, 16, Palette.ink, true).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val meta = if (currentTab == Kind.TEMPLATE) "版本 " + item.revision else item.subtitle.ifBlank { "自由书写" }
            val whenText = meta + "  ·  " + localTime(item.updated)
            put(copy, label(whenText, 13, Palette.muted), 4)
            put(line, label("›", 24, Palette.forest), space = 9)
            line.contentDescription = item.title + "，" + whenText + "，打开"
        }
        if (data.total > data.items.size) {
            put(content, button("more", "显示更多记录", Tone.LINE) {
                val y = scroller.scrollY
                library(currentTab, search, limit + 24)
                rememberScroll(y)
            }, 12)
        }
    }
    for ((index, target) in Kind.entries.withIndex()) {
        val active = target == currentTab
        val nav = button("tab_" + target.name, target.shortTitle, if (active) Tone.SOFT else Tone.QUIET) {
            if (!active) library(target) else scroller.smoothScrollTo(0, 0)
        }
        nav.isSelected = active
        if (!active) nav.setTextColor(Palette.muted)
        put(footer, nav, space = if (index == 0) 0 else 5, weight = 1f)
    }
}

private fun MainActivity.findByTitle(): Unit = with(ui) {
    val container = column().apply { padded(this, 22, 8) }
    val query = form(container, "标题或模板名", "filter_input", search, "输入关键词") {}
    val dialog = AlertDialog.Builder(this@findByTitle).setTitle("查找" + currentTab.shortTitle)
        .setView(container).setNegativeButton("取消", null).setPositiveButton("查找") { _, _ ->
            library(currentTab, query.text.toString().trim())
        }.create()
    present(dialog)
    query.requestFocus()
}

private fun MainActivity.confirmHistoryClear() {
    request({ it.historyKeys() }) { ids ->
        if (ids.isEmpty()) return@request library(Kind.HISTORY)
        ask("清空所有展开历史？", "将永久删除 " + ids.size + " 条历史快照。草稿、模板和已导出的文件将保留。", "确认清空") {
            request({ it.clearHistory(ids) }) { library(Kind.HISTORY, "", message = "已清空展开历史。") }
        }
    }
}

internal fun MainActivity.confirmRemoval(doc: Document) {
    val scope = when (doc.kind) {
        Kind.TEMPLATE -> "使用它创建的草稿和历史快照会保留。"
        Kind.DRAFT -> "这份草稿会被删除，独立保存的历史快照会保留。"
        Kind.HISTORY -> "只删除这条历史快照，原草稿和导出文件会保留。"
    }
    ask("删除「" + doc.title + "」？", scope + "此操作无法撤销。", "确认删除") {
        request({ it.remove(doc) }) { library(doc.kind, "", message = "已删除这条" + doc.kind.shortTitle + "。") }
    }
}

internal fun MainActivity.showTemplate(doc: Document): Unit = with(ui) {
    start(Screen.TEMPLATE, doc)
    put(content, title(doc.title))
    put(content, subtitle((if (doc.builtin) "内置模板 · 可复制编辑" else "我的模板") + "  ·  版本 " + doc.revision), 6)
    val box = put(content, card(), 18)
    put(box, title("模板原文", 17))
    put(box, label(doc.pattern, 16).apply {
        tag = "template_body"
        setTextIsSelectable(true)
    }, 10)
    val fields = Pattern.parse(doc.pattern).names
    val hint = if (fields.isEmpty()) "固定文本，可直接预览。" else "填写变量  ·  " + fields.joinToString("、")
    put(content, subtitle(hint), 14)
    put(content, button("export_template", "导出模板原文 · TXT", Tone.LINE) { export(doc, Format.TEMPLATE) }, 15)
    if (!doc.builtin) {
        put(content, button("clone_template", "复制为新模板") { showTemplateEdit(TemplateEdit(doc.asTemplate())) }, 10)
        put(content, button("delete_template", "删除模板", Tone.WARN) { confirmRemoval(doc) }, 10)
    }
    put(footer, button("edit_template", if (doc.builtin) "复制编辑" else "编辑模板") {
        showTemplateEdit(TemplateEdit(if (doc.builtin) doc.asTemplate() else doc))
    }, weight = 1f)
    put(footer, button("use_template", if (fields.isEmpty()) "用作草稿" else "填写变量", Tone.MAIN) {
        showDraft(DraftEdit(doc.asDraft()))
    }, space = 10, weight = 1.3f)
    Unit
}
