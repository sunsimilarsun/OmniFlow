/// S08H/B1 bounded read-only projection envelope for the existing native Home.
/// It does not fetch RSS, Todo or Memo records; producers remain S05I/S04/S01.
/// B10 wires source events to the existing HomeSnapshotStore after first frame.
enum HomePortableStatus {
  ready,
  stale,
  unbound,
  missing,
  deleted,
  permissionLost,
  unsupported,
  error,
}

enum HomePortableInvalidation {
  sourceStale,
  credentialUnbound,
  sourceDeleted,
  recordDeleted,
  permissionRevoked,
  indexRebuilding,
  notFound,
  unsupportedProvider,
  sourceError,
}

const int _maxPortableGeneration = 0x7fffffffffffffff;

void _checkGeneration(int generation, int updatedAtMs) {
  if (generation < 0 || generation > _maxPortableGeneration ||
      updatedAtMs < 0 || updatedAtMs > _maxPortableGeneration) {
    throw FormatException('BAD_GENERATION_OR_TIME');
  }
}

String _requiredString(Map<String, Object?> raw, String name) {
  final value = raw[name];
  if (value is! String) throw FormatException('BAD_WIRE_FIELD_$name');
  return value;
}

int _requiredInt(Map<String, Object?> raw, String name) {
  final value = raw[name];
  if (value is! int) throw FormatException('BAD_WIRE_FIELD_$name');
  return value;
}

void _exactKeys(Map<String, Object?> raw, Set<String> expected) {
  if (raw.keys.toSet().length != expected.length ||
      !raw.keys.toSet().containsAll(expected)) {
    throw FormatException('UNKNOWN_OR_MISSING_WIRE_FIELDS');
  }
}

bool _safeUtf16(String value, int maxLength) {
  if (value.length > maxLength ||
      RegExp(r'[\x00-\x1f\x7f]').hasMatch(value)) return false;
  var i = 0;
  while (i < value.length) {
    final unit = value.codeUnitAt(i);
    if (unit >= 0xd800 && unit <= 0xdbff) {
      if (++i >= value.length) return false;
      final tail = value.codeUnitAt(i);
      if (tail < 0xdc00 || tail > 0xdfff) return false;
    } else if (unit >= 0xdc00 && unit <= 0xdfff) {
      return false;
    }
    i++;
  }
  return true;
}

HomePortableStatus _statusFor(HomePortableInvalidation reason) =>
    switch (reason) {
      HomePortableInvalidation.sourceStale => HomePortableStatus.stale,
      HomePortableInvalidation.credentialUnbound => HomePortableStatus.unbound,
      HomePortableInvalidation.permissionRevoked =>
        HomePortableStatus.permissionLost,
      HomePortableInvalidation.recordDeleted ||
      HomePortableInvalidation.sourceDeleted =>
        HomePortableStatus.deleted,
      HomePortableInvalidation.unsupportedProvider =>
        HomePortableStatus.unsupported,
      HomePortableInvalidation.sourceError => HomePortableStatus.error,
      HomePortableInvalidation.indexRebuilding ||
      HomePortableInvalidation.notFound =>
        HomePortableStatus.missing,
    };

/// Deep links carry original business identity, not a URI/row/SAF document ID.
class HomePortableSourceRef {
  HomePortableSourceRef({
    required this.module,
    required this.nativeId,
    required this.kind,
  }) {
    if (!RegExp(r'^[A-Za-z0-9_-]{1,90}$').hasMatch(nativeId)) {
      throw FormatException('BAD_SOURCE_ID');
    }
    final uuid = RegExp(
      r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
    );
    final allowed = switch (module) {
      'b05' => kind == 'note' && uuid.hasMatch(nativeId),
      'todo' => (kind == 'summary' &&
              (nativeId == 'today' || nativeId == 'next')) ||
          (kind == 'item' && uuid.hasMatch(nativeId)),
      'info' => kind == 'source',
      _ => false,
    };
    if (!allowed) throw FormatException('BAD_DEEP_LINK');
  }

  final String module;
  final String nativeId;
  final String kind;

  String get cacheKey => '$module|$kind|$nativeId';

  Map<String, String> toRouteArgs() => {
        'module': module, 'nativeId': nativeId, 'kind': kind,
      };

  factory HomePortableSourceRef.fromWire(Map<String, Object?> raw) {
    _exactKeys(raw, const {'module', 'nativeId', 'kind'});
    return HomePortableSourceRef(
      module: _requiredString(raw, 'module'),
      nativeId: _requiredString(raw, 'nativeId'),
      kind: _requiredString(raw, 'kind'),
    );
  }
}

