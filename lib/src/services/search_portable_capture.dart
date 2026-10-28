import 'route_repository.dart';
import 'search_portable_config.dart';
import 'search_ui_preferences.dart';

/// A conservative, read-only adapter for the TWO existing legacy stores.
/// Rules live in Flutter SharedPreferencesAsync/DataStore; search appearance
/// lives in native OmniUiPreferences. There is no shared transaction across
/// these stores. Matching repeated observations are ONLY a B2 staging candidate,
/// never proof of a consistent transaction, G3 authority or migrated content.
enum RouterCaptureError { changedDuringRead, changedBeforeStage }

class RouterCaptureException implements Exception {
  const RouterCaptureException(this.code);
  final RouterCaptureError code;

  @override
  String toString() => 'RouterCaptureException(' + code.name + ')';
}

class RouterCaptureCandidate {
  const RouterCaptureCandidate._({
    required this.json,
    required this.ruleCount,
    required this.disabledCount,
  });

  /// Exact UTF-8 text submitted for later S00 stage/readback; no credentials.
  final String json;
  final int ruleCount;
  final int disabledCount;

  /// S00's workspace ledger must receive a source SHA-256 plus an explicit
  /// monotonically increasing observed revision supplied by the B10 integrator.
  /// A hashed timestamp or a fabricated legacy revision is NOT acceptable.
  static const module = 'router';
  static const nativeId = 'search-rules';
  static const logicalPath = 'Config/search-rules.json';
  static const formatVersion = 'router.search-rules.v1';

  /// Not from a transactional snapshot and NEVER sufficient for file_primary.
  bool get sourceTransactionVerified => false;
}

class RouterLegacyCapture {
  const RouterLegacyCapture({
    required RuleStore rules,
    required SearchUiTransport appearance,
  })  : _rules = rules,
        _appearance = appearance;

  final RuleStore _rules;
  final SearchUiTransport _appearance;

  Future<({RouterPortableSnapshot snapshot, String json})> _read() async {
    // IMPORTANT: read RuleStore full list (disabled included), not native
    // NativeRouteStore.load() which filters disabled rules.
    final rules = await _rules.load();
    final prefs = await _appearance.read();
    final snapshot = RouterPortableSnapshot(rules: rules, preferences: prefs);
    return (snapshot: snapshot, json: SearchPortableConfigCodec.encode(snapshot));
  }

  /// Compare TWO consecutive source observations. Do not return a candidate
  /// when a user edits rules/preferences during a capture, or a secret URI
  /// fails the codec's privacy preflight.
  Future<RouterCaptureCandidate> captureCandidate() async {
    final first = await _read();
    final second = await _read();
    if (first.json != second.json) {
      throw const RouterCaptureException(RouterCaptureError.changedDuringRead);
    }
    return RouterCaptureCandidate._(
      json: second.json,
      ruleCount: second.snapshot.rules.length,
      disabledCount: second.snapshot.rules.where((rule) => !rule.enabled).length,
    );
  }

  /// Called immediately before the S00 staging request. Even a positive result
  /// only observes freshness at this instant; B10 must freeze or transactionally
  /// guard the old writers and recheck after staging before any G3 activation.
  Future<void> recheckBeforeStage(RouterCaptureCandidate candidate) async {
    final current = await _read();
    if (current.json != candidate.json) {
      throw const RouterCaptureException(RouterCaptureError.changedBeforeStage);
    }
  }
}
