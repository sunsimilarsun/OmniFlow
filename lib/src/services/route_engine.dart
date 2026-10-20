import '../models/route_rule.dart';

class ResolvedRoute {
  const ResolvedRoute({required this.rule, required this.url, required this.query});
  final RouteRule rule;
  final String url;
  final String query;
}

class RouteEngine {
  const RouteEngine();

  /// Detects a typed alias without launching. UI and execution use the same
  /// match rules, so "g math" immediately previews the Google source icon.
  RouteRule? aliasForInput(String input, Iterable<RouteRule> rules) {
    final match = RegExp(r'^([a-zA-Z0-9_-]{1,20})\s+([\s\S]+)$').firstMatch(input.trim());
    if (match == null) return null;
    final alias = match.group(1)!.toLowerCase();
    for (final rule in rules) {
      if (rule.enabled && rule.alias.isNotEmpty &&
          rule.alias.toLowerCase() == alias) return rule;
    }
    return null;
  }
  ResolvedRoute resolve(String input, RouteRule selected, List<RouteRule> rules,
      {bool honorAliases = true}) {
    var query = input.trim();
    var rule = selected;
    if (honorAliases && query.isNotEmpty) {
      final match = RegExp(r'^([a-zA-Z0-9_-]{1,20})\s+([\s\S]+)$').firstMatch(query);
      if (match != null) {
        final alias = match.group(1)!.toLowerCase();
        for (final candidate in rules) {
          if (candidate.enabled && candidate.alias.isNotEmpty &&
              candidate.alias.toLowerCase() == alias) {
            rule = candidate;
            query = match.group(2)!.trim();
            break;
          }
        }
      }
    } else if (rule.alias.isNotEmpty) {
      final prefix = '${rule.alias} ';
      if (query.toLowerCase().startsWith(prefix.toLowerCase())) {
        query = query.substring(prefix.length).trim();
      }
    }
    // Explicit activities are not search APIs: no query is passed to the destination.
    if (rule.actionType == RouteActionType.activity) {
      return ResolvedRoute(rule:rule,url:'',query:query);
    }
    final direct = Uri.tryParse(query);
    if (query.isNotEmpty && direct != null &&
        (direct.scheme == 'http' || direct.scheme == 'https') && direct.host.isNotEmpty) {
      return ResolvedRoute(rule:rule,url:query,query:query);
    }
    if (query.isEmpty && rule.urlTemplate.contains('{query}')) {
      throw const FormatException('搜索关键词不能为空');
    }
    final url = rule.urlTemplate.replaceAll('{query}', Uri.encodeComponent(query));
    final check = RouteRule.validationError(rule.copyWith(urlTemplate:url));
    if (check != null) throw FormatException('生成的 URL 无效：$check');
    return ResolvedRoute(rule:rule,url:url,query:query);
  }
}
)
        .firstMatch(input.trim());
    if (match == null) return null;
    final alias = match.group(1)!.toLowerCase();
    for (final rule in rules) {
      if (rule.enabled && rule.alias.isNotEmpty &&
          rule.alias.toLowerCase() == alias) return rule;
    }
    return null;
  }

  ResolvedRoute resolve(String input, RouteRule selected, List<RouteRule> rules,
      {bool honorAliases = true}) {
    var query = input.trim();
    var rule = selected;
    if (honorAliases && query.isNotEmpty) {
      final match = RegExp(r'^([a-zA-Z0-9_-]{1,20})\s+([\s\S]+)$').firstMatch(query);
      if (match != null) {
        final alias = match.group(1)!.toLowerCase();
        for (final candidate in rules) {
          if (candidate.enabled && candidate.alias.isNotEmpty &&
              candidate.alias.toLowerCase() == alias) {
            rule = candidate;
            query = match.group(2)!.trim();
            break;
          }
        }
      }
    } else if (rule.alias.isNotEmpty) {
      final prefix = '${rule.alias} ';
      if (query.toLowerCase().startsWith(prefix.toLowerCase())) {
        query = query.substring(prefix.length).trim();
      }
    }
    // Explicit activities are not search APIs: no query is passed to the destination.
    if (rule.actionType == RouteActionType.activity) {
      return ResolvedRoute(rule:rule,url:'',query:query);
    }
    final direct = Uri.tryParse(query);
    if (query.isNotEmpty && direct != null &&
        (direct.scheme == 'http' || direct.scheme == 'https') && direct.host.isNotEmpty) {
      return ResolvedRoute(rule:rule,url:query,query:query);
    }
    if (query.isEmpty && rule.urlTemplate.contains('{query}')) {
      throw const FormatException('搜索关键词不能为空');
    }
    final url = rule.urlTemplate.replaceAll('{query}', Uri.encodeComponent(query));
    final check = RouteRule.validationError(rule.copyWith(urlTemplate:url));
    if (check != null) throw FormatException('生成的 URL 无效：$check');
    return ResolvedRoute(rule:rule,url:url,query:query);
  }
}
