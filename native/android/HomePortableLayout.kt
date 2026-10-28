package dev.omniflow.omniflow

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * S08H/B1 portable Home layout model. It does not read SAF, SharedPreferences,
 * AppWidgetHost or HomeLayoutStore. The old local layout remains authoritative.
 *
 * Portable layout path after S00 freeze: Config/home-layout.json.
 * Device-specific Widget IDs, release queues, user serials and shortcut IDs
 * are deliberately not represented in this model or its wire format.
 */
internal class HomePortableError(val code: String) : IllegalArgumentException(code)

internal data class HomePortableRef(
    val module: String,
    val nativeId: String,
    val kind: String,
)

internal sealed interface HomePortableItem {
    val id: String
}

internal data class HomePortableApp(
    override val id: String,
    val component: String,
    val label: String,
    val wasShortcut: Boolean,
    val binding: String = "needs_rebind",
) : HomePortableItem

internal data class HomePortableWidget(
    override val id: String,
    val provider: String?,
    val heightDp: Int,
    val binding: String = "needs_rebind",
) : HomePortableItem

internal data class HomePortableCard(
    override val id: String,
    val cardKind: String,
    val source: HomePortableRef,
    val widthUnits: Int,
    val heightDp: Int,
) : HomePortableItem

internal data class HomePortablePage(
    val id: String,
    val items: List<HomePortableItem>,
)

internal data class HomePortableLayout(
    val schemaVersion: Int = 1,
    val sourceRevision: Long,
    val columns: Int,
    val showClock: Boolean,
    val activePageId: String,
    val pages: List<HomePortablePage>,
    val themeRef: String = "system",
    val fontRef: String = "system",
)

/** Read-only warnings. No migration state, binding or file authority is changed. */
internal data class HomePortablePreflight(
    val layout: HomePortableLayout,
    val warnings: List<String>,
    val needsRebind: List<String>,
    val unsupported: List<String>,
)

internal object HomePortableLayoutCodec {
    const val FILE_NAME = "Config/home-layout.json"
    const val MAX_BYTES = 64 * 1024
    private val idPattern = Regex("[A-Za-z0-9_-]{1,80}")
    private val refIdPattern = Regex("[A-Za-z0-9_-]{1,90}")
    private val themePattern = Regex("[A-Za-z0-9_.-]{1,48}")
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val allowedKinds = mapOf(
        "today_todo" to HomePortableRef("todo", "today", "summary"),
        "next_reminder" to HomePortableRef("todo", "next", "summary"),
    )

    private fun demand(condition: Boolean, code: String) {
        if (!condition) throw HomePortableError(code)
    }

    private fun keys(raw: Map<*, *>, allowed: Set<String>) {
        demand(raw.keys == allowed, "UNKNOWN_OR_MISSING_FIELDS")
    }

    private fun string(raw: Any?, code: String): String =
        raw as? String ?: throw HomePortableError(code)

    private fun integer(raw: Any?, code: String): Long {
        demand(raw is Int || raw is Long, code)
        return (raw as Number).toLong()
    }

    private fun smallInt(raw: Any?, code: String): Int {
        val value = integer(raw, code)
        demand(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong(), code)
        return value.toInt()
    }

    private fun boolean(raw: Any?): Boolean =
        raw as? Boolean ?: throw HomePortableError("BAD_BOOLEAN")

    private fun objectMap(raw: Any?): Map<*, *> =
        raw as? Map<*, *> ?: throw HomePortableError("BAD_OBJECT")

    private fun array(raw: Any?): List<*> =
        raw as? List<*> ?: throw HomePortableError("BAD_ARRAY")

    private fun itemId(value: String) = demand(idPattern.matches(value), "BAD_ITEM_ID")

