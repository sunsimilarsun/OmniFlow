import 'dart:convert';

/// V2 separates transport configuration, individual extracted values and cards.
/// A source can feed multiple cards without issuing multiple HTTP requests.
enum InfoSourceType { httpJson, legacy }
enum InfoMetricType { number, percentage, text, datetime, list }
enum InfoCardView { number, progress, text, list, legacy }

int safeRefreshMinutes(Object? value) =>
    value is int && const [0, 15, 30, 60].contains(value) ? value : 30;

class InfoMetric {
  const InfoMetric({
    required this.id,
    required this.name,
    required this.type,
    this.path = r'$.data',
    this.operator = 'value',
    this.otherPath = '',
    this.factor = 1,
    this.itemTitlePath = 'title',
    this.itemUrlPath = 'url',
  });

  final String id;
  final String name;
  final InfoMetricType type;
  /// Restricted JSONPath or legacy dotted path, never executable JSONPath.
  final String path;
  /// value | invert | ratio | seconds | milliseconds.
  final String operator;
  final String otherPath;
  final double factor;
  final String itemTitlePath;
  final String itemUrlPath;

  Map<String, Object?> toJson() => {
    'id': id, 'name': name, 'type': type.name, 'path': path,
    'operator': operator, 'otherPath': otherPath, 'factor': factor,
    'itemTitlePath': itemTitlePath, 'itemUrlPath': itemUrlPath,
  };

  factory InfoMetric.fromJson(Map<String, dynamic> value) => InfoMetric(
    id: value['id']?.toString() ?? '',
    name: value['name']?.toString() ?? '',
    type: InfoMetricType.values.firstWhere(
      (v) => v.name == value['type'],
      orElse: () => throw const FormatException('未知指标类型'),
    ),
    path: value['path']?.toString() ?? '',
    operator: value['operator']?.toString() ?? 'value',
    otherPath: value['otherPath']?.toString() ?? '',
    factor: (value['factor'] is num)
        ? (value['factor'] as num).toDouble() : 1,
    itemTitlePath: value['itemTitlePath']?.toString() ?? 'title',
    itemUrlPath: value['itemUrlPath']?.toString() ?? 'url',
  );

  void validate() {
    // Never copy obvious auth fields into a snapshot or connection preview.
    // Credentials may only enter through CredentialStore.
    final secretField = RegExp(
      r'(access[_-]?token|refresh[_-]?token|id[_-]?token|'
      r'secret|password|authorization|cookie|api[_-]?key|credential)',
      caseSensitive: false,
    );
    final bareToken = RegExp(
      r'(^|[^a-z0-9])token($|[^a-z0-9])', caseSensitive: false,
    );
    if ([id, path, otherPath, itemTitlePath, itemUrlPath].any(
        (value) => secretField.hasMatch(value) ||
            bareToken.hasMatch(value))) {
      throw const FormatException('认证字段不得作为展示指标');
    }
    if (id.isEmpty || id.length > 90 || name.isEmpty || name.length > 80 ||
        path.length > 200 || otherPath.length > 200 ||
        itemTitlePath.length > 80 || itemUrlPath.length > 80 ||
        !factor.isFinite || factor == 0 ||
        !const ['value', 'invert', 'ratio', 'seconds', 'milliseconds']
            .contains(operator) ||
        (operator == 'ratio' && otherPath.isEmpty)) {
      throw const FormatException('指标配置无效');
    }
  }
}

class InfoSource {
  const InfoSource({
    required this.id,
    required this.name,
    required this.type,
    this.url = '',
    this.method = 'GET',
    this.headers = const {},
    this.jsonBody = '',
    this.authRef = '',
    this.metrics = const [],
    this.refreshMinutes = 30,
    this.version = 1,
  });

  final String id;
  final String name;
  final InfoSourceType type;
  final String url;
  final String method;
  final Map<String, String> headers;
  final String jsonBody;
  final String authRef;
  final List<InfoMetric> metrics;
  final int refreshMinutes;
  final int version;

