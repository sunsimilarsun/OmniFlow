import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import 'ai_history_store.dart';
import 'ai_models.dart';
import 'ai_source_purge_guard.dart';
import 'ai_trace_run.dart';

class AiTracePrivacyPreview {
  const AiTracePrivacyPreview({
    required this.runCount,
    required this.chatCount,
    required this.savedArtifactCount,
  });
  final int runCount;
  final int chatCount;
  /// B05 saved AI artifacts remain independently editable.
  final int savedArtifactCount;
}

class AiTracePrivacyReceipt {
  const AiTracePrivacyReceipt({
    required this.sourceItemId,
    required this.removedRuns,
    required this.removedConversations,
    required this.preservedArtifacts,
  });
  final String sourceItemId;
  final int removedRuns;
  final int removedConversations;
  final int preservedArtifacts;
}

class _SourceRunKey {
  const _SourceRunKey(this.key, this.hasArtifact);
  final String key;
  final bool hasArtifact;
}

/// B07 consumer of a B05 confirmed deletion. No Room schema or native delete
/// operation is performed by this service. A durable marker prevents a delayed
/// response or a process restart from re-persisting a deleted source snapshot.
class AiTracePrivacyService {
  AiTracePrivacyService({SharedPreferencesAsync? preferences})
      : _preferences = preferences ?? SharedPreferencesAsync();

  final SharedPreferencesAsync _preferences;
  AiSourcePurgeGuard get _guard => AiSourcePurgeGuard(_preferences);

  Future<List<_SourceRunKey>> _matchingRuns(String sourceItemId) async {
    final matching = <_SourceRunKey>[];
    for (final key in await _preferences.getKeys()) {
      if (!key.startsWith(PreferencesAiTraceRunStore.runKeyPrefix)) continue;
      final raw = await _preferences.getString(key);
      if (raw == null) continue;
      // An unidentifiable corrupt entry could retain a plaintext snapshot.
      // Refuse to claim success instead of silently ignoring such an entry.
      final decoded = jsonDecode(raw);
      if (decoded is! Map || decoded['sourceItemId'] is! String) {
        throw const FormatException('Unidentifiable AI trace record');
      }
      if (decoded['sourceItemId'] == sourceItemId) {
        matching.add(_SourceRunKey(key, decoded['artifactItemId'] is String &&
            (decoded['artifactItemId'] as String).isNotEmpty));
      }
    }
    return matching;
  }

  Future<AiChatData> _rawHistory() async {
    final raw = await _preferences.getString(PreferencesAiHistoryStore.key);
    return raw == null ? const AiChatData() : AiChatData.fromJson(jsonDecode(raw));
  }

  Future<AiTracePrivacyPreview> inspect(String sourceItemId) async {
    await _guard.isPurged(sourceItemId); // validates source ID
    final runs = await _matchingRuns(sourceItemId);
    final history = await _rawHistory();
    return AiTracePrivacyPreview(
      runCount: runs.length,
      chatCount: history.conversations
          .where((item) => AiSourcePurgeGuard.referencesSource(item, sourceItemId))
          .length,
      savedArtifactCount: runs.where((item) => item.hasArtifact).length,
    );
  }

  /// Called only after ContentMutation.deleted == true. Safe to retry.
  /// Counts refer to this sweep only, not previous partial attempts.
  Future<AiTracePrivacyReceipt> purgeAfterConfirmedDelete(String sourceItemId) async {
    final pending = await _matchingRuns(sourceItemId);
    final history = await _rawHistory();
    final removedChats = history.conversations
        .where((item) => AiSourcePurgeGuard.referencesSource(item, sourceItemId))
        .length;

    await _guard.markPurged(sourceItemId);
    for (final run in pending) {
      await _preferences.remove(run.key);
    }
    if (removedChats != 0) {
      final pruned = AiSourcePurgeGuard.withoutSources(history, {sourceItemId});
      await PreferencesAiHistoryStore(preferences: _preferences).save(pruned);
    }
    // Verify the persisted values, not a UI read filtered by the marker.
    if ((await _matchingRuns(sourceItemId)).isNotEmpty ||
        (await _rawHistory()).conversations.any(
          (item) => AiSourcePurgeGuard.referencesSource(item, sourceItemId))) {
      throw StateError('AI privacy purge could not be verified');
    }
    return AiTracePrivacyReceipt(
      sourceItemId: sourceItemId,
      removedRuns: pending.length,
      removedConversations: removedChats,
      preservedArtifacts: pending.where((item) => item.hasArtifact).length,
    );
  }
}
