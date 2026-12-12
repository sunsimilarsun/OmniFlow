package dev.omniflow.home

import java.text.Normalizer

/** Fixed product catalog. Nothing from disk or an incoming intent is a package name. */
internal enum class Tool(
    val id: String,
    val brand: String,
    val shortName: String,
    val defaultTitle: String,
    val packageName: String,
) {
    SEARCH("search", "Search", "搜索", "统一搜索", "dev.omniflow.search"),
    BROWSER("browser", "Browser", "浏览器", "网页阅读", "dev.omniflow.browser"),
    NOTES("notes", "Notes", "笔记", "我的笔记", "dev.omniflow.notes"),
    TODO("todo", "Todo", "待办", "待办清单", "dev.omniflow.todo"),
    RSS("rss", "RSS", "订阅", "订阅阅读", "dev.omniflow.rss"),
    MEDIA("media", "Media", "媒体", "媒体播放", "dev.omniflow.media"),
    AI("ai", "AI", "整理", "智能整理", "dev.omniflow.ai"),
    ACTIONS("actions", "Actions", "动作", "快捷动作", "dev.omniflow.actions");

    companion object {
        fun byId(id: String) = entries.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Unknown shortcut")
    }
}

internal data class QuickCard(
    val tool: Tool?,
    val alias: String = "",
    val wide: Boolean = tool == null,
) {
    val key get() = tool?.id ?: CLOCK
    val title get() = alias.ifBlank { tool?.defaultTitle ?: "山水时钟" }

    companion object {
        const val CLOCK = "clock"
        fun fromKey(key: String) = QuickCard(if (key == CLOCK) null else Tool.byId(key))
    }
}

internal data class Group(val id: Int, val name: String, val cards: List<QuickCard>)

internal data class Board(
    val groups: List<Group>,
    val active: Int,
    val favorites: List<Tool>,
    val columns: Int,
) {
    val group get() = groups.first { it.id == active }
    val groupIndex get() = groups.indexOfFirst { it.id == active }
    val count get() = groups.sumOf { it.cards.size }
    fun sameLayout(other: Board) = copy(active = other.active) == other
    fun select(id: Int) = copy(active = id).also { require(groups.any { g -> g.id == id }) }
    fun replaceGroup(group: Group) = copy(groups = groups.map { if (it.id == group.id) group else it })
    fun withCards(cards: List<QuickCard>) = replaceGroup(group.copy(cards = cards))

    fun addGroup(name: String): Board {
        val newId = (1..MAX_GROUPS).firstOrNull { id -> groups.none { it.id == id } } ?: error("Group limit")
        return copy(groups = groups + Group(newId, label(name), emptyList()), active = newId).checked()
    }
    fun renameGroup(id: Int, name: String) =
        replaceGroup(groups.first { it.id == id }.copy(name = label(name))).checked()
    fun removeGroup(id: Int): Board {
        require(groups.size > 1)
        val next = groups.filterNot { it.id == id }
        return copy(groups = next, active = if (active == id) next.first().id else active).checked()
    }
    fun reorderGroup(index: Int, delta: Int) = copy(groups = groups.shifted(index, delta))
    fun add(card: QuickCard) = withCards(group.cards + card).checked()
    fun hide(key: String) = withCards(group.cards.filterNot { it.key == key })
    fun update(card: QuickCard): Board {
        require(group.cards.any { it.key == card.key })
        return withCards(group.cards.map { if (it.key == card.key) card else it }).checked()
    }
    fun reorderCard(index: Int, delta: Int) = withCards(group.cards.shifted(index, delta))
    fun moveCard(key: String, to: Int): Board {
        val card = group.cards.first { it.key == key }
        val target = groups.first { it.id == to }
        require(target.cards.none { it.key == key })
        return hide(key).replaceGroup(target.copy(cards = target.cards + card)).select(to).checked()
    }
    fun toggleFavorite(tool: Tool) = copy(
        favorites = if (tool in favorites) favorites - tool else favorites + tool
    ).checked()
    fun reorderFavorite(index: Int, delta: Int) = copy(favorites = favorites.shifted(index, delta))

    fun checked(): Board = apply {
        require(columns in 3..6)
        require(groups.size in 1..MAX_GROUPS && groups.any { it.id == active })
        require(groups.map { it.id }.distinct().size == groups.size)
        require(groups.map { it.name }.distinct().size == groups.size)
        require(favorites.size <= MAX_FAVORITES && favorites.distinct().size == favorites.size)
        for (g in groups) {
            require(g.id in 1..MAX_GROUPS && label(g.name) == g.name && g.name.isNotBlank())
            require(g.cards.size <= Tool.entries.size + 1)
            require(g.cards.distinctBy { it.key }.size == g.cards.size)
            g.cards.forEach {
                require(label(it.alias, MAX_ALIAS) == it.alias)
                if (it.tool == null) require(it.alias.isEmpty())
            }
        }
    }

    companion object {
        const val MAX_GROUPS = 5
        const val MAX_FAVORITES = 4
        const val MAX_NAME = 8
        const val MAX_ALIAS = 12
        fun defaults() = Board(
            groups = listOf(
                Group(1, "日常", listOf(QuickCard(null), QuickCard(Tool.TODO), QuickCard(Tool.RSS),
                    QuickCard(Tool.NOTES), QuickCard(Tool.MEDIA))),
                Group(2, "阅读", listOf(QuickCard(Tool.RSS, wide = true),
                    QuickCard(Tool.BROWSER), QuickCard(Tool.NOTES))),
            ),
            active = 1,
            favorites = listOf(Tool.SEARCH, Tool.BROWSER, Tool.NOTES),
            columns = 4,
        )
        private val forbidden = Regex("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]")
        fun label(value: String, limit: Int = MAX_NAME): String {
            val normalized = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
            require(!forbidden.containsMatchIn(normalized))
            require(normalized.codePointCount(0, normalized.length) <= limit)
            return normalized
        }
    }
}

private fun <T> List<T>.shifted(index: Int, delta: Int): List<T> {
    val next = index + delta
    if (delta !in listOf(-1, 1) || index !in indices || next !in indices) return this
    return toMutableList().apply { add(next, removeAt(index)) }
}

/** Active group navigation persists without evicting the last edited layout. */
internal data class Snapshot(val revision: Long = 0, val current: Board = Board.defaults(), val previous: Board? = null) {
    fun commit(board: Board): Snapshot {
        board.checked()
        if (board == current) return this
        require(revision in 0 until Long.MAX_VALUE)
        return Snapshot(revision + 1, board, if (board.sameLayout(current)) previous else current)
    }
    fun restore(): Snapshot = previous?.let(::commit) ?: this
}

internal data class Cell(val card: QuickCard, val span: Int)

/** Port of Home Web arrange(): wide cards break a row. Auto rows never leave a hole. */
internal fun Board.rows(): List<List<Cell>> {
    val capacity = when (columns) { 3 -> 1; 6 -> 3; else -> 2 }
    val out = mutableListOf<List<Cell>>()
    val pending = mutableListOf<QuickCard>()
    fun flush() {
        if (pending.isEmpty()) return
        out.add(pending.mapIndexed { index, card ->
            Cell(card, columns / pending.size + if (index < columns % pending.size) 1 else 0)
        })
        pending.clear()
    }
    for (card in group.cards) {
        if (card.wide) {
            flush()
            out.add(listOf(Cell(card, columns)))
        } else {
            pending.add(card)
            if (pending.size == capacity) flush()
        }
    }
    flush()
    return out
}
