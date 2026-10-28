import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/ai/ai_context.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/ai_source_purge_guard.dart';
import 'package:omniflow/src/ai/ai_trace_privacy.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';

const sourceId = '11111111-1111-1111-1111-111111111111';
const otherSource = '22222222-2222-2222-2222-222222222222';

AiTraceRun traced(String source, String runId, {String? artifactItemId}) =>
    AiTraceRun(
      runId: runId,
      sourceItemId: source,
      sourceRevision: 1,
      sourceBodyHash: 'hash-v1',
      sourceTitle: 'Private source',
      sourceKind: 'note',
      snapshotText: 'private body',
      rangeStart: 0,
      rangeEnd: 12,
      providerOrigin: 'https://example.com',
      model: 'test-model',
      templateId: 'summary',
      templateVersion: 'b07-p1-v1',
      createdAt: DateTime.utc(2026, 10, 27),
      status: AiTraceRunStatus.complete,
      output: 'model output',
      artifactItemId: artifactItemId,
    );

AiConversation conversation(String id, String source) => AiConversation(
      id: id,
      title: 'test chat',
      updatedAt: DateTime.utc(2026, 10, 27),
      messages: [
        AiChatMessage(
          id: 'msg-$id',
          role: AiRole.user,
          content: 'Summarize',
          contexts: [
            AiChatContext(
              kind: 'content_snapshot',
              referenceId: 'content:$source:hash:0-12',
              title: 'source',
              excerpt: 'private body',
            ),
          ],
        ),
        AiChatMessage(id: 'reply-$id', role: AiRole.assistant,
            content: source == sourceId
                ? 'Possibly quotes private body' : 'Independent source output'),
      ],
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    // setMockInitialValues only mocks the legacy synchronous API.
    // All persistence assertions below use SharedPreferencesAsync.
    SharedPreferences.setMockInitialValues(<String, Object>{});
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });

  test('each privacy test receives an isolated async preference store', () async {
    final preferences = SharedPreferencesAsync();
    expect(await preferences.getString(PreferencesAiHistoryStore.key), isNull);
    await preferences.setString('isolated-privacy-fixture', 'written');
    expect(await preferences.getString('isolated-privacy-fixture'), 'written');
  });

  test('confirmed purge deletes B07 trace/chat copies; keeps independent data',
      () async {
    final prefs = SharedPreferencesAsync();
    final traces = PreferencesAiTraceRunStore(preferences: prefs);
    final history = PreferencesAiHistoryStore(preferences: prefs);
    final privacy = AiTracePrivacyService(preferences: prefs);
    final linked = traced(sourceId, 'linked-run-12345678',
        artifactItemId: '33333333-3333-3333-3333-333333333333');
    final unrelated = traced(otherSource, 'other-run-12345678');
    await traces.save(linked);
    await traces.save(unrelated);
    final original = AiChatData(
      activeConversationId: 'linked',
      conversations: [
        conversation('linked', sourceId),
        conversation('unrelated', otherSource),
      ],
    );
    await history.save(original);

    final preview = await privacy.inspect(sourceId);
    expect(preview.runCount, 1);
    expect(preview.chatCount, 1);
    expect(preview.savedArtifactCount, 1);

    final receipt = await privacy.purgeAfterConfirmedDelete(sourceId);
    expect(receipt.sourceItemId, sourceId);
    expect(receipt.removedRuns, 1);
    expect(receipt.removedConversations, 1);
    expect(receipt.preservedArtifacts, 1);
    expect(await traces.read(linked.runId), isNull);
    expect(await traces.read(unrelated.runId), isNotNull);
    final after = await history.load();
    expect(after.activeConversationId, isNull);
    expect(after.conversations.map((c) => c.id), ['unrelated']);
    expect(after.conversations.single.messages.last.content,
        'Independent source output');
    final persisted = await prefs.getString(PreferencesAiHistoryStore.key);
    expect(persisted, isNot(contains('Possibly quotes private body')));

    final second = await privacy.purgeAfterConfirmedDelete(sourceId);
    expect(second.removedRuns, 0);
    expect(second.removedConversations, 0);
    await expectLater(traces.save(linked), throwsStateError);
    // Stale controllers are not allowed to bring deleted conversations back.
    await history.save(original);
    expect((await history.load()).conversations.map((c) => c.id),
        ['unrelated']);
    expect((await prefs.getString(PreferencesAiHistoryStore.key))!,
        isNot(contains('Possibly quotes private body')));
  });

  test('purge markers conceal older B07 records and block delayed save',
      () async {
    final prefs = SharedPreferencesAsync();
    final traces = PreferencesAiTraceRunStore(preferences: prefs);
    final linked = traced(sourceId, 'running-run-12345678');
    await traces.save(linked);
    await AiSourcePurgeGuard(prefs).markPurged(sourceId);
    expect(await traces.read(linked.runId), isNull);
    expect(await traces.listForSource(sourceId), isEmpty);
    await expectLater(traces.save(linked), throwsStateError);
    // Even if the marker came from an interrupted purge, a later sweep
    // removes the actual raw entry and verifies the result.
    final receipt = await AiTracePrivacyService(preferences: prefs)
        .purgeAfterConfirmedDelete(sourceId);
    expect(receipt.removedRuns, 1);
    expect(await prefs.getString(
        '${PreferencesAiTraceRunStore.runKeyPrefix}${linked.runId}'), isNull);
  });

  test('unidentifiable damaged raw trace blocks deletion preflight',
      () async {
    final prefs = SharedPreferencesAsync();
    await prefs.setString(
        '${PreferencesAiTraceRunStore.runKeyPrefix}damaged', '{invalid');
    final privacy = AiTracePrivacyService(preferences: prefs);
    await expectLater(privacy.inspect(sourceId), throwsFormatException);
    expect(await AiSourcePurgeGuard(prefs).isPurged(sourceId), false);
    // A valid run cannot be swept while the unknown raw record remains.
    await expectLater(
        privacy.purgeAfterConfirmedDelete(sourceId), throwsFormatException);
  });

  test('only explicit content_snapshot references match the source ID',
      () {
    final unrelated = conversation('other', otherSource);
    expect(AiSourcePurgeGuard.referencesSource(unrelated, sourceId), false);
    final related = conversation('linked', sourceId);
    expect(AiSourcePurgeGuard.referencesSource(related, sourceId), true);
    expect(jsonEncode(related.toJson()), contains('content:$sourceId:'));
  });
}
