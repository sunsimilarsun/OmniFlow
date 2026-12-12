"""Source wiring and invariants, NOT Android/Widget UI execution."""
from pathlib import Path
import unittest
ROOT=Path(__file__).resolve().parents[1]
def read(name):return (ROOT/name).read_text(encoding='utf-8-sig')
class HomeSourceTests(unittest.TestCase):
    def setUp(self):
        self.home=read('native/android/OmniHomeActivity.kt');self.store=read('native/android/HomeLayoutStore.kt')
        self.model=read('native/android/HomeLayoutModel.kt');self.widget=read('native/android/HomeWidgetCoordinator.kt')
        self.gesture=read('native/android/HomeGestureLayout.kt');self.ui=read('native/android/HomeUi.kt')
    def test_shell_before_io(self):
        section=self.home[self.home.index('override fun onCreate'):self.home.index('private fun installInsets')]
        self.assertLess(section.index('setContentView(root)'),section.index('reloadState(); loadApps()'))
        self.assertIn('addOnPreDrawListener',section)
    def test_no_heavy_startup(self):
        for forbidden in ('FlutterEngine','WebView(', 'ExoPlayer', 'MediaOfflineDownloads', 'HttpClient(', 'fetchInfoCard('):
            self.assertNotIn(forbidden,self.home)
    def test_rss_snapshot_not_fake_values(self):
        self.assertIn('HomeSnapshotStore.read(applicationContext)',self.home)
        self.assertNotIn('32 GB',self.home);self.assertNotIn('条未读',self.home)
    def test_actual_rss_navigation(self):
        self.assertIn('putExtra(MainActivity.EXTRA_DESTINATION, "info_hub")',self.home)
        self.assertIn('onClick = ::openInfoHub',self.home)
    def test_no_home_search_button_in_dock(self):
        section=self.home[self.home.index('val dock ='):self.home.index('private fun moduleTiles')]
        self.assertNotIn('"搜索"',section);self.assertNotIn('RouterEntryActivity',section)
    def test_dots_outside_scroll(self):
        self.assertIn('root.addView(gestures, LinearLayout.LayoutParams(-1, 0, 1f))',self.home)
        self.assertIn('root.addView(dots, LinearLayout.LayoutParams(-1, dp(44)))',self.home)
    def test_scroll_identity_and_resume(self):
        self.assertIn('renderedPageId',self.home);self.assertIn('scrollAnchors[id]',self.home)
        self.assertIn('outState.putBundle("home.scrolls"',self.home)
    def test_no_delayed_click_suppression(self):
        self.assertNotIn('suppressClickUntil',self.gesture)
        self.assertIn('MotionEvent.ACTION_CANCEL',self.gesture)
        self.assertIn('HomeTouchRegion.INTERACTIVE',self.gesture)
    def test_widget_touch_has_priority(self):
        self.assertIn('if (v is AppWidgetHostView) return HomeTouchRegion.WIDGET',self.gesture)
        self.assertIn('requestDisallowInterceptTouchEvent',self.gesture)
    def test_system_edges_respected(self):
        self.assertIn('systemGestureInsets',self.gesture);self.assertIn('HomeTouchRegion.SYSTEM_EDGE',self.gesture)
    def test_unique_stable_host_id(self):
        self.assertEqual(self.home.count('AppWidgetHost(this, 41201)'),1)
        self.assertNotIn('deleteHost(',self.home+self.widget);self.assertNotIn('deleteAllHosts(',self.home+self.widget)
    def test_configuration_result_is_authoritative(self):
        self.assertIn('startAppWidgetConfigureActivityForResult',self.widget)
        self.assertIn('HomeWidgetState.accepts',self.widget);self.assertIn('boundInfo(t) == null',self.widget)
    def test_no_system_ui_while_background(self):
        self.assertGreaterEqual(self.widget.count('if (!allowSystemUi())'),3)
        self.assertIn('widgetHost, widgetManager, { foreground }',self.home)
    def test_id_journal_before_binding(self):
        self.assertLess(self.widget.index('store.beginWidget'),self.widget.index('host.allocateAppWidgetId()'))
        self.assertIn('store.updateWidget(planned.token)',self.widget)
    def test_recovery_does_not_infer_configuration(self):
        self.assertIn('WAITING_CONFIGURE -> configure()',self.widget)
        self.assertIn('ASK_RESUME_OR_CANCEL',read('native/android/HomeWidgetState.kt'))
    def test_release_after_layout_commit(self):
        self.assertIn('releaseWidgetIds = s.releaseWidgetIds + widgetId',self.model)
        self.assertIn('if (state.containsWidget(id))',self.widget)
        self.assertIn('HomeLayoutPolicy.acknowledgeRelease',self.widget)
    def test_store_is_bounded_atomic_and_worker_only(self):
        for text in ('AtomicFile','MAX_BYTES = 128 * 1024','workerOnly()','atomic.failWrite(stream)','atomic.finishWrite(stream)','synchronized(lock)'):
            self.assertIn(text,self.store)
    def test_v1_preserved_and_backup_before_write(self):
        self.assertIn('getSharedPreferences("omniflow_home_v1", Context.MODE_PRIVATE).all',self.store)
        self.assertIn('legacy_v1_snapshot.json',self.store)
        self.assertNotIn('.clear()',self.store);self.assertNotIn('prefs.edit()',self.store)
    def test_revision_and_unknown_schema(self):
        self.assertIn('expectedRevision == current.revision',self.model)
        self.assertIn('UNSUPPORTED_SCHEMA',self.store)
        self.assertIn('LEGACY_BAD_TYPE',self.model)
    def test_pending_phase_not_overwritten_by_old_callback(self):
        self.assertIn('if (it != t) throw HomeStateException("STALE_BINDING")',self.widget)
        self.assertIn('t.phase != HomeWidgetPhase.READY',self.store)
        self.assertIn('expected != null && j.pending != expected',self.store)
    def test_optional_zip_modules_check_capability_before_navigation(self):
        for route in ('"notes", "notes.edit", "library"', '"ai", "ai.chat", "chat"',
                      '"todo", "tasks.manage", "list"', '"actions", "actions.review", "review"'):
            self.assertIn('openOptionalWorkspace(' + route, self.home)
        gate = self.home.split('private fun openOptionalWorkspace(', 1)[1].split('private fun openSettings()', 1)[0]
        self.assertIn('ModulePreferences.resolveCapability(', gate)
        self.assertIn('if (!found.available || found.moduleId != moduleId)', gate)
        self.assertLess(gate.index('return'), gate.index('startActivity('))
        self.assertIn('ModuleHostActivity.intentFor(this, moduleId, route)', gate)
    def test_existing_app_profile_and_no_fallback(self):
        self.assertIn('launcher.startMainActivity(app.info.componentName, app.info.user',self.home)
        self.assertIn('getBadgedIcon(0)',self.home);self.assertIn('app.serial',self.home)
        self.assertIn('不会改用其他应用',self.home)
    def test_shortcut_checks_real_host_permission(self):
        self.assertIn('Build.VERSION.SDK_INT < 25',self.home)
        self.assertGreaterEqual(self.home.count('launcher.hasShortcutHostPermission()'),2)
        self.assertIn('launcher.startShortcut',self.home)
    def test_home_role_only_explicit(self):
        self.assertIn('createRequestRoleIntent(RoleManager.ROLE_HOME)',self.home)
        section=self.home[self.home.index('override fun onCreate'):self.home.index('private fun installInsets')]
        self.assertNotIn('requestHomeRole()',section)
    def test_preview_escapable_actual_home_retained(self):
        self.assertIn('else if (isPreview) finish()',self.home)
        self.assertIn('else render() // Actual HOME',self.home)
    def test_widget_size_and_no_repeated_host_instance(self):
        self.assertIn('updateAppWidgetSize',self.home)
        self.assertIn('widgetSizeListeners.remove(item.widgetId)',self.home)
        self.assertIn('hosted[item.widgetId] ?: ',self.home)
    def test_five_page_and_six_column_configuration(self):
        self.assertIn('(3..6).forEach',self.home)
        self.assertIn('MAX_PAGES = 5',self.model)
        self.assertIn('PAGE_NOT_EMPTY',self.model)
    def test_local_theme_not_new_ui_framework(self):
        self.assertIn('OmniPalette.current(this)',self.home)
        self.assertIn('OmniNativeUi.background',self.ui)
        self.assertNotIn('setContent {',self.home)
    def test_blank_gesture_zone_owns_event_sequence(self):
        self.assertIn('return handled || consumesSequence',self.gesture)
        self.assertIn('tracking = region == HomeTouchRegion.BLANK_CONTENT || region == HomeTouchRegion.SEARCH_ZONE',self.gesture)
    def test_widget_framework_padding_not_subtracted_twice(self):
        self.assertIn('val width = ((r - l) / density)',self.home)
        self.assertNotIn('r - l - padding.left - padding.right',self.home)
    def test_failed_journal_stops_automatic_release(self):
        self.assertIn('state?.takeIf { !journalFailure }',self.home)
        self.assertIn('if (!journalFailure && next.releaseWidgetIds.isNotEmpty())',self.home)
    def test_reserved_page_is_checked_inside_store_lock(self):
        self.assertIn('val reservation = journalLocked().pending',self.store)
        self.assertIn('next.page(reservation.pageId) == null',self.store)
    def test_removed_widget_releases_view_listener(self):
        self.assertIn('detachHostedWidget(item.widgetId)',self.home)
        self.assertIn('widgetSizeListeners.remove(id)?.let(view::removeOnLayoutChangeListener)',self.home)
    def test_two_summary_cards_have_real_or_unavailable_state(self):
        self.assertIn('if (summary.rss.isBlank()) "暂无缓存" else "最近订阅"',self.home)
        self.assertIn('val info = summary.infoCards.firstOrNull()',self.home)
        self.assertIn('info?.title ?: "暂无缓存"',self.home)
        self.assertIn('暂无信息卡片本地快照；打开信息中心',self.home)
        self.assertIn('info.isStaleAt(System.currentTimeMillis())',self.home)
        self.assertIn('已过期 · 上次成功 ',self.home)
        self.assertIn('尚未成功同步',self.home)
        self.assertIn('Triple("助手", "sparkle", {})',self.home)
        self.assertIn('contentDescription = "AI 助手，尚未接入"',self.home)
if __name__=='__main__':unittest.main()
