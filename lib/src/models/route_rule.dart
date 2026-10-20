enum OpenMode { system, specifiedApp, internalBrowser }
enum RouteActionType { url, activity }

class RouteRule {
  const RouteRule({
    required this.id,
    required this.name,
    required this.alias,
    required this.urlTemplate,
    required this.mode,
    this.actionType = RouteActionType.url,
    this.packageName,
    this.targetClass,
    this.iconKey = 'search',
    this.enabled = true,
  });

  final String id;
  final String name;
  final String alias; // Optional: bottom buttons work without an alias.
  final String urlTemplate;
  final OpenMode mode;
  final RouteActionType actionType;
  final String? packageName;
  final String? targetClass;
  final String iconKey;
  final bool enabled;

  RouteRule copyWith({String? id, String? name, String? alias,
    String? urlTemplate, OpenMode? mode, RouteActionType? actionType,
    String? packageName, bool clearPackage = false,
    String? targetClass, bool clearTargetClass = false,
    String? iconKey, bool? enabled}) => RouteRule(
      id:id ?? this.id,
      name:name ?? this.name,
      alias:alias ?? this.alias,
      urlTemplate:urlTemplate ?? this.urlTemplate,
      mode:mode ?? this.mode,
      actionType:actionType ?? this.actionType,
      packageName:clearPackage ? null : (packageName ?? this.packageName),
      targetClass:clearTargetClass ? null : (targetClass ?? this.targetClass),
      iconKey:iconKey ?? this.iconKey,
      enabled:enabled ?? this.enabled,
    );

  Map<String,Object?> toJson() => {
    'id':id,'name':name,'alias':alias,'urlTemplate':urlTemplate,
    'mode':mode.name,'actionType':actionType.name,
    'packageName':packageName,'targetClass':targetClass,
    'iconKey':iconKey,'enabled':enabled,
  };

  factory RouteRule.fromJson(Map<String,dynamic> json) {
    final mode = OpenMode.values.where((x) => x.name == json['mode']).firstOrNull;
    final type = RouteActionType.values.where((x) => x.name == (json['actionType'] ?? 'url')).firstOrNull;
    if (mode == null || type == null) throw const FormatException('无效的打开方式或动作类型');
    return RouteRule(
      id:json['id'] as String,
      name:json['name'] as String,
      alias:json['alias'] as String? ?? '',
      urlTemplate:json['urlTemplate'] as String? ?? '',
      mode:mode,
      actionType:type,
      packageName:json['packageName'] as String?,
      targetClass:json['targetClass'] as String?,
      iconKey:json['iconKey'] as String? ?? 'search',
      enabled:json['enabled'] as bool? ?? true,
    );
  }

  static final _validScheme = RegExp(r'^[a-zA-Z][a-zA-Z0-9+.-]*$');
  static final _package = RegExp(r'^[a-zA-Z_][a-zA-Z0-9_]*(\.[a-zA-Z_][a-zA-Z0-9_]*)+$');

  static String? validationError(RouteRule rule) {
    if (rule.id.trim().isEmpty) return '规则 ID 不可为空';
    if (rule.name.trim().isEmpty || rule.name.length > 60) return '名称长度应为 1—60 字';
    if (rule.alias.isNotEmpty && !RegExp(r'^[a-zA-Z0-9_-]{1,20}$').hasMatch(rule.alias)) {
      return '前缀只能包含英文字母、数字、_、-（可留空）';
    }
    if (rule.packageName != null && !_package.hasMatch(rule.packageName!)) {
      return 'Android 包名格式无效';
    }
    if (rule.targetClass != null && rule.targetClass!.isNotEmpty &&
        (rule.mode != OpenMode.specifiedApp || rule.packageName == null ||
         rule.targetClass!.contains(' ') || rule.targetClass!.contains('/') ||
         !RegExp(r'^[a-zA-Z_.$][a-zA-Z0-9_.$]*$').hasMatch(rule.targetClass!))) {
      return 'Activity 必须与指定 App 一起使用，且类名格式正确';
    }
    if (rule.actionType == RouteActionType.activity) {
      if (rule.mode != OpenMode.specifiedApp || rule.packageName == null ||
          rule.targetClass == null || rule.targetClass!.isEmpty) {
        return '启动 Activity 需要指定 App 包名及 Activity 类名';
      }
      if (rule.urlTemplate.trim().isNotEmpty) return 'Activity 动作不可填写搜索 URL';
      return null;
    }
    final demo = rule.urlTemplate.replaceAll('{query}', 'test');
    final uri = Uri.tryParse(demo);
    if (uri == null || uri.scheme.isEmpty || !_validScheme.hasMatch(uri.scheme) ||
        uri.userInfo.isNotEmpty || uri.toString().contains(RegExp(r'[\u0000-\u001f]'))) {
      return '请输入有效的 URL / Scheme';
    }
    if (['file','javascript','data','content','intent','shell'].contains(uri.scheme.toLowerCase())) {
      return '不支持此 Scheme；Intent URI / Shell 尚未开放';
    }
    if ((uri.scheme == 'http' || uri.scheme == 'https') && uri.host.isEmpty) {
      return 'HTTP(S) URL 必须包含域名';
    }
    if (rule.mode == OpenMode.internalBrowser &&
        (uri.scheme != 'http' && uri.scheme != 'https')) {
      return '内置浏览器目前仅支持 HTTP(S) URL';
    }
    if (rule.mode == OpenMode.specifiedApp &&
        (rule.packageName == null || rule.packageName!.isEmpty)) {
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
