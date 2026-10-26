import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/legacy_mail_retirement.dart';

class FakeKeys implements LegacyMailKeyStore {
  FakeKeys(Map<String, String> initial) : values = Map.of(initial);
  final Map<String, String> values;
  final attempts = <String>[];
  String? failKey;
  bool ignoreDeletes = false;
  Completer<void>? wait;

  @override
  Future<void> remove(String key) async {
    attempts.add(key);
    if (wait != null) await wait!.future;
    if (key == failKey) throw StateError('simulated unavailable key');
    if (!ignoreDeletes) values.remove(key);
  }

  @override
  Future<bool> contains(String key) async => values.containsKey(key);
}

void main() {
  Map<String, String> initial() => {
    'mail_ms_refresh_v1': 'fake-refresh',
    'mail_ms_send_consent_v1': '1',
    'ai_api_key_v1': 'keep-this',
    'unknown_feature': 'keep-too',
  };

  test('only the two confirmed mail keys are deleted', () async {
    final store = FakeKeys(initial());
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    expect((await runner.run()).complete, isTrue);
    expect(store.values, {'ai_api_key_v1': 'keep-this', 'unknown_feature': 'keep-too'});
    expect(store.attempts, legacyMailCredentialKeys);
    expect(runner.phase.value, MailRetirementPhase.completed);
  });

  test('fresh install without legacy keys is safe', () async {
    final store = FakeKeys({'other': 'value'});
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    expect((await runner.run()).complete, isTrue);
    expect(store.values, {'other': 'value'});
  });

  test('repeated runs are safe and preserve unrelated values', () async {
    final store = FakeKeys(initial());
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    await runner.run();
    await runner.run();
    expect(store.values, {'ai_api_key_v1': 'keep-this', 'unknown_feature': 'keep-too'});
    expect(store.attempts.length, 4);
  });

  test('a restored backup cannot bypass cleanup via a completed flag', () async {
    final store = FakeKeys(initial());
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    await runner.run();
    store.values['mail_ms_refresh_v1'] = 'restored-fake-token';
    expect((await runner.run()).complete, isTrue);
    expect(store.values.containsKey('mail_ms_refresh_v1'), isFalse);
  });

  test('key deletion failure leaves retryable state, never wipes other keys', () async {
    final store = FakeKeys(initial())..failKey = 'mail_ms_refresh_v1';
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    final first = await runner.run();
    expect(first.credentialsRemoved, isFalse);
    expect(first.snapshotRemoved, isTrue);
    expect(runner.phase.value, MailRetirementPhase.retryRequired);
    expect(store.values['ai_api_key_v1'], 'keep-this');
    store.failKey = null;
    expect((await runner.run()).complete, isTrue);
  });

  test('failed consent deletion does not prevent trying the token deletion', () async {
    final store = FakeKeys(initial())..failKey = 'mail_ms_send_consent_v1';
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    expect((await runner.run()).complete, isFalse);
    expect(store.attempts, legacyMailCredentialKeys);
    expect(store.values.containsKey('mail_ms_refresh_v1'), isFalse);
  });

  test('silent no-op deletion is detected by contains check', () async {
    final store = FakeKeys(initial())..ignoreDeletes = true;
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async => true);
    expect((await runner.run()).credentialsRemoved, isFalse);
    expect(runner.phase.value, MailRetirementPhase.retryRequired);
  });

  test('snapshot failure is visible and retryable without undoing key cleanup', () async {
    final store = FakeKeys(initial());
    var failed = true;
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async {
      if (failed) throw StateError('simulated native failure');
      return true;
    });
    final first = await runner.run();
    expect(first.credentialsRemoved, isTrue);
    expect(first.snapshotRemoved, isFalse);
    failed = false;
    expect((await runner.run()).complete, isTrue);
  });

  test('native false is not reported as completed', () async {
    final runner = LegacyMailRetirement(store: FakeKeys(initial()),
        removeSnapshot: () async => false);
    expect((await runner.run()).complete, isFalse);
    expect(runner.phase.value, MailRetirementPhase.retryRequired);
  });

  test('concurrent callers share one deletion attempt', () async {
    final store = FakeKeys(initial())..wait = Completer<void>();
    var snapshots = 0;
    final runner = LegacyMailRetirement(store: store, removeSnapshot: () async {
      snapshots++;
      return true;
    });
    final first = runner.run();
    final second = runner.run();
    store.wait!.complete();
    expect((await first).complete, isTrue);
    expect((await second).complete, isTrue);
    expect(store.attempts, legacyMailCredentialKeys);
    expect(snapshots, 1);
  });
}
