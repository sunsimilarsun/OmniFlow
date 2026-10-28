import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/ai_chat_controller.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_context.dart';
import 'package:omniflow/src/ai/ai_trace_privacy.dart';

class _HistoryApi implements AiChatApi {
  _HistoryApi({this.hold = false});
  final bool hold;
  final started = Completer<void>();
  final release = Completer<void>();
  int calls = 0;

  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    calls++;
    onDelta('reply');
    if (!started.isCompleted) started.complete();
    if (hold) await release.future;
    cancelToken.throwIfCancelled();
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

void main() {
  setUp(() {
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });

  test(
    'real SharedPreferencesAsync round trip retains conversations',
    () async {
      final repository = PreferencesAiHistoryStore();
      final snapshot = AiChatData(
        settings: const AiModelSettings(model: 'model-A'),
        activeConversationId: 'chat1',
        conversations: [
          AiConversation(
            id: 'chat1',
            title: '数学问题',
            updatedAt: DateTime.utc(2026, 10, 27),
            messages: const [
              AiChatMessage(
                id: 'user1',
                role: AiRole.user,
                content: '1 + 1 = ?',
              ),
              AiChatMessage(
                id: 'assistant1',
                role: AiRole.assistant,
                content: '2',
                state: AiMessageState.complete,
              ),
            ],
          ),
        ],
      );
      await repository.save(snapshot);
      final restored = await PreferencesAiHistoryStore().load();
      expect(restored.settings.model, 'model-A');
      expect(restored.activeConversationId, 'chat1');
      expect(restored.conversations.single.messages.last.content, '2');
      final json = await SharedPreferencesAsync().getString(
        PreferencesAiHistoryStore.key,
      );
      expect(json, isNotNull);
      expect((jsonDecode(json!) as Map).containsKey('apiKey'), isFalse);
    },
  );

  test('unreadable version is not cleared or migrated destructively', () async {
    const old = '{"schemaVersion":999,"unknown":"preserve-me"}';
    final preferences = SharedPreferencesAsync();
    await preferences.setString(PreferencesAiHistoryStore.key, old);
    await expectLater(
      PreferencesAiHistoryStore().load(),
      throwsFormatException,
    );
    expect(await preferences.getString(PreferencesAiHistoryStore.key), old);
  });

  test('in-progress message is recovered as interrupted after restart', () {
    final saved = AiChatData(
      activeConversationId: 'chat',
      conversations: [
        AiConversation(
          id: 'chat',
          title: '测试',
          updatedAt: DateTime.utc(2026, 10, 27),
          messages: const [
            AiChatMessage(
              id: 'partial',
              role: AiRole.assistant,
              content: 'partial response',
              state: AiMessageState.streaming,
            ),
          ],
        ),
      ],
    );
    final reloaded = AiChatData.fromJson(
      jsonDecode(jsonEncode(saved.toJson())),
    );
    expect(
      reloaded.conversations.single.messages.single.state,
      AiMessageState.interrupted,
    );
  });

  test(
    'schema v1 is read without rewriting and next mutation preserves it in v2',
    () async {
      final preferences = SharedPreferencesAsync();
      final legacy = AiChatData(
        conversations: [
          AiConversation(
            id: 'legacy',
            title: 'old',
            updatedAt: DateTime.utc(2026),
            messages: const [
              AiChatMessage(
                id: 'old-message',
                role: AiRole.user,
                content: 'preserve',
              ),
            ],
          ),
        ],
      ).toJson()..['schemaVersion'] = 1;
      final raw = jsonEncode(legacy);
      await preferences.setString(PreferencesAiHistoryStore.key, raw);
      final repository = PreferencesAiHistoryStore();
      expect(
        (await repository.load()).conversations.single.messages.single.content,
        'preserve',
      );
      expect(await preferences.getString(PreferencesAiHistoryStore.key), raw);
      await repository.update(
        (current) => current.copyWith(
          settings: const AiModelSettings(model: 'new-model'),
        ),
      );
      final saved =
          jsonDecode(
                (await preferences.getString(PreferencesAiHistoryStore.key))!,
              )
              as Map;
      expect(saved['schemaVersion'], 2);
      expect(
        (await repository.load()).conversations.single.messages.single.id,
        'old-message',
      );
    },
  );

  test(
    'two production controllers reserve one request and restart queries same receipt',
    () async {
      final apiA = _HistoryApi(), apiB = _HistoryApi();
      final a = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: apiA,
      );
      final b = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: apiB,
      );
      await a.load();
      await b.load();
      await a.saveSettings(const AiModelSettings(), newApiKey: 'key');
      await b.saveSettings(const AiModelSettings(), newApiKey: 'key');
      final results = await Future.wait([
        a.send('one question', requestId: 'shared-request'),
        b.send('one question', requestId: 'shared-request'),
      ]);
      expect(apiA.calls + apiB.calls, 1);
      expect(results[0]!.userMessageId, results[1]!.userMessageId);
      expect(results[0]!.attemptId, results[1]!.attemptId);
      a.dispose();
      b.dispose();
      final restarted = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: _HistoryApi(),
      );
      await restarted.load();
      final receipt = await restarted.receiptForRequest('shared-request');
      expect(receipt!.state, AiSendState.complete);
      expect(receipt.userMessageId, results.first!.userMessageId);
      expect(
        restarted.data.conversations.single.messages
            .where((m) => m.role == AiRole.user)
            .length,
        1,
      );
      restarted.dispose();
    },
  );

  test(
    'a late completion preserves another controller conversation and settings',
    () async {
      final api = _HistoryApi(hold: true);
      final a = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      final b = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: _HistoryApi(),
      );
      await a.load();
      await b.load();
      await a.saveSettings(const AiModelSettings(), newApiKey: 'key');
      await b.saveSettings(const AiModelSettings(), newApiKey: 'key');
      final pending = a.send('A', requestId: 'request-a');
      await api.started.future;
      await b.send('B', requestId: 'request-b');
      await b.saveSettings(const AiModelSettings(model: 'changed-model'));
      api.release.complete();
      await pending;
      final stored = await PreferencesAiHistoryStore().load();
      expect(stored.settings.model, 'changed-model');
      expect(stored.conversations.length, 2);
      expect(
        stored.receiptForRequest('request-a')!.state,
        AiSendState.complete,
      );
      expect(
        stored.receiptForRequest('request-b')!.state,
        AiSendState.complete,
      );
      a.dispose();
      b.dispose();
    },
  );

  test(
    'another controller cannot retry a live attempt and late finish cannot resurrect deletion',
    () async {
      final api = _HistoryApi(hold: true);
      final otherApi = _HistoryApi();
      final a = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      await a.load();
      await a.saveSettings(const AiModelSettings(), newApiKey: 'key');
      final pending = a.send('delete me', requestId: 'deleted-request');
      await api.started.future;
      final b = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: otherApi,
      );
      await b.load();
      await b.saveSettings(const AiModelSettings(), newApiKey: 'key');
      await b.retryLast();
      expect(otherApi.calls, 0);
      expect(b.error, contains('仍在其他页面发送'));
      await b.deleteConversation(b.selectedConversation!.id);
      api.release.complete();
      expect(await pending, isNull);
      expect((await PreferencesAiHistoryStore().load()).conversations, isEmpty);
      // This intentionally does NOT turn a missing receipt into auto-replay.
      expect(await a.receiptForRequest('deleted-request'), isNull);
      a.dispose();
      b.dispose();
    },
  );

  test(
    'privacy purge and independent update preserve latest unrelated data',
    () async {
      const source = '11111111-1111-1111-1111-111111111111';
      final api = _HistoryApi(hold: true);
      final a = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: api,
      );
      final b = AiChatController(
        historyStore: PreferencesAiHistoryStore(),
        api: _HistoryApi(),
      );
      await a.load();
      await b.load();
      await a.saveSettings(const AiModelSettings(), newApiKey: 'key');
      await b.saveSettings(const AiModelSettings(), newApiKey: 'key');
      final pending = a.send(
        'private question',
        requestId: 'private-request',
        selectedContexts: const [
          AiChatContext(
            kind: 'content_snapshot',
            referenceId: 'content:$source:1',
            title: 'private',
            excerpt: 'secret body',
          ),
        ],
      );
      await api.started.future;
      await Future.wait([
        b.send('independent text', requestId: 'independent-request'),
        AiTracePrivacyService().purgeAfterConfirmedDelete(source),
      ]);
      api.release.complete();
      await pending;
      final raw = (await SharedPreferencesAsync().getString(
        PreferencesAiHistoryStore.key,
      ))!;
      expect(raw, isNot(contains('secret body')));
      expect(raw, isNot(contains('private question')));
      expect(raw, contains('independent text'));
      expect(
        (await PreferencesAiHistoryStore().load())
            .receiptForRequest('independent-request')!
            .state,
        AiSendState.complete,
      );
      a.dispose();
      b.dispose();
    },
  );

  test(
    'failed transaction reports its error and does not poison queued successor',
    () async {
      final a = PreferencesAiHistoryStore(), b = PreferencesAiHistoryStore();
      final failed = expectLater(
        a.update((_) => throw StateError('blocked')),
        throwsStateError,
      );
      final successor = b.update(
        (current) => current.copyWith(
          settings: const AiModelSettings(model: 'successor'),
        ),
      );
      await failed;
      await successor;
      expect((await a.load()).settings.model, 'successor');
    },
  );
}
