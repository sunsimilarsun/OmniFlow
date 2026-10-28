import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/search_portable_config.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

void main() {
  String readFixture(String name) =>
      File('test/fixtures/' + name).readAsStringSync();

  test('v1 interoperability fixture has lossless canonical round-trip', () {
    final source = readFixture('s05r_portable_router_v1.json');
    final candidate = SearchPortableConfigCodec.decode(source);
    expect(candidate.rules.length, 3);
    expect(candidate.rules.map((rule) => rule.id), [
      'zhihu', 'wx_fts', 'bilibili_disabled',
    ]);
    expect(candidate.rules[0].urlTemplate,
      'https://www.zhihu.com/search?type=content&q={query}');
    expect(candidate.rules[1].actionType, RouteActionType.activity);
    expect(candidate.rules[1].packageName, 'com.tencent.mm');
    expect(candidate.rules[1].targetClass,
      'com.tencent.mm.plugin.fts.ui.FTSMainUI');
    expect(candidate.rules[1].urlTemplate, isEmpty);
    expect(candidate.rules[2].mode, OpenMode.specifiedApp);
    expect(candidate.rules[2].enabled, isFalse);
    expect(candidate.preferences.defaultRuleId, 'wx_fts');
    expect(candidate.preferences.showSourceLabels, isFalse);
    expect(candidate.preferences.contacts, isFalse);
    expect(candidate.preferences.todos, isFalse);
    expect(candidate.preferences.sourceIcons['wx_fts'], 'app');
    expect(jsonDecode(SearchPortableConfigCodec.encode(candidate)),
      jsonDecode(source));
  });

  test('legacy v2 fixture retains IDs, disabled activity, and current UI', () {
    final legacy = readFixture('s05r_legacy_router_v2.json');
    const currentUi = SearchUiPreferences(
      theme: OmniThemePreference.dark,
      defaultRuleId: 'legacy_disabled',
      contacts: false,
      showSourceLabels: false,
    );
    final restored = SearchPortableConfigCodec.decode(
      legacy, legacyPreferences: currentUi);
    expect(restored.rules.map((rule) => rule.id),
      ['legacy_search', 'legacy_disabled']);
    expect(restored.rules[0].actionType, RouteActionType.url);
    expect(restored.rules[0].enabled, isTrue);
    expect(restored.rules[1].enabled, isFalse);
    expect(restored.rules[1].actionType, RouteActionType.activity);
    expect(restored.preferences.toWire(), currentUi.toWire());
    expect(jsonDecode(SearchPortableConfigCodec.encode(restored))['format'],
      SearchPortableConfigCodec.format);
  });

  test('canonical fixture defaults are not a system-execution fallback', () {
    final snapshot = SearchPortableConfigCodec.decode(
      readFixture('s05r_portable_router_v1.json'));
    expect(snapshot.rules[1].id, snapshot.preferences.defaultRuleId);
    expect(snapshot.rules[2].enabled, isFalse);
    // No fallbackPackage, alternate app, or executable approval in portable data.
    final serialized = jsonDecode(
      SearchPortableConfigCodec.encode(snapshot)) as Map<String, dynamic>;
    for (final item in serialized['rules'] as List) {
      final rule = item as Map;
      expect(rule.containsKey('fallbackPackage'), isFalse);
      expect(rule.containsKey('approval'), isFalse);
    }
  });
}
