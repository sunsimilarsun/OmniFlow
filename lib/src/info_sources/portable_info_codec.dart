import 'dart:convert';

import '../services/info_cards_repository.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';

/// B1 open-file candidate only. This codec neither reads SAF nor changes
/// InfoHubRepository's SharedPreferences authority.
const portableInfoConfigPath = 'Config/info-sources.json';

class PortableInfoSource {
  const PortableInfoSource({
    required this.id,
    required this.name,
    required this.type,
    required this.method,
    required this.metrics,
    required this.refreshMinutes,
    required this.version,
    required this.connectionState,
    required this.endpointDisposition,
    this.endpoint,
  });

  final String id;
  final String name;
  final InfoSourceType type;
  final String method;
  final String? endpoint;
  final String endpointDisposition;
  final String connectionState;
  final List<InfoMetric> metrics;
  final int refreshMinutes;
  final int version;

  /// Never includes credentials, auth references, request bodies or headers.
  Map<String, Object?> toJson() => <String, Object?>{
        'id': id,
        'name': name,
        'type': type.name,
        'method': method,
        'endpoint': endpoint,
        'endpointDisposition': endpointDisposition,
        'connectionState': connectionState,
        'metrics': metrics.map((metric) => metric.toJson()).toList(),
        'refreshMinutes': refreshMinutes,
        'version': version,
      };

  factory PortableInfoSource.fromJson(Map<String, dynamic> json) {
    _onlyKeys(json, const {
      'id', 'name', 'type', 'method', 'endpoint',
      'endpointDisposition', 'connectionState', 'metrics',
      'refreshMinutes', 'version',
    });
    final metrics = _objectList(json['metrics'], '指标');
    final rawType = json['type'];
    final type = InfoSourceType.values.firstWhere(
      (value) => value.name == rawType,
      orElse: () => throw const FormatException('不支持的数据源类型'),
    );
    final record = PortableInfoSource(
      id: _string(json['id'], '数据源 ID'),
      name: _string(json['name'], '数据源名称'),
      type: type,
      method: _string(json['method'], '请求方法'),
      endpoint: json['endpoint'] == null
          ? null
          : _string(json['endpoint'], '连接地址'),
      endpointDisposition: _string(
          json['endpointDisposition'], '地址处理状态'),
      connectionState: _string(json['connectionState'], '连接状态'),
      metrics: [
        for (final raw in metrics)
          () {
            _onlyKeys(raw, const {
              'id', 'name', 'type', 'path', 'operator', 'otherPath',
              'factor', 'itemTitlePath', 'itemUrlPath',
            });
            if (raw['id'] is! String || raw['name'] is! String ||
                raw['type'] is! String || raw['path'] is! String ||
                raw['operator'] is! String || raw['otherPath'] is! String ||
                raw['factor'] is! num ||
                raw['itemTitlePath'] is! String ||
                raw['itemUrlPath'] is! String) {
              throw const FormatException('指标字段类型错误，拒绝有损读取');
            }
            return InfoMetric.fromJson(raw);
          }(),
      ],
      refreshMinutes: _integer(json['refreshMinutes'], '刷新间隔'),
      version: _integer(json['version'], '来源版本'),
    );
    record.validate();
    return record;
  }

  void validate() {
    if (id.isEmpty || id.length > 90 || name.isEmpty ||
        name.length > 80 || _hasControl(id) || _hasControl(name) ||
        _looksLikeSecret(name) ||
        version < 1 || version > 1000000 || metrics.length > 24 ||
        !const [0, 15, 30, 60].contains(refreshMinutes) ||
        !const ['GET', 'POST'].contains(method) ||
        !const ['included', 'query_removed', 'omitted'].contains(
            endpointDisposition) ||
        connectionState != (type == InfoSourceType.legacy
            ? 'legacy_projection' : 'unbound')) {
      throw const FormatException('开放数据源属性无效');
    }
    if ((endpoint == null) != (endpointDisposition == 'omitted')) {
      throw const FormatException('地址状态与内容不一致');
    }
    if (endpoint != null) {
      final parsed = _safePortableUri(endpoint!);
      if (parsed == null || parsed.hasQuery) {
        throw const FormatException('开放来源地址不安全');
      }
    }
    final ids = <String>{};
    for (final metric in metrics) {
      metric.validate();
      if (_looksLikeSecret(metric.name)) {
        throw const FormatException('指标显示名称包含疑似凭据');
      }
      if (!ids.add(metric.id)) {
        throw const FormatException('开放数据源指标 ID 重复');
      }
      if (type == InfoSourceType.httpJson) {
        _validateRestrictedPath(metric.path);
        if (metric.otherPath.isNotEmpty) {
          _validateRestrictedPath(metric.otherPath);
        }
        if (metric.type == InfoMetricType.list) {
          _validateRestrictedPath(metric.itemTitlePath);
          _validateRestrictedPath(metric.itemUrlPath);
        }
      }
    }
  }

