import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';

void main() {
  setUp(() {
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });

  test('real SharedPreferencesAsync round trip retains conversations', () async {
    final repository = PreferencesAiHistoryStore();
    final snapshot = AiChatData(
      settings: const AiModelSettings(model: 'model-A'),
      activeConversationId: 'chat1',
      conversations: [
        AiConversation(
          id: 'chat1', title: '数学问题',
          updatedAt: DateTime.utc(2026, 10, 27),
          messages: const [
            AiChatMessage(id: 'user1', role: AiRole.user, content: '1 + 1 = ?'),
            AiChatMessage(id: 'assistant1', role: AiRole.assistant,
                content: '2', state: AiMessageState.complete),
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
        PreferencesAiHistoryStore.key);
    expect(json, isNotNull);
    expect((jsonDecode(json!) as Map).containsKey('apiKey'), isFalse);
  });

  test('unreadable version is not cleared or migrated destructively', () async {
    const old = '{"schemaVersion":999,"unknown":"preserve-me"}';
    final preferences = SharedPreferencesAsync();
    await preferences.setString(PreferencesAiHistoryStore.key, old);
    await expectLater(PreferencesAiHistoryStore().load(), throwsFormatException);
    expect(await preferences.getString(PreferencesAiHistoryStore.key), old);
  });

  test('in-progress message is recovered as interrupted after restart', () {
    final saved = AiChatData(
      activeConversationId: 'chat',
      conversations: [
        AiConversation(
          id: 'chat', title: '测试',
          updatedAt: DateTime.utc(2026, 10, 27),
          messages: const [
            AiChatMessage(
              id: 'partial', role: AiRole.assistant,
              content: 'partial response', state: AiMessageState.streaming,
            ),
          ],
        ),
      ],
    );
    final reloaded = AiChatData.fromJson(jsonDecode(jsonEncode(saved.toJson())));
    expect(reloaded.conversations.single.messages.single.state,
        AiMessageState.interrupted);
  });
}
