import 'dart:convert';

import '../security/credential_store.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';
import 'metric_extractor.dart';
import 'restricted_http_client.dart';

/// UI activity is tracked by the complete source generation, not just ID.
/// A new edited source may start immediately while an old request is pending;
/// the old request must not clear the new loading indicator on completion.
class SourceRefreshBusyTracker {
  final Map<String, String> _active = <String, String>{};

  bool begin(InfoSource source) {
    final signature = jsonEncode(source.toJson());
    if (_active[source.id] == signature) return false;
    _active[source.id] = signature;
    return true;
  }

  bool finish(InfoSource source) {
    final signature = jsonEncode(source.toJson());
    if (_active[source.id] != signature) return false;
    _active.remove(source.id);
    return true;
  }

  bool isBusy(String sourceId) => _active.containsKey(sourceId);
}

class _PendingSource {
  const _PendingSource(this.signature, this.future);
  final String signature;
  final Future<InfoSourceSnapshot> future;
}

/// One-flight per identical Source configuration, not per card. A changed
/// source/version never consumes an obsolete in-flight response.
class SourceRefreshController {
  SourceRefreshController({
    required this.repository,
    required this.credentials,
    RestrictedHttpClient? client,
  }) : _client = client ?? const RestrictedHttpClient();

  final InfoHubRepository repository;
  final CredentialStore credentials;
  final RestrictedHttpClient _client;
  final Map<String, _PendingSource> _inFlight = {};
  Future<void> _writeTail = Future<void>.value();

  Future<Map<String, Object?>> preview(InfoSource source) async {
    final decoded = await _client.getJson(source, credentials);
    return extractSourceMetrics(source, decoded);
  }

  Future<InfoSourceSnapshot> refresh(InfoSource source) {
    final signature = jsonEncode(source.toJson());
    final active = _inFlight[source.id];
    if (active != null && active.signature == signature) {
      return active.future;
    }
    final future = _refreshNow(source, signature);
    final pending = _PendingSource(signature, future);
    _inFlight[source.id] = pending;
    // The caller handles the result; this callback only clears internal state.
    future.then((_) {
      if (identical(_inFlight[source.id], pending)) {
        _inFlight.remove(source.id);
      }
    }, onError: (Object _) {
      if (identical(_inFlight[source.id], pending)) {
        _inFlight.remove(source.id);
      }
    });
    return future;
  }

  Future<InfoSourceSnapshot> _refreshNow(
    InfoSource source, String signature,
  ) async {
    late InfoSourceSnapshot outcome;
    try {
      final values = await preview(source);
      outcome = InfoSourceSnapshot(
        sourceId: source.id, fetchedAt: DateTime.now(),
        sourceVersion: source.version, values: values,
      );
    } catch (error) {
      final prior = (await repository.loadSnapshots())[source.id];
      final code = error is SourceRequestException
          ? error.reason.name
          : error is FormatException ? 'field' : 'credentialOrTransport';
      final seconds = error is SourceRequestException &&
              error.reason == SourceFailure.rateLimited
          ? (error.retryAfterSeconds ?? 60).clamp(15, 3600).toInt()
          : 30;
      // A prior snapshot from another configuration/account is NOT a
      // successful baseline for this generation, even on HTTP 401/429.
      final compatible = prior != null && prior.sourceVersion == source.version;
      outcome = (compatible ? prior! : InfoSourceSnapshot(
        sourceId: source.id,
        sourceVersion: source.version,
        fetchedAt: DateTime.fromMillisecondsSinceEpoch(0),
        values: const <String, Object?>{},
      )).stale(code, retryAt: DateTime.now().add(
        Duration(seconds: seconds),
      ));
    }
    // Validate the generation inside the queued write, not before it.
    // That is both closer to persistence and avoids a redundant config read.
    await _serialSave(outcome, signature);
    return outcome;
  }

  Future<void> _serialSave(
    InfoSourceSnapshot snapshot, String signature,
  ) {
    final write = _writeTail.then((_) async {
      final latest = await repository.loadSnapshots();
      // The config could have changed while this write waited behind another
      // source. Recheck immediately before persisting a whole snapshot map.
      final current = await repository.load();
      if (!current.sources.any((s) => s.id == snapshot.sourceId &&
          jsonEncode(s.toJson()) == signature)) {
        return;
      }
      await repository.saveSnapshots({
        ...latest, snapshot.sourceId: snapshot,
      });
    });
    _writeTail = write.catchError((Object _) {});
    return write;
  }
}
