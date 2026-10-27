import 'dart:convert';
import 'dart:math';
import '../models/route_rule.dart';
import '../services/android_router.dart';

typedef ActionClock = DateTime Function();
class ActionInputException implements Exception {
  const ActionInputException(this.message, {this.field});
  final String message;
  final String? field;
  @override String toString() => message;
}
class ActionIds {
  static const openApp = 'open_app', search = 'search', alarm = 'alarm',
      calendar = 'calendar_draft', copy = 'copy_text', save = 'save_content';
  static const all = {openApp, search, alarm, calendar, copy, save};
}
class ActionDraft {
  ActionDraft(this.actionId, Map<String, Object?> values)
      : arguments = Map.unmodifiable(values);
  final String actionId;
  final Map<String, Object?> arguments;
}
class ActionPlan {
  ActionPlan({required this.planId, required this.revision,
    required this.actionId, required Map<String, Object?> arguments,
    required this.preview}) : arguments = Map.unmodifiable(arguments);
  final String planId, actionId, preview;
  final int revision;
  final Map<String, Object?> arguments;
  String get signature => jsonEncode({
    'planId': planId, 'revision': revision, 'actionId': actionId,
    'arguments': Map.fromEntries(arguments.entries.toList()
        ..sort((a, b) => a.key.compareTo(b.key))),
  });
  static String newId() {
    final random = Random.secure();
    return 'a-' + base64Url.encode(List<int>.generate(
      18, (_) => random.nextInt(256))).replaceAll('=', '');
  }
}
class ActionApproval {
  const ActionApproval(this.planId, this.revision, this.signature);
  final String planId, signature;
  final int revision;
  factory ActionApproval.forPlan(ActionPlan p) =>
      ActionApproval(p.planId, p.revision, p.signature);
  bool matches(ActionPlan p) =>
      p.planId == planId && p.revision == revision && p.signature == signature;
}

