import 'dart:convert';
import 'dart:math';
import '../models/route_rule.dart';
import '../services/android_router.dart';

import '../core/action_command_contract.dart';
export '../core/action_command_contract.dart';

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

class ActionRegistry {
  static const allowedDraftFields = <String, Set<String>>{
    ActionIds.openApp: {'appName'}, ActionIds.search: {'sourceName', 'query'},
    ActionIds.alarm: {'hour', 'minute'},
    ActionIds.calendar: {
      'title', 'date', 'hour', 'minute', 'durationMinutes',
      'location', 'targetPackage',
    },
    ActionIds.copy: {'text'}, ActionIds.save: {'text'},
  };
  // Model output cannot nominate arbitrary packages. Calendar target
  // selection is resolved locally from actual ACTION_INSERT handlers.
  static const allowedModelFields = <String, Set<String>>{
    ActionIds.openApp: {'appName'}, ActionIds.search: {'sourceName', 'query'},
    ActionIds.alarm: {'hour', 'minute'},
    ActionIds.calendar: {
      'title', 'date', 'hour', 'minute', 'durationMinutes', 'location',
    },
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
    final allowed = allowedModelFields[id];
    if (allowed == null) throw const ActionInputException('模型请求了未授权动作');
    final args = Map<String, dynamic>.from(decoded['arguments'] as Map);
    const numericFields = {'hour', 'minute', 'durationMinutes'};
    if (args.keys.toSet().difference(allowed).isNotEmpty ||
        args.entries.any((entry) => numericFields.contains(entry.key)
            ? entry.value is! int : entry.value is! String)) {
      throw const ActionInputException('模型参数类型或字段不合法');
    }
    return ActionDraft(id, Map<String, Object?>.from(args));
  }

  ActionPlan prepare(ActionDraft draft, {
    required List<AndroidAppInfo> apps, required List<RouteRule> rules,
    List<AndroidAppInfo> calendarApps = const [],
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
        final source = matches.single;
        if (source.alias.length > 120 ||
            source.urlTemplate.length > 32768 ||
            (source.packageName?.length ?? 0) > 180 ||
            (source.targetClass?.length ?? 0) > 300) {
          throw const ActionInputException(
            '搜索来源配置超出 Action Hub 可安全绑定的范围',
            field: 'sourceName',
          );
        }
        result.addAll({
          'sourceId': source.id,
          'query': query,
          'sourceName': source.name,
          'sourceAlias': source.alias,
          'sourceUrlTemplate': source.urlTemplate,
          'sourceMode': source.mode.name,
          'sourceActionType': source.actionType.name,
          'sourcePackageName': source.packageName ?? '',
          'sourceTargetClass': source.targetClass ?? '',
        });
        preview = '使用 ${source.name} 搜索：$query';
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
        final targetPackage = _str(draft, 'targetPackage', 180);
        final targetMatches = calendarApps
            .where((app) => app.packageName == targetPackage)
            .toList();
        if (targetMatches.length != 1) {
          throw const ActionInputException(
            '请选择当前确实支持日历草稿的目标应用',
            field: 'targetPackage',
          );
        }
        String? location;
        if (draft.arguments['location'] != null) {
          location = _str(draft, 'location', 500);
        }
        final start = DateTime(parts[0], parts[1], parts[2], hour, minute);
        if (start.year != parts[0] || start.month != parts[1] ||
            start.day != parts[2] || start.hour != hour || start.minute != minute) {
          throw const ActionInputException('日期或当地时间不存在', field: 'date');
        }
        if (!start.isAfter(now)) {
          throw const ActionInputException('日程开始时间已经过去', field: 'date');
        }
        if (_ambiguousLocalTime(start)) {
          throw const ActionInputException(
            '当地时区该时刻出现重复，无法安全确定日历开始时间，请手动核对',
            field: 'hour',
          );
        }
        result.addAll({
          'title': title,
          'startMillis': start.millisecondsSinceEpoch,
          'endMillis': start.add(Duration(minutes: duration)).millisecondsSinceEpoch,
          'targetPackage': targetPackage,
          if (location != null) 'location': location,
        });
        final place = location == null ? '' : '，地点：$location';
        final offset = start.timeZoneOffset.inMinutes;
        final sign = offset < 0 ? '-' : '+';
        final absolute = offset.abs();
        final zone = '${start.timeZoneName} UTC$sign'
            '${(absolute ~/ 60).toString().padLeft(2, '0')}:'
            '${(absolute % 60).toString().padLeft(2, '0')}';
        preview = '打开 ${targetMatches.single.label}'
            '（${targetMatches.single.packageName}）日历草稿：'
            '$date ${_timeText(hour, minute)}，$duration 分钟，$title$place'
            '（时区：$zone；重复规则：未设置，待目标应用确认）';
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
          preview = link ? '保存网页链接到 Markdown 笔记：${uri.host}' : '保存 Markdown 笔记（${body.length} 字）';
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
  static bool _ambiguousLocalTime(DateTime value) {
    // A clock rollback can map two distinct instants to identical wall time.
    // A local DateTime constructor chooses one silently; reject that ambiguity.
    for (final shift in <int>[-120, -90, -60, -30, 30, 60, 90, 120]) {
      final other = value.add(Duration(minutes: shift));
      if (other.year == value.year && other.month == value.month &&
          other.day == value.day && other.hour == value.hour &&
          other.minute == value.minute &&
          other.timeZoneOffset != value.timeZoneOffset) {
        return true;
      }
    }
    return false;
  }

  static String _timeText(int hour, int minute) =>
      '${hour.toString().padLeft(2, '0')}:${minute.toString().padLeft(2, '0')}';
}
