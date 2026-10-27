package dev.omniflow.omniflow

import java.time.Instant

/**
 * Pure Kotlin executable contract cases. Add this file and
 * HomePortableLayout.kt to the native Host test sources during B10 bootstrap.
 */
internal object HomePortableLayoutChecks {
    private var completed = 0
    private fun case(name: String, action: () -> Unit) {
        action()
        completed++
        println("PASS S08H " + name)
    }
    private fun rejects(code: String, action: () -> Unit) {
        val failure = runCatching(action).exceptionOrNull()
        check((failure as? HomePortableError)?.code == code) {
            "Expected " + code + ", got " + failure
        }
    }
    private val memoId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
    private fun native(): HomeLayoutSnapshot = HomeLayoutPolicy.validate(
        HomeLayoutSnapshot(schemaVersion = 3, revision = 12, columns = 5,
            showClock = false, activePageId = "p0", pages = listOf(
                HomePage("p0",
                    pins = listOf(HomePin("pin-one", "example.app/.Main", 7,
                        shortcutId = "private-shortcut", label = "资料")),
                    widgets = listOf(HomeWidget("widget-41", 41,
                        "sample.widget/.Provider", 7, 220)),
                    cards = listOf(HomeCard("memo-one", HomeCardKind.PINNED_MEMO,
                        memoId, 2, 152))),
                HomePage("p1")), releaseWidgetIds = listOf(99)))