/// Deliberately finite grammar. Time always uses the device-local clock.
class DeterministicActionParser {
  const DeterministicActionParser();
  static final _time = RegExp(
    r'(凌晨|早上|上午|中午|下午|晚上)?([0-2]?\d|[一二三四五六七八九十]{1,3})点(半|[0-9]{1,2}分?|[一二三四五六七八九十]{1,3}分?)?');
  ActionDraft parse(String raw, {ActionClock? clock}) {
    final value = raw.trim();
    if (value.isEmpty || value.length > 12000) {
      throw const ActionInputException('请输入不超过 12000 字的明确指令');
    }
    if (value.startsWith('打开')) {
      return ActionDraft(ActionIds.openApp,
          {'appName': value.substring(2).trim()});
    }
    final search = RegExp(r'^用(.+?)搜索(.+)$').firstMatch(value);
    if (search != null) {
      return ActionDraft(ActionIds.search, {
        'sourceName': search.group(1)!.trim(), 'query': search.group(2)!.trim(),
      });
    }
    if (value.startsWith('设置') && value.endsWith('闹钟')) {
      if (RegExp(r'今天|明天|后天|\d{4}[-/年]\d').hasMatch(value)) {
        throw const ActionInputException('闹钟 Intent 不支持指定日期，请使用日历草稿');
      }
      final time = parseTime(value);
      return ActionDraft(ActionIds.alarm,
          {'hour': time.$1, 'minute': time.$2});
    }
    if (value.startsWith('新建') && value.endsWith('日程')) {
      final dateMatch = RegExp(r'今天|明天|后天|\d{4}-\d{1,2}-\d{1,2}')
          .firstMatch(value);
      if (dateMatch == null) {
        throw const ActionInputException('请输入日程日期（今天、明天、后天或 YYYY-MM-DD）',
            field: 'date');
      }
      final time = parseTime(value);
      final timeMatch = _time.firstMatch(value)!;
      var title = value.substring(2, value.length - 2)
          .replaceFirst(dateMatch.group(0)!, '')
          .replaceFirst(timeMatch.group(0)!, '').trim();
      title = title.replaceFirst(RegExp(r'^的'), '')
          .replaceFirst(RegExp(r'的$'), '').trim();
      if (title.isEmpty) {
        throw const ActionInputException('日程标题不能为空', field: 'title');
      }
      final now = (clock ?? DateTime.now)().toLocal();
      final date = switch (dateMatch.group(0)!) {
        '今天' => DateTime(now.year, now.month, now.day),
        '明天' => DateTime(now.year, now.month, now.day + 1),
        '后天' => DateTime(now.year, now.month, now.day + 2),
        final String text => _date(text),
      };
      return ActionDraft(ActionIds.calendar, {
        'title': title, 'date': _dateText(date), 'hour': time.$1,
        'minute': time.$2, 'durationMinutes': 60,
      });
    }
    final save = RegExp(r'^把(.+?)保存(?:为笔记|到内容库)$', dotAll: true)
        .firstMatch(value);
    if (save != null) {
      final text = save.group(1)!.trim();
      return ActionDraft(ActionIds.save,
          {'text': text == '这段文字' || text == '选中文字' ? '' : text});
    }
    final copy = RegExp(r'^复制(.+)$', dotAll: true).firstMatch(value);
    if (copy != null) {
      final text = copy.group(1)!.trim();
      return ActionDraft(ActionIds.copy,
          {'text': text == '这段文字' || text == '选中文字' ? '' : text});
    }
    throw const ActionInputException(
      '支持：打开应用、用来源搜索、设置时分闹钟、新建日程、复制文字和保存笔记');
  }
  static (int, int) parseTime(String value) {
    final match = _time.firstMatch(value);
    if (match == null) {
      throw const ActionInputException('请输入明确时间，例如下午三点半', field: 'hour');
    }
    final tail = value.substring(match.end);
    if (RegExp(r'^[0-9]+').hasMatch(tail)) {
      throw const ActionInputException('分钟必须在 0—59 之间', field: 'minute');
    }
    var hour = _cnNumber(match.group(2)!);
    final prefix = match.group(1);
    if (prefix != null) {
      if (hour < 1 || hour > 12) {
        throw const ActionInputException('带上午/下午前缀须使用 1—12 点');
      }
      if ((prefix == '下午' || prefix == '晚上') && hour < 12) hour += 12;
      if ((prefix == '凌晨' || prefix == '早上' || prefix == '上午') && hour == 12) hour = 0;
      if (prefix == '中午' && hour < 11) hour += 12;
    }
    final suffix = match.group(3);
    final minute = suffix == '半' ? 30 : suffix == null
        ? 0 : _cnNumber(suffix.replaceAll('分', ''));
    if (hour > 23 || minute > 59) {
      throw const ActionInputException('时间必须在 00:00—23:59 范围内');
    }
    return (hour, minute);
  }
  static int _cnNumber(String raw) {
    if (RegExp(r'^\d+
    final parts = text.split('-').map(int.parse).toList();
    final d = DateTime(parts[0], parts[1], parts[2]);
    if (d.year != parts[0] || d.month != parts[1] || d.day != parts[2]) {
      throw const ActionInputException('日期不存在', field: 'date');
    }
    return d;
  }
  static String _dateText(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
}

class ActionRegistry {
  static const allowedDraftFields = <String, Set<String>>{
    ActionIds.openApp: {'appName'}, ActionIds.search: {'sourceName', 'query'},
    ActionIds.alarm: {'hour', 'minute'},
    ActionIds.calendar: {'title', 'date', 'hour', 'minute', 'durationMinutes'},
    ActionIds.copy: {'text'}, ActionIds.save: {'text'},
  };
  static ActionDraft fromModelJson(String value) {
    if (value.length > 16000) {
      throw const ActionInputException('模型输出超过限制');
    }
    Object? decoded;
    try { decoded = jsonDecode(value.trim()); }
    on FormatException { throw const ActionInputException('模型没有返回有效 JSON'); }
    if (decoded is! Map<String, dynamic> ||
        decoded.keys.toSet().difference({'actionId', 'arguments'}).isNotEmpty ||
        decoded['actionId'] is! String ||
        decoded['arguments'] is! Map<String, dynamic>) {
      throw const ActionInputException('模型草稿格式不支持');
    }
    final id = decoded['actionId'] as String;
    final allowed = allowedDraftFields[id];
    if (allowed == null) throw const ActionInputException('模型请求了未授权动作');
    final args = Map<String, dynamic>.from(decoded['arguments'] as Map);
    if (args.keys.toSet().difference(allowed).isNotEmpty ||
        args.values.any((v) => v is! String && v is! int)) {
      throw const ActionInputException('模型参数类型或字段不合法');
    }
    return ActionDraft(id, Map<String, Object?>.from(args));
  }

  ActionPlan prepare(ActionDraft draft, {
    required List<AndroidAppInfo> apps, required List<RouteRule> rules,
    ActionClock? clock, String? planId, int revision = 1,
  }) {
    final fields = allowedDraftFields[draft.actionId];
    if (fields == null || draft.arguments.keys.toSet().difference(fields).isNotEmpty) {
      throw const ActionInputException('未知动作或未登记字段');
    }
    final now = (clock ?? DateTime.now)().toLocal();
    final result = <String, Object?>{};
    late final String preview;
    switch (draft.actionId) {
      case ActionIds.openApp:
        final value = _str(draft, 'appName', 120);
        final matches = apps.where((app) =>
          app.label.toLowerCase() == value.toLowerCase() ||
          app.packageName.toLowerCase() == value.toLowerCase()).toList();
        if (matches.isEmpty) {
          throw const ActionInputException('设备找不到指定应用，请从已安装应用中选择',
              field: 'appName');
        }
        if (matches.length != 1) {
          throw const ActionInputException('应用名称重复，请选择具体包名', field: 'appName');
        }
        result['packageName'] = matches.single.packageName;
        preview = '打开 ${matches.single.label}（${matches.single.packageName}）';
      case ActionIds.search:
        final name = _str(draft, 'sourceName', 120), query = _str(draft, 'query', 2000);
        final matches = rules.where((r) => r.enabled &&
            r.actionType == RouteActionType.url &&
            (r.id.toLowerCase() == name.toLowerCase() ||
             r.name.toLowerCase() == name.toLowerCase() ||
             (r.alias.isNotEmpty && r.alias.toLowerCase() == name.toLowerCase()))).toList();
        if (matches.isEmpty) {
          throw const ActionInputException('来源不存在或已关闭，请从配置中选择', field: 'sourceName');
        }
        if (matches.length != 1) {
          throw const ActionInputException('来源名称有歧义，请选择规则 ID', field: 'sourceName');
        }
        result.addAll({'sourceId': matches.single.id, 'query': query});
        preview = '使用 ${matches.single.name} 搜索：$query';
      case ActionIds.alarm:
        final hour = _int(draft, 'hour', 0, 23), minute = _int(draft, 'minute', 0, 59);
        if (hour < now.hour || (hour == now.hour && minute <= now.minute)) {
          throw const ActionInputException('当地时间已过，不自动推测为明天', field: 'hour');
        }
        result.addAll({'hour': hour, 'minute': minute});
        preview = '请求闹钟应用设置 ${_timeText(hour, minute)}（不指定日期）';
      case ActionIds.calendar:
        final title = _str(draft, 'title', 160);
        final date = _str(draft, 'date', 10);
        if (!RegExp(r'^\d{4}-\d{2}-\d{2}$').hasMatch(date)) {
          throw const ActionInputException('日期应为 YYYY-MM-DD', field: 'date');
        }
        final parts = date.split('-').map(int.parse).toList();
        final hour = _int(draft, 'hour', 0, 23), minute = _int(draft, 'minute', 0, 59);
        final duration = _int(draft, 'durationMinutes', 1, 1440);
        final start = DateTime(parts[0], parts[1], parts[2], hour, minute);
        if (start.year != parts[0] || start.month != parts[1] ||
            start.day != parts[2] || start.hour != hour || start.minute != minute) {
          throw const ActionInputException('日期或当地时间不存在', field: 'date');
        }
        if (!start.isAfter(now)) {
          throw const ActionInputException('日程开始时间已经过去', field: 'date');
        }
        result.addAll({'title': title, 'startMillis': start.millisecondsSinceEpoch,
          'endMillis': start.add(Duration(minutes: duration)).millisecondsSinceEpoch});
        preview = '打开日历草稿：$date ${_timeText(hour, minute)}，$duration 分钟，$title';
      case ActionIds.copy:
      case ActionIds.save:
        final body = _str(draft, 'text', draft.actionId == ActionIds.copy ? 10000 : 60000);
        if (draft.actionId == ActionIds.copy) {
          result['text'] = body;
          preview = '复制已选择的文字（${body.length} 字）';
        } else {
          final uri = Uri.tryParse(body);
          final link = uri != null && uri.hasAuthority &&
              uri.userInfo.isEmpty && uri.host.isNotEmpty &&
              (uri.scheme == 'http' || uri.scheme == 'https') &&
              !body.contains(RegExp(r'\s'));
          result.addAll({
            'kind': link ? 'web' : 'note',
            'title': link ? uri.host : (body.length <= 40 ? body : body.substring(0, 40)),
            'text': body,
          });
          preview = link ? '保存网页链接：${uri.host}' : '保存笔记（${body.length} 字）';
        }
      default:
        throw const ActionInputException('动作不在白名单中');
    }
    return ActionPlan(planId: planId ?? ActionPlan.newId(),
      revision: revision, actionId: draft.actionId,
      arguments: result, preview: preview);
  }

  static String _str(ActionDraft draft, String key, int limit) {
    final value = draft.arguments[key];
    if (value is! String || value.trim().isEmpty) {
      throw ActionInputException('缺少参数 $key', field: key);
    }
    final text = value.trim();
    if (text.length > limit || text.contains('\u0000')) {
      throw ActionInputException('参数 $key 长度或字符不合法', field: key);
    }
    return text;
  }
  static int _int(ActionDraft draft, String key, int min, int max) {
    final value = draft.arguments[key];
    if (value is! int || value < min || value > max) {
      throw ActionInputException('参数 $key 应在 $min—$max 之间', field: key);
    }
    return value;
  }
  static String _timeText(int hour, int minute) =>
      '${hour.toString().padLeft(2, '0')}:${minute.toString().padLeft(2, '0')}';
}
).hasMatch(raw)) return int.parse(raw);
    const values = {'一': 1, '二': 2, '三': 3, '四': 4, '五': 5,
      '六': 6, '七': 7, '八': 8, '九': 9};
    if (raw == '十') return 10;
    if (values.containsKey(raw)) return values[raw]!;
    if (raw.startsWith('十') && values.containsKey(raw.substring(1))) {
      return 10 + values[raw.substring(1)]!;
    }
    if (raw.endsWith('十') && values.containsKey(raw.substring(0, raw.length - 1))) {
      return values[raw.substring(0, raw.length - 1)]! * 10;
    }
    final parts = raw.split('十');
    if (parts.length == 2 &&
        values.containsKey(parts[0]) && values.containsKey(parts[1])) {
      return values[parts[0]]! * 10 + values[parts[1]]!;
    }
    throw const ActionInputException('无法识别中文时间数字');
  }
  static DateTime _date(String text) {
    final parts = text.split('-').map(int.parse).toList();
    final d = DateTime(parts[0], parts[1], parts[2]);
    if (d.year != parts[0] || d.month != parts[1] || d.day != parts[2]) {
      throw const ActionInputException('日期不存在', field: 'date');
    }
    return d;
  }
  static String _dateText(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';
}

