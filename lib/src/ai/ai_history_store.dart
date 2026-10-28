import 'dart:async';
import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import 'ai_models.dart';
import 'ai_source_purge_guard.dart';

/// Only non-secret chat text and model options live here. Credentials are
/// intentionally absent from AiChatData and its JSON serialization.
abstract interface class AiHistoryStore {
  Future<AiChatData> load();
  Future<void> save(AiChatData data);
}

/// One writer in the current Flutter isolate. Transactions read the latest
/// history and apply a domain change, rather than saving a controller's stale
/// whole-history snapshot. This is deliberately NOT a cross-process CAS.
class AiHistoryTransactions {
  static final _injectedQueues = Expando<_HistoryQueue>();

  static Future<AiChatData> update(
    AiHistoryStore store,
    AiChatData Function(AiChatData current) change,
  ) {
    if (store is PreferencesAiHistoryStore) return store.update(change);
    final queue = _injectedQueues[store] ??= _HistoryQueue();
    return queue.run(() async {
      final current = await store.load();
      final changed = change(current);
      if (identical(changed, current)) return current;
      final next = changed.protectRequestsFrom(current);
      AiChatData.fromJson(next.toJson()); // Validate before replacing old data.
      await store.save(next);
      return next;
    });
  }
}

class _HistoryQueue {
  Future<void>? _tail;

  Future<T> run<T>(Future<T> Function() work) {
    final done = Completer<T>();
    late final Future<void> queued;
    queued = (_tail ?? Future<void>.value()).then((_) async {
      try {
        done.complete(await work());
      } catch (error, trace) {
        done.completeError(error, trace);
      } finally {
        // Do not retain a completed test/app Zone when the writer is idle.
        if (identical(_tail, queued)) _tail = null;
      }
    });
    _tail = queued;
    return done.future;
  }
}

class PreferencesAiHistoryStore implements AiHistoryStore {
  PreferencesAiHistoryStore({SharedPreferencesAsync? preferences})
    : _providedPreferences = preferences;

  static const key = 'omniflow.ai.chat.history.v1';
  // All production instances address the same preference key.
  static final _queue = _HistoryQueue();
  final SharedPreferencesAsync? _providedPreferences;
  late final SharedPreferencesAsync _preferences =
      _providedPreferences ?? SharedPreferencesAsync();

  @override
  Future<AiChatData> load() => _queue.run(_read);

  Future<AiChatData> _read() async {
    final data = await _readRaw();
    final deleted = await AiSourcePurgeGuard(_preferences).purgedIds();
    return AiSourcePurgeGuard.withoutSources(data, deleted);
  }

  Future<AiChatData> _readRaw() async {
    final content = await _preferences.getString(key);
    if (content == null) return const AiChatData();
    // Corruption is surfaced to the UI: never overwrite an unreadable history.
    return AiChatData.fromJson(jsonDecode(content));
  }

  @override
  Future<void> save(AiChatData data) => _queue.run(() async {
    await _write(data);
  });

  Future<AiChatData> update(AiChatData Function(AiChatData current) change) =>
      _queue.run(() async {
        final raw = await _readRaw();
        final current = AiSourcePurgeGuard.withoutSources(
          raw,
          await AiSourcePurgeGuard(_preferences).purgedIds(),
        );
        final next = change(current);
        return identical(next, current) && identical(raw, current)
            ? current
            : await _write(next);
      });

  Future<AiChatData> _write(AiChatData data) async {
    final protected = data.protectRequestsFrom(await _readRaw());
    AiChatData.fromJson(protected.toJson());
    final guard = AiSourcePurgeGuard(_preferences);
    final filtered = AiSourcePurgeGuard.withoutSources(
      protected,
      await guard.purgedIds(),
    );
    var encoded = jsonEncode(filtered.toJson());
    await _preferences.setString(key, encoded);
    // A deletion marker can be written during an asynchronous chat save.
    final after = AiSourcePurgeGuard.withoutSources(
      filtered,
      await guard.purgedIds(),
    );
    if (!identical(after, filtered)) {
      encoded = jsonEncode(after.toJson());
      await _preferences.setString(key, encoded);
    }
    if (await _preferences.getString(key) != encoded) {
      throw StateError('AI history write could not be verified');
    }
    return after;
  }
}
