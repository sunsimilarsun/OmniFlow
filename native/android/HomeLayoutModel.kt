package dev.omniflow.omniflow

import java.util.UUID

/** Pure, bounded Home state. Never shares storage with Router/RSS/Media. */
internal data class HomePin(
    val id: String,
    val component: String,
    val userSerial: Long,
    val shortcutId: String? = null,
    val label: String = "",
)
internal data class HomeWidget(
    val id: String,
    val widgetId: Int,
    val provider: String? = null,
    val userSerial: Long? = null,
    val heightDp: Int = 180,
)
/** Home-owned placement only; tasks and notes remain in their own stores. */
internal enum class HomeCardKind(val wireValue: String) {
    TODAY_TODO("today_todo"), NEXT_REMINDER("next_reminder"), PINNED_MEMO("pinned_memo");
    companion object {
        fun fromWire(value: String): HomeCardKind = values().firstOrNull { it.wireValue == value }
            ?: throw HomeStateException("BAD_CARD_KIND")
    }
}
internal data class HomeCard(
    val id: String,
    val kind: HomeCardKind,
    val itemId: String? = null,
    val widthUnits: Int = 2,
    val heightDp: Int = 152,
)
internal data class HomePage(
    val id: String,
    val pins: List<HomePin> = emptyList(),
    val widgets: List<HomeWidget> = emptyList(),
    val cards: List<HomeCard> = emptyList(),
)
internal data class HomeLayoutSnapshot(
    val schemaVersion: Int = 2,
    val revision: Long = 0,
    val columns: Int = 4,
    val showClock: Boolean = true,
    val activePageId: String,
    val pages: List<HomePage>,
    val releaseWidgetIds: List<Int> = emptyList(),
) {
    fun page(id: String) = pages.firstOrNull { it.id == id }
    fun containsWidget(id: Int) = pages.any { page -> page.widgets.any { it.widgetId == id } }
}
internal class HomeStateException(val code: String) : IllegalStateException(code)

internal object HomeLayoutPolicy {
    const val MAX_PAGES = 5
    const val MAX_PINS = 30
    const val MAX_WIDGETS = 3
    const val MAX_CARDS = 6
    private val uuidPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val idPattern = Regex("[A-Za-z0-9_-]{1,80}")
    private val componentPattern = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
    fun validId(id: String) = idPattern.matches(id)
    fun validComponent(value: String) = value.length <= 512 && componentPattern.matches(value)
    private fun demand(ok: Boolean, code: String) { if (!ok) throw HomeStateException(code) }

    fun validate(s: HomeLayoutSnapshot): HomeLayoutSnapshot {
        demand(s.schemaVersion == 2 || s.schemaVersion == 3, "UNSUPPORTED_SCHEMA")
        demand(s.revision >= 0, "BAD_REVISION")
        demand(s.columns in 3..6, "BAD_COLUMNS")
        demand(s.pages.size in 1..MAX_PAGES, "BAD_PAGE_COUNT")
        demand(s.pages.map { it.id }.distinct().size == s.pages.size, "DUPLICATE_PAGE")
        demand(s.page(s.activePageId) != null, "BAD_ACTIVE_PAGE")
        val ids = mutableSetOf<String>()
        val widgetIds = mutableSetOf<Int>()
        val cardSignatures = mutableSetOf<String>()
        s.pages.forEach { page ->
            demand(validId(page.id) && ids.add(page.id), "BAD_PAGE_ID")
            demand(page.pins.size <= MAX_PINS && page.widgets.size <= MAX_WIDGETS &&
                page.cards.size <= MAX_CARDS, "PAGE_FULL")
            demand(s.schemaVersion == 3 || page.cards.isEmpty(), "BAD_CARD_SCHEMA")
            val pins = mutableSetOf<String>()
            page.pins.forEach { pin ->
                demand(validId(pin.id) && ids.add(pin.id), "BAD_ITEM_ID")
                demand(validComponent(pin.component) && pin.userSerial >= 0, "BAD_APP_REF")
                demand(pin.label.length <= 120 && pin.label.none(Char::isISOControl), "BAD_LABEL")
                demand(pin.shortcutId == null || pin.shortcutId.length in 1..200, "BAD_SHORTCUT")
                demand(pins.add("${pin.userSerial}|${pin.component}|${pin.shortcutId.orEmpty()}"), "DUPLICATE_PIN")
            }
            page.widgets.forEach { widget ->
                demand(widget.widgetId > 0 && widgetIds.add(widget.widgetId), "DUPLICATE_WIDGET")
                demand(validId(widget.id) && ids.add(widget.id), "BAD_ITEM_ID")
                demand(widget.provider == null || validComponent(widget.provider), "BAD_WIDGET_PROVIDER")
                demand(widget.userSerial == null || widget.userSerial >= 0, "BAD_PROFILE")
                demand(widget.heightDp in 80..1200, "BAD_WIDGET_HEIGHT")
            }
            page.cards.forEach { card ->
                demand(validId(card.id) && ids.add(card.id), "BAD_ITEM_ID")
                demand(card.widthUnits in 1..2 && card.heightDp in 112..400, "BAD_CARD_SIZE")
                if (card.kind == HomeCardKind.PINNED_MEMO)
                    demand(card.itemId != null && uuidPattern.matches(card.itemId), "BAD_CARD_TARGET")
                else demand(card.itemId == null, "BAD_CARD_TARGET")
                demand(cardSignatures.add("${card.kind.wireValue}|${card.itemId.orEmpty()}"),
                    "DUPLICATE_CARD")
            }
        }
        demand(s.releaseWidgetIds.size <= 32 && s.releaseWidgetIds.all { it > 0 }, "BAD_RELEASE_QUEUE")
        demand(s.releaseWidgetIds.distinct().size == s.releaseWidgetIds.size, "DUPLICATE_RELEASE")
        demand(s.releaseWidgetIds.none { it in widgetIds }, "REFERENCED_WIDGET_RELEASE")
        return s
    }

