/// S08H/B1 read-only Todo/Memo/Info projection protocol.
 ///
 /// This is not another Home database, not a producer, and not a persistence
 /// writer. B10 will bind source events to the existing bounded native Home
 /// snapshot. The Home first-frame path must not open SAF, Room or Flutter.
enum HomePortableStatus {
  ready,
  missing,
  deleted,
  permissionLost,
  unsupported,
  error,
}

enum HomePortableInvalidation {
  sourceDeleted,
  recordDeleted,
  permissionRevoked,
  indexRebuilding,
  notFound,
  unsupportedProvider,
  sourceError,
}

/// Deep-link identity: module + original native ID + kind; never a URL/path,
/// SQLite local row, SAF documentId, display title or AppWidget binding ID.
class HomePortableSourceRef {
  HomePortableSourceRef({
    required this.module,
    required this.nativeId,
    required this.kind,
  }) {
    final safe = RegExp(r'^[A-Za-z0-9_-]{1,90}$');
    if (!safe.hasMatch(nativeId)) {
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
        'module': module,
        'nativeId': nativeId,
        'kind': kind,
      };
}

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
    if (sourceGeneration < 0 || updatedAtMs < 0) {
      throw FormatException('BAD_GENERATION_OR_TIME');
    }
    bool safeText(String value, int maxLength) =>
        value.length <= maxLength &&
        !RegExp(r'[\x00-\x1f\x7f]').hasMatch(value);
    if (!safeText(title, 100) || !safeText(excerpt, 140)) {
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
  }) {
    final status = switch (reason) {
      HomePortableInvalidation.permissionRevoked =>
        HomePortableStatus.permissionLost,
      HomePortableInvalidation.recordDeleted ||
      HomePortableInvalidation.sourceDeleted =>
        HomePortableStatus.deleted,
      HomePortableInvalidation.unsupportedProvider =>
        HomePortableStatus.unsupported,
      HomePortableInvalidation.sourceError =>
        HomePortableStatus.error,
      HomePortableInvalidation.indexRebuilding ||
      HomePortableInvalidation.notFound =>
        HomePortableStatus.missing,
    };
    return HomePortableSummary(
      source: source,
      sourceGeneration: sourceGeneration,
      updatedAtMs: updatedAtMs,
      status: status,
      reason: reason,
      errorCode: errorCode,
    );
  }

  /// A bounded, non-sensitive wire DTO for the future B10 native adapter.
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
}

/// In-memory reducer for source-produced, *complete* snapshots and explicit
/// tombstones. It never polls or silently treats a 24h TTL as privacy deletion.
///
/// Producers must increment sourceGeneration for every source mutation or
/// permission change; a revoked generation may never be resurrected by replay.
class HomePortableProjectionIndex {
  final Map<String, int> _generation = {};
  final Map<String, HomePortableSummary> _items = {};

  int? generationOf(String module) => _generation[module];

  HomePortableSummary? find(HomePortableSourceRef ref) => _items[ref.cacheKey];

  List<HomePortableSummary> all() {
    final keys = _items.keys.toList()..sort();
    return List.unmodifiable(keys.map((key) => _items[key]!));
  }

  /// Missing records from a complete snapshot lose any old preview on receipt.
  /// Incomplete/failed producer scans must not masquerade as a full snapshot.
  bool replaceSource({
    required String module,
    required int sourceGeneration,
    required int updatedAtMs,
    required bool complete,
    required List<HomePortableSummary> items,
  }) {
    _validateModule(module);
    if (!complete) throw StateError('PARTIAL_SOURCE_SNAPSHOT');
    if (sourceGeneration < 0 || updatedAtMs < 0) {
      throw FormatException('BAD_GENERATION_OR_TIME');
    }
    final previous = _generation[module] ?? -1;
    if (sourceGeneration <= previous) return false;
    final seen = <String>{};
    for (final item in items) {
      if (item.source.module != module ||
          item.sourceGeneration != sourceGeneration ||
          !seen.add(item.source.cacheKey)) {
        throw FormatException('BAD_SOURCE_BATCH');
      }
    }
    final keys = _items.keys.where((key) =>
        _items[key]!.source.module == module).toList();
    for (final key in keys) {
      final old = _items[key]!;
      _items[key] = HomePortableSummary.invalidated(
        source: old.source,
        sourceGeneration: sourceGeneration,
        updatedAtMs: updatedAtMs,
        reason: HomePortableInvalidation.notFound,
      );
    }
    for (final item in items) {
      _items[item.source.cacheKey] = item;
    }
    _generation[module] = sourceGeneration;
    return true;
  }

  /// Clear a single deleted/revoked item immediately, even at the same source
  /// generation. Stale producers may no longer write that generation.
  bool invalidateItem({
    required HomePortableSourceRef source,
    required int sourceGeneration,
    required int updatedAtMs,
    required HomePortableInvalidation reason,
  }) {
    final old = _generation[source.module] ?? -1;
    if (sourceGeneration < old) return false;
    final current = _items[source.cacheKey];
    if (current != null && current.sourceGeneration > sourceGeneration) {
      return false;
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

  /// On SAF revoke/source removal/index reset, clear all previews synchronously
  /// before any next Home render; do not wait for clock time or TTL expiry.
  bool invalidateSource({
    required String module,
    required int sourceGeneration,
    required int updatedAtMs,
    required HomePortableInvalidation reason,
  }) {
    _validateModule(module);
    final old = _generation[module] ?? -1;
    if (sourceGeneration < old) return false;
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
    if (!const {'b05', 'todo', 'info'}.contains(module)) {
      throw FormatException('BAD_SOURCE_MODULE');
    }
  }
}
