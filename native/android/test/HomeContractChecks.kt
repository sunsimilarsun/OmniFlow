package dev.omniflow.omniflow

internal object HomeContractChecks {
    private var count = 0
    private fun case(name: String, body: () -> Unit) { body(); count++; println("PASS $name") }
    private fun reject(code: String? = null, body: () -> Unit) {
        val error = runCatching(body).exceptionOrNull() ?: error("Expected rejection")
        if (code != null) check((error as? HomeStateException)?.code == code) { "Expected $code, got $error" }
    }
    private fun base() = HomeLayoutSnapshot(activePageId = "p0", pages = listOf(HomePage("p0"), HomePage("p1")))
    private fun pin(id: String = "app-a", component: String = "example.app/.Main", serial: Long = 0) = HomePin(id, component, serial)
    private fun widget(id: Int = 41) = HomeWidget("widget-$id", id, "example.widget/.Provider", 0)
    private fun tx(phase: HomeWidgetPhase = HomeWidgetPhase.PLANNED) = HomeWidgetTransaction("binding-1", "p0",
        "example.widget/.Provider", 0, if (phase == HomeWidgetPhase.PLANNED) 0 else 41, 8000, 8001, phase)
    private fun infoWire(
        id: String = "card-1",
        primary: String = "0",
        status: String = "ready",
        updatedAt: Long = 1L,
        refreshMinutes: Int = 30,
    ): Map<String, Any> = mapOf(
        "cardId" to id,
        "sourceId" to "source-1",
        "title" to "额度",
        "primary" to primary,
        "secondary" to "测试来源",
        "status" to status,
        "updatedAt" to updatedAt,
        "refreshMinutes" to refreshMinutes,
    )
    fun runAll(): Int {
        count = 0
        case("fresh_has_three_pages") { check(HomeLegacyMigration.migrate(emptyMap<String, Any>(), 0).pages.size == 3) }
        case("legacy_default_stays_two") { check(HomeLegacyMigration.migrate(mapOf("columns" to 4), 0).pages.size == 2) }
        case("legacy_preserves_page_and_columns") { val s = HomeLegacyMigration.migrate(mapOf("pages" to 4, "columns" to 6, "current_page" to 2), 7); check(s.columns == 6 && s.activePageId == "page-legacy-2") }
        case("legacy_preserves_pins") { val s = HomeLegacyMigration.migrate(mapOf("pins_0" to "a.b/.Main\nc.d/.Other"), 9); check(s.pages.first().pins.map { it.component } == listOf("a.b/.Main", "c.d/.Other")); check(s.pages.first().pins.all { it.userSerial == 9L }) }
        case("legacy_preserves_widget_ids") { val s = HomeLegacyMigration.migrate(mapOf("widgets_0" to "21,22,23"), 0); check(s.pages.first().widgets.map { it.widgetId } == listOf(21,22,23)) }
        case("legacy_stable_repeat") { val raw = mapOf("pins_0" to "a.b/.Main", "widgets_1" to "14"); check(HomeLegacyMigration.migrate(raw,0) == HomeLegacyMigration.migrate(raw,0)) }
        case("legacy_hidden_page_recovered") { val s = HomeLegacyMigration.migrate(mapOf("pages" to 1, "widgets_4" to "99"),0); check(s.pages.size == 5 && s.pages[4].widgets.single().widgetId == 99) }
        case("legacy_same_page_duplicate_reference_deduplicated") { check(HomeLegacyMigration.migrate(mapOf("widgets_0" to "12,12"),0).pages[0].widgets.size == 1) }
        case("legacy_cross_page_widget_rejected") { reject("DUPLICATE_WIDGET") { HomeLegacyMigration.migrate(mapOf("widgets_0" to "12", "widgets_1" to "12"),0) } }
        case("legacy_bad_prefs_type_rejected") { reject("LEGACY_BAD_TYPE") { HomeLegacyMigration.migrate(mapOf("columns" to "4"),0) } }
        case("legacy_bad_component_rejected") { reject("LEGACY_BAD_COMPONENT") { HomeLegacyMigration.migrate(mapOf("pins_0" to "../../bad"),0) } }
        case("legacy_invalid_widget_rejected") { reject("LEGACY_BAD_WIDGET") { HomeLegacyMigration.migrate(mapOf("widgets_0" to "1,no"),0) } }
        case("legacy_oversize_widgets_not_truncated") { reject("PAGE_FULL") { HomeLegacyMigration.migrate(mapOf("widgets_0" to "1,2,3,4"),0) } }
        case("legacy_bad_pages_rejected") { reject("LEGACY_INVALID") { HomeLegacyMigration.migrate(mapOf("pages" to 8),0) } }
        case("legacy_negative_serial_rejected") { reject("LEGACY_INVALID") { HomeLegacyMigration.migrate(emptyMap<String,Any>(),-1) } }
        case("legacy_unknown_keys_do_not_change_known_layout") { check(HomeLegacyMigration.migrate(mapOf("pages" to 2,"newkey" to "kept-in-backup"),0).pages.size == 2) }
        case("legacy_out_of_range_occupied_slot_refused") { reject("LEGACY_UNSUPPORTED_SLOT") { HomeLegacyMigration.migrate(mapOf("widgets_5" to "91"),0) } }
        case("legacy_unknown_named_slot_refused") { reject("LEGACY_UNSUPPORTED_SLOT") { HomeLegacyMigration.migrate(mapOf("pins_unknown" to "a.b/.Main"),0) } }
        case("legacy_empty_out_of_range_slot_kept_in_backup") { check(HomeLegacyMigration.migrate(mapOf("widgets_8" to ""),0).pages.size == 2) }
        case("initial_pages_ids_unique") { val s = HomeLayoutPolicy.initial(5); check(s.pages.map { it.id }.distinct().size == 5) }
        case("unknown_schema_not_defaulted") { reject("UNSUPPORTED_SCHEMA") { HomeLayoutPolicy.validate(base().copy(schemaVersion = 7)) } }
        case("invalid_active_page_not_defaulted") { reject("BAD_ACTIVE_PAGE") { HomeLayoutPolicy.select(base(), "missing") } }
        case("bad_columns_rejected") { reject("BAD_COLUMNS") { HomeLayoutPolicy.appearance(base(), columns = 7) } }
        case("clock_and_columns_keep_items") { val s = HomeLayoutPolicy.pin(HomeLayoutPolicy.addWidget(base(),"p0",widget()),"p1",pin()); val n = HomeLayoutPolicy.appearance(s,6,false); check(n.pages == s.pages && !n.showClock) }
        case("page_add_selects_stable_id") { val n = HomeLayoutPolicy.addPage(base(),"new-page"); check(n.activePageId == "new-page" && n.pages.last().id == "new-page") }
        case("sixth_page_rejected") { reject("BAD_PAGE_COUNT") { HomeLayoutPolicy.addPage(HomeLayoutPolicy.initial(5),"sixth") } }
        case("last_page_rejected") { reject("LAST_PAGE") { HomeLayoutPolicy.removeLastPage(HomeLayoutPolicy.initial(1)) } }
        case("remove_empty_last_keeps_first_id") { val n=HomeLayoutPolicy.removeLastPage(base());check(n.pages.single().id == "p0") }
        case("remove_nonempty_pin_page_refused") { reject("PAGE_NOT_EMPTY") { HomeLayoutPolicy.removeLastPage(HomeLayoutPolicy.pin(base(),"p1",pin())) } }
        case("remove_nonempty_widget_page_refused") { reject("PAGE_NOT_EMPTY") { HomeLayoutPolicy.removeLastPage(HomeLayoutPolicy.addWidget(base(),"p1",widget())) } }
        case("remove_last_preserves_active_elsewhere") { val s=HomeLayoutPolicy.addPage(base(),"p2").copy(activePageId="p1");check(HomeLayoutPolicy.removeLastPage(s).activePageId == "p1") }
        case("move_widget_before_remove_keeps_id") { var s=HomeLayoutPolicy.addWidget(base(),"p1",widget());s=HomeLayoutPolicy.moveWidget(s,41,"p0");s=HomeLayoutPolicy.removeLastPage(s);check(s.pages.single().widgets.single().widgetId == 41) }
        case("move_to_full_page_refused") { var s=base();(1..3).forEach { s=HomeLayoutPolicy.addWidget(s,"p0",widget(it)) };s=HomeLayoutPolicy.addWidget(s,"p1",widget(10));reject("PAGE_FULL") { HomeLayoutPolicy.moveWidget(s,10,"p0") } }
        case("duplicate_pin_is_noop") { val s=HomeLayoutPolicy.pin(base(),"p0",pin());check(HomeLayoutPolicy.pin(s,"p0",pin("different")) == s) }
        case("same_component_other_profile_distinct") { val s=HomeLayoutPolicy.pin(HomeLayoutPolicy.pin(base(),"p0",pin()),"p0",pin("other",serial=10));check(s.pages[0].pins.size == 2) }
        case("pin_custom_name_keeps_app_and_user_identity") {
            val original = HomeLayoutPolicy.pin(base(), "p0", pin())
            val renamed = HomeLayoutPolicy.renamePin(original, "app-a", "课程")
            check(renamed.pages[0].pins.single() == pin().copy(label = "课程"))
        }
        case("pin_empty_name_resets_to_provider_label") {
            val original = HomeLayoutPolicy.pin(base(), "p0", pin().copy(label = "自定义"))
            check(HomeLayoutPolicy.renamePin(original, "app-a", "").pages[0].pins.single().label.isEmpty())
        }
        case("pin_invalid_name_rejected_without_silent_truncation") {
            val original = HomeLayoutPolicy.pin(base(), "p0", pin())
            reject("BAD_LABEL") { HomeLayoutPolicy.renamePin(original, "app-a", "x".repeat(121)) }
            reject("BAD_LABEL") { HomeLayoutPolicy.renamePin(original, "app-a", "a\u0000b") }
        }
        case("pin_rename_unknown_id_refused") {
            reject("ITEM_MISSING") { HomeLayoutPolicy.renamePin(base(), "missing", "名称") }
        }
        case("pin_drag_before_exact_target_preserves_stable_identity") {
            var s = base()
            s = HomeLayoutPolicy.pin(s, "p0", pin("a", "app.a/.Main"))
            s = HomeLayoutPolicy.pin(s, "p0", pin("b", "app.b/.Main"))
            s = HomeLayoutPolicy.pin(s, "p0", pin("c", "app.c/.Main"))
            val result = HomeLayoutPolicy.reorderPinBefore(s, "c", "a")
            check(result.pages[0].pins.map { it.id } == listOf("c", "a", "b"))
            check(result.pages[0].pins.associateBy { it.id } == s.pages[0].pins.associateBy { it.id })
        }
        case("pin_drag_self_is_noop_and_missing_target_refused") {
            val s = HomeLayoutPolicy.pin(base(), "p0", pin())
            check(HomeLayoutPolicy.reorderPinBefore(s, "app-a", "app-a") == s)
            reject("TARGET_MISSING") { HomeLayoutPolicy.reorderPinBefore(s, "app-a", "other") }
            reject("ITEM_MISSING") { HomeLayoutPolicy.reorderPinBefore(s, "absent", "app-a") }
        }
        case("pin_drag_does_not_reorder_a_different_page") {
            val s = HomeLayoutPolicy.pin(HomeLayoutPolicy.pin(base(), "p0", pin()), "p1", pin("b", "app.b/.Main"))
            reject("TARGET_MISSING") { HomeLayoutPolicy.reorderPinBefore(s, "app-a", "b") }
        }
        case("pin_reorder_no_new_identity") { val s=HomeLayoutPolicy.pin(HomeLayoutPolicy.pin(base(),"p0",pin()),"p0",pin("b","other.app/.Main"));val n=HomeLayoutPolicy.movePin(s,"b","p0",-1);check(n.pages[0].pins.map { it.id } == listOf("b","app-a")) }
        case("pin_move_preserves_serial") { val s=HomeLayoutPolicy.pin(base(),"p0",pin(serial=11));val n=HomeLayoutPolicy.movePin(s,"app-a","p1");check(n.pages[0].pins.isEmpty() && n.pages[1].pins.single().userSerial == 11L) }
        case("pin_move_duplicate_target_refused") { val s=HomeLayoutPolicy.pin(HomeLayoutPolicy.pin(base(),"p0",pin()),"p1",pin("b"));reject("DUPLICATE_PIN") { HomeLayoutPolicy.movePin(s,"app-a","p1") } }
        case("unpin_keeps_widgets") { val s=HomeLayoutPolicy.pin(HomeLayoutPolicy.addWidget(base(),"p0",widget()),"p0",pin());check(HomeLayoutPolicy.unpin(s,"app-a").containsWidget(41)) }
        case("widget_commit_replay_is_noop") { val s=HomeLayoutPolicy.addWidget(base(),"p0",widget());check(HomeLayoutPolicy.addWidget(s,"p0",widget()) == s) }
        case("widget_remove_queues_specific_id") { val s=HomeLayoutPolicy.addWidget(base(),"p0",widget());val n=HomeLayoutPolicy.removeWidget(s,41);check(!n.containsWidget(41) && n.releaseWidgetIds == listOf(41)) }
        case("widget_unknown_remove_does_not_queue") { check(HomeLayoutPolicy.removeWidget(base(),77) == base()) }
        case("widget_release_ack_keeps_other_queue") { val s=base().copy(releaseWidgetIds=listOf(41,42));check(HomeLayoutPolicy.acknowledgeRelease(s,41).releaseWidgetIds == listOf(42)) }
        case("widget_referenced_release_refused") { reject("REFERENCED_WIDGET_RELEASE") { HomeLayoutPolicy.validate(HomeLayoutPolicy.addWidget(base(),"p0",widget()).copy(releaseWidgetIds=listOf(41))) } }
        case("widget_pending_release_cannot_readd") { reject("WIDGET_RELEASE_PENDING") { HomeLayoutPolicy.addWidget(base().copy(releaseWidgetIds=listOf(41)),"p0",widget()) } }
        case("widget_resize_keeps_identity") { val s=HomeLayoutPolicy.addWidget(base(),"p0",widget());val n=HomeLayoutPolicy.resizeWidget(s,41,320);check(n.pages[0].widgets.single() == widget().copy(heightDp=320)) }
        case("widget_bad_size_refused") { reject("BAD_WIDGET_HEIGHT") { HomeLayoutPolicy.resizeWidget(HomeLayoutPolicy.addWidget(base(),"p0",widget()),41,9000) } }
        case("stale_revision_refused") { reject("REVISION_CONFLICT") { HomeLayoutPolicy.commit(base().copy(revision=2),1) { it.copy(showClock=false) } } }
        case("noop_does_not_increment_revision") { check(HomeLayoutPolicy.commit(base(),0) { it } == base()) }
        case("successful_mutation_increments_once") { check(HomeLayoutPolicy.commit(base(),0) { it.copy(columns=5) }.revision == 1L) }
        case("caller_cannot_change_revision") { reject("CALLER_CHANGED_REVISION") { HomeLayoutPolicy.commit(base(),0) { it.copy(revision=3) } } }
        case("revision_overflow_refused") { reject("REVISION_EXHAUSTED") { HomeLayoutPolicy.commit(base().copy(revision=Long.MAX_VALUE),Long.MAX_VALUE) { it.copy(columns=5) } } }
        case("gesture_scrollable_content_not_search") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,true);check(p.up(180f,100f)==HomeGesture.NONE) }
        case("gesture_empty_content_search") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,false);check(p.up(180f,100f)==HomeGesture.SEARCH) }
        case("gesture_dedicated_zone_search_even_long_page") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.SEARCH_ZONE,true);check(p.up(180f,100f)==HomeGesture.SEARCH) }
        case("gesture_widget_never_stolen") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.WIDGET,false);check(p.up(300f,200f)==HomeGesture.NONE) }
        case("gesture_app_click_never_stolen") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.INTERACTIVE,false);check(p.up(180f,80f)==HomeGesture.NONE) }
        case("gesture_system_edge_never_stolen") { val p=HomeGesturePolicy();p.down(5f,200f,360f,HomeTouchRegion.SYSTEM_EDGE,false);check(p.up(200f,200f)==HomeGesture.NONE) }
        case("gesture_left_next") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,true);check(p.up(70f,200f)==HomeGesture.NEXT) }
        case("gesture_right_previous") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,true);check(p.up(290f,200f)==HomeGesture.PREVIOUS) }
        case("gesture_short_tap_no_navigation") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.SEARCH_ZONE,false);check(p.up(185f,199f)==HomeGesture.NONE) }
        case("gesture_diagonal_no_navigation") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,false);check(p.up(270f,110f)==HomeGesture.NONE) }
        case("gesture_not_center_no_search") { val p=HomeGesturePolicy();p.down(25f,200f,360f,HomeTouchRegion.SEARCH_ZONE,false);check(p.up(25f,100f)==HomeGesture.NONE) }
        case("gesture_cancel_never_dispatches") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.SEARCH_ZONE,false);p.move(180f,100f);p.cancel();check(p.up(180f,50f)==HomeGesture.NONE) }
        case("gesture_reverse_at_release_cancelled") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,false);p.move(280f,200f);check(p.up(70f,200f)==HomeGesture.NONE) }
        case("gesture_nan_rejected") { val p=HomeGesturePolicy();p.down(Float.NaN,200f,360f,HomeTouchRegion.SEARCH_ZONE,false);check(p.up(180f,50f)==HomeGesture.NONE) }
        case("gesture_next_stream_not_time_suppressed") { val p=HomeGesturePolicy();p.down(180f,200f,360f,HomeTouchRegion.SEARCH_ZONE,false);check(p.up(180f,100f)==HomeGesture.SEARCH);p.down(180f,200f,360f,HomeTouchRegion.BLANK_CONTENT,false);check(p.up(290f,200f)==HomeGesture.PREVIOUS) }
        case("info_snapshot_zero_is_real_data") {
            val card = HomeInfoSnapshotPolicy.fromWire(listOf(infoWire(primary = "0 次"))).single()
            check(card.primary == "0 次" && card.status == "ready")
        }
        case("info_snapshot_stale_preserves_success_time") {
            val card = HomeInfoSnapshotPolicy.fromWire(listOf(infoWire(status = "stale", updatedAt = 42L))).single()
            check(card.status == "stale" && card.updatedAt == 42L)
        }
        case("info_snapshot_card_count_is_bounded") {
            reject { HomeInfoSnapshotPolicy.fromWire((0..HomeInfoSnapshotPolicy.MAX_CARDS).map {
                infoWire(id = "card-$it")
            }) }
        }
        case("info_snapshot_control_text_rejected") {
            reject { HomeInfoSnapshotPolicy.fromWire(listOf(infoWire(primary = "bad\nvalue"))) }
        }
        case("info_snapshot_ttl_expires_without_network") {
            val at = 1_000L
            val card = HomeInfoSnapshotPolicy.fromWire(
                listOf(infoWire(updatedAt = at, refreshMinutes = 15))).single()
            check(!card.isStaleAt(at + 14L * 60_000))
            check(card.isStaleAt(at + 15L * 60_000))
        }
        case("info_snapshot_manual_source_does_not_auto_expire") {
            val card = HomeInfoSnapshotPolicy.fromWire(
                listOf(infoWire(updatedAt = 1L, refreshMinutes = 0))).single()
            check(!card.isStaleAt(90L * 24 * 3600 * 1000))
        }
        case("info_snapshot_legacy_missing_ttl_uses_manual_mode") {
            val card = HomeInfoSnapshotPolicy.fromWire(
                listOf(infoWire().minus("refreshMinutes"))).single()
            check(card.refreshMinutes == 0)
        }
        case("info_snapshot_invalid_ttl_refused") {
            reject { HomeInfoSnapshotPolicy.fromWire(
                listOf(infoWire(refreshMinutes = 1))) }
        }
        case("home_card_add_upgrades_layout_without_replacing_widgets") {
            val old = HomeLayoutPolicy.addWidget(base(), "p0", widget())
            val next = HomeLayoutPolicy.addCard(old, "p0", HomeCard("focus-todo", HomeCardKind.TODAY_TODO))
            check(next.schemaVersion == 3 && next.containsWidget(41))
            check(next.pages[0].cards.single().kind == HomeCardKind.TODAY_TODO)
        }
        case("home_card_reorder_move_resize_remove") {
            var s = HomeLayoutPolicy.addCard(base(), "p0", HomeCard("todo", HomeCardKind.TODAY_TODO))
            s = HomeLayoutPolicy.addCard(s, "p0", HomeCard("reminder", HomeCardKind.NEXT_REMINDER))
            s = HomeLayoutPolicy.moveCard(s, "reminder", "p0", -1)
            check(s.pages[0].cards.first().id == "reminder")
            s = HomeLayoutPolicy.moveCard(s, "reminder", "p1")
            s = HomeLayoutPolicy.resizeCard(s, "reminder", 1, 192)
            check(s.pages[1].cards.single().widthUnits == 1)
            s = HomeLayoutPolicy.removeCard(s, "reminder")
            check(s.pages[1].cards.isEmpty() && s.pages[0].cards.single().id == "todo")
        }
        case("home_card_duplicate_kind_refused") {
            val s = HomeLayoutPolicy.addCard(base(), "p0", HomeCard("todo", HomeCardKind.TODAY_TODO))
            reject("DUPLICATE_CARD") { HomeLayoutPolicy.addCard(s, "p1", HomeCard("todo2", HomeCardKind.TODAY_TODO)) }
        }
        case("home_card_bad_memo_target_refused") {
            reject("BAD_CARD_TARGET") { HomeLayoutPolicy.addCard(base(), "p0",
                HomeCard("memo", HomeCardKind.PINNED_MEMO, itemId = "../../bad")) }
        }
        case("home_card_memo_exact_uuid_preserved") {
            val id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val s = HomeLayoutPolicy.addCard(base(), "p0",
                HomeCard("memo", HomeCardKind.PINNED_MEMO, itemId = id))
            check(s.pages[0].cards.single().itemId == id)
        }
        case("home_card_page_cannot_be_deleted_while_nonempty") {
            val s = HomeLayoutPolicy.addCard(base(), "p1", HomeCard("todo", HomeCardKind.TODAY_TODO))
            reject("PAGE_NOT_EMPTY") { HomeLayoutPolicy.removeLastPage(s) }
        }
        case("home_card_bad_height_rejected") {
            val s = HomeLayoutPolicy.addCard(base(), "p0", HomeCard("todo", HomeCardKind.TODAY_TODO))
            reject("BAD_CARD_SIZE") { HomeLayoutPolicy.resizeCard(s, "todo", 2, 40) }
        }
        case("focus_snapshot_todo_counts_and_memo_states") {
            val id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val wire = mapOf(
                "schemaVersion" to 1, "updatedAt" to 1_000L,
                "todo" to mapOf("status" to "ready", "incompleteCount" to 4,
                    "overdueCount" to 1, "upcoming" to listOf("交资料")),
                "nextReminder" to mapOf("status" to "missing",
                    "itemId" to null, "title" to "", "dueAt" to 0L),
                "memos" to listOf(mapOf("itemId" to id, "status" to "permission_lost",
                    "title" to "", "excerpt" to "")),
            )
            val snap = HomeFocusSnapshotPolicy.fromWire(wire)
            check(snap.todo.incompleteCount == 4 && snap.todo.overdueCount == 1)
            check(snap.memos.single().status == "permission_lost")
            check(!snap.isStaleAt(1_000L) && snap.isStaleAt(86_401_000L))
        }
        case("focus_snapshot_does_not_treat_missing_as_zero_completed") {
            val wire = mapOf("schemaVersion" to 1, "updatedAt" to 1L,
                "todo" to mapOf("status" to "missing", "incompleteCount" to 1,
                    "overdueCount" to 0, "upcoming" to emptyList<String>()),
                "nextReminder" to mapOf("status" to "missing",
                    "itemId" to null, "title" to "", "dueAt" to 0L),
                "memos" to emptyList<Map<String, Any>>())
            reject { HomeFocusSnapshotPolicy.fromWire(wire) }
        }
        case("focus_snapshot_deleted_memo_must_not_leak_old_excerpt") {
            val id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
            val wire = mapOf("schemaVersion" to 1, "updatedAt" to 1L,
                "todo" to mapOf("status" to "ready", "incompleteCount" to 0,
                    "overdueCount" to 0, "upcoming" to emptyList<String>()),
                "nextReminder" to mapOf("status" to "missing",
                    "itemId" to null, "title" to "", "dueAt" to 0L),
                "memos" to listOf(mapOf("itemId" to id, "status" to "deleted",
                    "title" to "old private data", "excerpt" to "")))
            reject { HomeFocusSnapshotPolicy.fromWire(wire) }
        }
        case("binding_allocates_only_planned") { check(HomeWidgetState.allocate(tx(),41).phase == HomeWidgetPhase.ALLOCATED);reject { HomeWidgetState.allocate(tx(HomeWidgetPhase.WAITING_BIND),42) } }
        case("binding_matching_result_accepted") { check(HomeWidgetState.accepts(tx(HomeWidgetPhase.WAITING_BIND),8000,41)) }
        case("binding_null_id_uses_journal") { check(HomeWidgetState.accepts(tx(HomeWidgetPhase.WAITING_CONFIGURE),8001,null)) }
        case("binding_different_id_refused") { check(!HomeWidgetState.accepts(tx(HomeWidgetPhase.WAITING_BIND),8000,42)) }
        case("binding_old_request_refused") { check(!HomeWidgetState.accepts(tx(HomeWidgetPhase.WAITING_BIND),7998,41)) }
        case("binding_wrong_phase_refused") { check(!HomeWidgetState.accepts(tx(HomeWidgetPhase.READY),8001,41)) }
        case("binding_committed_recovery_only_clear") { val s=HomeLayoutPolicy.addWidget(base(),"p0",widget());check(HomeWidgetState.recover(tx(HomeWidgetPhase.READY),s)=="CLEAR_COMMITTED_JOURNAL") }
        case("binding_configuration_not_inferred") { check(HomeWidgetState.recover(tx(HomeWidgetPhase.WAITING_CONFIGURE),base())=="ASK_RESUME_OR_CANCEL") }
        case("binding_ready_can_recover_commit") { check(HomeWidgetState.recover(tx(HomeWidgetPhase.READY),base())=="COMMIT_READY") }
        case("binding_missing_page_not_relocated") { check(HomeWidgetState.recover(tx(HomeWidgetPhase.READY).copy(pageId="gone"),base())=="PAGE_REMOVED") }
        case("binding_no_id_never_deleted") { check(!HomeWidgetState.canRelease(base(),tx())) }
        case("binding_reference_never_deleted") { val s=HomeLayoutPolicy.addWidget(base(),"p0",widget());check(!HomeWidgetState.canRelease(s,tx(HomeWidgetPhase.ABORTING))) }
        case("binding_only_owned_abort_released") { check(HomeWidgetState.canRelease(base(),tx(HomeWidgetPhase.ABORTING)));check(!HomeWidgetState.canRelease(base(),tx(HomeWidgetPhase.WAITING_BIND))) }
        case("binding_request_pair_validated") { reject { HomeWidgetState.validate(tx().copy(configureRequest=9000)) } }
        case("state_mutation_sequence_invariants") {
            var s=base()
            repeat(300) { i ->
                val before=s; val col=3+i%4
                s=HomeLayoutPolicy.commit(s,s.revision) { HomeLayoutPolicy.appearance(it,col,i%2==0) }
                HomeLayoutPolicy.validate(s);check(s.pages==before.pages);check(s.revision>=before.revision)
            }
        }
        case("pin_full_limit_no_truncation") {
            var s=base();repeat(30) { i ->s=HomeLayoutPolicy.pin(s,"p0",pin("p-$i","app.n$i/.Main")) }
            reject("PAGE_FULL") { HomeLayoutPolicy.pin(s,"p0",pin("overflow","overflow.app/.Main")) }
            check(s.pages[0].pins.size==30)
        }
        println("Home contract: $count named cases passed")
        return count
    }
}
fun main() { HomeContractChecks.runAll() }