    fun initial(pageCount: Int = 2): HomeLayoutSnapshot {
        demand(pageCount in 1..MAX_PAGES, "BAD_PAGE_COUNT")
        val pages = (0 until pageCount).map { HomePage("page-" + UUID.randomUUID()) }
        return HomeLayoutSnapshot(activePageId = pages.first().id, pages = pages)
    }
    private fun updatePage(s: HomeLayoutSnapshot, id: String, block: (HomePage) -> HomePage): HomeLayoutSnapshot {
        demand(s.page(id) != null, "PAGE_MISSING")
        return validate(s.copy(pages = s.pages.map { if (it.id == id) block(it) else it }))
    }
    fun select(s: HomeLayoutSnapshot, id: String) = validate(s.copy(activePageId = id))
    fun appearance(s: HomeLayoutSnapshot, columns: Int = s.columns, showClock: Boolean = s.showClock) =
        validate(s.copy(columns = columns, showClock = showClock))
    fun addPage(s: HomeLayoutSnapshot, id: String): HomeLayoutSnapshot =
        validate(s.copy(pages = s.pages + HomePage(id), activePageId = id))
    fun removeLastPage(s: HomeLayoutSnapshot): HomeLayoutSnapshot {
        demand(s.pages.size > 1, "LAST_PAGE")
        val removed = s.pages.last()
        demand(removed.pins.isEmpty() && removed.widgets.isEmpty() && removed.cards.isEmpty(), "PAGE_NOT_EMPTY")
        val kept = s.pages.dropLast(1)
        return validate(s.copy(pages = kept,
            activePageId = if (s.activePageId == removed.id) kept.last().id else s.activePageId))
    }
    fun pin(s: HomeLayoutSnapshot, pageId: String, item: HomePin): HomeLayoutSnapshot =
        updatePage(s, pageId) { page ->
            if (page.pins.any { it.component == item.component && it.userSerial == item.userSerial && it.shortcutId == item.shortcutId }) page
            else page.copy(pins = page.pins + item)
        }
    fun unpin(s: HomeLayoutSnapshot, itemId: String) = validate(s.copy(pages = s.pages.map {
        it.copy(pins = it.pins.filterNot { pin -> pin.id == itemId })
    }))
    /** Empty resets to the provider name; no copy of app data or shortcut metadata. */
    fun renamePin(s: HomeLayoutSnapshot, itemId: String, label: String): HomeLayoutSnapshot {
        demand(label.length <= 120 && label.none(Char::isISOControl), "BAD_LABEL")
        demand(s.pages.any { p -> p.pins.any { it.id == itemId } }, "ITEM_MISSING")
        return validate(s.copy(pages = s.pages.map { page ->
            page.copy(pins = page.pins.map { pin ->
                if (pin.id == itemId) pin.copy(label = label) else pin
            })
        }))
    }
    /** Exact drop ordering, without assigning a new app, profile or shortcut identity. */
    fun reorderPinBefore(s: HomeLayoutSnapshot, itemId: String, beforeId: String): HomeLayoutSnapshot {
        val page = s.pages.firstOrNull { p -> p.pins.any { it.id == itemId } }
            ?: throw HomeStateException("ITEM_MISSING")
        demand(page.pins.any { it.id == beforeId }, "TARGET_MISSING")
        if (itemId == beforeId) return s
        return updatePage(s, page.id) { current ->
            val pins = current.pins.toMutableList()
            val item = pins.removeAt(pins.indexOfFirst { it.id == itemId })
            pins.add(pins.indexOfFirst { it.id == beforeId }, item)
            current.copy(pins = pins)
        }
    }
    fun movePin(s: HomeLayoutSnapshot, itemId: String, target: String, delta: Int = 0): HomeLayoutSnapshot {
        val source = s.pages.firstOrNull { it.pins.any { item -> item.id == itemId } }
            ?: throw HomeStateException("ITEM_MISSING")
        val item = source.pins.first { it.id == itemId }
        demand(s.page(target) != null, "PAGE_MISSING")
        if (source.id == target) return updatePage(s, target) { p ->
            val from = p.pins.indexOf(item); val to = (from + delta.coerceIn(-1, 1)).coerceIn(0, p.pins.lastIndex)
            val pins = p.pins.toMutableList(); pins.removeAt(from); pins.add(to, item); p.copy(pins = pins)
        }
        demand(s.page(target)!!.pins.none { it.component == item.component && it.userSerial == item.userSerial && it.shortcutId == item.shortcutId }, "DUPLICATE_PIN")
        return pin(unpin(s, itemId), target, item)
    }
    fun addCard(s: HomeLayoutSnapshot, pageId: String, card: HomeCard): HomeLayoutSnapshot {
        val upgraded = if (s.schemaVersion == 2) s.copy(schemaVersion = 3) else s
        demand(upgraded.pages.none { p -> p.cards.any {
            it.kind == card.kind && it.itemId == card.itemId
        } }, "DUPLICATE_CARD")
        return updatePage(upgraded, pageId) { it.copy(cards = it.cards + card) }
    }
    fun removeCard(s: HomeLayoutSnapshot, cardId: String): HomeLayoutSnapshot =
        validate(s.copy(pages = s.pages.map { p ->
            p.copy(cards = p.cards.filterNot { it.id == cardId })
        }))
    fun resizeCard(s: HomeLayoutSnapshot, cardId: String, widthUnits: Int, heightDp: Int): HomeLayoutSnapshot {
        demand(s.pages.any { p -> p.cards.any { it.id == cardId } }, "ITEM_MISSING")
        return validate(s.copy(pages = s.pages.map { p -> p.copy(cards = p.cards.map { c ->
            if (c.id == cardId) c.copy(widthUnits = widthUnits, heightDp = heightDp) else c
        }) }))
    }
    fun moveCard(s: HomeLayoutSnapshot, cardId: String, target: String, delta: Int = 0): HomeLayoutSnapshot {
        val source = s.pages.firstOrNull { p -> p.cards.any { it.id == cardId } }
            ?: throw HomeStateException("ITEM_MISSING")
        demand(s.page(target) != null, "PAGE_MISSING")
        val card = source.cards.first { it.id == cardId }
        if (source.id == target) return updatePage(s, target) { p ->
            val from = p.cards.indexOf(card)
            val to = (from + delta.coerceIn(-1, 1)).coerceIn(0, p.cards.lastIndex)
            val cards = p.cards.toMutableList()
            cards.removeAt(from); cards.add(to, card)
            p.copy(cards = cards)
        }
        return validate(s.copy(pages = s.pages.map { p -> when (p.id) {
            source.id -> p.copy(cards = p.cards.filterNot { it.id == cardId })
            target -> p.copy(cards = p.cards + card)
            else -> p
        } }))
    }
    fun addWidget(s: HomeLayoutSnapshot, pageId: String, item: HomeWidget): HomeLayoutSnapshot {
        // Idempotent replay after a layout commit but before clearing the binding journal.
        if (s.containsWidget(item.widgetId)) return s
        demand(item.widgetId !in s.releaseWidgetIds, "WIDGET_RELEASE_PENDING")
        return updatePage(s, pageId) { it.copy(widgets = it.widgets + item) }
    }
    fun resizeWidget(s: HomeLayoutSnapshot, widgetId: Int, heightDp: Int) = validate(s.copy(pages = s.pages.map { p ->
        p.copy(widgets = p.widgets.map { if (it.widgetId == widgetId) it.copy(heightDp = heightDp) else it })
    }))
    fun moveWidget(s: HomeLayoutSnapshot, widgetId: Int, target: String): HomeLayoutSnapshot {
        val source = s.pages.firstOrNull { it.widgets.any { w -> w.widgetId == widgetId } }
            ?: throw HomeStateException("ITEM_MISSING")
        if (source.id == target) return s
        demand(s.page(target) != null, "PAGE_MISSING")
        val item = source.widgets.first { it.widgetId == widgetId }
        return validate(s.copy(pages = s.pages.map { p -> when (p.id) {
            source.id -> p.copy(widgets = p.widgets.filterNot { it.widgetId == widgetId })
            target -> p.copy(widgets = p.widgets + item)
            else -> p
        } }))
    }
    fun removeWidget(s: HomeLayoutSnapshot, widgetId: Int): HomeLayoutSnapshot {
        if (!s.containsWidget(widgetId)) return s
        return validate(s.copy(pages = s.pages.map { p -> p.copy(widgets = p.widgets.filterNot { it.widgetId == widgetId }) },
            releaseWidgetIds = s.releaseWidgetIds + widgetId))
    }
    fun acknowledgeRelease(s: HomeLayoutSnapshot, id: Int) =
        validate(s.copy(releaseWidgetIds = s.releaseWidgetIds.filterNot { it == id }))
    fun commit(current: HomeLayoutSnapshot, expectedRevision: Long,
               mutation: (HomeLayoutSnapshot) -> HomeLayoutSnapshot): HomeLayoutSnapshot {
        validate(current)
        demand(expectedRevision == current.revision, "REVISION_CONFLICT")
        val next = validate(mutation(current))
        demand(next.revision == current.revision, "CALLER_CHANGED_REVISION")
        if (next == current) return current
        demand(current.revision < Long.MAX_VALUE, "REVISION_EXHAUSTED")
        return next.copy(revision = current.revision + 1)
    }
}

