"""Compact UI source regression gates. Not rendering, Android compilation or device acceptance."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "apps/search/app/src/main/java/dev/omniflow/omniflow"


def code(name):
    return (SRC / name).read_text(encoding="utf-8")


def function(text, name):
    start = text.index("private fun " + name + "(")
    end = text.find("\n    private fun ", start + 1)
    return text[start:] if end < 0 else text[start:end]


class SearchCompactSourceTest(unittest.TestCase):
    def test_helper_row_removed_not_hidden(self):
        panel = code("FloatingSearchPanel.kt")
        for old in ["helperText", "private val helper", "范围与权限", "本机优先", "setPermissionsAction"]:
            self.assertNotIn(old, panel)
        self.assertIn('SearchGlassMenu.Item("权限与能力"', code("SearchMainActivity.kt"))
        self.assertIn('"permissions"', code("SearchMainActivity.kt"))

    def test_tabs_are_lines_and_reuse_labels(self):
        tabs = code("SearchLineTabs.kt")
        self.assertIn("canvas.drawRoundRect", tabs)
        self.assertIn("isSelected = choice.first == selected", tabs)
        self.assertIn("minimumHeight = dp(48)", tabs)
        self.assertNotIn("removeAllViews", tabs)
        self.assertNotIn("style.chip", tabs)
        self.assertIn("ValueAnimator.areAnimatorsEnabled", tabs)
        self.assertIn("ANIMATOR_DURATION_SCALE", tabs)

    def test_swipe_only_wraps_results(self):
        panel = code("FloatingSearchPanel.kt")
        self.assertIn("resultHost.addView(resultScroll", panel)
        for view in ["input", "sourceScroll", "scopeTabs"]:
            self.assertNotIn("resultHost.addView(" + view, panel)
        host = code("SearchSwipeHost.kt")
        for token in ["scaledTouchSlop", "ACTION_CANCEL", "ACTION_POINTER_DOWN",
                      "requestDisallowInterceptTouchEvent", "systemGestureInsets", "getLongPressTimeout"]:
            self.assertIn(token, host)
        self.assertNotIn("systemGestureExclusionRects", host)

    def test_scope_switch_never_requeries(self):
        body = function(code("SearchMainActivity.kt"), "selectResultScope")
        for token in ["scheduleSearch(", "NativeLocalSearch.search(", "cancelSearch()"]:
            self.assertNotIn(token, body)
        self.assertIn("presentCurrentResults()", body)
        self.assertIn("resultBinder.cancel()", body)
        self.assertIn("panel.setResultScope(selected", body)

    def test_left_icon_and_long_press_are_explicit(self):
        main = code("SearchMainActivity.kt")
        self.assertIn("SearchCompactPolicy.leftAction", main)
        self.assertIn("panel.setSourceLongPressAction { openSettings() }", main)
        self.assertIn("current.setOnLongClickListener { action(); true }", code("FloatingSearchPanel.kt"))
        self.assertIn("directTarget = true", function(main, "executeDefault"))

    def test_default_selection_revalidates_before_write(self):
        picker = function(code("SearchMainActivity.kt"), "showDefaultSourcePicker")
        for token in ["canChoose(it.enabled, it.acceptsQuery)", "synchronized(NativeRouteStore)",
                      "NativeRouteStore.loadAll(context)", "it == selected && it.enabled && it.acceptsQuery",
                      "OmniUiPreferences.update(context)", "current.defaultRuleId == expectedDefault"]:
            self.assertIn(token, picker)
        self.assertLess(picker.index("NativeRouteStore.loadAll(context)"), picker.index("OmniUiPreferences.update(context)"))
        self.assertNotIn("executeRule(", picker)
        self.assertNotIn("NativeRouteDispatch.execute", picker)
        self.assertNotIn("NativeRouteStore.save", picker)

    def test_default_picker_restore_and_lifecycle(self):
        picker = function(code("SearchMainActivity.kt"), "showDefaultSourcePicker")
        for token in ["selectionStart", "selectionEnd", "sessionGeneration", "displayOptions.keyboard",
                      "isFinishing || isDestroyed", "picker.dismiss()"]:
            self.assertIn(token, picker)
        self.assertNotIn('panel.input.setText("")', picker)

    def test_picker_success_updates_same_query_and_conflicts_reload_configuration(self):
        main = code("SearchMainActivity.kt")
        picker = function(main, "showDefaultSourcePicker")
        result = picker.split("result.onSuccess { (prefs, rules) ->", 1)[1]
        success, failure = result.split("}.onFailure", 1)
        self.assertLess(success.index("sourceRules = rules"), success.index("presentCurrentResults()"))
        self.assertIn("loadSettingsAndSources()", failure)
        present = function(main, "presentCurrentResults")
        self.assertIn("cached.raw == query", present)
        self.assertIn("presentBatch(query, cached.batch)", present)
        delivery = function(main, "presentBatch")
        self.assertIn("hasPermission(Manifest.permission.READ_CONTACTS)", delivery)
        self.assertIn("SearchResultWindow.withPersonalAccess", delivery)
        self.assertNotIn("scheduleSearch(", present)

    def test_dock_rectangles_and_query_only_identity(self):
        panel = code("FloatingSearchPanel.kt")
        self.assertIn("style.glass(12, backgroundBlur)", panel)
        self.assertIn("if (showLabel) -2 else dp(48), dp(48)", panel)
        self.assertIn("rightMargin = dp(8)", panel)
        self.assertIn("isSelected = false", panel)
        self.assertIn("sourceRules.filter { it.dockVisible }", code("SearchMainActivity.kt"))
        self.assertNotIn("sources.addView(manage", panel)

    def test_category_items_have_separate_glass_surfaces(self):
        panel = code("FloatingSearchPanel.kt")
        surfaces = panel.split("fun glassSurfaces()", 1)[1].split("fun selected", 1)[0]
        self.assertIn("scopeTabs.glassSurfaces()", surfaces)
        self.assertIn("scopeSurface.addView(scopeTabs", panel)
        self.assertIn("scopeSurface.setBackgroundColor(Color.TRANSPARENT)", panel)
        self.assertIn("scopeTabs.setSeparateGlass(true)", panel)
        self.assertNotIn("surface, dock, scopeSurface", surfaces)
        self.assertNotIn("sources", surfaces)
        self.assertNotIn("translationX", panel)

    def test_landing_has_shortcut_cards_without_a_section_heading(self):
        main = code("SearchMainActivity.kt")
        landing = function(main, "showLanding")
        self.assertNotIn("resultHeading(", landing)
        self.assertIn("panel.addShortcutCard(panel.shortcutCardWithIcon(rule.name,", landing)
        self.assertIn("loadSourceIcon(rule, image, iconGeneration)", landing)
        self.assertIn('panel.card("发现入口",', landing)
        results = function(main, "renderResults")
        self.assertIn('panel.resultHeadingView("本机结果", heading)', results)
        self.assertIn('panel.reconcileResultCards(resultPrefix,', results)

    def test_catalog_grouping_uses_actual_types(self):
        catalog = code("SearchCatalogActivity.kt")
        self.assertIn("SearchCompactPolicy.group(entry.kind.name, entry.staticRef != null)", catalog)
        self.assertIn("choices.candidates.distinctBy { it.entry.key }", catalog)
        self.assertIn("打开应用 · 不是二级功能", catalog)
        self.assertIn("SearchProductPolicy.origins", catalog)
        self.assertNotIn("productStyle.chip", catalog)

    def test_catalog_group_switch_no_scan_or_keyword_reset(self):
        body = function(code("SearchCatalogActivity.kt"), "selectGroup")
        statements = "\n".join(line.split("//", 1)[0] for line in body.splitlines())
        for token in ["fetch()", "discover(", "query.setText", "clearPendingTest"]:
            self.assertNotIn(token, statements)
        self.assertIn("rememberPanel()", statements)
        self.assertIn("loadPanel()", statements)

    def test_catalog_saves_independent_paging_and_trial(self):
        catalog = code("SearchCatalogActivity.kt")
        for token in ["${id}_category", "${id}_origin", "${id}_page", "${id}_scroll",
                      "pendingStaticRef", "fingerprint", "entry.requiresTest", "正常，添加",
                      "NativeStaticShortcuts.prepare", "NativeStaticShortcutStore.saveConfirmed",
                      "this@SearchCatalogActivity::scroll.isInitialized"]:
            self.assertIn(token, catalog)

    def test_stale_frames_icons_and_scroll_guarded(self):
        main = code("SearchMainActivity.kt")
        catalog = code("SearchCatalogActivity.kt")
        for token in ["epoch != presentationGeneration", "epoch == presentationGeneration", "scopeScrolls.clear()"]:
            self.assertIn(token, main)
        for token in ["rows.cancel()", "epoch != renderEpoch", "epoch == renderEpoch"]:
            self.assertIn(token, catalog)

    def test_perf_fast_path_and_optimized_build_preserved(self):
        main = code("SearchMainActivity.kt")
        for token in ["SearchPerformancePolicy.queryDelayMs", "val aliases = sourceAliases()",
                      "sourceBinder.submit", "resultBinder.submit", "!preferencesLoaded || !displayOptions.keyboard"]:
            self.assertIn(token, main)
        gradle = (ROOT / "apps/search/app/build.gradle.kts").read_text(encoding="utf-8")
        for token in ["isMinifyEnabled = true", "isShrinkResources = true", 'create("benchmark")', "isDebuggable = false"]:
            self.assertIn(token, gradle)
        self.assertGreaterEqual(int(re.search(r"versionCode\s*=\s*(\d+)", gradle).group(1)), 16)
        self.assertEqual([line.strip() for line in gradle.splitlines()
            if re.match(r"^\s*(?:implementation|api|runtimeOnly)\s*\(", line)],
            ['implementation("com.google.zxing:core:3.5.4")'])


if __name__ == "__main__":
    unittest.main()