class ActionRegistry {
  static const allowedDraftFields = <String, Set<String>>{
    ActionIds.openApp: {'appName'}, ActionIds.search: {'sourceName', 'query'},
    ActionIds.alarm: {'hour', 'minute'},
    ActionIds.calendar: {'title', 'date', 'hour', 'minute', 'durationMinutes'},
    ActionIds.copy: {'text'}, ActionIds.save: {'text'},
  };
  static ActionDraft fromModelJson(String value) {
    if (value.length > 16000) {
      throw const ActionInputException('模型输出超过限制');
    }
    Object? decoded;
    try { decoded = jsonDecode(value.trim()); }
    on FormatException { throw const ActionInputException('模型没有返回有效 JSON'); }
    if (decoded is! Map<String, dynamic> ||
        decoded.keys.toSet().difference({'actionId', 'arguments'}).isNotEmpty ||
        decoded['actionId'] is! String ||
        decoded['arguments'] is! Map<String, dynamic>) {
      throw const ActionInputException('模型草稿格式不支持');
    }
    final id = decoded['actionId'] as String;
    final allowed = allowedDraftFields[id];
    if (allowed == null) throw const ActionInputException('模型请求了未授权动作');
    final args = Map<String, dynamic>.from(decoded['arguments'] as Map);
    if (args.keys.toSet().difference(allowed).isNotEmpty ||
        args.values.any((v) => v is! String && v is! int)) {
      throw const ActionInputException('模型参数类型或字段不合法');
    }
    return ActionDraft(id, Map<String, Object?>.from(args));
  }

