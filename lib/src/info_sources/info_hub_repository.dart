import 'dart:convert';

import 'package:shared_preferences/shared_preferences.dart';

import '../services/info_cards_repository.dart';
import 'info_models.dart';

class InfoHubData {
  const InfoHubData({
    required this.sources,
    required this.cards,
    required this.legacyFingerprint,
  });
  final List<InfoSource> sources;
  final List<InfoCardLink> cards;
  final String legacyFingerprint;

  Map<String, Object?> toJson() => {
    'schemaVersion': 2,
    'legacyFingerprint': legacyFingerprint,
    'sources': sources.map((s) => s.toJson()).toList(),
    'cards': cards.map((c) => c.toJson()).toList(),
  };

  factory InfoHubData.fromJson(Map<String, dynamic> json) {
    if (json['schemaVersion'] != 2 || json['sources'] is! List ||
        json['cards'] is! List) {
      throw const FormatException('信息中心版本或格式无效');
    }
    return InfoHubData(
      legacyFingerprint: json['legacyFingerprint']?.toString() ?? '',
      sources: [
        for (final entry in json['sources'] as List)
          if (entry is Map<String, dynamic>) InfoSource.fromJson(entry)
          else throw const FormatException('数据源结构错误'),
      ],
      cards: [
        for (final entry in json['cards'] as List)
          if (entry is Map<String, dynamic>) InfoCardLink.fromJson(entry)
          else throw const FormatException('卡片结构错误'),
      ],
    )..validate();
  }

  void validate() {
    if (sources.length > 36 || cards.length > 24 ||
        cards.where((c) => c.kind == InfoCardView.legacy).length >
            InfoCardRepository.maxCards ||
        cards.where((c) => c.kind != InfoCardView.legacy).length > 12) {
      throw const FormatException('信息中心容量超出限制');
    }
    final byId = <String, InfoSource>{};
    for (final source in sources) {
      source.validate();
      if (byId.containsKey(source.id)) {
        throw const FormatException('数据源 ID 重复');
      }
      byId[source.id] = source;
    }
    final cardIds = <String>{};
    for (final card in cards) {
      if (!cardIds.add(card.id) || !byId.containsKey(card.sourceId)) {
        throw const FormatException('卡片 ID 或来源引用无效');
      }
      card.validate(byId[card.sourceId]!);
    }
  }
}

/// V1 keys are deliberately *never* deleted or modified by migration.
/// V2 is committed as a single, validated JSON value after full conversion.
/// Legacy editing keeps using existing RSS/OPML/read-state/cache paths.
class InfoHubRepository {
  InfoHubRepository({InfoCardRepository? legacy})
      : _legacy = legacy ?? InfoCardRepository();
  static const configKey = 'omniflow_info_sources_v2';
  static const snapshotKey = 'omniflow_info_sources_cache_v2';

  final InfoCardRepository _legacy;

