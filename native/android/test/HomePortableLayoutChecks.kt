package dev.omniflow.omniflow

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
            check(candidate.warnings == listOf("DEVICE_RELEASE_QUEUE_PENDING", "PROVISIONAL_WIDGET_IDS"))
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
            val at = 1793061000000L // 2026-10-27T00:30:00Z
            check(HomePortableLayoutCodec.calendarDay(at, "America/Los_Angeles") == "2026-10-26")
            check(HomePortableLayoutCodec.calendarDay(at, "Asia/Shanghai") == "2026-10-27")
        }

        case("json_canonical_roundtrip_and_full_sha") {
            val raw = HomePortableLayoutJson.encode(layout)
            val decoded = HomePortableLayoutJson.decode(raw)
            check(decoded == layout)
            check(HomePortableLayoutJson.encode(decoded) == raw)
            check(Regex("[0-9a-f]{64}").matches(HomePortableLayoutJson.sha256(decoded)))
        }
        case("json_unknown_schema_fail_closed") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("UNSUPPORTED_SCHEMA") {
                HomePortableLayoutJson.decode(raw.replace("\"schemaVersion\":1", "\"schemaVersion\":5"))
            }
        }
        case("json_duplicate_top_level_key_rejected") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("DUPLICATE_JSON_KEY") {
                HomePortableLayoutJson.decode(raw.replaceFirst("{", "{\"columns\":5,"))
            }
        }
        case("json_duplicate_key_with_unicode_escape_rejected") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("DUPLICATE_JSON_KEY") {
                HomePortableLayoutJson.decode(raw.replaceFirst("{", "{\"col\\u0075mns\":5,"))
            }
        }
        case("json_nested_duplicate_key_rejected") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("DUPLICATE_JSON_KEY") {
                HomePortableLayoutJson.decode(raw.replace(
                    "\"nativeId\":", "\"nativeId\":\"x\",\"nativeId\":"))
            }
        }
        case("json_truncated_document_rejected") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("BAD_JSON") { HomePortableLayoutJson.decode(raw.dropLast(4)) }
        }
        case("json_size_limit_includes_multibyte_utf8") {
            rejects("LAYOUT_TOO_LARGE") {
                HomePortableLayoutJson.decode("中".repeat(25000))
            }
        }
        case("json_root_unknown_system_id_rejected") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("UNKNOWN_OR_MISSING_FIELDS") {
                HomePortableLayoutJson.decode(raw.dropLast(1) + ",\"widgetId\":44}")
            }
        }
        case("json_wrong_type_and_null_refused") {
            val raw = HomePortableLayoutJson.encode(layout)
            rejects("BAD_BOOLEAN") {
                HomePortableLayoutJson.decode(raw.replace("\"showClock\":false", "\"showClock\":null"))
            }
        }
        case("json_rejects_invalid_unicode_surrogate") {
            val first = layout.pages.first()
            val modified = first.copy(items = first.items.map { item ->
                if (item is HomePortableApp) item.copy(label = "\uD800") else item
            })
            rejects("BAD_UNICODE") {
                HomePortableLayoutJson.encode(layout.copy(pages =
                    listOf(modified, layout.pages[1])))
            }
        }
        case("widget_provisional_id_is_warned") {
            check("PROVISIONAL_WIDGET_IDS" in candidate.warnings)
        }
        case("stable_widget_mapping_survives_cross_page_move") {
            val mapped = HomePortableLayoutCodec.fromNative(native(),
                mapOf(41 to "logical-widget-aaaa"))
            val w1 = mapped.layout.pages.flatMap { it.items }
                .filterIsInstance<HomePortableWidget>().single()
            check(w1.id == "logical-widget-aaaa")
            check("PROVISIONAL_WIDGET_IDS" !in mapped.warnings)
            val original = native()
            val widget = original.pages[0].widgets.single()
            val moved = original.copy(pages = listOf(
                original.pages[0].copy(widgets = emptyList()),
                original.pages[1].copy(widgets = listOf(widget))))
            val w2 = HomePortableLayoutCodec.fromNative(moved,
                mapOf(41 to "logical-widget-aaaa")).layout.pages.flatMap { it.items }
                .filterIsInstance<HomePortableWidget>().single()
            check(w1.id == w2.id)
        }
        case("widget_mapping_orphan_refused") {
            rejects("ORPHAN_WIDGET_MAPPING") {
                HomePortableLayoutCodec.fromNative(native(), mapOf(99 to "orphan"))
            }
        }
        case("widget_mapping_must_not_encode_os_id") {
            rejects("DEVICE_WIDGET_ID") {
                HomePortableLayoutCodec.fromNative(native(), mapOf(41 to "widget-41"))
            }
        }
        case("storage_staging_blocked_until_stable_widget_ids") {
            val legacy = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()))
            val obs = HomePortableHeadObservation("ws-example", "granted", null, null, 12L)
            val plan = HomePortableStoragePlan.prepare(legacy, obs)
            check(plan.disposition == "blocked" && plan.errorCode == "NEEDS_WIDGET_ID_MAPPING")
        }
        case("storage_staging_blocked_while_release_pending") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native(), mapOf(41 to "logical-widget-aaaa"))
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            check(plan.disposition == "blocked" && plan.errorCode == "DEVICE_RELEASE_QUEUE_PENDING")
        }
        case("storage_ready_request_carries_full_content_hash") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            check(plan.disposition == "ready_to_stage")
            check(plan.errorCode == null && plan.module == "home")
            check(plan.logicalPath == "Config/home-layout.json")
            check(plan.contentSha256 == HomePortableLayoutJson.sha256(mapped.layout))
            check(plan.utf8ByteCount == plan.canonicalJson.toByteArray(Charsets.UTF_8).size)
            check(HomePortableLayoutJson.decode(plan.canonicalJson) == mapped.layout)
            check(!plan.canonicalJson.contains("widget-41"))
            check(!plan.toString().contains("资料"))
        }
        case("storage_conflicting_external_file_is_not_overwritten") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val oldHash = "a".repeat(64)
            val currentHash = "b".repeat(64)
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", currentHash, oldHash, 12L))
            check(plan.disposition == "conflict" && plan.errorCode == "EXTERNAL_EDIT_CONFLICT")
        }
        case("storage_untracked_file_is_conflict") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", "c".repeat(64), null, 12L))
            check(plan.disposition == "conflict" && plan.errorCode == "UNTRACKED_EXISTING_FILE")
        }
        case("storage_mismatched_legacy_revision_is_conflict") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 13L))
            check(plan.disposition == "conflict" && plan.errorCode == "SOURCE_REVISION_CONFLICT")
        }
        case("storage_permission_revocation_does_not_stage") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val plan = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "permission_lost", null, null, 12L))
            check(plan.disposition == "blocked" && plan.errorCode == "PERMISSION_LOST")
        }
        case("storage_invalid_observed_digest_is_rejected") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            rejects("BAD_HASH") {
                HomePortableStoragePlan.prepare(mapped,
                    HomePortableHeadObservation("ws-example", "granted", "not-a-hash", null, 12L))
            }
        }
        case("storage_receipt_verification_keeps_legacy_authority") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val request = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            val receipt = HomePortableStageReceipt("ws-example", "home",
                "Config/home-layout.json", 12L, "verified", request.contentSha256,
                request.contentSha256, request.utf8ByteCount)
            val audit = HomePortableStoragePlan.audit(request, receipt)
            check(audit.state == "verified" && audit.acceptedSha256 == request.contentSha256)
            check(audit.authorityState == "legacy_authority")
        }
        case("storage_receipt_wrong_workspace_is_rejected") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val request = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            rejects("RECEIPT_IDENTITY_MISMATCH") {
                HomePortableStoragePlan.audit(request,
                    HomePortableStageReceipt("another-workspace", "home",
                        request.logicalPath, 12L, "verified",
                        request.contentSha256, request.contentSha256,
                        request.utf8ByteCount))
            }
        }
        case("storage_stage_is_not_qualified_as_verified") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val request = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            val audit = HomePortableStoragePlan.audit(request,
                HomePortableStageReceipt("ws-example", "home",
                    request.logicalPath, 12L, "staged", request.contentSha256,
                    null, null))
            check(audit.state == "staged" && audit.acceptedSha256 == null)
        }
        case("storage_readback_mismatch_reports_conflict") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val request = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            val audit = HomePortableStoragePlan.audit(request,
                HomePortableStageReceipt("ws-example", "home",
                    request.logicalPath, 12L, "verified", request.contentSha256,
                    "d".repeat(64), request.utf8ByteCount))
            check(audit.state == "conflict" && audit.errorCode == "READ_BACK_MISMATCH")
        }
        case("storage_cannot_accept_file_primary_from_candidate_receipt") {
            val mapped = HomePortableLayoutCodec.fromNative(
                native().copy(releaseWidgetIds = emptyList()),
                mapOf(41 to "logical-widget-aaaa"))
            val request = HomePortableStoragePlan.prepare(mapped,
                HomePortableHeadObservation("ws-example", "granted", null, null, 12L))
            rejects("UNSUPPORTED_RECEIPT_STATE") {
                HomePortableStoragePlan.audit(request,
                    HomePortableStageReceipt("ws-example", "home",
                        request.logicalPath, 12L, "file_primary",
                        request.contentSha256, request.contentSha256,
                        request.utf8ByteCount))
            }
        }

        case("info_multi_card_same_source_retains_distinct_card_id") {
            val base = layout.copy(pages = listOf(HomePortablePage("p0", listOf(
                HomePortableCard("info-card-a", "info_source",
                    HomePortableRef("info", "shared-source", "source"), 1, 140),
                HomePortableCard("info-card-b", "info_source",
                    HomePortableRef("info", "shared-source", "source"), 2, 180)
            ))))
            check(HomePortableLayoutJson.decode(HomePortableLayoutJson.encode(base)) == base)
            check(base.pages.first().items.map { it.id } == listOf("info-card-a", "info-card-b"))
        }
        case("info_duplicate_card_id_rejected_even_with_other_sources") {
            val base = HomePortableLayout(sourceRevision = 1, columns = 4, showClock = true,
                activePageId = "p0", pages = listOf(HomePortablePage("p0", listOf(
                    HomePortableCard("shared", "info_source",
                        HomePortableRef("info", "a", "source"), 1, 140),
                    HomePortableCard("shared", "info_source",
                        HomePortableRef("info", "b", "source"), 1, 140)
                ))))
            rejects("DUPLICATE_ID") { HomePortableLayoutCodec.validate(base) }
        }

        case("utf8_codec_roundtrip_preserves_cjk_labels") {
            val encoded = HomePortableLayoutJson.encodeUtf8(layout)
            val roundtrip = HomePortableLayoutJson.decodeUtf8(encoded)
            check(roundtrip == layout)
            check(String(encoded, Charsets.UTF_8) == HomePortableLayoutJson.encode(layout))
        }
        case("utf8_invalid_continuation_byte_is_rejected") {
            rejects("BAD_UTF8") {
                HomePortableLayoutJson.decodeUtf8(byteArrayOf(0x7b, 0xc3.toByte(), 0x28, 0x7d))
            }
        }
        case("utf8_file_over_budget_fails_before_decode") {
            rejects("LAYOUT_TOO_LARGE") {
                HomePortableLayoutJson.decodeUtf8(ByteArray(HomePortableLayoutCodec.MAX_BYTES + 1))
            }
        }
        return completed
    }
}
