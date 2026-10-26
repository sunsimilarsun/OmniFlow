import '../services/info_cards_repository.dart' show safeHotItemUrl;
import 'info_models.dart';

/// A deliberately small JSONPath subset. No wildcards, scripts, filters,
/// recursive descent, string-key brackets, or arbitrary expressions.
Object? readMetricPath(Object? root, String raw) {
  var path = raw.trim();
  if (path == r'$' || path.isEmpty) return root;
  if (path.startsWith(r'$.')) path = path.substring(2);
  if (path.startsWith(r'$[')) path = path.substring(1);
  if (path.length > 200 || path.contains('..')) {
    throw const FormatException('指标路径无效');
  }
  final segment = RegExp(r'(?:^|\.)([A-Za-z_][A-Za-z0-9_-]*|[0-9]+)|\[([0-9]+)\]');
  var offset = 0;
  Object? current = root;
  for (final match in segment.allMatches(path)) {
    if (match.start != offset) {
      throw const FormatException('不支持该 JSONPath 表达式');
    }
    final token = match.group(1) ?? match.group(2)!;
    if (current is Map) {
      current = current[token];
    } else if (current is List) {
      final index = int.tryParse(token);
      if (index == null || index < 0 || index >= current.length) return null;
      current = current[index];
    } else {
      return null;
    }
    offset = match.end;
  }
  if (offset != path.length || offset == 0) {
    throw const FormatException('不支持该 JSONPath 表达式');
  }
  return current;
}

bool _looksLikeSecret(String value) {
  return RegExp(
    r'(Bearer\\s+\\S{8,}|(?:sk-|ghp_|github_pat_)[A-Za-z0-9_-]{12,}|eyJ[A-Za-z0-9_-]{20,}\\.eyJ)',
    caseSensitive: false,
  ).hasMatch(value);
}

double _number(Object? value) {
  final n = value is num ? value.toDouble()
      : value is String ? double.tryParse(value.trim()) : null;
  if (n == null || !n.isFinite) {
    throw const FormatException('指标数值缺失或不是有限数');
  }
  return n;
}

Object _extractMetric(InfoMetric metric, Object? response) {
  if (metric.type == InfoMetricType.list) {
    final list = readMetricPath(response, metric.path);
    if (list is! List) throw const FormatException('列表字段不是数组');
    final items = <Map<String, Object?>>[];
    for (final row in list.take(10)) {
      final title = readMetricPath(row, metric.itemTitlePath)?.toString().trim();
      if (title == null || title.isEmpty) continue;
      if (_looksLikeSecret(title)) {
        throw const FormatException('列表条目包含疑似认证令牌');
      }
      final url = safeHotItemUrl(readMetricPath(row, metric.itemUrlPath));
      final parsedUrl = url == null ? null : Uri.tryParse(url);
      final safeUrl = parsedUrl != null &&
          !parsedUrl.queryParameters.keys.any((key) =>
            RegExp(r'(token|secret|password|auth|api[_-]?key|signature|sig)',
                caseSensitive: false).hasMatch(key))
          ? url : null;
      items.add({
        'title': title.length > 150 ? title.substring(0, 150) : title,
        'url': safeUrl,
      });
    }
    return items;
  }

  final value = readMetricPath(response, metric.path);
  if (value == null) throw const FormatException('指标字段不存在');

  if (metric.type == InfoMetricType.text) {
    if (value is Map || value is List) {
      throw const FormatException('文本指标不能是对象或数组');
    }
    final text = value.toString().trim();
    if (text.isEmpty) throw const FormatException('指标文本为空');
    if (_looksLikeSecret(text)) {
      throw const FormatException('指标值疑似认证令牌，拒绝保存');
    }
    return text.length > 500 ? text.substring(0, 500) : text;
  }

  if (metric.type == InfoMetricType.datetime) {
    DateTime dt;
    if (metric.operator == 'seconds' || metric.operator == 'milliseconds') {
      final number = _number(value);
      final ms = metric.operator == 'seconds' ? number * 1000 : number;
      if (ms < 0 || ms > 8640000000000000) {
        throw const FormatException('时间戳不在允许范围内');
      }
      dt = DateTime.fromMillisecondsSinceEpoch(ms.round(), isUtc: true);
    } else {
      if (value is! String) {
        throw const FormatException('时间字段必须为 ISO8601 字符串');
      }
      final parsed = DateTime.tryParse(value);
      if (parsed == null) throw const FormatException('无法识别时间格式');
      dt = parsed.toUtc();
    }
    return dt.toIso8601String();
  }

  var amount = _number(value);
  switch (metric.operator) {
    case 'value':
      amount *= metric.factor;
    case 'invert':
      amount = 100 - amount;
    case 'ratio':
      final total = _number(readMetricPath(response, metric.otherPath));
      if (total == 0) throw const FormatException('百分比除数为零');
      amount = amount / total * 100;
    default:
      throw const FormatException('数值指标转换方式无效');
  }
  if (!amount.isFinite) throw const FormatException('指标数值溢出');
  if (metric.type == InfoMetricType.percentage &&
      (amount < 0 || amount > 100)) {
    throw const FormatException('百分比必须介于 0 到 100');
  }
  return amount;
}

/// Persist extracted, size-bounded display values only. Never persist raw
/// responses, unselected fields, request headers or credential secrets.
Map<String, Object?> extractSourceMetrics(InfoSource source, Object? data) {
  source.validate();
  final values = <String, Object?>{};
  for (final metric in source.metrics) {
    values[metric.id] = _extractMetric(metric, data);
  }
  return values;
}