  Future<InfoHubData> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(configKey);
    final legacyCards = await _legacy.load();
    final fingerprint = _legacyHash(legacyCards);
    if (raw == null) {
      final migrated = _migrateLegacy(legacyCards, fingerprint);
      await save(migrated);
      return migrated;
    }
    // If invalid, throw without overwriting V2 or the V1 recovery copy.
    final parsed = jsonDecode(raw);
    if (parsed is! Map<String, dynamic>) {
      throw const FormatException('信息中心配置无法解析；旧数据未删除');
    }
    final current = InfoHubData.fromJson(parsed);
    if (current.legacyFingerprint == fingerprint) return current;
    final legacy = _migrateLegacy(legacyCards, fingerprint);
    // Regenerate v1 projections from the real legacy store, but retain the
    // user's mixed card order by stable ID. New cards append at the end.
    final combined = InfoHubData(
      legacyFingerprint: fingerprint,
      sources: [
        ...legacy.sources,
        ...current.sources.where((s) => s.type != InfoSourceType.legacy),
      ],
      cards: _retainOrder(current.cards, [
        ...legacy.cards,
        ...current.cards.where((c) => c.kind != InfoCardView.legacy),
      ]),
    )..validate();
    await save(combined);
    return combined;
  }

  Future<void> save(InfoHubData data) async {
    data.validate();
    final json = jsonEncode(data.toJson());
    if (utf8.encode(json).length > 150 * 1024) {
      throw const FormatException('数据源配置超出 150 KiB 限制');
    }
    final prefs = await SharedPreferences.getInstance();
    if (!await prefs.setString(configKey, json)) {
      throw const FormatException('信息中心配置写入失败');
    }
  }

  Future<Map<String, InfoSourceSnapshot>> loadSnapshots() async {
    final prefs = await SharedPreferences.getInstance();
    try {
      final raw = prefs.getString(snapshotKey);
      final json = jsonDecode(raw ?? '{}');
      if (json is! Map<String, dynamic>) return {};
      return {
        for (final entry in json.entries)
          if (entry.value is Map<String, dynamic>)
            entry.key: InfoSourceSnapshot.fromJson(entry.value),
      };
    } catch (_) {
      return {};
    }
  }

  Future<void> saveSnapshots(Map<String, InfoSourceSnapshot> snapshots) async {
    final encoded = jsonEncode({
      for (final entry in snapshots.entries) entry.key: entry.value.toJson(),
    });
    if (utf8.encode(encoded).length > 256 * 1024) {
      throw const FormatException('信息中心显示缓存超出大小限制');
    }
    final prefs = await SharedPreferences.getInstance();
    if (!await prefs.setString(snapshotKey, encoded)) {
      throw const FormatException('信息中心显示缓存写入失败');
    }
  }

  /// Add/update API sources and cards while preserving the latest migrated
  /// legacy set. Avoid writing an obsolete legacy projection over new edits.
  Future<void> saveCustom({
    required List<InfoSource> sources,
    required List<InfoCardLink> cards,
  }) async {
    final latest = await load();
    final document = InfoHubData(
      legacyFingerprint: latest.legacyFingerprint,
      sources: [
        ...latest.sources.where((s) => s.type == InfoSourceType.legacy),
        ...sources.where((s) => s.type == InfoSourceType.httpJson),
      ],
      cards: _retainOrder(latest.cards, [
        ...latest.cards.where((c) => c.kind == InfoCardView.legacy),
        ...cards.where((c) => c.kind != InfoCardView.legacy),
      ]),
    );
    await save(document);
  }

  /// The order in InfoHubData.cards is the only ordering authority; no
  /// duplicate per-type order keys are stored in the old v1 configuration.
  /// Re-read before writing so stale UI lists cannot drop added/deleted cards.
  Future<void> reorderCards(List<String> orderedIds) async {
    final latest = await load();
    final byId = {for (final card in latest.cards) card.id: card};
    if (orderedIds.length != byId.length ||
        orderedIds.toSet().length != byId.length ||
        orderedIds.any((id) => !byId.containsKey(id))) {
      throw const FormatException('卡片列表已发生变化，请重新加载后排序');
    }
    await save(InfoHubData(
      legacyFingerprint: latest.legacyFingerprint,
      sources: latest.sources,
      cards: [for (final id in orderedIds) byId[id]!],
    ));
  }

  /// Stable v1 projection identity for nonempty IDs. Historic empty IDs use
  /// their existing index-based fallback, matching the original migration.
  static String legacyCardId(String rawId, int index) =>
      'legacy-card-' + _idHash(
        rawId.isEmpty ? 'index-' + index.toString() : rawId,
      );

  static List<InfoCardLink> _retainOrder(
    List<InfoCardLink> previous, List<InfoCardLink> active,
  ) {
    final remaining = <String, InfoCardLink>{};
    for (final card in active) {
      if (remaining.containsKey(card.id)) {
        throw const FormatException('卡片 ID 重复');
      }
      remaining[card.id] = card;
    }
    final ordered = <InfoCardLink>[];
    for (final old in previous) {
      final current = remaining.remove(old.id);
      if (current != null) ordered.add(current);
    }
    ordered.addAll(remaining.values);
    return ordered;
  }

  static String _legacyHash(List<InfoCardConfig> cards) {
    final serialized = jsonEncode(cards.map((c) => c.toJson()).toList());
    var h = 0x811c9dc5;
    for (final unit in utf8.encode(serialized)) {
      h = ((h ^ unit) * 0x01000193) & 0xffffffff;
    }
    return h.toRadixString(16).padLeft(8, '0');
  }

  static InfoHubData _migrateLegacy(
    List<InfoCardConfig> cards, String fingerprint,
  ) {
    final sources = <InfoSource>[];
    final links = <InfoCardLink>[];
    final byEndpoint = <String, int>{};
    for (var index = 0; index < cards.length; index++) {
      final card = cards[index];
      // Historic cards may have user-controlled IDs; derive bounded stable
      // surrogate IDs without altering v1 read-state or OPML identifiers.
      final rawId = card.id.isEmpty ? 'index-$index' : card.id;
      final code = _idHash(rawId);
      final remote = card.isRemote;
      final dedupKey = remote ? '${card.kind.name}:${card.endpoint}' : '';
      var sourceIndex = remote ? byEndpoint[dedupKey] : null;
      if (sourceIndex == null) {
        sourceIndex = sources.length;
        final id = 'legacy-src-$code';
        sources.add(InfoSource(
          id: id, name: card.title.isEmpty ? '旧信息卡片' : card.title,
          type: InfoSourceType.legacy, url: card.endpoint,
          refreshMinutes: card.refreshMinutes,
        ));
        if (remote) byEndpoint[dedupKey] = sourceIndex;
      }
      final source = sources[sourceIndex];
      final metrics = <InfoMetric>[];
      if (card.kind == InfoCardKind.quota) {
        metrics.add(InfoMetric(
          id: 'legacy-rem-$code', name: '剩余额度',
          type: InfoMetricType.number, path: card.remainingPath,
        ));
        if (card.totalPath.isNotEmpty) {
          metrics.add(InfoMetric(
            id: 'legacy-total-$code', name: '总额度',
            type: InfoMetricType.number, path: card.totalPath,
          ));
        }
      } else if (card.kind == InfoCardKind.hotlist ||
          card.kind == InfoCardKind.feed) {
        metrics.add(InfoMetric(
          id: 'legacy-list-$code', name: '条目',
          type: InfoMetricType.list,
          path: card.listPath,
          itemTitlePath: card.itemTitlePath,
          itemUrlPath: card.itemUrlPath,
        ));
      } else {
        metrics.add(InfoMetric(
          id: 'legacy-note-$code', name: '文字',
          type: InfoMetricType.text, path: r'$',
        ));
      }
      sources[sourceIndex] = source.copyWith(metrics: [
        ...source.metrics, ...metrics,
      ]);
      links.add(InfoCardLink(
        id: 'legacy-card-$code',
        title: card.title.isEmpty ? '旧信息卡片' : card.title,
        kind: InfoCardView.legacy, sourceId: source.id,
        metricIds: metrics.map((m) => m.id).take(2).toList(),
        unit: card.unit, legacyKind: card.kind.name,
      ));
    }
    return InfoHubData(
      sources: sources, cards: links, legacyFingerprint: fingerprint,
    )..validate();
  }

  static String _idHash(String value) {
    var h = 0x811c9dc5;
    for (final unit in utf8.encode(value)) {
      h = ((h ^ unit) * 0x01000193) & 0xffffffff;
    }
    return h.toRadixString(16).padLeft(8, '0');
  }
}
