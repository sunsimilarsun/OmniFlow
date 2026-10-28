import 'dart:convert';

import '../services/info_cards_repository.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';

/// Candidate only: preserves the actual V1 records, not their incomplete V2
/// InfoSource projections. Never writes SharedPreferences or the SAF tree.
const portableLegacyInfoPath = 'Config/info-cards-legacy.json';

class PortableLegacyCardSlot {
  const PortableLegacyCardSlot({
    required this.legacyIndex,
    required this.projectionCardId,
    required this.card,
  });

  final int legacyIndex;
  final String projectionCardId;
  final InfoCardConfig card;

  Map<String, Object?> toJson() => {
        'legacyIndex': legacyIndex,
        'projectionCardId': projectionCardId,
        'card': card.toJson(),
      };
}

/// Complete source of truth for V1 manual cards, quota cards, feeds and
/// hotlists. Numeric/manual note values and dotted field paths are preserved
/// byte-for-byte as Dart Strings, subject to a fail-closed privacy preflight.
class PortableLegacyInfoDocument {
  const PortableLegacyInfoDocument({
    required this.legacyFingerprint,
    required this.records,
  });

  static const format = 'omniflow.info-v1-cards.v1';
  static const schemaVersion = 1;
  static const maxBytes = 128 * 1024;
  static const maxRawV1Bytes = 100 * 1024;

  final String legacyFingerprint;
  final List<PortableLegacyCardSlot> records;

  List<InfoCardConfig> get cards => [
        for (final record in records) record.card,
      ];

  /// Audit-only parity with InfoHubRepository's private V1 fingerprint.
  /// It is a 32-bit legacy change marker, NOT a cryptographic source hash.
  /// S00 must independently freeze and SHA-256 the complete raw snapshot.
  String get calculatedLegacyFingerprint {
    final normalized = jsonEncode(cards.map((card) => card.toJson()).toList());
    var hash = 0x811c9dc5;
    for (final unit in utf8.encode(normalized)) {
      hash = ((hash ^ unit) * 0x01000193) & 0xffffffff;
    }
    return hash.toRadixString(16).padLeft(8, '0');
  }

  static PortableLegacyInfoDocument fromRuntime(
    List<InfoCardConfig> cards, {
    String legacyFingerprint = '',
  }) {
    final document = PortableLegacyInfoDocument(
      legacyFingerprint: legacyFingerprint,
      records: [
        for (var index = 0; index < cards.length; index++)
          PortableLegacyCardSlot(
            legacyIndex: index,
            projectionCardId: InfoHubRepository.legacyCardId(
              cards[index].id, index),
            card: cards[index],
          ),
      ],
    );
    document.validate();
    return document;
  }

  /// Strictly parse the raw persisted V1 array before InfoCardRepository.load
  /// can silently take only 12 records. Unknown fields, invalid scalar types,
  /// duplicate identity and unrecognized kinds are NOT silently normalized.
  /// Older sparse records are interpreted by the existing native V1 parser
  /// using its actual defaults, then exported in the complete V1 shape.
  static PortableLegacyInfoDocument fromRawV1(
    String raw, {
    String legacyFingerprint = '',
  }) {
    if (utf8.encode(raw).length > maxRawV1Bytes) {
      throw const FormatException('旧信息卡片快照超出大小限制');
    }
    final Object? decoded;
    try {
      decoded = jsonDecode(raw);
    } on FormatException {
      throw const FormatException('旧信息卡片 JSON 已损坏');
    }
    // V1 preferences are authored by jsonEncode in InfoCardRepository.save.
    // A noncanonical/duplicate-key input could already have lost content in
    // jsonDecode, so reject it instead of quietly producing fewer fields.
    if (jsonEncode(decoded) != raw.trim()) {
      throw const FormatException('旧信息卡片原始 JSON 无法无损读取');
    }
    if (decoded is! List ||
        decoded.length > InfoCardRepository.maxCards) {
      throw const FormatException('旧信息卡片根结构或数量异常');
    }
    final cards = <InfoCardConfig>[];
    for (final item in decoded) {
      final value = _object(item, '旧信息卡片');
      _onlyKeys(value, _v1Fields);
      if (value['kind'] is! String ||
          (value.containsKey('id') && value['id'] is! String) ||
          (value.containsKey('title') && value['title'] is! String)) {
        throw const FormatException('旧信息卡片身份或类型缺失');
      }
      for (final entry in value.entries) {
        if (entry.key == 'refreshMinutes') {
          if (entry.value is! int) {
            throw const FormatException('旧信息卡片刷新间隔类型错误');
          }
        } else if (entry.value is! String) {
          throw const FormatException('旧信息卡片字段类型错误');
        }
      }
      if (!InfoCardKind.values.any((kind) =>
          kind.name == value['kind'])) {
        throw const FormatException('旧信息卡片类型无法识别');
      }
      final parsed = InfoCardConfig.fromJson(value);
      // Missing historic fields may adopt established V1 defaults. Explicit
      // invalid refresh values or malformed folder data must not be repaired
      // without telling the user.
      if (value.containsKey('refreshMinutes') &&
          parsed.refreshMinutes != value['refreshMinutes']) {
        throw const FormatException('旧信息卡片刷新间隔不兼容');
      }
      if (value.containsKey('folder') &&
          parsed.folder != value['folder']) {
        throw const FormatException('旧信息卡片文件夹值已损坏');
      }
      cards.add(parsed);
    }
    return fromRuntime(cards, legacyFingerprint: legacyFingerprint);
  }

