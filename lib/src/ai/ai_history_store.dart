import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import 'ai_models.dart';

/// Only non-secret chat text and model options live here. Credentials are
/// intentionally absent from AiChatData and its JSON serialization.
abstract interface class AiHistoryStore {
  Future<AiChatData> load();
  Future<void> save(AiChatData data);
}

class PreferencesAiHistoryStore implements AiHistoryStore {
  PreferencesAiHistoryStore({SharedPreferencesAsync? preferences})
      : _providedPreferences = preferences;

  static const key = 'omniflow.ai.chat.history.v1';
  final SharedPreferencesAsync? _providedPreferences;
  late final SharedPreferencesAsync _preferences =
      _providedPreferences ?? SharedPreferencesAsync();

  @override
  Future<AiChatData> load() async {
    final content = await _preferences.getString(key);
    if (content == null) return const AiChatData();
    // Corruption is surfaced to the UI: never overwrite an unreadable history.
    return AiChatData.fromJson(jsonDecode(content));
  }

  @override
  Future<void> save(AiChatData data) async {
    await _preferences.setString(key, jsonEncode(data.toJson()));
  }
}