  Map<String, Object?> toJson() => {
    'id': id, 'name': name, 'type': type.name,
    'url': url, 'method': method, 'headers': headers,
    'jsonBody': jsonBody, 'authRef': authRef,
    'metrics': metrics.map((metric) => metric.toJson()).toList(),
    'refreshMinutes': refreshMinutes, 'version': version,
  };

  factory InfoSource.fromJson(Map<String, dynamic> value) {
    final rawHeaders = value['headers'];
    return InfoSource(
      id: value['id']?.toString() ?? '',
      name: value['name']?.toString() ?? '',
      type: InfoSourceType.values.firstWhere(
        (v) => v.name == value['type'],
        orElse: () => throw const FormatException('未知数据源类型'),
      ),
      url: value['url']?.toString() ?? '',
      method: value['method']?.toString() ?? 'GET',
      headers: rawHeaders is Map
          ? rawHeaders.map((key, val) =>
              MapEntry(key.toString(), val.toString())) : const {},
      jsonBody: value['jsonBody']?.toString() ?? '',
      authRef: value['authRef']?.toString() ?? '',
      metrics: [
        for (final metric in (value['metrics'] is List
            ? value['metrics'] as List : const []))
          if (metric is Map<String, dynamic>) InfoMetric.fromJson(metric),
      ],
      refreshMinutes: safeRefreshMinutes(value['refreshMinutes']),
      version: value['version'] is int ? value['version'] as int : 1,
    );
  }

  /// Legacy sources are projections of still-supported v1 cards and never
  /// drive the new HTTP executor. Their original parser/cache remain in use.
  void validate() {
    if (id.isEmpty || id.length > 90 || name.isEmpty || name.length > 80 ||
        version < 1 || version > 1000000 || metrics.length > 24 ||
        authRef.length > 90 ||
        !const [0, 15, 30, 60].contains(refreshMinutes)) {
      throw const FormatException('数据源基本配置无效');
    }
    if (authRef.isNotEmpty &&
        !RegExp(r'^cred_[A-Za-z0-9_-]{32}$').hasMatch(authRef)) {
      throw const FormatException('凭据引用格式无效');
    }
    if (type == InfoSourceType.httpJson) {
      validatePublicApiUrl(url);
      if (!const ['GET', 'POST'].contains(method) ||
          jsonBody.length > 16384 || headers.length > 8 ||
          (method == 'GET' && jsonBody.trim().isNotEmpty)) {
        throw const FormatException('请求方式或请求内容无效');
      }
      if (jsonBody.trim().isNotEmpty) {
        Object? decoded;
        try { decoded = jsonDecode(jsonBody); } catch (_) {
          throw const FormatException('请求体不是有效 JSON');
        }
        if (decoded is! Map && decoded is! List) {
          throw const FormatException('JSON 请求体必须为对象或数组');
        }
        if (_hasSecretField(decoded, 0)) {
          throw const FormatException('认证密钥须使用安全凭据，不能写入 JSON Body');
        }
      }
      for (final entry in headers.entries) {
        if (!validPublicHeader(entry.key) ||
            entry.value.length > 256 ||
            entry.value.codeUnits.any((c) => c < 32 || c == 127)) {
          throw const FormatException('HTTP Header 不在允许范围内');
        }
      }
    }
    final ids = <String>{};
    for (final metric in metrics) {
      metric.validate();
      if (!ids.add(metric.id)) throw const FormatException('指标 ID 重复');
    }
  }

  InfoSource copyWith({
    String? name, String? url, String? method, Map<String, String>? headers,
    String? jsonBody, String? authRef, List<InfoMetric>? metrics,
    int? refreshMinutes, int? version,
  }) => InfoSource(
    id: id, name: name ?? this.name, type: type,
    url: url ?? this.url, method: method ?? this.method,
    headers: headers ?? this.headers, jsonBody: jsonBody ?? this.jsonBody,
    authRef: authRef ?? this.authRef, metrics: metrics ?? this.metrics,
    refreshMinutes: refreshMinutes ?? this.refreshMinutes,
    version: version ?? this.version,
  );
}