  Map<String, Object?> toJson() => {
        'format': format,
        'schemaVersion': schemaVersion,
        'legacyFingerprint': legacyFingerprint,
        'records': [for (final record in records) record.toJson()],
      };

  String encode() {
    validate();
    final output = jsonEncode(toJson());
    if (utf8.encode(output).length > maxBytes) {
      throw const FormatException('开放旧信息卡片文件超过 128 KiB');
    }
    return output;
  }

  static PortableLegacyInfoDocument decode(String raw) {
    if (utf8.encode(raw).length > maxBytes) {
      throw const FormatException('开放旧信息卡片文件超过 128 KiB');
    }
    final Object? decoded;
    try {
      decoded = jsonDecode(raw);
    } on FormatException {
      throw const FormatException('开放旧信息卡片 JSON 格式错误');
    }
    final root = _object(decoded, '旧卡片开放配置');
    _onlyKeys(root, const {
      'format', 'schemaVersion', 'legacyFingerprint', 'records',
    });
    if (root['format'] != format ||
        root['schemaVersion'] != schemaVersion ||
        root['legacyFingerprint'] is! String) {
      throw const FormatException('旧信息卡片开放配置版本无效');
    }
    final data = root['records'];
    if (data is! List || data.length > InfoCardRepository.maxCards) {
      throw const FormatException('旧信息卡片数量或结构异常');
    }
    final records = <PortableLegacyCardSlot>[];
    for (final item in data) {
      final entry = _object(item, '旧卡片记录');
      _onlyKeys(entry, const {
        'legacyIndex', 'projectionCardId', 'card',
      });
      if (entry['legacyIndex'] is! int ||
          entry['projectionCardId'] is! String) {
        throw const FormatException('旧卡片索引或映射类型无效');
      }
      final cardJson = _object(entry['card'], '旧卡片正文');
      _onlyKeys(cardJson, _v1Fields);
      if (cardJson.length != _v1Fields.length ||
          cardJson['refreshMinutes'] is! int ||
          cardJson.entries.any((field) =>
            field.key != 'refreshMinutes' && field.value is! String) ||
          !InfoCardKind.values.any((kind) =>
            kind.name == cardJson['kind'])) {
        throw const FormatException('旧卡片记录字段不完整或类型已损坏');
      }
      final card = InfoCardConfig.fromJson(cardJson);
      // Ensure the native parser didn't silently fix any serialized values.
      final roundTrip = card.toJson();
      if (roundTrip.length != cardJson.length ||
          roundTrip.entries.any((field) =>
            cardJson[field.key] != field.value)) {
        throw const FormatException('旧卡片字段存在有损归一化');
      }
      records.add(PortableLegacyCardSlot(
        legacyIndex: entry['legacyIndex'] as int,
        projectionCardId: entry['projectionCardId'] as String,
        card: card,
      ));
    }
    final result = PortableLegacyInfoDocument(
      legacyFingerprint: root['legacyFingerprint'] as String,
      records: records,
    );
    result.validate();
    return result;
  }

