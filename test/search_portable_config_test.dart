import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/route_engine.dart';
import 'package:omniflow/src/services/search_portable_config.dart';
import 'package:omniflow/src/services/search_portable_handoff.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

void main() {
  final disabled = defaultRules[1].copyWith(enabled: false);
  final rules = [defaultRules[2], disabled, defaultRules[0]];
  const prefs = SearchUiPreferences(
    defaultRuleId: 'bing', contacts: false,
    sourceIcons: {'bing': 'app'}, showSourceLabels: false,
  );
  final snapshot = RouterPortableSnapshot(rules: rules, preferences: prefs);

  test('legacy preference defaults to visible source labels', () {
    final old = prefs.toWire()..remove('showSourceLabels');
    final restored = SearchUiPreferences.fromWire(old);
    expect(restored.showSourceLabels, isTrue);
    expect(restored.contacts, isFalse);
    expect(restored.defaultRuleId, 'bing');
  });

  test('icon-only mode does not change source identity or search scopes', () {
    final changed = prefs.copyWith(showSourceLabels: true);
    expect(changed.showSourceLabels, isTrue);
    expect(changed.defaultRuleId, prefs.defaultRuleId);
    expect(changed.sourceIcons, prefs.sourceIcons);
    expect(changed.contacts, prefs.contacts);
    expect(changed.todos, prefs.todos);
    expect(SearchUiPreferences.fromWire(changed.toWire()).showSourceLabels, isTrue);
    final invalid = prefs.toWire()..['showSourceLabels'] = 'off';
    expect(() => SearchUiPreferences.fromWire(invalid), throwsFormatException);
    final unknown = prefs.toWire()..['cookie'] = 'should reject';
    expect(() => SearchUiPreferences.fromWire(unknown), throwsFormatException);
    final scope = prefs.toWire();
    scope['scopes'] = {
      ...(scope['scopes'] as Map<String, Object?>), 'unknownScope': true,
    };
    expect(() => SearchUiPreferences.fromWire(scope), throwsFormatException);
  });

  test('portable JSON roundtrip preserves disabled rules, order, IDs', () {
    final json = SearchPortableConfigCodec.encode(snapshot);
    final doc = jsonDecode(json) as Map<String, dynamic>;
    expect(doc['format'], SearchPortableConfigCodec.format);
    expect(doc.containsKey('cookie'), isFalse);
    expect((doc['searchUi'] as Map)['showSourceLabels'], isFalse);
    final restored = SearchPortableConfigCodec.decode(json);
    expect(restored.rules.map((r) => r.id), ['bilibili', 'bing', 'google']);
    expect(restored.rules[1].enabled, isFalse);
    expect(restored.rules[0].urlTemplate, defaultRules[2].urlTemplate);
    expect(restored.preferences.toWire(), prefs.toWire());
  });

  test('legacy rules require saved preferences and retain disabled IDs', () {
    for (final schema in [1, 2]) {
      final old = jsonEncode({
        'schemaVersion': schema,
        'rules': rules.map((r) => r.toJson()).toList(),
      });
      expect(() => SearchPortableConfigCodec.decode(old),
        throwsA(isA<RouterPortableException>().having(
          (e) => e.code, 'code',
          RouterPortableErrorCode.missingCurrentPreferences)));
      final restored = SearchPortableConfigCodec.decode(
        old, legacyPreferences: prefs);
      expect(restored.preferences.showSourceLabels, isFalse);
      expect(restored.rules[1].enabled, isFalse);
      expect(restored.rules[1].id, 'bing');
    }
  });

  test('imported rules use existing encoded URL query resolution', () {
    final restored = SearchPortableConfigCodec.decode(
      SearchPortableConfigCodec.encode(snapshot));
    final resolved = const RouteEngine().resolve(
      '圆锥曲线 &+?#', restored.rules[0], restored.rules,
      honorAliases: false);
    expect(resolved.url, contains('%26%2B%3F%23'));
  });

  test('duplicate IDs, duplicate aliases and forbidden scheme rejected', () {
    void rejects(List<RouteRule> rs) {
      expect(() => SearchPortableConfigCodec.encode(
        RouterPortableSnapshot(rules: rs, preferences: prefs)),
        throwsA(isA<RouterPortableException>()));
    }
    rejects([rules[0], rules[0]]);
    rejects([rules[0], rules[1].copyWith(alias: 'B')]);
    rejects([defaultRules[0].copyWith(urlTemplate: 'javascript:alert(1)')]);
  });

  test('unknown schema and additional sensitive fields are rejected', () {
    final data = jsonDecode(SearchPortableConfigCodec.encode(snapshot))
        as Map<String, dynamic>;
    expect(() => SearchPortableConfigCodec.decode(
      jsonEncode({...data, 'schemaVersion': 3})),
      throwsA(isA<RouterPortableException>()));
    expect(() => SearchPortableConfigCodec.decode(
      jsonEncode({...data, 'approval': true})),
      throwsA(isA<RouterPortableException>()));
    final rawUi = data['searchUi'] as Map<String, dynamic>;
    rawUi['showSourceLabels'] = 'off';
    expect(() => SearchPortableConfigCodec.decode(jsonEncode(data)),
      throwsA(isA<RouterPortableException>()));
    rawUi['showSourceLabels'] = false;
    rawUi['apiKey'] = 'secret-not-safe';
    expect(() => SearchPortableConfigCodec.decode(jsonEncode(data)),
      throwsA(isA<RouterPortableException>()));
  });

  test('secret and signed URL query parameters block export', () {
    for (final template in [
      'https://example.org/?api_key=SECRET&q={query}',
      'https://example.org/?api%5Fkey=SECRET',
      'https://example.org/?authToken=SECRET',
      'https://example.org/?X-Amz-Signature=SIGNATURE',
      'https://example.org/#access_token=SECRET',
      'https://example.org/private/sk-' + List.filled(25, 'A').join(),
      'https://example.org/private/github_pat_' + List.filled(25, 'A').join(),
    ]) {
      final sensitive = defaultRules[0].copyWith(urlTemplate: template);
      expect(() => SearchPortableConfigCodec.encode(
        RouterPortableSnapshot(rules: [sensitive], preferences: prefs)),
        throwsA(isA<RouterPortableException>().having(
          (e) => e.code, 'code', RouterPortableErrorCode.sensitiveUrl)));
    }
  });

  test('oversized and nonobject imports reject without truncation', () {
    expect(() => SearchPortableConfigCodec.decode(
      List.filled(524289, ' ').join()),
      throwsA(isA<RouterPortableException>().having(
        (e) => e.code, 'code', RouterPortableErrorCode.tooLarge)));
    expect(() => SearchPortableConfigCodec.decode('[]'),
      throwsA(isA<RouterPortableException>()));
  });

  test('AI handoff is explicit input only, never a pre-approved action', () {
    final request = RouterAiLaunchRequest(
      requestId: 'router:launch-1',
      rawInput: '圆锥曲线的焦点弦是什么？',
      sourceRuleId: 'bing',
    );
    final read = RouterAiLaunchRequest.fromWire(request.toWire());
    expect(read.requestId, request.requestId);
    expect(read.rawInput, request.rawInput);
    expect(read.sourceRuleId, 'bing');
    expect(read.toWire()['format'], RouterAiLaunchRequest.format);
    expect(read.toWire()['sourceScreen'], 'router');
    expect(read.toWire().containsKey('classification'), isFalse);
    expect(() => RouterAiLaunchRequest.fromWire({
      ...request.toWire(), 'approved': true,
    }), throwsFormatException);
    expect(() => RouterAiLaunchRequest(requestId: 'bad id', rawInput: 'x'),
      throwsFormatException);
  });
}
