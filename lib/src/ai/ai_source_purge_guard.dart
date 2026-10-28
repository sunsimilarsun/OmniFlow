import 'package:shared_preferences/shared_preferences.dart';

import 'ai_models.dart';

/// Durable B07-only marker. A B05 item ID cannot be reused after deletion.
class AiSourcePurgeGuard {
  AiSourcePurgeGuard(SharedPreferencesAsync preferences) : _preferences = preferences;

  static const markerPrefix = 'omniflow.ai.trace.purged_source.v1.';
  final SharedPreferencesAsync _preferences;

  static String _markerKey(String sourceItemId) {
    if (!RegExp(r'^[A-Za-z0-9._:-]{1,128}$').hasMatch(sourceItemId)) {
      throw const FormatException('Invalid content source ID');
    }
    return '$markerPrefix$sourceItemId';
  }

  Future<void> markPurged(String sourceItemId) =>
      _preferences.setBool(_markerKey(sourceItemId), true);

  Future<bool> isPurged(String sourceItemId) async =>
      await _preferences.getBool(_markerKey(sourceItemId)) == true;

  Future<Set<String>> purgedIds() async {
    final result = <String>{};
    for (final key in await _preferences.getKeys()) {
      if (!key.startsWith(markerPrefix)) continue;
      if (await _preferences.getBool(key) == true) {
        result.add(key.substring(markerPrefix.length));
      }
    }
    return result;
  }

  /// Remove a source-linked conversation whole; later follow-up messages may
  /// contain the copied original and cannot be proven independent.
  static bool referencesSource(AiConversation conversation, String sourceItemId) {
    final prefix = 'content:$sourceItemId:';
    return conversation.messages.any((message) => message.contexts.any(
        (context) => context.kind == 'content_snapshot' &&
            context.referenceId.startsWith(prefix)));
  }

  static AiChatData withoutSources(AiChatData data, Set<String> sourceIds) {
    if (sourceIds.isEmpty) return data;
    final kept = data.conversations.where((conversation) =>
        !sourceIds.any((id) => referencesSource(conversation, id))).toList();
    if (kept.length == data.conversations.length) return data;
    final keptIds = kept.map((item) => item.id).toSet();
    return data.copyWith(
      conversations: kept,
      clearActive: data.activeConversationId != null &&
          !keptIds.contains(data.activeConversationId),
    ).protectRequestsFrom(data);
  }
}
