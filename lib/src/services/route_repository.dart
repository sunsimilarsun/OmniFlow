import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import '../models/route_rule.dart';

/// Narrow contract used by UI pages and tests; the production implementation
/// remains the single SharedPreferencesAsync writer.
abstract interface class RuleStore {
  Future<List<RouteRule>> load();
  Future<void> save(List<RouteRule> rules);
}

class RouteRepository implements RuleStore {
  RouteRepository({SharedPreferencesAsync? preferences})
      : _prefs = preferences ?? SharedPreferencesAsync();
  static const storageKey = 'omniflow.router.rules.v1';
  final SharedPreferencesAsync _prefs;

  @override
  Future<List<RouteRule>> load() async {
    final raw = await _prefs.getString(storageKey);
    if (raw == null) return List<RouteRule>.of(defaultRules);
    return decode(raw);
  }

  @override
  Future<void> save(List<RouteRule> rules) async {
    validateAll(rules);
    await _prefs.setString(storageKey, encode(rules));
  }

  static String encode(List<RouteRule> rules) {
    validateAll(rules);
    return const JsonEncoder.withIndent('  ').convert({
      'schemaVersion': 2,
      'rules': rules.map((r) => r.toJson()).toList(),
    });
  }

  static List<RouteRule> decode(String raw) {
    if (raw.length > 524288) throw const FormatException('导入数据超过 512KB');
    final data = jsonDecode(raw);
    if (data is! Map || ![1,2].contains(data['schemaVersion']) || data['rules'] is! List) {
      throw const FormatException('只支持 OmniFlow schemaVersion=1/2');
    }
    final rules = <RouteRule>[];
    for (final entry in data['rules'] as List) {
      if (entry is! Map<String, dynamic>) throw const FormatException('规则对象格式错误');
      rules.add(RouteRule.fromJson(entry));
    }
    validateAll(rules);
    return rules;
  }

  static void validateAll(List<RouteRule> rules) {
    if (rules.isEmpty) throw const FormatException('至少保留一条规则');
    if (rules.length > 200) throw const FormatException('最多支持 200 条搜索规则');
    final ids = <String>{};
    final aliases = <String>{};
    for (final rule in rules) {
      final error = RouteRule.validationError(rule);
      if (error != null) throw FormatException('${rule.name}：$error');
      if (!ids.add(rule.id)) throw const FormatException('规则 ID 重复');
      if (rule.alias.isNotEmpty && !aliases.add(rule.alias.toLowerCase())) {
        throw const FormatException('非空快捷前缀重复');
      }
    }
  }
}