  /// Used only for schema/reference checks. It is NOT a ready-to-run source:
  /// the empty URL deliberately prevents activation without user re-binding.
  InfoSource asUnboundSource() => InfoSource(
        id: id, name: name, type: type, method: method,
        metrics: metrics, refreshMinutes: refreshMinutes, version: version,
      );
}

class PortableInfoConfig {
  const PortableInfoConfig({
    required this.sources,
    required this.cards,
    required this.legacyFingerprint,
  });

  static const format = 'omniflow.info-sources.v1';
  static const schemaVersion = 1;
  static const maxBytes = 150 * 1024;

  final List<PortableInfoSource> sources;
  /// Array position is the v1/v2 mixed-card ordering authority.
  final List<InfoCardLink> cards;
  /// Fingerprint of the old projection, not a proof that V1 was migrated.
  final String legacyFingerprint;

  Map<String, Object?> toJson() => <String, Object?>{
        'format': format,
        'schemaVersion': schemaVersion,
        'legacyFingerprint': legacyFingerprint,
        'sources': sources.map((source) => source.toJson()).toList(),
        'cards': cards.map((card) => card.toJson()).toList(),
      };

  static PortableInfoConfig fromRuntime(InfoHubData data) {
    data.validate();
    final result = PortableInfoConfig(
      legacyFingerprint: data.legacyFingerprint,
      sources: [
        for (final source in data.sources)
          () {
            final safe = _safePortableUri(source.url);
            final cleaned = safe == null
                ? null : safe.toString().split('?').first;
            final disposition = cleaned == null
                ? 'omitted' : safe!.hasQuery ? 'query_removed' : 'included';
            return PortableInfoSource(
              id: source.id, name: source.name, type: source.type,
              method: source.method, endpoint: cleaned,
              endpointDisposition: disposition,
              connectionState: source.type == InfoSourceType.legacy
                  ? 'legacy_projection' : 'unbound',
              metrics: source.metrics,
              refreshMinutes: source.refreshMinutes, version: source.version,
            );
          }(),
      ],
      cards: List<InfoCardLink>.of(data.cards),
    );
    result.validate();
    return result;
  }

  String encode() {
    validate();
    final text = jsonEncode(toJson());
    if (utf8.encode(text).length > maxBytes) {
      throw const FormatException('开放信息配置超过 150 KiB');
    }
    return text;
  }

  factory PortableInfoConfig.decode(String input) {
    if (utf8.encode(input).length > maxBytes) {
      throw const FormatException('开放信息配置超过 150 KiB');
    }
    final Object? decoded;
    try {
      decoded = jsonDecode(input);
    } on FormatException {
      throw const FormatException('开放信息配置不是有效 JSON');
    }
    final map = _object(decoded, '信息配置');
    _onlyKeys(map, const {
      'format', 'schemaVersion', 'legacyFingerprint', 'sources', 'cards',
    });
    if (map['format'] != format || map['schemaVersion'] != schemaVersion) {
      throw const FormatException('未知信息中心开放配置版本');
    }
    final sources = _objectList(map['sources'], '数据源');
    final cards = _objectList(map['cards'], '卡片');
    final result = PortableInfoConfig(
      legacyFingerprint: _string(map['legacyFingerprint'], '原始指纹'),
      sources: sources.map(PortableInfoSource.fromJson).toList(),
      cards: [
        for (final raw in cards)
          () {
            _onlyKeys(raw, const {
              'id', 'title', 'kind', 'sourceId', 'metricIds',
              'unit', 'legacyKind',
            });
            final metricIds = raw['metricIds'];
            if (raw['id'] is! String || raw['title'] is! String ||
                raw['kind'] is! String || raw['sourceId'] is! String ||
                raw['unit'] is! String ||
                (raw.containsKey('legacyKind') &&
                    raw['legacyKind'] is! String) ||
                metricIds is! List ||
                metricIds.any((item) => item is! String)) {
              throw const FormatException('卡片字段类型错误，拒绝有损读取');
            }
            return InfoCardLink.fromJson(raw);
          }(),
      ],
    );
    result.validate();
    return result;
  }

  void validate() {
    if (sources.length > 36 || cards.length > 24 ||
        cards.where((card) => card.kind == InfoCardView.legacy).length >
            InfoCardRepository.maxCards ||
        cards.where((card) => card.kind != InfoCardView.legacy).length > 12 ||
        !(legacyFingerprint.isEmpty ||
          RegExp(r'^[0-9a-f]{8}$').hasMatch(legacyFingerprint))) {
      throw const FormatException('开放信息配置容量或指纹无效');
    }
    final byId = <String, PortableInfoSource>{};
    for (final source in sources) {
      source.validate();
      if (byId.containsKey(source.id)) {
        throw const FormatException('开放数据源 ID 重复');
      }
      byId[source.id] = source;
    }
    final cardIds = <String>{};
    for (final card in cards) {
      final source = byId[card.sourceId];
      if (!cardIds.add(card.id) || source == null) {
        throw const FormatException('开放卡片 ID 重复或来源丢失');
      }
      if (_hasControl(card.title) || _hasControl(card.unit) ||
          _looksLikeSecret(card.title) || _looksLikeSecret(card.unit) ||
          _looksLikeSecret(card.legacyKind)) {
        throw const FormatException('开放卡片包含不安全的展示字段');
      }
      card.validate(source.asUnboundSource());
    }
  }
}