  /// Also returns the original, ordered card objects for later S00 audit. It
  /// does not claim the SHA/fingerprint came from an atomic source snapshot.
  void validate() {
    if (records.length > InfoCardRepository.maxCards ||
        (legacyFingerprint.isNotEmpty &&
            !RegExp(r'^[0-9a-f]{8}$').hasMatch(legacyFingerprint))) {
      throw const FormatException('旧卡片数量或指纹不合法');
    }
    final rawIds = <String>{};
    final projectionIds = <String>{};
    for (var i = 0; i < records.length; i++) {
      final entry = records[i];
      final card = entry.card;
      if (entry.legacyIndex != i ||
          entry.projectionCardId !=
            InfoHubRepository.legacyCardId(card.id, i) ||
          !projectionIds.add(entry.projectionCardId)) {
        throw const FormatException('旧卡片顺序或投影映射冲突');
      }
      // Empty historical IDs use the original index-based fallback. Their
      // identity is only stable within a frozen V1 order, not after reorder.
      if (card.id.isNotEmpty && !rawIds.add(card.id)) {
        throw const FormatException('旧卡片原始 ID 重复');
      }
      _validateV1Card(card);
    }
    if (utf8.encode(jsonEncode(toJson())).length > maxBytes) {
      throw const FormatException('旧卡片开放配置容量超限');
    }
  }
}

const _v1Fields = <String>{
  'id', 'kind', 'title', 'folder', 'endpoint', 'listPath',
  'itemTitlePath', 'itemUrlPath', 'remainingPath', 'totalPath',
  'unit', 'manualRemaining', 'manualTotal', 'note', 'refreshMinutes',
};

const maxV1FieldLength = 128 * 1024;

void _validateV1Card(InfoCardConfig card) {
  // Historic empty title/ID are explicitly supported by the V1 parser and
  // mapped to fallback projection identity/title by InfoHubRepository.
  if (card.id.length > maxV1FieldLength ||
      card.title.length > maxV1FieldLength ||
      card.folder.length > maxV1FieldLength ||
      !const [0, 15, 30, 60].contains(card.refreshMinutes)) {
    throw const FormatException('旧卡片展示信息或刷新策略异常');
  }
  final safeText = [
    card.id, card.title, card.folder, card.unit,
    card.manualRemaining, card.manualTotal, card.note,
  ];
  if (safeText.any((field) =>
      field.contains('\u0000') || _looksLikeCredential(field))) {
    throw const FormatException('旧卡片含有不宜明文导出的敏感值');
  }
  if (card.endpoint.isNotEmpty) {
    // Reuse the existing B06 public HTTPS validation rather than introducing
    // a second HTTP URL / SSRF admission policy.
    final url = validatePublicApiUrl(card.endpoint);
    if (url.hasQuery ||
        url.pathSegments.any((segment) =>
            _looksLikeCredential(segment) ||
            RegExp(r'^[A-Za-z0-9_-]{48,}$').hasMatch(segment))) {
      throw const FormatException('旧卡片 URL 可能包含私密查询参数或路径');
    }
  }
  for (final path in [
    card.listPath, card.itemTitlePath, card.itemUrlPath,
    card.remainingPath, card.totalPath,
  ]) {
    if (!_validV1Path(path)) {
      throw const FormatException('旧卡片字段路径不受支持');
    }
  }
}

bool _validV1Path(String path) {
  if (path.length > 200 || _looksLikeCredential(path)) return false;
  if (path.isEmpty) return true; // V1 readInfoPath(empty) reads the root.
  return path.split('.').every((segment) =>
      RegExp(r'^(?:[A-Za-z_][A-Za-z0-9_-]*|[0-9]+)$')
          .hasMatch(segment));
}

bool _looksLikeCredential(String value) => RegExp(
  r'(Bearer\s+\S{8,}|(?:sk-|ghp_|github_pat_)[A-Za-z0-9_-]{12,}|'
  r'(?:token|api[_-]?key|authorization|cookie|secret|password)\s*[:=]\s*\S+)',
  caseSensitive: false,
).hasMatch(value);

Map<String, dynamic> _object(Object? data, String label) {
  if (data is Map<String, dynamic>) return data;
  throw FormatException('$label 必须为 JSON 对象');
}

void _onlyKeys(Map<String, dynamic> object, Set<String> keys) {
  if (object.keys.any((key) => !keys.contains(key))) {
    throw const FormatException('旧信息卡片含未知或认证字段');
  }
}