    private fun text(value: String, max: Int) {
        demand(value.length <= max && value.none { it.code < 32 || it.code == 127 },
            "BAD_TEXT")
        // UTF-8 must round-trip. Java would otherwise silently encode an
        // unpaired UTF-16 surrogate as '?' and corrupt a user-entered label.
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch.isHighSurrogate()) {
                demand(index + 1 < value.length && value[index + 1].isLowSurrogate(),
                    "BAD_UNICODE")
                index += 2
            } else {
                demand(!ch.isLowSurrogate(), "BAD_UNICODE")
                index++
            }
        }
    }

    fun validateRef(ref: HomePortableRef): HomePortableRef {
        demand(refIdPattern.matches(ref.nativeId), "BAD_SOURCE_ID")
        demand(when (ref.module) {
            "b05" -> ref.kind == "note" && uuid.matches(ref.nativeId)
            "todo" -> (ref.kind == "summary" && ref.nativeId in setOf("today", "next")) ||
                (ref.kind == "item" && uuid.matches(ref.nativeId))
            "info" -> ref.kind == "source"
            else -> false
        }, "BAD_DEEP_LINK")
        return ref
    }

    fun validate(layout: HomePortableLayout): HomePortableLayout {
        demand(layout.schemaVersion == 1, "UNSUPPORTED_SCHEMA")
        demand(layout.sourceRevision >= 0, "BAD_REVISION")
        demand(layout.columns in 3..6, "BAD_COLUMNS")
        demand(layout.pages.size in 1..5, "BAD_PAGE_COUNT")
        demand(themePattern.matches(layout.themeRef) && themePattern.matches(layout.fontRef),
            "BAD_APPEARANCE")
        demand(layout.pages.any { it.id == layout.activePageId }, "BAD_ACTIVE_PAGE")
        val allIds = mutableSetOf<String>()
        val signatures = mutableSetOf<String>()
        layout.pages.forEach { page ->
            itemId(page.id)
            demand(allIds.add(page.id), "DUPLICATE_ID")
            demand(page.items.size <= 39, "PAGE_FULL")
            var apps = 0; var widgets = 0; var cards = 0
            page.items.forEach { item ->
                itemId(item.id)
                demand(allIds.add(item.id), "DUPLICATE_ID")
                when (item) {
                    is HomePortableApp -> {
                        apps++
                        demand(HomeLayoutPolicy.validComponent(item.component), "BAD_COMPONENT")
                        text(item.label, 120)
                        demand(item.binding == "needs_rebind" ||
                            item.binding == "unsupported", "BAD_BINDING")
                    }
                    is HomePortableWidget -> {
                        widgets++
                        // Legacy IDs like widget-41 are derived from AppWidgetId.
                        demand(!Regex("widget-[0-9]+").matches(item.id), "DEVICE_WIDGET_ID")
                        demand(item.provider == null ||
                            HomeLayoutPolicy.validComponent(item.provider), "BAD_PROVIDER")
                        demand(item.heightDp in 80..1200, "BAD_WIDGET_HEIGHT")
                        demand(item.binding == "needs_rebind" ||
                            item.binding == "unsupported", "BAD_BINDING")
                        demand(item.provider != null || item.binding == "unsupported",
                            "BAD_BINDING")
                        demand(item.binding != "ready" && item.binding != "bound",
                            "DEVICE_BINDING_FORBIDDEN")
                    }
                    is HomePortableCard -> {
                        cards++
                        demand(item.cardKind in setOf("today_todo", "next_reminder",
                            "pinned_memo", "info_source"), "BAD_CARD_KIND")
                        validateRef(item.source)
                        val expected = allowedKinds[item.cardKind]
                        if (expected != null) demand(item.source == expected, "BAD_CARD_SOURCE")
                        if (item.cardKind == "pinned_memo")
                            demand(item.source.module == "b05" &&
                                item.source.kind == "note", "BAD_CARD_SOURCE")
                        if (item.cardKind == "info_source")
                            demand(item.source.module == "info" &&
                                item.source.kind == "source", "BAD_CARD_SOURCE")
                        demand(item.widthUnits in 1..2 && item.heightDp in 112..400,
                            "BAD_CARD_SIZE")
                        // Info has cardId != sourceId: one source can own
                        // several separately configured metric cards.
                        val uniqueCard = if (item.cardKind == "info_source")
                            item.cardKind + "|" + item.id
                        else item.cardKind + "|" + item.source.module + "|" + item.source.nativeId
                        demand(signatures.add(uniqueCard), "DUPLICATE_CARD")
                    }
                }
            }
            demand(apps <= 30 && widgets <= 3 && cards <= 6, "PAGE_FULL")
        }
        return layout
    }

    fun encode(layout: HomePortableLayout): Map<String, Any?> {
        validate(layout)
        return linkedMapOf(
            "schemaVersion" to 1,
            "sourceRevision" to layout.sourceRevision,
            "columns" to layout.columns,
            "showClock" to layout.showClock,
            "activePageId" to layout.activePageId,
            "themeRef" to layout.themeRef,
            "fontRef" to layout.fontRef,
            "pages" to layout.pages.map { page ->
                mapOf("id" to page.id, "items" to page.items.map { item ->
                    when (item) {
                        is HomePortableApp -> mapOf(
                            "type" to "app", "id" to item.id, "component" to item.component,
                            "label" to item.label, "wasShortcut" to item.wasShortcut,
                            "binding" to item.binding)
                        is HomePortableWidget -> mapOf(
                            "type" to "widget", "id" to item.id, "provider" to item.provider,
                            "heightDp" to item.heightDp, "binding" to item.binding)
                        is HomePortableCard -> mapOf(
                            "type" to "card", "id" to item.id, "cardKind" to item.cardKind,
                            "source" to mapOf("module" to item.source.module,
                                "nativeId" to item.source.nativeId, "kind" to item.source.kind),
                            "widthUnits" to item.widthUnits, "heightDp" to item.heightDp)
                    }
                })
            },
        )
    }

    fun decode(raw: Map<*, *>): HomePortableLayout {
        keys(raw, setOf("schemaVersion", "sourceRevision", "columns", "showClock",
            "activePageId", "themeRef", "fontRef", "pages"))
        demand(integer(raw["schemaVersion"], "BAD_SCHEMA") == 1L, "UNSUPPORTED_SCHEMA")
        val pageList = array(raw["pages"])
        demand(pageList.size in 1..5, "BAD_PAGE_COUNT")
        val pages = pageList.map { value ->
            val page = objectMap(value)
            keys(page, setOf("id", "items"))
            val itemsRaw = array(page["items"])
            demand(itemsRaw.size <= 39, "PAGE_FULL")
            HomePortablePage(string(page["id"], "BAD_PAGE_ID"), itemsRaw.map { entry ->
                val item = objectMap(entry)
                when (string(item["type"], "BAD_TYPE")) {
                    "app" -> {
                        keys(item, setOf("type", "id", "component", "label", "wasShortcut", "binding"))
                        HomePortableApp(string(item["id"], "BAD_ITEM_ID"),
                            string(item["component"], "BAD_COMPONENT"),
                            string(item["label"], "BAD_LABEL"),
                            boolean(item["wasShortcut"]), string(item["binding"], "BAD_BINDING"))
                    }
                    "widget" -> {
                        keys(item, setOf("type", "id", "provider", "heightDp", "binding"))
                        val provider = item["provider"]
                        demand(provider == null || provider is String, "BAD_PROVIDER")
                        HomePortableWidget(string(item["id"], "BAD_ITEM_ID"), provider as String?,
                            smallInt(item["heightDp"], "BAD_WIDGET_HEIGHT"),
                            string(item["binding"], "BAD_BINDING"))
                    }
                    "card" -> {
                        keys(item, setOf("type", "id", "cardKind", "source",
                            "widthUnits", "heightDp"))
                        val source = objectMap(item["source"])
                        keys(source, setOf("module", "nativeId", "kind"))
                        HomePortableCard(string(item["id"], "BAD_ITEM_ID"),
                            string(item["cardKind"], "BAD_CARD_KIND"),
                            HomePortableRef(string(source["module"], "BAD_SOURCE"),
                                string(source["nativeId"], "BAD_SOURCE"),
                                string(source["kind"], "BAD_SOURCE")),
                            smallInt(item["widthUnits"], "BAD_CARD_SIZE"),
                            smallInt(item["heightDp"], "BAD_CARD_SIZE"))
                    }
                    else -> throw HomePortableError("UNKNOWN_ITEM_TYPE")
                }
            })
        }
        return validate(HomePortableLayout(
            schemaVersion = 1,
            sourceRevision = integer(raw["sourceRevision"], "BAD_REVISION"),
            columns = smallInt(raw["columns"], "BAD_COLUMNS"),
            showClock = boolean(raw["showClock"]),
            activePageId = string(raw["activePageId"], "BAD_ACTIVE_PAGE"),
            themeRef = string(raw["themeRef"], "BAD_APPEARANCE"),
            fontRef = string(raw["fontRef"], "BAD_APPEARANCE"),
            pages = pages))
    }

    /**
     * From actual v2/v3 native data, preserving page/pin/card identities.
     * Widget placeholder ID depends on page+slot+provider, NOT widgetId.
     * Reordering an old widget can change the provisional placeholder ID;
     * B2 must maintain a durable logical-ID mapping before activation.
     */
    fun fromNative(
        source: HomeLayoutSnapshot,
        stableWidgetIds: Map<Int, String> = emptyMap()
    ): HomePortablePreflight {
        val current = HomeLayoutPolicy.validate(source)
        val actualWidgets = current.pages.flatMap { page -> page.widgets }.map { it.widgetId }.toSet()
        demand(stableWidgetIds.keys.all { it in actualWidgets }, "ORPHAN_WIDGET_MAPPING")
        demand(stableWidgetIds.values.size == stableWidgetIds.values.toSet().size,
            "DUPLICATE_WIDGET_MAPPING")
        stableWidgetIds.values.forEach { logical ->
            itemId(logical)
            demand(!Regex("widget-[0-9]+").matches(logical), "DEVICE_WIDGET_ID")
        }
        val warnings = mutableListOf<String>()
        if (current.releaseWidgetIds.isNotEmpty()) warnings += "DEVICE_RELEASE_QUEUE_PENDING"
        if (actualWidgets.any { it !in stableWidgetIds }) warnings += "PROVISIONAL_WIDGET_IDS"
        val pages = current.pages.map { page ->
            val items = mutableListOf<HomePortableItem>()
            page.pins.forEach { pin ->
                items += HomePortableApp(pin.id, pin.component, pin.label,
                    wasShortcut = pin.shortcutId != null)
            }
            page.widgets.forEachIndexed { slot, widget ->
                val logical = stableWidgetIds[widget.widgetId] ?: "widget-slot-" +
                    UUID.nameUUIDFromBytes(
                        ("omniflow-home-portable/" + page.id + "/" + slot + "/" +
                            widget.provider.orEmpty()).toByteArray(Charsets.UTF_8)).toString()
                items += HomePortableWidget(logical, widget.provider, widget.heightDp,
                    if (widget.provider == null) "unsupported" else "needs_rebind")
            }
            page.cards.forEach { card ->
                val (kind, ref) = when (card.kind) {
                    HomeCardKind.TODAY_TODO -> "today_todo" to HomePortableRef("todo", "today", "summary")
                    HomeCardKind.NEXT_REMINDER -> "next_reminder" to HomePortableRef("todo", "next", "summary")
                    HomeCardKind.PINNED_MEMO -> "pinned_memo" to HomePortableRef(
                        "b05", card.itemId ?: throw HomePortableError("BAD_CARD_SOURCE"), "note")
                }
                items += HomePortableCard(card.id, kind, ref, card.widthUnits, card.heightDp)
            }
            HomePortablePage(page.id, items)
        }
        val layout = validate(HomePortableLayout(
            sourceRevision = current.revision, columns = current.columns,
            showClock = current.showClock, activePageId = current.activePageId, pages = pages))
        return HomePortablePreflight(
            layout, warnings,
            pages.flatMap { p -> p.items.filter {
                (it is HomePortableWidget && it.binding == "needs_rebind") ||
                    (it is HomePortableApp && it.binding == "needs_rebind")
            }.map { it.id } },
            pages.flatMap { p -> p.items.filter {
                (it is HomePortableWidget && it.binding == "unsupported") ||
                    (it is HomePortableApp && it.binding == "unsupported")
            }.map { it.id } })
    }

    /** Non-destructive v1 audit only. The caller must preserve original preferences. */
    fun fromLegacyV1(raw: Map<String, *>, currentSerial: Long): HomePortablePreflight =
        fromNative(HomeLegacyMigration.migrate(raw, currentSerial))

    /** No silent page loss, especially while a Widget still occupies a removed page. */
    fun shrink(layout: HomePortableLayout, keepPages: Int): HomePortableLayout {
        validate(layout)
        demand(keepPages in 1..layout.pages.size, "BAD_PAGE_COUNT")
        val removed = layout.pages.drop(keepPages)
        demand(removed.none { p -> p.items.any { it is HomePortableWidget } },
            "WIDGET_PAGE_OCCUPIED")
        demand(removed.all { it.items.isEmpty() }, "PAGE_NOT_EMPTY")
        val pages = layout.pages.take(keepPages)
        return validate(layout.copy(pages = pages,
            activePageId = if (pages.any { it.id == layout.activePageId }) layout.activePageId
                else pages.last().id))
    }

    /** Date cards use source timestamps and the requested IANA zone, never a stored "today" label. */
    fun calendarDay(instantMs: Long, zoneId: String): String {
        // java.util.Calendar remains available below Android API 26 without desugaring.
        demand(TimeZone.getAvailableIDs().contains(zoneId), "BAD_TIME_ZONE")
        val cal = GregorianCalendar(TimeZone.getTimeZone(zoneId))
        cal.timeInMillis = instantMs
        return String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
    }
}
