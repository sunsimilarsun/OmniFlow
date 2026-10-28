import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/route_repository.dart';
import 'package:omniflow/src/services/search_portable_capture.dart';
import 'package:omniflow/src/services/search_portable_config.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

class _Rules implements RuleStore {
  _Rules(this.current);
  List<RouteRule> current;
  int reads = 0;
  int writes = 0;
  void Function(_Rules)? onRead;
  @override
  Future<List<RouteRule>> load() async {
    reads++;
    final result = List<RouteRule>.of(current);
    onRead?.call(this);
    return result;
  }

  @override
  Future<void> save(List<RouteRule> rules) async {
    writes++;
    current = List<RouteRule>.of(rules);
  }
}

class _Appearance implements SearchUiTransport {
  _Appearance(this.current);
  SearchUiPreferences current;
  int reads = 0;
  int writes = 0;
  void Function(_Appearance)? onRead;
  @override
  Future<SearchUiPreferences> read() async {
    reads++;
    final result = current;
    onRead?.call(this);
    return result;
  }

  @override
  Future<SearchUiPreferences> write(SearchUiPreferences value) async {
    writes++;
    current = value;
    return value;
  }
}

void main() {
  test('dual store read-only capture includes all disabled rules', () async {
    final rules = _Rules([
      defaultRules[2],
      defaultRules[1].copyWith(enabled: false),
      defaultRules[0],
    ]);
    final appearance = _Appearance(const SearchUiPreferences(
      showSourceLabels: false, defaultRuleId: 'bing',
    ));
    final capture = RouterLegacyCapture(rules: rules, appearance: appearance);
    final candidate = await capture.captureCandidate();
    expect(candidate.ruleCount, 3);
    expect(candidate.disabledCount, 1);
    expect(candidate.sourceTransactionVerified, isFalse);
    expect(RouterCaptureCandidate.module, 'router');
    expect(RouterCaptureCandidate.nativeId, 'search-rules');
    expect(RouterCaptureCandidate.logicalPath, 'Config/search-rules.json');
    expect(RouterCaptureCandidate.formatVersion, 'router.search-rules.v1');
    final doc = jsonDecode(candidate.json) as Map<String, dynamic>;
    final roundtrip = SearchPortableConfigCodec.decode(candidate.json);
    expect(doc['format'], SearchPortableConfigCodec.format);
    expect(roundtrip.rules.map((e) => e.id),
      ['bilibili', 'bing', 'google']);
    expect(roundtrip.rules[1].enabled, isFalse);
    expect(roundtrip.preferences.showSourceLabels, isFalse);
    expect(rules.reads, 2);
    expect(appearance.reads, 2);
    expect(rules.writes, 0);
    expect(appearance.writes, 0);
    await capture.recheckBeforeStage(candidate);
    expect(rules.reads, 3);
    expect(appearance.reads, 3);
  });

  test('rules edited between source observations block staging', () async {
    final rules = _Rules([defaultRules[0]]);
    final appearance = _Appearance(const SearchUiPreferences());
    rules.onRead = (store) {
      if (store.reads == 1) {
        store.current = [defaultRules[1]];
      }
    };
    final capture = RouterLegacyCapture(rules: rules, appearance: appearance);
    await expectLater(capture.captureCandidate(),
      throwsA(isA<RouterCaptureException>().having(
        (e) => e.code, 'code', RouterCaptureError.changedDuringRead)));
    expect(rules.writes, 0);
  });

  test('native preference edited during capture blocks staged snapshot', () async {
    final rules = _Rules([defaultRules[0]]);
    final appearance = _Appearance(const SearchUiPreferences());
    appearance.onRead = (store) {
      if (store.reads == 1) {
        store.current = store.current.copyWith(showSourceLabels: false);
      }
    };
    await expectLater(
      RouterLegacyCapture(rules: rules, appearance: appearance)
        .captureCandidate(),
      throwsA(isA<RouterCaptureException>().having(
        (e) => e.code, 'code', RouterCaptureError.changedDuringRead)));
  });

  test('a later source change is caught before staging', () async {
    final rules = _Rules([defaultRules[0]]);
    final appearance = _Appearance(const SearchUiPreferences());
    final capture = RouterLegacyCapture(rules: rules, appearance: appearance);
    final candidate = await capture.captureCandidate();
    appearance.current =
      appearance.current.copyWith(showSourceLabels: false);
    await expectLater(capture.recheckBeforeStage(candidate),
      throwsA(isA<RouterCaptureException>().having(
        (e) => e.code, 'code', RouterCaptureError.changedBeforeStage)));
    expect(rules.writes, 0);
    expect(appearance.writes, 0);
  });

  test('sensitive URL makes entire source capture fail closed', () async {
    final rules = _Rules([defaultRules[0].copyWith(
      urlTemplate: 'https://example.org/search?api_key=SECRET&q={query}',
    )]);
    final appearance = _Appearance(const SearchUiPreferences());
    await expectLater(
      RouterLegacyCapture(rules: rules, appearance: appearance)
        .captureCandidate(),
      throwsA(isA<RouterPortableException>().having(
        (e) => e.code, 'code', RouterPortableErrorCode.sensitiveUrl)));
    expect(rules.writes, 0);
    expect(appearance.writes, 0);
  });

  test('a failed legacy preference read cannot be reported as captured', () async {
    final rules = _Rules([defaultRules[0]]);
    final appearance = _Appearance(const SearchUiPreferences());
    appearance.onRead = (_) { throw StateError('native read failure'); };
    await expectLater(
      RouterLegacyCapture(rules: rules, appearance: appearance)
        .captureCandidate(),
      throwsStateError);
    expect(rules.writes, 0);
  });
}
