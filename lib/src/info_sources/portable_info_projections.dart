import 'home_info_snapshot.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';

/// Read-only S05I projections. B10 subscribes to the existing refresh/store
/// events; this library does not create a timer, poll SAF or own Home writes.
enum PortableInfoRefreshState { running, stale, failed, complete }

class PortableInfoRefreshTask {
  const PortableInfoRefreshTask({
    required this.sourceId,
    required this.state,
    this.lastSuccess,
    this.errorCode,
    this.progress,
  });

  final String sourceId;
  final PortableInfoRefreshState state;
  final DateTime? lastSuccess;
  final String? errorCode;
  /// Unknown is null. Do not fabricate percent from cached JSON.
  final double? progress;

  Map<String, Object?> toWire() => <String, Object?>{
        'sourceId': sourceId,
        'state': state.name,
        'lastSuccess': lastSuccess?.millisecondsSinceEpoch,
        'errorCode': errorCode,
        'progress': progress,
      };
}

PortableInfoRefreshTask projectInfoRefreshTask({
  required InfoSource source,
  required InfoSourceSnapshot? snapshot,
  required bool running,
  required DateTime now,
}) {
  final valid = snapshot != null &&
      snapshot.sourceId == source.id &&
      snapshot.sourceVersion == source.version;
  final latest = valid ? snapshot : null;
  final lastSuccess = latest != null &&
          latest.fetchedAt.millisecondsSinceEpoch > 0
      ? latest.fetchedAt : null;
  final staleByTime = lastSuccess == null ||
      lastSuccess.isAfter(now.add(const Duration(minutes: 5))) ||
      (source.refreshMinutes > 0 &&
          now.difference(lastSuccess) >
              Duration(minutes: source.refreshMinutes));

  final state = running
      ? PortableInfoRefreshState.running
      : latest == null
          ? PortableInfoRefreshState.stale
          : latest.status != 'ready'
              ? (latest.values.isEmpty
                  ? PortableInfoRefreshState.failed
                  : PortableInfoRefreshState.stale)
              : staleByTime
                  ? PortableInfoRefreshState.stale
                  : PortableInfoRefreshState.complete;

  return PortableInfoRefreshTask(
    sourceId: source.id,
    state: state,
    lastSuccess: lastSuccess,
    errorCode: valid ? latest!.errorCode : 'missingOrGenerationChanged',
  );
}

class PortableInfoHomeCard {
  const PortableInfoHomeCard({
    required this.cardId,
    required this.sourceId,
    required this.title,
    required this.metric,
    required this.status,
    required this.updatedAt,
    required this.expired,
    required this.deleted,
  });

  final String cardId;
  final String sourceId;
  final String title;
  final String metric;
  /// ready | stale | missing | unbound | permission_lost | deleted.
  final String status;
  final DateTime? updatedAt;
  final bool expired;
  final bool deleted;

  Map<String, Object?> toWire() => <String, Object?>{
        'cardId': cardId,
        'sourceId': sourceId,
        'title': title,
        'metric': metric,
        'status': status,
        'updatedAt': updatedAt?.millisecondsSinceEpoch,
        'expired': expired,
        'deleted': deleted,
      };
}

/// At most four titles/metrics. Deletes, revoked grants and credential rebinding
/// invalidate display *before* consulting cached values. Existing v1/legacy
/// projections remain in the legacy Home path until B10 integration.
List<PortableInfoHomeCard> projectPortableInfoHome({
  required InfoHubData config,
  required Map<String, InfoSourceSnapshot> snapshots,
  required DateTime now,
  Set<String> deletedCardIds = const {},
  Set<String> deletedSourceIds = const {},
  Set<String> permissionLostSourceIds = const {},
  Set<String> unboundSourceIds = const {},
}) {
  config.validate();
  final sources = {
    for (final source in config.sources) source.id: source,
  };
  final compact = buildHomeInfoCardSnapshots(
    sources: config.sources, cards: config.cards, snapshots: snapshots,
  );
  return [
    for (final item in compact)
      () {
        final source = sources[item.sourceId]!;
        final removed = deletedCardIds.contains(item.cardId) ||
            deletedSourceIds.contains(item.sourceId);
        final permissionLost =
            permissionLostSourceIds.contains(item.sourceId);
        final unbound = unboundSourceIds.contains(item.sourceId);
        final compatible = snapshots[item.sourceId]?.sourceVersion ==
            source.version;
        final actual = compatible ? snapshots[item.sourceId] : null;
        final lastSuccess = actual != null &&
                actual.fetchedAt.millisecondsSinceEpoch > 0
            ? actual.fetchedAt : null;
        final expired = lastSuccess == null ||
            lastSuccess.isAfter(now.add(const Duration(minutes: 5))) ||
            (source.refreshMinutes > 0 &&
                now.difference(lastSuccess) >
                    Duration(minutes: source.refreshMinutes));
        final status = removed
            ? 'deleted'
            : permissionLost
                ? 'permission_lost'
                : unbound
                    ? 'unbound'
                    : item.status == 'missing'
                        ? 'missing'
                        : item.status != 'ready' || expired
                            ? 'stale' : 'ready';
        final safe = status == 'deleted' || status == 'permission_lost' ||
            status == 'unbound' || status == 'missing';
        final value = safe ? '' : _safeMetric(item.primary);
        return PortableInfoHomeCard(
          cardId: item.cardId,
          sourceId: item.sourceId,
          title: item.title,
          metric: value,
          status: status,
          updatedAt: safe ? null : lastSuccess,
          expired: status != 'ready',
          deleted: removed,
        );
      }(),
  ];
}

String _safeMetric(String input) {
  if (RegExp(
    r'(Bearer\s+\S{8,}|(?:sk-|ghp_|github_pat_)[A-Za-z0-9_-]{12,})',
    caseSensitive: false,
  ).hasMatch(input)) {
    return '数据已隐藏';
  }
  return input;
}
