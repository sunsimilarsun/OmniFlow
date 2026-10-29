import 'package:flutter/services.dart';

import 'info_models.dart';

/// Small, display-only projection written to the native Home snapshot store.
///
/// It deliberately contains no URL, credential reference, raw response or
/// request configuration. Home reads this local projection only after its
/// first frame and never refreshes a source by itself.
class HomeInfoCardSnapshot {
  const HomeInfoCardSnapshot({
    required this.cardId,
    required this.sourceId,
    required this.title,
    required this.primary,
    required this.secondary,
    required this.status,
    required this.updatedAt,
    this.refreshMinutes = 0,
  });

  final String cardId;
  final String sourceId;
  final String title;
  final String primary;
  final String secondary;
  final String status;
  final DateTime updatedAt;
  /// Source freshness TTL for native Home; zero means manual refresh.
  final int refreshMinutes;

  Map<String, Object?> toWire() => <String, Object?>{
        'cardId': cardId,
        'sourceId': sourceId,
        'title': title,
        'primary': primary,
        'secondary': secondary,
        'status': status,
        'updatedAt': updatedAt.millisecondsSinceEpoch,
        'refreshMinutes': refreshMinutes,
      };
}

const int maxHomeInfoCards = 4;

List<HomeInfoCardSnapshot> buildHomeInfoCardSnapshots({
  required List<InfoSource> sources,
  required List<InfoCardLink> cards,
  required Map<String, InfoSourceSnapshot> snapshots,
}) {
  final byId = <String, InfoSource>{
    for (final source in sources)
      if (source.type == InfoSourceType.httpJson) source.id: source,
  };
  final result = <HomeInfoCardSnapshot>[];
  for (final card in cards) {
    if (result.length >= maxHomeInfoCards) break;
    if (card.kind == InfoCardView.legacy) continue;
    final source = byId[card.sourceId];
    if (source == null) continue;
    final stored = snapshots[source.id];
    // A cached value belonging to a prior source/account definition is not
    // eligible for display, even if it was previously marked ready.
    final snapshot = stored != null && stored.sourceVersion == source.version
        ? stored : null;
    final values = snapshot?.values ?? const <String, Object?>{};
    final status = snapshot == null
        ? 'missing'
        : snapshot.status == 'ready'
            ? 'ready'
            : 'stale';

    final display = _displayCard(card, source, values, snapshot != null);
    result.add(HomeInfoCardSnapshot(
      cardId: _bounded(card.id, 90),
      sourceId: _bounded(source.id, 90),
      title: _bounded(card.title, 80),
      primary: _bounded(display.$1, 120),
      secondary: _bounded(display.$2, 120),
      status: status,
      updatedAt: snapshot?.fetchedAt ??
          DateTime.fromMillisecondsSinceEpoch(0),
      refreshMinutes: source.refreshMinutes,
    ));
  }
  return result;
}

(String, String) _displayCard(
  InfoCardLink card,
  InfoSource source,
  Map<String, Object?> values,
  bool hasSnapshot,
) {
  if (!hasSnapshot) return ('未同步', source.name);

  Object? firstValue;
  if (card.metricIds.isNotEmpty) {
    firstValue = values[card.metricIds.first];
  }
  switch (card.kind) {
    case InfoCardView.number:
      return (
        firstValue == null
            ? '数据缺失'
            : _withUnit(_formatValue(firstValue), card.unit),
        source.name,
      );
    case InfoCardView.progress:
      if (card.metricIds.length == 1) {
        return (
          firstValue == null
              ? '数据缺失'
              : _withUnit(
                  _formatValue(firstValue),
                  card.unit.isEmpty ? '%' : card.unit,
                ),
          source.name,
        );
      }
      final secondValue = card.metricIds.length > 1
          ? values[card.metricIds[1]]
          : null;
      return (
        firstValue == null || secondValue == null
            ? '数据缺失'
            : _withUnit(
                '${_formatValue(firstValue)} / ${_formatValue(secondValue)}',
                card.unit,
              ),
        source.name,
      );
    case InfoCardView.text:
      return (
        firstValue == null ? '数据缺失' : _formatValue(firstValue),
        source.name,
      );
    case InfoCardView.list:
      final items = firstValue is List ? firstValue : const <Object?>[];
      String firstTitle = '';
      if (items.isNotEmpty && items.first is Map) {
        final raw = (items.first as Map)['title']?.toString().trim() ?? '';
        firstTitle = raw;
      }
      return (
        firstTitle.isEmpty ? (items.isEmpty ? '暂无条目' : '有新条目') : firstTitle,
        '${items.length} 条 · ${source.name}',
      );
    case InfoCardView.legacy:
      return ('', source.name);
  }
}

String _formatValue(Object? value) {
  if (value is num) {
    final number = value.toDouble();
    if (!number.isFinite) return '数据缺失';
    if (number == number.roundToDouble()) return number.toInt().toString();
    return number
        .toStringAsFixed(2)
        .replaceFirst(RegExp(r'0+$'), '')
        .replaceFirst(RegExp(r'\.$'), '');
  }
  final text = value?.toString().trim() ?? '';
  return text.isEmpty ? '数据缺失' : text;
}

String _withUnit(String value, String unit) {
  final normalized = unit.trim();
  if (normalized.isEmpty) return value;
  if (normalized == '%') return '$value%';
  return '$value $normalized';
}

String _bounded(String value, int maxLength) {
  final sanitized = value
      .replaceAll(RegExp(r'[\u0000-\u001f\u007f]'), ' ')
      .replaceAll(RegExp(r'\s+'), ' ')
      .trim();
  if (sanitized.length <= maxLength) return sanitized;
  return sanitized.substring(0, maxLength);
}

/// RSS owns serialization of its bounded projection; Core sees no RSS DTO.
Future<void> publishHomeInfoCards(List<HomeInfoCardSnapshot> cards) async {
  await const MethodChannel('dev.omniflow/router').invokeMethod<void>(
    'updateHomeInfoCards',
    {'cards': cards.take(maxHomeInfoCards).map((card) => card.toWire()).toList()},
  );
}