  ActionPlan prepare(ActionDraft draft, {
    required List<AndroidAppInfo> apps, required List<RouteRule> rules,
    ActionClock? clock, String? planId, int revision = 1,
  }) {
    final fields = allowedDraftFields[draft.actionId];
    if (fields == null || draft.arguments.keys.toSet().difference(fields).isNotEmpty) {
      throw const ActionInputException('未知动作或未登记字段');
    }
    final now = (clock ?? DateTime.now)().toLocal();
    final result = <String, Object?>{};
    late final String preview;
    switch (draft.actionId) {
      case ActionIds.openApp:
        final value = _str(draft, 'appName', 120);
        final matches = apps.where((app) =>
          app.label.toLowerCase() == value.toLowerCase() ||
          app.packageName.toLowerCase() == value.toLowerCase()).toList();
        if (matches.isEmpty) {
          throw const ActionInputException('设备找不到指定应用，请从已安装应用中选择',
              field: 'appName');
        }
        if (matches.length != 1) {
          throw const ActionInputException('应用名称重复，请选择具体包名', field: 'appName');
        }
        result['packageName'] = matches.single.packageName;
        preview = '打开 ${matches.single.label}（${matches.single.packageName}）';
      case ActionIds.search:
        final name = _str(draft, 'sourceName', 120), query = _str(draft, 'query', 2000);
        final matches = rules.where((r) => r.enabled &&
            r.actionType == RouteActionType.url &&
            (r.id.toLowerCase() == name.toLowerCase() ||
             r.name.toLowerCase() == name.toLowerCase() ||
             (r.alias.isNotEmpty && r.alias.toLowerCase() == name.toLowerCase()))).toList();
        if (matches.isEmpty) {
          throw const ActionInputException('来源不存在或已关闭，请从配置中选择', field: 'sourceName');
        }
        if (matches.length != 1) {
          throw const ActionInputException('来源名称有歧义，请选择规则 ID', field: 'sourceName');
        }
        result.addAll({'sourceId': matches.single.id, 'query': query});
        preview = '使用 ${matches.single.name} 搜索：$query';
      case ActionIds.alarm:
        final hour = _int(draft, 'hour', 0, 23), minute = _int(draft, 'minute', 0, 59);
        if (hour < now.hour || (hour == now.hour && minute <= now.minute)) {
          throw const ActionInputException('当地时间已过，不自动推测为明天', field: 'hour');
        }
        result.addAll({'hour': hour, 'minute': minute});
        preview = '请求闹钟应用设置 ${_timeText(hour, minute)}（不指定日期）';
      case ActionIds.calendar:
        final title = _str(draft, 'title', 160);
        final date = _str(draft, 'date', 10);
        if (!RegExp(r'^\d{4}-\d{2}-\d{2}$').hasMatch(date)) {
          throw const ActionInputException('日期应为 YYYY-MM-DD', field: 'date');
        }
        final parts = date.split('-').map(int.parse).toList();
        final hour = _int(draft, 'hour', 0, 23), minute = _int(draft, 'minute', 0, 59);
        final duration = _int(draft, 'durationMinutes', 1, 1440);
        final start = DateTime(parts[0], parts[1], parts[2], hour, minute);
        if (start.year != parts[0] || start.month != parts[1] ||
            start.day != parts[2] || start.hour != hour || start.minute != minute) {
          throw const ActionInputException('日期或当地时间不存在', field: 'date');
        }
        if (!start.isAfter(now)) {
          throw const ActionInputException('日程开始时间已经过去', field: 'date');
        }
        result.addAll({'title': title, 'startMillis': start.millisecondsSinceEpoch,
          'endMillis': start.add(Duration(minutes: duration)).millisecondsSinceEpoch});
        preview = '打开日历草稿：$date ${_timeText(hour, minute)}，$duration 分钟，$title';
      case ActionIds.copy:
      case ActionIds.save:
        final body = _str(draft, 'text', draft.actionId == ActionIds.copy ? 10000 : 60000);
        if (draft.actionId == ActionIds.copy) {
          result['text'] = body;
          preview = '复制已选择的文字（${body.length} 字）';
        } else {
          final uri = Uri.tryParse(body);
          final link = uri != null && uri.hasAuthority &&
              uri.userInfo.isEmpty && uri.host.isNotEmpty &&
              (uri.scheme == 'http' || uri.scheme == 'https') &&
              !body.contains(RegExp(r'\s'));
          result.addAll({
            'kind': link ? 'web' : 'note',
            'title': link ? uri.host : (body.length <= 40 ? body : body.substring(0, 40)),
            'text': body,
          });
          preview = link ? '保存网页链接：${uri.host}' : '保存笔记（${body.length} 字）';
        }
      default:
        throw const ActionInputException('动作不在白名单中');
    }
    return ActionPlan(planId: planId ?? ActionPlan.newId(),
      revision: revision, actionId: draft.actionId,
      arguments: result, preview: preview);
  }

  static String _str(ActionDraft draft, String key, int limit) {
    final value = draft.arguments[key];
    if (value is! String || value.trim().isEmpty) {
      throw ActionInputException('缺少参数 $key', field: key);
    }
    final text = value.trim();
    if (text.length > limit || text.contains('\u0000')) {
      throw ActionInputException('参数 $key 长度或字符不合法', field: key);
    }
    return text;
  }
  static int _int(ActionDraft draft, String key, int min, int max) {
    final value = draft.arguments[key];
    if (value is! int || value < min || value > max) {
      throw ActionInputException('参数 $key 应在 $min—$max 之间', field: key);
    }
    return value;
  }
  static String _timeText(int hour, int minute) =>
      '${hour.toString().padLeft(2, '0')}:${minute.toString().padLeft(2, '0')}';
}
