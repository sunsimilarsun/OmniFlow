import 'dart:convert';
import 'package:shared_preferences/shared_preferences.dart';
import '../models/route_rule.dart';

class RouteRepository {
  RouteRepository({SharedPreferencesAsync? preferences})
      : _prefs = preferences ?? SharedPreferencesAsync();
  static const storageKey = 'omniflow.router.rules.v1';
  final SharedPreferencesAsync _prefs;

  Future<List<RouteRule>> load() async {
    final raw = await _prefs.getString(storageKey);
    if (raw == null) return List<RouteRule>.of(defaultRules);
    return decode(raw);
  }

  Future<void> save(List<RouteRule> rules) async {
    validateAll(rules);
    await _prefs.setString(storageKey, encode(rules));
  }

  static String encode(List<RouteRule> rules) {
    validateAll(rules);
    return const JsonEncoder.withIndent('  ').convert({
      'schemaVersion': 1,
      'rules': rules.map((r) => r.toJson()).toList(),
    });
  }

  static List<RouteRule> decode(String raw) {
    if (raw.length > 262144) throw const FormatException('导入数据超过 256KB');
    final data = jsonDecode(raw);
    if (data is! Map || data['schemaVersion'] != 1 || data['rules'] is! List) {
      throw const FormatException('不是受支持的路由配置（schemaVersion=1）');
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
    if (rules.length > 100) throw const FormatException('最多支持 100 条规则');
    final ids = <String>{};
    final aliases = <String>{};
    for (final rule in rules) {
      final error = RouteRule.validationError(rule);
      if (error != null) throw FormatException('${rule.name}：$error');
      if (!ids.add(rule.id)) throw const FormatException('规则 ID 重复');
      if (!aliases.add(rule.alias.toLowerCase())) throw const FormatException('快捷前缀重复');
    }
  }
}