/// Safe for source-specific output; no full note text, URL, credential or body.
/// Non-ready records must always be redacted before they enter this object.
class HomePortableSummary {
  HomePortableSummary({
    required this.source,
    required this.sourceGeneration,
    required this.updatedAtMs,
    required this.status,
    this.title = '',
    this.excerpt = '',
    this.count,
    this.reason,
    this.errorCode,
  }) {
    _checkGeneration(sourceGeneration, updatedAtMs);
    if (!_safeUtf16(title, 100) || !_safeUtf16(excerpt, 140)) {
      throw FormatException('BAD_SUMMARY_TEXT');
    }
    if (count != null && (count! < 0 || count! > 1000000)) {
      throw FormatException('BAD_SUMMARY_COUNT');
    }
    if (errorCode != null &&
        !RegExp(r'^[A-Z0-9_]{1,48}$').hasMatch(errorCode!)) {
      throw FormatException('BAD_ERROR_CODE');
    }
    if (status == HomePortableStatus.ready) {
      if (reason != null || errorCode != null) {
        throw FormatException('READY_HAS_FAILURE');
      }
    } else {
      if (title.isNotEmpty || excerpt.isNotEmpty || count != null ||
          reason == null) {
        throw FormatException('INVALIDATED_CONTENT_NOT_CLEARED');
      }
      if (_statusFor(reason!) != status) {
        throw FormatException('MISMATCHED_INVALIDATION_STATUS');
      }
    }
  }

  final HomePortableSourceRef source;
  final int sourceGeneration;
  final int updatedAtMs;
  final HomePortableStatus status;
  final String title;
  final String excerpt;
  final int? count;
  final HomePortableInvalidation? reason;
  final String? errorCode;

  factory HomePortableSummary.invalidated({
    required HomePortableSourceRef source,
    required int sourceGeneration,
    required int updatedAtMs,
    required HomePortableInvalidation reason,
    String? errorCode,
  }) => HomePortableSummary(
        source: source,
        sourceGeneration: sourceGeneration,
        updatedAtMs: updatedAtMs,
        status: _statusFor(reason),
        reason: reason,
        errorCode: errorCode,
      );

  Map<String, Object?> toWire() => {
        'module': source.module,
        'nativeId': source.nativeId,
        'kind': source.kind,
        'sourceGeneration': sourceGeneration,
        'updatedAt': updatedAtMs,
        'status': switch (status) {
          HomePortableStatus.permissionLost => 'permission_lost',
          _ => status.name,
        },
        'title': title,
        'excerpt': excerpt,
        'count': count,
        'reason': reason?.name,
        'errorCode': errorCode,
      };

  factory HomePortableSummary.fromWire(Map<String, Object?> raw) {
    _exactKeys(raw, const {
      'module', 'nativeId', 'kind', 'sourceGeneration', 'updatedAt',
      'status', 'title', 'excerpt', 'count', 'reason', 'errorCode',
    });
    final source = HomePortableSourceRef(
      module: _requiredString(raw, 'module'),
      nativeId: _requiredString(raw, 'nativeId'),
      kind: _requiredString(raw, 'kind'),
    );
    final wireStatus = _requiredString(raw, 'status');
    final status = switch (wireStatus) {
      'ready' => HomePortableStatus.ready,
      'stale' => HomePortableStatus.stale,
      'unbound' => HomePortableStatus.unbound,
      'missing' => HomePortableStatus.missing,
      'deleted' => HomePortableStatus.deleted,
      'permission_lost' => HomePortableStatus.permissionLost,
      'unsupported' => HomePortableStatus.unsupported,
      'error' => HomePortableStatus.error,
      _ => throw FormatException('UNKNOWN_SUMMARY_STATUS'),
    };
    final reasonString = raw['reason'];
    if (reasonString != null && reasonString is! String) {
      throw FormatException('BAD_WIRE_REASON');
    }
    final reason = switch (reasonString) {
      null => null,
      'sourceStale' => HomePortableInvalidation.sourceStale,
      'credentialUnbound' => HomePortableInvalidation.credentialUnbound,
      'sourceDeleted' => HomePortableInvalidation.sourceDeleted,
      'recordDeleted' => HomePortableInvalidation.recordDeleted,
      'permissionRevoked' => HomePortableInvalidation.permissionRevoked,
      'indexRebuilding' => HomePortableInvalidation.indexRebuilding,
      'notFound' => HomePortableInvalidation.notFound,
      'unsupportedProvider' => HomePortableInvalidation.unsupportedProvider,
      'sourceError' => HomePortableInvalidation.sourceError,
      _ => throw FormatException('UNKNOWN_SUMMARY_REASON'),
    };
    final count = raw['count'];
    if (count != null && count is! int) {
      throw FormatException('BAD_WIRE_COUNT');
    }
    final errorCode = raw['errorCode'];
    if (errorCode != null && errorCode is! String) {
      throw FormatException('BAD_WIRE_ERROR');
    }
    return HomePortableSummary(
      source: source,
      sourceGeneration: _requiredInt(raw, 'sourceGeneration'),
      updatedAtMs: _requiredInt(raw, 'updatedAt'),
      status: status,
      title: _requiredString(raw, 'title'),
      excerpt: _requiredString(raw, 'excerpt'),
      count: count as int?,
      reason: reason,
      errorCode: errorCode as String?,
    );
  }
}