Map<String, dynamic> _object(Object? raw, String label) {
  if (raw is Map<String, dynamic>) return raw;
  throw FormatException('$label 结构错误');
}

List<Map<String, dynamic>> _objectList(Object? raw, String label) {
  if (raw is! List) throw FormatException('$label 必须为列表');
  return [for (final item in raw) _object(item, label)];
}

String _string(Object? raw, String label) {
  if (raw is String) return raw;
  throw FormatException('$label 必须为字符串');
}

int _integer(Object? raw, String label) {
  if (raw is int) return raw;
  throw FormatException('$label 必须为整数');
}

void _onlyKeys(Map<String, dynamic> data, Set<String> allowed) {
  for (final key in data.keys) {
    if (!allowed.contains(key)) {
      throw const FormatException('开放配置出现未知或敏感字段');
    }
  }
}

bool _hasControl(String value) =>
    value.codeUnits.any((unit) => unit < 32 || unit == 127);

bool _looksLikeSecret(String value) => RegExp(
  r'(Bearer\s+\S{8,}|(?:sk-|ghp_|github_pat_)[A-Za-z0-9_-]{12,}|'
  r'(?:token|api[_-]?key|authorization|cookie|secret|password)\s*[:=]\s*\S+)',
  caseSensitive: false,
).hasMatch(value);

Uri? _safePortableUri(String input) {
  if (input.isEmpty || input.length > 2048 || _hasControl(input)) return null;
  final uri = Uri.tryParse(input);
  if (uri == null || uri.scheme != 'https' || uri.host.isEmpty ||
      uri.userInfo.isNotEmpty || uri.hasFragment ||
      (uri.hasPort && uri.port != 443) ||
      uri.host.endsWith('.') || uri.host.contains('%') ||
      uri.host.toLowerCase() == 'localhost' ||
      RegExp(r'\.(local|internal|test|invalid|localhost)$',
          caseSensitive: false).hasMatch(uri.host)) {
    return null;
  }
  if (uri.pathSegments.any((segment) =>
      _looksLikeSecret(segment) ||
      RegExp(r'^[A-Za-z0-9_-]{48,}
    return null;
  }
  // Query strings may contain authentication in innocently named parameters.
  // They are ALWAYS removed from the portable representation.
  return uri;
}

void _validateRestrictedPath(String raw) {
  var path = raw.trim();
  if (path == r'$') return;
  if (path.startsWith(r'$.')) {
    path = path.substring(2);
  } else if (path.startsWith(r'$[')) {
    path = path.substring(1);
  }
  if (path.isEmpty || path.length > 200 || path.contains('..')) {
    throw const FormatException('开放信息指标路径无效');
  }
  final token = RegExp(
      r'(?:^|\.)([A-Za-z_][A-Za-z0-9_-]*|[0-9]+)|\[([0-9]+)\]');
  var end = 0;
  for (final match in token.allMatches(path)) {
    if (match.start != end) {
      throw const FormatException('不支持的开放信息 JSONPath');
    }
    end = match.end;
  }
  if (end != path.length) {
    throw const FormatException('不支持的开放信息 JSONPath');
  }
}
).hasMatch(segment)) ||
      RegExp(r'(^|[/_-])(token|api[-_]?key|credential|secret|signature|sig)([/_-]|$)',
          caseSensitive: false).hasMatch(uri.path)) {
    return null;
  }
  // Query strings may contain authentication in innocently named parameters.
  // They are ALWAYS removed from the portable representation.
  return uri;
}

void _validateRestrictedPath(String raw) {
  var path = raw.trim();
  if (path == r'$') return;
  if (path.startsWith(r'$.')) {
    path = path.substring(2);
  } else if (path.startsWith(r'$[')) {
    path = path.substring(1);
  }
  if (path.isEmpty || path.length > 200 || path.contains('..')) {
    throw const FormatException('开放信息指标路径无效');
  }
  final token = RegExp(
      r'(?:^|\.)([A-Za-z_][A-Za-z0-9_-]*|[0-9]+)|\[([0-9]+)\]');
  var end = 0;
  for (final match in token.allMatches(path)) {
    if (match.start != end) {
      throw const FormatException('不支持的开放信息 JSONPath');
    }
    end = match.end;
  }
  if (end != path.length) {
    throw const FormatException('不支持的开放信息 JSONPath');
  }
}
