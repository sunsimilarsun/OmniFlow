import '../models/route_rule.dart';

class ResolvedRoute {
  const ResolvedRoute({required this.rule, required this.url, required this.query});
  final RouteRule rule;
  final String url;
  final String query;
}

class RouteEngine {
  const RouteEngine();

  ResolvedRoute resolve(String input, RouteRule selected, List<RouteRule> rules,
      {bool honorAliases = true}) {
    var query = input.trim();
    if (query.isEmpty) throw const FormatException('请输入关键词或网址');
    var rule = selected;
    final parsed = Uri.tryParse(query);
    if (parsed != null && (parsed.scheme == 'http' || parsed.scheme == 'https')) {
      if (parsed.host.isEmpty || parsed.userInfo.isNotEmpty) {
        throw const FormatException('请输入有效的 HTTP(S) 网址');
      }
      return ResolvedRoute(rule: rule, url: query, query: query);
    }
    if (honorAliases) {
      final match = RegExp(r'^([a-zA-Z0-9_-]{1,20})\s+([\s\S]+)$').firstMatch(query);
      if (match != null) {
        final alias = match.group(1)!.toLowerCase();
        for (final candidate in rules) {
          if (candidate.enabled && candidate.alias.toLowerCase() == alias) {
            rule = candidate;
            query = match.group(2)!.trim();
            break;
          }
        }
      }
    } else {
      // 点击快捷键时优先选择该快捷键，仅剥离与当前目标匹配的前缀。
      final prefix = '${rule.alias} ';
      if (query.toLowerCase().startsWith(prefix.toLowerCase())) {
        query = query.substring(prefix.length).trim();
      }
    }
    if (query.isEmpty) throw const FormatException('搜索关键词不能为空');
    final finalUrl = rule.urlTemplate.replaceAll('{query}', Uri.encodeComponent(query));
    final uri = Uri.tryParse(finalUrl);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty || uri.userInfo.isNotEmpty) {
      throw const FormatException('生成的搜索 URL 无效');
    }
    return ResolvedRoute(rule: rule, url: finalUrl, query: query);
  }
}