    @JvmStatic fun main(args: Array<String>) { runAll() }
    fun runAll(): Int {
        completed = 0
        val candidate = HomePortableLayoutCodec.fromNative(native())
        val layout = candidate.layout
        case("preserve_page_columns_clock_revision") {
            check(layout.pages.map { it.id } == listOf("p0", "p1"))
            check(layout.columns == 5 && !layout.showClock && layout.sourceRevision == 12L)
            check(layout.activePageId == "p0")
        }
        case("no_os_widget_identifiers_in_export") {
            val wire = HomePortableLayoutCodec.encode(layout).toString()
            check(!wire.contains("widget-41"))
            check(!wire.contains("widgetId"))
            check(!wire.contains("userSerial"))
            check(!wire.contains("private-shortcut"))
            check(!wire.contains("releaseWidgetIds"))
            check(!wire.contains("bindIntent"))
        }
        case("widget_is_unbound_placeholder") {
            val widget = layout.pages.first().items.filterIsInstance<HomePortableWidget>().single()
            check(widget.binding == "needs_rebind")
            check(widget.provider == "sample.widget/.Provider")
            check(widget.id != "widget-41")
        }
        case("pin_shortcut_keeps_indicator_not_secret") {
            val pin = layout.pages.first().items.filterIsInstance<HomePortableApp>().single()
            check(pin.wasShortcut && pin.binding == "needs_rebind")
            check(pin.id == "pin-one")
        }
        case("pending_release_warning_without_export") {
            check(candidate.warnings == listOf("DEVICE_RELEASE_QUEUE_PENDING"))
            check(candidate.needsRebind.size == 2)
        }
        case("memo_target_precise_business_uuid") {
            val card = layout.pages.first().items.filterIsInstance<HomePortableCard>().single()
            check(card.source == HomePortableRef("b05", memoId, "note"))
        }
        case("codec_map_roundtrip") {
            check(HomePortableLayoutCodec.decode(HomePortableLayoutCodec.encode(layout)) == layout)
        }
        case("v2_native_preflight") {
            val v2 = HomeLayoutSnapshot(activePageId = "p0", pages = listOf(HomePage("p0")))
            check(HomePortableLayoutCodec.fromNative(v2).layout.pages.size == 1)
        }
        case("v1_pref_preflight_is_non_destructive") {
            val source = mapOf("pages" to 1, "widgets_0" to "7", "columns" to 3)
            val plan = HomePortableLayoutCodec.fromLegacyV1(source, 5)
            check(plan.layout.columns == 3)
            check(plan.layout.pages.first().items.filterIsInstance<HomePortableWidget>().single()
                .binding == "unsupported")
            check(source["widgets_0"] == "7")
        }
        case("unknown_schema_refused") {
            rejects("UNSUPPORTED_SCHEMA") { HomePortableLayoutCodec.validate(layout.copy(schemaVersion = 2)) }
        }
        case("extra_root_widget_id_refused") {
            val raw = HomePortableLayoutCodec.encode(layout).toMutableMap()
            raw["widgetId"] = 41
            rejects("UNKNOWN_OR_MISSING_FIELDS") { HomePortableLayoutCodec.decode(raw) }
        }
        case("extra_root_host_id_refused") {
            val raw = HomePortableLayoutCodec.encode(layout).toMutableMap()
            raw["appWidgetHostId"] = 41201
            rejects("UNKNOWN_OR_MISSING_FIELDS") { HomePortableLayoutCodec.decode(raw) }
        }
        case("wrong_column_count_refused") {
            rejects("BAD_COLUMNS") { HomePortableLayoutCodec.validate(layout.copy(columns = 7)) }
        }
        case("sixth_page_refused") {
            val extra = (2..5).map { HomePortablePage("extra-" + it, emptyList()) }
            rejects("BAD_PAGE_COUNT") {
                HomePortableLayoutCodec.validate(layout.copy(pages = layout.pages + extra))
            }
        }
        case("widget_binding_cannot_be_ported") {
            val first = layout.pages.first()
            val modified = first.copy(items = first.items.map { item ->
                if (item is HomePortableWidget) item.copy(binding = "bound") else item
            })
            rejects("BAD_BINDING") {
                HomePortableLayoutCodec.validate(layout.copy(pages =
                    listOf(modified, layout.pages[1])))
            }
        }
        case("imported_legacy_device_id_is_rejected") {
            val first = layout.pages.first()
            val modified = first.copy(items = first.items.map { item ->
                if (item is HomePortableWidget) item.copy(id = "widget-41") else item
            })
            rejects("DEVICE_WIDGET_ID") {
                HomePortableLayoutCodec.validate(layout.copy(pages =
                    listOf(modified, layout.pages[1])))
            }
        }
        case("widget_without_provider_must_be_unsupported") {
            val first = layout.pages.first()
            val modified = first.copy(items = first.items.map { item ->
                if (item is HomePortableWidget) item.copy(provider = null) else item
            })
            rejects("BAD_BINDING") {
                HomePortableLayoutCodec.validate(layout.copy(pages =
                    listOf(modified, layout.pages[1])))
            }
        }
        case("unknown_card_source_refused") {
            val first = layout.pages.first()
            val modified = first.copy(items = first.items.map { item ->
                if (item is HomePortableCard) item.copy(
                    source = HomePortableRef("b05", "web-url", "note")) else item
            })
            rejects("BAD_DEEP_LINK") {
                HomePortableLayoutCodec.validate(layout.copy(pages =
                    listOf(modified, layout.pages[1])))
            }
        }
        case("deep_link_path_injection_refused") {
            rejects("BAD_SOURCE_ID") {
                HomePortableLayoutCodec.validateRef(
                    HomePortableRef("b05", "../../settings", "note"))
            }
        }
        case("widget_page_cannot_be_shrunk") {
            val originalFirst = layout.pages.first()
            val widget = originalFirst.items.filterIsInstance<HomePortableWidget>().single()
            val modified = layout.copy(pages = listOf(
                originalFirst.copy(items = originalFirst.items.filterNot { it is HomePortableWidget }),
                layout.pages[1].copy(items = listOf(widget))))
            rejects("WIDGET_PAGE_OCCUPIED") {
                HomePortableLayoutCodec.shrink(modified, 1)
            }
        }
        case("page_cannot_be_shrunk_with_memo") {
            val originalFirst = layout.pages.first()
            val memo = originalFirst.items.filterIsInstance<HomePortableCard>().single()
            val modified = layout.copy(pages = listOf(
                originalFirst.copy(items = originalFirst.items.filterNot { it is HomePortableCard }),
                layout.pages[1].copy(items = listOf(memo))))
            rejects("PAGE_NOT_EMPTY") { HomePortableLayoutCodec.shrink(modified, 1) }
        }
        case("empty_last_page_can_shrink") {
            check(HomePortableLayoutCodec.shrink(layout, 1).pages.map { it.id } == listOf("p0"))
        }
        case("time_zone_day_not_saved_display_string") {
            val at = Instant.parse("2026-10-27T00:30:00Z").toEpochMilli()
            check(HomePortableLayoutCodec.calendarDay(at, "America/Los_Angeles") == "2026-10-26")
            check(HomePortableLayoutCodec.calendarDay(at, "Asia/Shanghai") == "2026-10-27")
        }
        return completed
    }
}