bool _hasSecretField(Object? value, int depth) {
  if (depth > 12) return true;
  if (value is Map) {
    for (final entry in value.entries) {
      if (RegExp(r'(secret|password|token|api[_-]?key|authorization|credential|cookie)',
          caseSensitive: false).hasMatch(entry.key.toString())) return true;
      if (_hasSecretField(entry.value, depth + 1)) return true;
    }
  } else if (value is List) {
    if (value.length > 500) return true;
    for (final item in value) {
      if (_hasSecretField(item, depth + 1)) return true;
    }
  }
  return false;
}

/// Only non-secret, explicitly vetted ordinary headers. Authentication always
/// comes from CredentialStore and is never mixed into config/export JSON.
bool validPublicHeader(String key) => const <String>{
  'accept', 'content-type', 'accept-language', 'x-client-id',
  'x-request-id', 'x-api-version', 'x-app-version',
}.contains(key.toLowerCase());

Uri validatePublicApiUrl(String input) {
  if (input.isEmpty || input.length > 2048 ||
      input.codeUnits.any((c) => c < 33 || c == 127)) {
    throw const FormatException('无效的 HTTPS 地址');
  }
  final uri = Uri.tryParse(input);
  if (uri == null || uri.scheme != 'https' ||
      uri.host.isEmpty || uri.userInfo.isNotEmpty || uri.fragment.isNotEmpty ||
      (uri.hasPort && uri.port != 443) ||
      uri.host.endsWith('.') ||
      uri.host.toLowerCase() == 'localhost' ||
      uri.host.toLowerCase().endsWith('.localhost') ||
      uri.host.toLowerCase().endsWith('.local') ||
      uri.host.toLowerCase().endsWith('.internal') ||
      uri.host.toLowerCase().endsWith('.test') ||
      uri.host.toLowerCase().endsWith('.invalid') ||
      uri.host.contains('%')) {
    throw const FormatException('仅支持公共 HTTPS 443 域名或地址');
  }
  for (final key in uri.queryParametersAll.keys) {
    if (RegExp(r'(secret|password|token|api[_-]?key|auth|credential|cookie|signature|sig)',
        caseSensitive: false).hasMatch(key)) {
      throw const FormatException('URL 不允许携带认证密钥参数');
    }
  }
  return uri;
}

class InfoCardLink {
  const InfoCardLink({
    required this.id, required this.title, required this.kind,
    required this.sourceId, this.metricIds = const [],
    this.unit = '', this.legacyKind = '',
  });
  final String id;
  final String title;
  final InfoCardView kind;
  final String sourceId;
  final List<String> metricIds;
  final String unit;
  final String legacyKind;

  Map<String, Object?> toJson() => {
    'id': id, 'title': title, 'kind': kind.name, 'sourceId': sourceId,
    'metricIds': metricIds, 'unit': unit,
    if (legacyKind.isNotEmpty) 'legacyKind': legacyKind,
  };
  factory InfoCardLink.fromJson(Map<String, dynamic> value) => InfoCardLink(
    id: value['id']?.toString() ?? '',
    title: value['title']?.toString() ?? '',
    kind: InfoCardView.values.firstWhere(
      (v) => v.name == value['kind'],
      orElse: () => throw const FormatException('未知卡片类型'),
    ),
    sourceId: value['sourceId']?.toString() ?? '',
    metricIds: [
      for (final id in (value['metricIds'] is List
          ? value['metricIds'] as List : const []))
        id.toString(),
    ],
    unit: value['unit']?.toString() ?? '',
    legacyKind: value['legacyKind']?.toString() ?? '',
  );