/** v1 remains untouched; validates all old references rather than silently truncating. */
internal object HomeLegacyMigration {
    fun migrate(raw: Map<String, *>, currentSerial: Long): HomeLayoutSnapshot {
        fun integer(key: String, default: Int): Int = if (!raw.containsKey(key)) default else
            (raw[key] as? Int ?: throw HomeStateException("LEGACY_BAD_TYPE"))
        fun text(key: String): String = if (!raw.containsKey(key)) "" else
            (raw[key] as? String ?: throw HomeStateException("LEGACY_BAD_TYPE"))
        raw.keys.filter { it.startsWith("pins_") || it.startsWith("widgets_") }.forEach { key ->
            val index = key.substringAfterLast('_').toIntOrNull()
            if ((index == null || index !in 0..4) && text(key).isNotBlank())
                throw HomeStateException("LEGACY_UNSUPPORTED_SLOT")
        }
        val count = integer("pages", if (raw.isEmpty()) 3 else 2)
        val columns = integer("columns", 4)
        val active = integer("current_page", 0)
        if (count !in 1..5 || columns !in 3..6 || active !in 0..4 || currentSerial < 0)
            throw HomeStateException("LEGACY_INVALID")
        // A legacy page-count setter could hide items on the remaining slots.
        // Recover those slots without relocating or releasing any Widget ID.
        val occupied = (0..4).filter { text("pins_$it").isNotBlank() || text("widgets_$it").isNotBlank() }
        val effective = maxOf(count, (occupied.maxOrNull() ?: -1) + 1)
        fun stable(value: String) = UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
        val pages = (0 until effective).map { page ->
            val pins = text("pins_$page").split('\n').filter { it.isNotBlank() }.map { c ->
                if (!HomeLayoutPolicy.validComponent(c)) throw HomeStateException("LEGACY_BAD_COMPONENT")
                HomePin("pin-" + stable("$page/$currentSerial/$c"), c, currentSerial)
            }.distinctBy { it.component }
            val widgets = if (text("widgets_$page").isBlank()) emptyList() else
                text("widgets_$page").split(',').map { s ->
                    val id = s.toIntOrNull()?.takeIf { it > 0 } ?: throw HomeStateException("LEGACY_BAD_WIDGET")
                    HomeWidget("widget-$id", id)
                }.distinctBy { it.widgetId }
            HomePage("page-legacy-$page", pins, widgets)
        }
        return HomeLayoutPolicy.validate(HomeLayoutSnapshot(columns = columns,
            activePageId = pages[active.coerceAtMost(pages.lastIndex)].id, pages = pages))
    }
}
