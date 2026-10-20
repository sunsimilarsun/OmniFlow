enum OpenMode { system, specifiedApp, internalBrowser }

class RouteRule {
  const RouteRule({
    required this.id,
    required this.name,
    required this.alias,
    required this.urlTemplate,
    required this.mode,
    this.packageName,
    this.iconKey = 'search',
    this.enabled = true,
  });
  final String id;
  final String name;
  final String alias;
  final String urlTemplate;
  final OpenMode mode;
  final String? packageName;
  final String iconKey;
  final bool enabled;

  RouteRule copyWith({String? id, String? name, String? alias,
    String? urlTemplate, OpenMode? mode, String? packageName,
    bool clearPackage = false, String? iconKey, bool? enabled}) {
    return RouteRule(
      id: id ?? this.id,
      name: name ?? this.name,
      alias: alias ?? this.alias,
      urlTemplate: urlTemplate ?? this.urlTemplate,
      mode: mode ?? this.mode,
      packageName: clearPackage ? null : (packageName ?? this.packageName),
      iconKey: iconKey ?? this.iconKey,
      enabled: enabled ?? this.enabled,
    );
  }

  Map<String, Object?> toJson() => {
    'id': id, 'name': name, 'alias': alias, 'urlTemplate': urlTemplate,
    'mode': mode.name, 'packageName': packageName, 'iconKey': iconKey,
    'enabled': enabled,
  };

  factory RouteRule.fromJson(Map<String, dynamic> json) {
    final modeName = json['mode'];
    final mode = OpenMode.values.where((m) => m.name == modeName).firstOrNull;
    if (mode == null) throw const FormatException('无效的打开方式');
    return RouteRule(
      id: json['id'] as String,
      name: json['name'] as String,
      alias: json['alias'] as String,
      urlTemplate: json['urlTemplate'] as String,
      mode: mode,
      packageName: json['packageName'] as String?,
      iconKey: json['iconKey'] as String? ?? 'search',
      enabled: json['enabled'] as bool? ?? true,
    );
  }

  static String? validationError(RouteRule rule) {
    if (rule.id.trim().isEmpty) return '规则 ID 不可为空';
    if (rule.name.trim().isEmpty || rule.name.length > 40) return '名称长度应为 1—40 字';
    if (!RegExp(r'^[a-zA-Z0-9_-]{1,20}$').hasMatch(rule.alias)) {
      return '快捷前缀只能包含英文字母、数字、_、-（1—20 字符）';
    }
    if (!rule.urlTemplate.contains('{query}')) return 'URL 模板必须包含 {query}';
    final demo = rule.urlTemplate.replaceAll('{query}', 'test');
    final uri = Uri.tryParse(demo);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https') ||
        uri.host.isEmpty || uri.userInfo.isNotEmpty) {
      return 'URL 必须是有效的 http:// 或 https:// 地址';
    }
    if (rule.mode == OpenMode.specifiedApp &&
        (rule.packageName == null || rule.packageName!.trim().isEmpty)) {
      return '指定 App 模式必须选择应用';
    }
    return null;
  }
}

const defaultRules = <RouteRule>[
  RouteRule(id:'google',name:'Google',alias:'g',urlTemplate:'https://www.google.com/search?q={query}',mode:OpenMode.system,iconKey:'globe'),
  RouteRule(id:'bing',name:'Bing',alias:'bing',urlTemplate:'https://www.bing.com/search?q={query}',mode:OpenMode.system,iconKey:'search'),
  RouteRule(id:'bilibili',name:'B站',alias:'b',urlTemplate:'https://search.bilibili.com/all?keyword={query}',mode:OpenMode.system,iconKey:'play'),
  RouteRule(id:'zhihu',name:'知乎',alias:'zh',urlTemplate:'https://www.zhihu.com/search?type=content&q={query}',mode:OpenMode.system,iconKey:'article'),
];