  void validate(InfoSource source) {
    if (id.isEmpty || id.length > 90 || title.isEmpty || title.length > 80 ||
        sourceId != source.id || unit.length > 30 ||
        metricIds.isEmpty && kind != InfoCardView.legacy ||
        metricIds.length > 2 || 
        metricIds.any((id) => !source.metrics.any((m) => m.id == id)) ||
        kind != InfoCardView.legacy && source.type != InfoSourceType.httpJson) {
      throw const FormatException('卡片与指标引用不一致');
    }
    if (kind != InfoCardView.legacy) {
      final selected = [
        for (final id in metricIds)
          source.metrics.firstWhere((m) => m.id == id),
      ];
      switch (kind) {
        case InfoCardView.number:
          if (selected.length != 1 ||
              (selected.first.type != InfoMetricType.number &&
               selected.first.type != InfoMetricType.percentage)) {
            throw const FormatException('数值卡指标类型不匹配');
          }
        case InfoCardView.progress:
          final percent = selected.length == 1 &&
              selected.first.type == InfoMetricType.percentage;
          final pair = selected.length == 2 &&
              selected.every((m) => m.type == InfoMetricType.number) &&
              selected[0].id != selected[1].id;
          if (!percent && !pair) {
            throw const FormatException('进度卡需要百分比或剩余与总量');
          }
        case InfoCardView.text:
          if (selected.length != 1 ||
              (selected.first.type != InfoMetricType.text &&
               selected.first.type != InfoMetricType.datetime)) {
            throw const FormatException('文本卡指标类型不匹配');
          }
        case InfoCardView.list:
          if (selected.length != 1 ||
              selected.first.type != InfoMetricType.list) {
            throw const FormatException('列表卡指标类型不匹配');
          }
        case InfoCardView.legacy:
          break;
      }
    }
  }
}

class InfoSourceSnapshot {
  const InfoSourceSnapshot({
    required this.sourceId,
    required this.fetchedAt,
    required this.values,
    this.status = 'ready',
    this.errorCode,
    this.sourceVersion = 1,
    this.nextRetryAt,
  });
  final String sourceId;
  final DateTime fetchedAt;
  final int sourceVersion;
  final DateTime? nextRetryAt;
  final Map<String, Object?> values;
  /// ready on success; stale on failure, with last successful values retained.
  final String status;
  final String? errorCode;

  Map<String, Object?> toJson() => {
    'sourceId': sourceId,
    'sourceVersion': sourceVersion,
    'fetchedAt': fetchedAt.millisecondsSinceEpoch,
    if (nextRetryAt != null)
      'nextRetryAt': nextRetryAt!.millisecondsSinceEpoch,
    'values': values,
    'status': status,
    'errorCode': errorCode,
  };
  factory InfoSourceSnapshot.fromJson(Map<String, dynamic> value) {
    final raw = value['values'];
    return InfoSourceSnapshot(
      sourceId: value['sourceId']?.toString() ?? '',
      sourceVersion: value['sourceVersion'] is int
          ? value['sourceVersion'] as int : 1,
      nextRetryAt: value['nextRetryAt'] is num
          ? DateTime.fromMillisecondsSinceEpoch(
              (value['nextRetryAt'] as num).toInt()) : null,
      fetchedAt: DateTime.fromMillisecondsSinceEpoch(
        (value['fetchedAt'] as num?)?.toInt() ?? 0,
      ),
      values: raw is Map<String, dynamic> ? Map.of(raw) : const {},
      status: value['status'] == 'ready' ? 'ready' : 'stale',
      errorCode: value['errorCode']?.toString(),
    );
  }
  InfoSourceSnapshot stale(String code, {DateTime? retryAt}) =>
      InfoSourceSnapshot(
        sourceId: sourceId, fetchedAt: fetchedAt, values: values,
        sourceVersion: sourceVersion,
        status: 'stale', errorCode: code, nextRetryAt: retryAt,
      );

  /// A new account, field mapping or source definition starts a new data
  /// generation. Do not display old values (or last-success time) under it.
  /// This does not delete the independently retained v1 recovery data.
  InfoSourceSnapshot invalidateForVersion(int version) => InfoSourceSnapshot(
        sourceId: sourceId,
        sourceVersion: version,
        fetchedAt: DateTime.fromMillisecondsSinceEpoch(0),
        values: const <String, Object?>{},
        status: 'stale',
        errorCode: 'configChanged',
      );
}
