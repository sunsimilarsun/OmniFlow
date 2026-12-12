package dev.omniflow.home

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.window.OnBackInvokedDispatcher
import kotlin.math.min

/** Only Android entry point. Incoming intent data is deliberately never routed. */
class HomeActivity : Activity() {
    private enum class Page { HOME, EDIT, GROUPS, FAVORITES, PREVIEW, HISTORY, OLD, CATALOG }

    private val ui by lazy { Ui(this) }
    private val store by lazy { HomeLayoutStore(applicationContext) }
    private val launcher by lazy { ToolLauncher(this) }
    private lateinit var header: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private var state = Snapshot()
    private var draft: Board? = null
    private var historyBoard: Board? = null
    private var page = Page.HOME
    private var ready = false
    private var busy = false
    private var dialog: AlertDialog? = null
    private var backHandler: Any? = null
    private var banner = ""
    private val unavailable = mutableSetOf<Tool>()
    private val board get() = when (page) {
        Page.OLD -> historyBoard ?: state.current
        Page.EDIT, Page.GROUPS, Page.FAVORITES, Page.PREVIEW -> draft ?: state.current
        else -> state.current
    }

    override fun onCreate(instance: Bundle?) {
        super.onCreate(instance)
        setupWindow()
        readLayout(instance)
    }