/// Small, source-event-driven reducer, not an alternate persistence engine.
///
/// The consumer must subscribe to each authoritative producer's complete
/// generation stream and clear the existing native Home projection on revoke.
/// A process restart is NOT permission verification and must fail closed until
/// source generation/grant revalidation by B10.
class HomePortableProjectionIndex {
  static const maxByModule = <String, int>{
    'b05': 12, 'todo': 4, 'info': 4,
  };
  final Map<String, int> _generation = {};
  final Map<String, HomePortableSummary> _items = {};

  int? generationOf(String module) => _generation[module];

  HomePortableSummary? find(HomePortableSourceRef ref) => _items[ref.cacheKey];

  List<HomePortableSummary> all() {
    final keys = _items.keys.toList()..sort();
    return List.unmodifiable(keys.map((key) => _items[key]!));
  }

  /// Only an *authoritative complete* producer batch may replace a source.
  /// It must use a module-wide monotone generation; no UI-created generation.
  bool replaceSource({
    required String module,
    required int sourceGeneration,
    required int updatedAtMs,
    required bool complete,
    required List<HomePortableSummary> items,
  }) {
    _validateModule(module);
    if (!complete) throw StateError('PARTIAL_SOURCE_SNAPSHOT');
    _checkGeneration(sourceGeneration, updatedAtMs);
    if (items.length > maxByModule[module]!) {
      throw FormatException('SOURCE_CAPACITY_EXCEEDED');
    }
    final previous = _generation[module] ?? -1;
    if (sourceGeneration <= previous) return false;
    final seen = <String>{};
    for (final item in items) {
      if (item.source.module != module ||
          item.sourceGeneration != sourceGeneration ||
          item.updatedAtMs > updatedAtMs ||
          !seen.add(item.source.cacheKey)) {
        throw FormatException('BAD_SOURCE_BATCH');
      }
    }
    // Build before mutation: validation errors must leave old data unchanged.
    final next = <String, HomePortableSummary>{
      for (final item in items) item.source.cacheKey: item,
    };
    for (final old in _items.values.where((item) =>
        item.source.module == module)) {
      if (next.length >= maxByModule[module]!) break;
      if (!next.containsKey(old.source.cacheKey)) {
        next[old.source.cacheKey] = HomePortableSummary.invalidated(
          source: old.source,
          sourceGeneration: sourceGeneration,
          updatedAtMs: updatedAtMs,
          reason: HomePortableInvalidation.notFound,
        );
      }
    }
    _items.removeWhere((_, item) => item.source.module == module);
    _items.addAll(next);
    _generation[module] = sourceGeneration;
    return true;
  }

  bool invalidateItem({
    required HomePortableSourceRef source,
    required int sourceGeneration,
    required int updatedAtMs,
    required HomePortableInvalidation reason,
  }) {
    _validateModule(source.module);
    _checkGeneration(sourceGeneration, updatedAtMs);
    final old = _generation[source.module] ?? -1;
    if (sourceGeneration < old) return false;
    final current = _items[source.cacheKey];
    if (current != null &&
        (current.sourceGeneration > sourceGeneration ||
         (current.sourceGeneration == sourceGeneration &&
          current.updatedAtMs > updatedAtMs))) return false;
    if (current == null) {
      final occupied = _items.values.where(
        (item) => item.source.module == source.module).length;
      if (occupied >= maxByModule[source.module]!) {
        // Fail closed: keep the higher generation barrier, but do not grow
        // private projection memory or displace other live cards.
        _generation[source.module] = sourceGeneration;
        return false;
      }
    }
    _items[source.cacheKey] = HomePortableSummary.invalidated(
      source: source,
      sourceGeneration: sourceGeneration,
      updatedAtMs: updatedAtMs,
      reason: reason,
    );
    _generation[source.module] = sourceGeneration;
    return true;
  }

  bool invalidateSource({
    required String module,
    required int sourceGeneration,
    required int updatedAtMs,
    required HomePortableInvalidation reason,
  }) {
    _validateModule(module);
    _checkGeneration(sourceGeneration, updatedAtMs);
    final old = _generation[module] ?? -1;
    if (sourceGeneration < old) return false;
    if (sourceGeneration == old &&
        _items.values.any((item) => item.source.module == module &&
            item.updatedAtMs > updatedAtMs)) return false;
    final keys = _items.keys.where((key) =>
        _items[key]!.source.module == module).toList();
    for (final key in keys) {
      _items[key] = HomePortableSummary.invalidated(
        source: _items[key]!.source,
        sourceGeneration: sourceGeneration,
        updatedAtMs: updatedAtMs,
        reason: reason,
      );
    }
    _generation[module] = sourceGeneration;
    return true;
  }

  static void _validateModule(String module) {
    if (!maxByModule.containsKey(module)) {
      throw FormatException('BAD_SOURCE_MODULE');
    }
  }
}
