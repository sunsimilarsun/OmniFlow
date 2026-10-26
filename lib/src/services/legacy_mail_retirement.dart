import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

// Confirmed keys from read_only_mail_service.dart at baseline 66184c2.
// Never enumerate or wipe the store: other features may use the same backend.
const legacyMailCredentialKeys = <String>[
  'mail_ms_send_consent_v1',
  'mail_ms_refresh_v1',
];

enum MailRetirementPhase { idle, running, completed, retryRequired }

@immutable
class MailRetirementResult {
  const MailRetirementResult(this.credentialsRemoved, this.snapshotRemoved);
  final bool credentialsRemoved;
  final bool snapshotRemoved;
  bool get complete => credentialsRemoved && snapshotRemoved;
}

/// Test seam: exposes only two key-specific operations, never clear/readAll.
abstract class LegacyMailKeyStore {
  Future<void> remove(String key);
  Future<bool> contains(String key);
}

class _SecureMailKeyStore implements LegacyMailKeyStore {
  // Use the old default namespace/ciphers. Disallow reset and opportunistic
  // cipher migration so a corrupt restore cannot erase unrelated credentials.
  static const _storage = FlutterSecureStorage(
    aOptions: AndroidOptions(
      resetOnError: false,
      migrateOnAlgorithmChange: false,
    ),
  );

  @override
  Future<void> remove(String key) => _storage.delete(key: key);
  @override
  Future<bool> contains(String key) => _storage.containsKey(key: key);
}

class LegacyMailRetirement {
  LegacyMailRetirement({
    required LegacyMailKeyStore store,
    required Future<bool> Function() removeSnapshot,
  }) : _store = store, _removeSnapshot = removeSnapshot;

  static const _channel = MethodChannel('dev.omniflow/router');
  static final instance = LegacyMailRetirement(
    store: _SecureMailKeyStore(),
    removeSnapshot: () async =>
        await _channel.invokeMethod<bool>('retireLegacyMailSnapshot') ?? false,
  );

  final LegacyMailKeyStore _store;
  final Future<bool> Function() _removeSnapshot;
  final phase = ValueNotifier<MailRetirementPhase>(MailRetirementPhase.idle);
  Future<MailRetirementResult>? _inFlight;

  /// No permanent skip flag: a restored backup may reintroduce the old keys.
  /// Repeated runs recheck the two keys. Concurrent callers share one attempt.
  Future<MailRetirementResult> run() {
    final running = _inFlight;
    if (running != null) return running;
    final future = Future<MailRetirementResult>(() => _run());
    _inFlight = future.whenComplete(() => _inFlight = null);
    return _inFlight!;
  }

  Future<MailRetirementResult> _run() async {
    phase.value = MailRetirementPhase.running;
    var credentialsRemoved = true;
    for (final key in legacyMailCredentialKeys) {
      try {
        await _store.remove(key);
        if (await _store.contains(key)) credentialsRemoved = false;
      } catch (_) {
        // Intentionally do not log exceptions, stored values or SDK responses.
        credentialsRemoved = false;
      }
    }
    var snapshotRemoved = false;
    try {
      snapshotRemoved = await _removeSnapshot();
    } catch (_) {
      // An older native host/missing plugin is not success; keep a retry path.
    }
    final result = MailRetirementResult(credentialsRemoved, snapshotRemoved);
    phase.value = result.complete
        ? MailRetirementPhase.completed
        : MailRetirementPhase.retryRequired;
    return result;
  }
}