    @Suppress("DEPRECATION")
    private fun setupWindow() = with(ui) {
        val host = FrameLayout(this@HomeActivity)
        val panel = column()
        header = row()
        scroll = ScrollView(this@HomeActivity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            isSaveEnabled = false
            clipToPadding = false
        }
        content = column().apply { setPaddingRelative(dp(15), dp(1), dp(15), dp(28)) }
        scroll.addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
        block(panel, header)
        panel.addView(scroll, LineParams(MATCH, 0, 1f))
        host.setBackgroundColor(paper)
        val max = if (resources.configuration.screenWidthDp >= 820) dp(820) else MATCH
        host.addView(panel, BoxParams(max, MATCH, Gravity.CENTER_HORIZONTAL))
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            host.setOnApplyWindowInsetsListener { view, insets ->
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
                insets
            }
        }
        setContentView(host)
        // PhoneWindow cannot supply a controller before it has installed its decor.
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (night) 0 else mask, mask)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!ready) return
        outState.putLong("revision", state.revision)
        outState.putString("screen", page.name)
        outState.putInt("offset", scroll.scrollY)
        outState.putStringArrayList("missing", ArrayList(unavailable.map { it.id }))
        draft?.let { outState.putString("draft", HomeJson.encode(Snapshot(current = it))) }
        historyBoard?.let { outState.putInt("historyGroup", it.active) }
    }

    override fun onDestroy() {
        dialog?.dismiss()
        clearBack()
        super.onDestroy()
    }

    private fun clearBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            (backHandler as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        backHandler = null
    }

    private fun enableBack() {
        clearBack()
        if (page == Page.HOME || Build.VERSION.SDK_INT < 33) return
        val callback = android.window.OnBackInvokedCallback { if (!busy) back() }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        backHandler = callback
    }

    // Compatibility path for pre-33 Android and systems with callbacks disabled.
    // When enabled, API 33+ uses the native OnBackInvokedDispatcher in enableBack().
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (page == Page.HOME) super.onBackPressed() else if (!busy) back()
    }

    private fun back() {
        when (page) {
            Page.EDIT -> cancelEdit()
            Page.PREVIEW, Page.FAVORITES, Page.GROUPS -> go(Page.EDIT)
            Page.OLD -> go(Page.HISTORY)
            else -> go(Page.HOME)
        }
    }

    private fun task(labelRes: Int, operation: () -> Snapshot,
                     done: (Snapshot) -> Unit, fail: (Exception) -> Unit) {
        if (busy) return
        busy = true
        header.removeAllViews()
        content.removeAllViews()
        with(ui) {
            block(content, label(getString(labelRes), 16, muted).apply { gravity = Gravity.CENTER }, 55)
        }
        HomeLayoutStore.worker.execute {
            val result = try { Result.success(operation()) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                result.fold(done) { fail(it as Exception) }
            }
        }
    }

    private fun readLayout(saved: Bundle? = null, recover: Boolean = false) {
        ready = false
        task(R.string.loading, { if (recover) store.recover() else store.load() }, { data ->
            ready = true
            state = data
            draft = null
            historyBoard = null
            page = Page.HOME
            banner = if (recover) "已从保护副本恢复布局。" else ""
            if (saved != null && saved.getLong("revision", -1L) == state.revision) {
                unavailable.addAll(saved.getStringArrayList("missing").orEmpty().mapNotNull {
                    key -> Tool.entries.find { it.id == key }
                })
                draft = saved.getString("draft")?.let { runCatching { HomeJson.decode(it).current }.getOrNull() }
                val wanted = Page.entries.firstOrNull { it.name == saved.getString("screen") }
                when {
                    wanted == Page.OLD && data.previous != null -> {
                        val id = saved.getInt("historyGroup", data.previous.active)
                        historyBoard = runCatching { data.previous.select(id) }.getOrDefault(data.previous)
                        page = Page.OLD
                    }
                    wanted == Page.HISTORY || wanted == Page.CATALOG -> page = wanted
                    draft != null && wanted != null && wanted in listOf(Page.EDIT, Page.PREVIEW, Page.GROUPS, Page.FAVORITES) ->
                        page = wanted
                }
            }
            render()
            if (saved != null) scroll.post { scroll.scrollTo(0, saved.getInt("offset")) }
        }, { error -> showLoadFailure(error is FutureSchema, recover) })
    }

    private fun showLoadFailure(newer: Boolean, recovered: Boolean) = with(ui) {
        header.removeAllViews()
        content.removeAllViews()
        block(content, label("无法读取布局", 21, ink, true), 30)
        val detail = when {
            newer -> getString(R.string.newer)
            recovered -> "没有找到可用的保护副本。未重置原有布局，请检查存储空间后重试。"
            else -> getString(R.string.corrupt)
        }
        block(content, label(detail, 15, muted, lines = 8), 14)
        block(content, action("重新读取", Style.PRIMARY, "reload") { readLayout() }, 20)
        if (!newer && !recovered) {
            block(content, action("恢复保护副本", Style.WHITE, "safety") { readLayout(recover = true) }, 9)
        }
    }

    private fun save(value: Board, notice: String) {
        val revision = state.revision
        task(R.string.saving, { store.save(revision, value) }, { updated ->
            state = updated
            draft = null
            historyBoard = null
            banner = notice
            go(Page.HOME, keepNotice = true)
        }, { error ->
            render()
            if (error is LayoutChanged) {
                confirm("布局已更新", getString(R.string.layout_changed), "重新载入") { readLayout() }
            } else {
                confirm("未保存", getString(R.string.cant_save), "重试") { save(value, notice) }
            }
        })
    }

    private fun go(to: Page, keepNotice: Boolean = false) {
        if (!keepNotice) banner = ""
        page = to
        render()
        scroll.scrollTo(0, 0)
    }

    private fun startEdit(to: Page = Page.EDIT) {
        draft = state.current
        go(to)
    }

    private fun cancelEdit() {
        val discard = { draft = null; go(Page.HOME) }
        if (draft?.sameLayout(state.current) != false) discard()
        else confirm("放弃本次修改？", "未保存的分组、排序、收藏和快捷卡改动都会丢弃。", "放弃修改", discard)
    }

    private fun change(updated: Board, focus: String? = null) {
        draft = updated.checked()
        val y = scroll.scrollY
        render()
        scroll.post {
            scroll.scrollTo(0, y)
            if (!focus.isNullOrEmpty() && !content.isInTouchMode) {
                content.findViewWithTag<View>(focus)?.requestFocus()
            }
        }
    }

    private fun render() {
        if (busy || !ready) return
        header.removeAllViews()
        content.removeAllViews()
        enableBack()
        topBar()
        if (banner.isNotEmpty()) with(ui) {
            val notice = label(banner, 13, green, lines = 4).apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(soft, 13)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                tag = "notice"
            }
            block(content, notice, 4)
        }
        when (page) {
            Page.HOME, Page.PREVIEW, Page.OLD -> desktop()
            Page.EDIT -> editor()
            Page.GROUPS -> groups()
            Page.FAVORITES -> favorites()
            Page.CATALOG -> catalog()
            Page.HISTORY -> history()
        }
    }

    private fun topBar() = with(ui) {
        header.setPaddingRelative(dp(14), dp(9), dp(13), dp(8))
        if (page == Page.HOME) {
            square(header, icon(R.drawable.ic_home), 34, 8)
            flex(header, label(getString(R.string.app_name), if (slim) 16 else 18, ink, true))
            square(header, symbol(R.drawable.ic_history, "布局历史", "history") { go(Page.HISTORY) }, 48, 2)
            header.addView(action("编辑布局", Style.PRIMARY, "edit") { startEdit() })
            return@with
        }
        val name = when (page) {
            Page.HOME -> ""
            Page.EDIT -> "编辑布局"
            Page.PREVIEW -> "布局预览"
            Page.GROUPS -> "管理分组"
            Page.FAVORITES -> "管理收藏"
            Page.CATALOG -> "全部入口"
            Page.HISTORY -> "布局历史"
            Page.OLD -> "上一版"
        }
        flex(header, label(name, if (slim) 18 else 20, ink, true))
        when (page) {
            Page.EDIT, Page.PREVIEW -> {
                header.addView(action(if (page == Page.EDIT) "取消" else "返回编辑",
                    Style.PLAIN, "cancel") { back() })
                if (page == Page.EDIT) header.addView(action("预览", Style.WHITE, "preview") { go(Page.PREVIEW) })
                header.addView(action("保存", Style.PRIMARY, "save") {
                    save(board, if (state.current.sameLayout(board)) "布局没有改动" else "已保存，可在布局历史中恢复上一版")
                }, LineParams(WRAP, WRAP).apply { marginStart = dp(6) })
            }
            Page.OLD -> {
                header.addView(action("返回", Style.PLAIN, "back") { back() })
                header.addView(action("恢复此版", Style.PRIMARY, "restore") { restore() })
            }
            else -> header.addView(action(if (page == Page.GROUPS || page == Page.FAVORITES) "返回编辑" else "返回",
                Style.WHITE, "back") { back() })
        }
    }

    private fun selectGroup(id: Int) {
        if (board.active == id) return
        when (page) {
            Page.HOME -> save(board.select(id), "")
            Page.OLD -> {
                historyBoard = board.select(id)
                render()
            }
            else -> change(board.select(id), "group-$id")
        }
    }

    private fun tabs() = with(ui) {
        val line = row()
        val strip = row()
        val horizontal = HorizontalScrollView(this@HomeActivity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(strip, FrameLayout.LayoutParams(WRAP, WRAP))
        }
        board.groups.forEach { group ->
            val active = group.id == board.active
            val tab = action(group.name, if (active) Style.SOFT else Style.PLAIN, "group-${group.id}") {
                selectGroup(group.id)
            }.apply {
                isSelected = active
                textSize = if (slim) 15f else 16f
                maxWidth = dp(152)
            }
            strip.addView(tab, LineParams(WRAP, WRAP).apply { marginEnd = dp(3) })
            if (active) horizontal.post {
                horizontal.scrollTo((tab.left - dp(14)).coerceAtLeast(0), 0)
            }
        }
        flex(line, horizontal)
        when (page) {
            Page.HOME -> line.addView(action("＋ 快捷卡", Style.WHITE, "add") { addCard() })
            Page.EDIT -> line.addView(action("管理分组", Style.WHITE, "groups") { go(Page.GROUPS) })
            else -> line.addView(label("${board.columns} 列 · ${board.group.cards.size} 张", 13, muted))
        }
        block(content, line, 7)
    }

    private fun desktop() = with(ui) {
        val live = page == Page.HOME
        tabs()
        if (board.group.cards.isEmpty()) {
            val empty = column().apply {
                gravity = Gravity.CENTER
                background = rounded(white, 19)
                setPadding(dp(18), dp(35), dp(18), dp(35))
            }
            empty.addView(label("这个分组还没有快捷卡", 16, ink, true))
            if (live) {
                spaced(empty, 14)
                empty.addView(action("添加快捷卡", Style.SOFT, "empty-add") { addCard() })
            }
            block(content, empty, 14)
        }
        val width = min(resources.configuration.screenWidthDp, 820) - 30
        board.rows().forEach { cells ->
            val line = row()
            val height = if (cells.size == 1 && cells.first().card.tool == null) {
                if (width > 500) 205 else 153
            } else if (resources.configuration.fontScale > 1.12f) 172 else 142
            cells.forEachIndexed { index, cell ->
                val tool = cell.card.tool
                val estimated = (width - 11 * (cells.size - 1)) * cell.span / board.columns
                val view = shortcut(cell.card, estimated < 146, tool in unavailable,
                    if (!live || tool == null) null else ({ openTool(tool) }))
                flex(line, view, cell.span.toFloat(), if (index == 0) 0 else 11, MATCH)
            }
            block(content, line, 12, dp(height))
        }
        val section = row()
        square(section, icon(R.drawable.ic_star, green), 19, 6)
        flex(section, label("我的收藏", 16, ink, true))
        if (live) section.addView(action("管理", Style.PLAIN, "manage-pins") { startEdit(Page.FAVORITES) })
        else section.addView(label("${board.favorites.size} / 4", 13, muted))
        block(content, section, 10)
        val dock = row().apply {
            background = rounded(white, 18)
            setPaddingRelative(dp(5), dp(9), dp(5), dp(9))
        }
        fun dockItem(tool: Tool?) {
            val missing = tool != null && tool in unavailable
            val entry = column().apply {
                gravity = Gravity.CENTER
                tag = "pin-${tool?.id ?: "all"}"
                setPaddingRelative(dp(1), dp(5), dp(1), dp(5))
                val name = tool?.shortName ?: "全部入口"
                contentDescription = when {
                    tool == null -> name
                    !live -> "${tool.brand} 收藏预览" + if (missing) "，不可用" else ""
                    missing -> "${tool.brand} 不可用，点按重试"
                    else -> "打开 OmniFlow ${tool.brand}"
                }
                val graphic = if (tool == null) icon(R.drawable.ic_catalog, green).apply {
                    val inset = dp(7)
                    setPadding(inset, inset, inset, inset)
                    background = rounded(soft, 13)
                } else badge(tool)
                if (missing) graphic.alpha = .45f
                addView(graphic, LineParams(dp(38), dp(38)))
                spaced(this, 6)
                addView(label(if (missing && live) "${tool.shortName} · 重试" else name,
                    if (slim || missing) 11 else 12, if (missing) danger else ink).apply { gravity = Gravity.CENTER })
                if (live) {
                    surface(this, Color.TRANSPARENT, 14)
                    setOnClickListener { if (tool == null) go(Page.CATALOG) else openTool(tool) }
                }
            }
            flex(dock, entry)
        }
        board.favorites.forEach { dockItem(it) }
        dockItem(null)
        block(content, dock, 3)
        block(content, label(
            if (live) "仅点按时查找对应的 OmniFlow 应用" else "预览期间不会打开其他应用",
            12, muted, lines = 2).apply { gravity = Gravity.CENTER }, 14)
    }

    private fun sectionTitle(title: String, button: View? = null) = with(ui) {
        val line = row()
        flex(line, label(title, 16, ink, true))
        if (button != null) line.addView(button)
        block(content, line, 14)
    }

    private fun editor() = with(ui) {
        tabs()
        sectionTitle("网格列数")
        val choices = row()
        (3..6).forEach { count ->
            flex(choices, action("$count 列", if (board.columns == count) Style.PRIMARY else Style.WHITE,
                "columns-$count") { change(board.copy(columns = count), "columns-$count") }.apply {
                isSelected = board.columns == count
            }, gap = if (count == 3) 0 else 7)
        }
        block(content, choices, 10)
        val rule = when (board.columns) {
            3 -> "自适应卡片每行 1 张"
            6 -> "自适应卡片每行最多 3 张"
            5 -> "自适应卡片成对时使用 3 + 2 列"
            else -> "自适应卡片每行最多 2 张"
        }
        block(content, label(rule, 12, muted), 8)
        sectionTitle("快捷卡 · ${board.group.cards.size}", action("＋ 添加", Style.SOFT, "add") { addCard() })
        board.group.cards.forEachIndexed { index, card ->
            editableRow("card-${card.key}", card.title, if (card.wide) "整行" else "自适应",
                card.tool, index, board.group.cards.size,
                edit = { cardOptions(card) },
                move = { delta -> change(board.reorderCard(index, delta), "item-card-${card.key}") },
                remove = { change(board.hide(card.key)) })
        }
        if (board.group.cards.isEmpty()) block(content, label("分组为空，保存后仍会保留。", 14, muted), 12)
        block(content, action("管理收藏  ·  ${board.favorites.size} / 4", Style.WHITE, "manage-pins") {
            go(Page.FAVORITES)
        }, 15)
        block(content, label("点卡片名称可改名、调整宽度或移到其他组。保存后生效。", 13, muted, lines = 3), 12)
    }

    private fun editableRow(key: String, title: String, detail: String, tool: Tool?, index: Int, total: Int,
                            edit: (() -> Unit)?, move: (Int) -> Unit, remove: (() -> Unit)?) = with(ui) {
        val line = row().apply {
            background = rounded(white, 15)
            setPaddingRelative(dp(8), dp(5), dp(2), dp(5))
            minimumHeight = dp(67)
        }
        val info = row().apply {
            tag = "item-$key"
            contentDescription = if (edit != null) "设置$title，$detail" else "$title，$detail"
            if (edit != null) {
                surface(this, Color.TRANSPARENT, 12)
                setOnClickListener { edit() }
            }
        }
        if (!key.startsWith("group-") && resources.configuration.screenWidthDp >= 348) square(info, badge(tool, 34), 34, 7)
        val words = column()
        block(words, label(title, 14, ink, true, 2))
        block(words, label(detail, 12, muted, lines = 2), 3)
        flex(info, words)
        flex(line, info, height = dp(60))
        square(line, symbol(R.drawable.ic_up, "前移$title", "up-$key", index > 0) { move(-1) }, 48)
        square(line, symbol(R.drawable.ic_down, "后移$title", "down-$key", index < total - 1) { move(1) }, 48)
        square(line, symbol(R.drawable.ic_remove, "移除$title", "remove-$key", remove != null,
            danger) { remove?.invoke() }, 48)
        block(content, line, 7)
    }

    private fun groups() = with(ui) {
        block(content, label("分组 ${board.groups.size} / 5", 18, ink, true), 12)
        block(content, label("点名称重命名。空组会保留，移除分组不会卸载应用或清空其他分组。", 14, muted, lines = 4), 10)
        board.groups.forEachIndexed { index, group ->
            editableRow("group-${group.id}", group.name, "${group.cards.size} 张卡" +
                if (group.id == board.active) " · 当前组" else "",
                null, index, board.groups.size, edit = { nameGroup(group) },
                move = { change(board.reorderGroup(index, it), "item-group-${group.id}") },
                remove = if (board.groups.size < 2) null else ({
                    confirm("移除「${group.name}」？", "只移除本组及其快捷卡，收藏不变。保存前仍可取消修改。", "移除") {
                        change(board.removeGroup(group.id))
                    }
                }))
        }
        block(content, action("新增分组", Style.PRIMARY, "new-group", board.groups.size < Board.MAX_GROUPS) {
            nameGroup(null)
        }, 16)
    }

    private fun favorites() = with(ui) {
        block(content, label("我的收藏  ${board.favorites.size} / 4", 18, ink, true), 9)
        block(content, label("所有分组共用。用箭头调整顺序，返回编辑后点保存。", 14, muted, lines = 3), 8)
        board.favorites.forEachIndexed { i, tool ->
            editableRow("pin-${tool.id}", tool.shortName, tool.brand, tool, i, board.favorites.size,
                edit = null, move = { change(board.reorderFavorite(i, it), "up-pin-${tool.id}") },
                remove = { change(board.toggleFavorite(tool)) })
        }
        sectionTitle("可添加的入口")
        if (board.favorites.size == Board.MAX_FAVORITES) {
            block(content, label("收藏已满，请先移除一个入口。", 13, muted), 6)
        }
        Tool.entries.filterNot { it in board.favorites }.forEach { tool ->
            appRow(tool, "收藏", "favorite-${tool.id}", board.favorites.size < Board.MAX_FAVORITES) {
                change(board.toggleFavorite(tool))
            }
        }
    }

    private fun catalog() = with(ui) {
        block(content, label("这里仅列出 OmniFlow 的八个预设入口。点「打开」时才查找应用，不读取本机应用列表。", 14, muted, lines = 5), 10)
        Tool.entries.forEach { tool ->
            appRow(tool, if (tool in unavailable) "重试" else "打开", "open-${tool.id}") { openTool(tool) }
        }
    }

    private fun appRow(tool: Tool, title: String, key: String, enabled: Boolean = true, tap: () -> Unit) = with(ui) {
        val row = row().apply {
            background = rounded(white, 15)
            setPaddingRelative(dp(12), dp(9), dp(9), dp(9))
        }
        square(row, badge(tool), 38, 11)
        val names = column()
        block(names, label(tool.shortName, 15, ink, true))
        block(names, label(tool.brand + if (tool in unavailable) " · 不可用" else "", 13, muted), 3)
        flex(row, names)
        row.addView(action(title, Style.SOFT, key, enabled, tap).apply {
            contentDescription = "$title OmniFlow ${tool.brand}"
        })
        block(content, row, 8)
    }

    private fun history() = with(ui) {
        fun summary(title: String, data: Board) {
            val box = column().apply {
                background = rounded(white, 18)
                val pad = dp(18)
                setPadding(pad, pad, pad, pad)
            }
            block(box, label(title, 17, ink, true))
            block(box, label("${data.columns} 列 · ${data.groups.size} 组 · ${data.count} 张卡 · ${data.favorites.size} 个收藏",
                14, green, true, 2), 8)
            block(box, label(data.groups.joinToString("　") { "${it.name}（${it.cards.size}）" },
                14, muted, lines = 5), 8)
            block(content, box, 12)
        }
        summary("当前布局", state.current)
        val previous = state.previous
        if (previous == null) {
            block(content, label("还没有上一版。保存一份不同的布局后，你可以在这里预览和恢复。", 14, muted, lines = 4), 16)
        } else {
            summary("上一版布局", previous)
            block(content, label("恢复会交换两版布局，包含分组、顺序、卡片名称、网格和收藏。不会打开其他应用。", 14, muted, lines = 5), 16)
            block(content, action("预览上一版", Style.WHITE, "preview-previous") {
                historyBoard = previous
                go(Page.OLD)
            }, 15)
            block(content, action("恢复上一版", Style.PRIMARY, "restore") { restore() }, 9)
        }
        if (!state.current.sameLayout(Board.defaults())) {
            block(content, action("使用初始布局", Style.PLAIN, "reset") {
                confirm("使用初始布局？", "将恢复日常与阅读分组，当前布局会保留为上一版。", "确认") {
                    save(Board.defaults(), "已恢复初始布局")
                }
            }, 16)
        }
    }

    private fun restore() {
        val old = state.previous ?: return
        confirm("恢复上一版？", "当前布局会保留为上一版，你仍可切换回来。", "确认恢复") {
            save(old, "已恢复上一版布局")
        }
    }

    private fun openTool(tool: Tool) {
        if (busy || !ready || page !in listOf(Page.HOME, Page.CATALOG)) return
        when (val result = launcher.open(tool)) {
            LaunchResult.OPENED -> {
                if (unavailable.remove(tool)) render()
            }
            else -> {
                unavailable.add(tool)
                val y = scroll.scrollY
                render()
                scroll.post { scroll.scrollTo(0, y) }
                val reason = when (result) {
                    LaunchResult.MISSING -> R.string.no_targets
                    LaunchResult.BLOCKED -> R.string.target_blocked
                    else -> R.string.target_error
                }
                show(AlertDialog.Builder(this)
                    .setTitle("OmniFlow ${tool.brand} 暂不可用")
                    .setMessage(getString(reason, tool.brand))
                    .setNegativeButton("留在 Home", null)
                    .setNeutralButton("编辑布局") { _, _ -> startEdit() }
                    .setPositiveButton("重试打开") { _, _ -> openTool(tool) })
            }
        }
    }

    private fun addCard() {
        val all = listOf(QuickCard(null)) + Tool.entries.map { QuickCard(it) }
        val remaining = all.filter { option -> board.group.cards.none { it.key == option.key } }
        if (remaining.isEmpty()) {
            show(AlertDialog.Builder(this).setTitle("本组已放满")
                .setMessage("每组可以放一个时钟和八个不同的应用快捷卡。请先移除一张，或新建分组。")
                .setPositiveButton("知道了", null))
            return
        }
        choose("添加到「${board.group.name}」", remaining.map {
            it.title + (it.tool?.let { tool -> "   ·   ${tool.brand}" } ?: "")
        }) { index ->
            if (page == Page.HOME) startEdit()
            change(board.add(remaining[index]))
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun cardOptions(card: QuickCard) {
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        val tool = card.tool
        if (tool != null) {
            choices += "修改卡片名称" to {
                input("卡片名称", card.alias, "留空恢复「${tool.defaultTitle}」", Board.MAX_ALIAS) { name ->
                    change(board.update(card.copy(alias = name)))
                }
            }
            if (tool in board.favorites || board.favorites.size < Board.MAX_FAVORITES) {
                choices += (if (tool in board.favorites) "取消收藏" else "加入收藏") to {
                    change(board.toggleFavorite(tool))
                }
            } else choices += "收藏已满 · 管理收藏" to { go(Page.FAVORITES) }
        }
        choices += (if (card.wide) "改为自适应" else "整行显示") to { change(board.update(card.copy(wide = !card.wide))) }
        val targets = board.groups.filter { group -> group.id != board.active && group.cards.none { it.key == card.key } }
        if (targets.isNotEmpty()) {
            choices += "移到其他分组" to {
                choose("移到分组", targets.map { it.name }) { index ->
                    change(board.moveCard(card.key, targets[index].id))
                }
            }
        } else choices += "其他分组已有此卡或暂时没有其他组" to { go(Page.GROUPS) }
        choices += "移除快捷卡" to { change(board.hide(card.key)) }
        choose(card.title, choices.map { it.first }) { index -> choices[index].second.invoke() }
    }

    private fun nameGroup(existing: Group?) {
        input(if (existing == null) "新增分组" else "重命名分组", existing?.name ?: "",
            "输入 1 至 8 个字符", Board.MAX_NAME) { title ->
            require(title.isNotBlank()) { "请输入分组名称" }
            require(board.groups.none { it.id != existing?.id && it.name == title }) { "分组名称已存在" }
            change(if (existing == null) board.addGroup(title) else board.renameGroup(existing.id, title))
        }
    }

    private fun input(title: String, initial: String, hint: String, limit: Int, apply: (String) -> Unit) {
        val field = EditText(this).apply {
            setSingleLine()
            isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE
            contentDescription = title
            this.hint = hint
            setText(initial)
            selectAll()
        }
        val wrap = FrameLayout(this)
        wrap.setPadding(ui.dp(22), ui.dp(9), ui.dp(22), 0)
        wrap.addView(field, BoxParams(MATCH, WRAP))
        val editor = show(AlertDialog.Builder(this).setTitle(title).setView(wrap)
            .setPositiveButton("确认", null).setNegativeButton("取消", null))
        val ok = editor.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            val value = runCatching { Board.label(field.text.toString(), limit) }.getOrNull()
            if (value == null) {
                field.error = "最多 $limit 个可见字符"
            } else {
                try {
                    apply(value)
                    editor.dismiss()
                } catch (e: IllegalArgumentException) {
                    field.error = e.message ?: "请换一个名称"
                }
            }
        }
        field.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { ok.performClick(); true } else false
        }
        field.requestFocus()
    }

    private fun choose(title: String, labels: List<String>, picked: (Int) -> Unit) {
        show(AlertDialog.Builder(this).setTitle(title)
            .setItems(labels.toTypedArray()) { _, index -> picked(index) }.setNegativeButton("取消", null))
    }

    private fun confirm(title: String, body: String, accept: String, proceed: () -> Unit) {
        show(AlertDialog.Builder(this).setTitle(title).setMessage(body)
            .setNegativeButton("取消", null).setPositiveButton(accept) { _, _ -> proceed() })
    }

    private fun show(builder: AlertDialog.Builder): AlertDialog {
        dialog?.dismiss()
        val next = builder.create()
        dialog = next
        next.setOnDismissListener { if (dialog === next) dialog = null }
        next.show()
        return next
    }
}
