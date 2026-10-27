import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/android_router.dart';

const apps = [
  AndroidAppInfo('时钟', 'com.example.clock'),
  AndroidAppInfo('浏览器', 'com.example.browser'),
];
const calendarApps = [
  AndroidAppInfo('系统日历', 'com.example.calendar'),
];

ActionDraft withCalendarTarget(ActionDraft draft) => ActionDraft(
  draft.actionId,
  {...draft.arguments, 'targetPackage': 'com.example.calendar'},
);
const rules = [
  RouteRule(id: 'google', name: 'Google', alias: 'g',
    urlTemplate: 'https://www.google.com/search?q={query}',
    mode: OpenMode.system),
  RouteRule(id: 'off', name: '隐藏', alias: 'off',
    urlTemplate: 'https://example.com/?q={query}',
    mode: OpenMode.system, enabled: false),
];
DateTime at = DateTime(2026, 10, 27, 8, 40);
void main() {
  final parser = DeterministicActionParser();
  final registry = ActionRegistry();

  test('strict grammar resolves known installed apps and sources', () {
    final app = registry.prepare(parser.parse('打开时钟'),
      apps: apps, rules: rules, clock: () => at);
    expect(app.arguments['packageName'], 'com.example.clock');
    final search = registry.prepare(parser.parse('用Google搜索空间向量'),
      apps: apps, rules: rules, clock: () => at);
    expect(search.arguments['sourceId'], 'google');
    expect(search.arguments['query'], '空间向量');
    expect(search.arguments['sourceUrlTemplate'],
        'https://www.google.com/search?q={query}');
    expect(search.arguments['sourceMode'], OpenMode.system.name);
    expect(search.arguments['sourcePackageName'], '');
    expect(() => parser.parse('关闭蓝牙'), throwsA(isA<ActionInputException>()));
  });

  test('alarm rejects date, elapsed time, and invalid minute', () {
    expect(() => parser.parse('设置明天下午五点的闹钟'),
      throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(parser.parse('设置上午八点的闹钟'),
      apps: apps, rules: rules, clock: () => at),
      throwsA(isA<ActionInputException>()));
    final alarm = registry.prepare(parser.parse('设置下午五点的闹钟'),
      apps: apps, rules: rules, clock: () => at);
    expect(alarm.arguments, {'hour': 17, 'minute': 0});
    expect(() => parser.parse('设置下午五点60分的闹钟'),
      throwsA(isA<ActionInputException>()));
  });

  test('calendar uses injected local clock and checks past/invalid dates', () {
    final draft = parser.parse('新建明天下午三点的会议日程', clock: () => at);
    expect(draft.arguments['date'], '2026-10-28');
    final plan = registry.prepare(withCalendarTarget(draft),
      apps: apps, rules: rules, calendarApps: calendarApps, clock: () => at);
    expect(plan.arguments['title'], '会议');
    expect(plan.arguments['targetPackage'], 'com.example.calendar');
    expect(plan.arguments['startMillis'],
      DateTime(2026, 10, 28, 15).millisecondsSinceEpoch);
    expect(plan.preview, contains('时区：'));
    expect(plan.preview, contains('UTC'));
    expect(plan.preview, contains('重复规则：未设置'));
    expect(plan.preview, contains('com.example.calendar'));
    expect(() => parser.parse('新建2026-02-30下午三点的会议日程',
      clock: () => at), throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(withCalendarTarget(parser.parse(
      '新建今天上午八点的会议日程', clock: () => at)),
      apps: apps, rules: rules, calendarApps: calendarApps, clock: () => at),
      throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(ActionDraft(
      ActionIds.calendar, {...draft.arguments, 'targetPackage': 'missing.calendar'}),
      apps: apps, rules: rules, calendarApps: calendarApps, clock: () => at),
      throwsA(isA<ActionInputException>()));
  });

  test('ambiguous apps, missing params and disabled sources reject', () {
    expect(() => registry.prepare(parser.parse('打开不存在的应用'),
      apps: apps, rules: rules, clock: () => at),
      throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(parser.parse('打开时钟'),
      apps: [...apps, const AndroidAppInfo('时钟', 'com.example.other')],
      rules: rules, clock: () => at),
      throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(parser.parse('用隐藏搜索关键词'),
      apps: apps, rules: rules, clock: () => at),
      throwsA(isA<ActionInputException>()));
    expect(() => registry.prepare(parser.parse('把这段文字保存为笔记'),
      apps: apps, rules: rules, clock: () => at),
      throwsA(isA<ActionInputException>()));
  });

  test('explicit copy, save with non-content preview', () {
    final copy = registry.prepare(parser.parse('复制测试片段'),
      apps: apps, rules: rules, clock: () => at);
    expect(copy.arguments['text'], '测试片段');
    final note = registry.prepare(parser.parse('把测试内容保存为笔记'),
      apps: apps, rules: rules, clock: () => at);
    expect(note.arguments['kind'], 'note');
    expect(note.preview.contains('测试内容'), false);
  });

  test('malformed model JSON, extra fields and unknown action fail shut', () {
    const valid = '{"actionId":"open_app","arguments":{"appName":"时钟"}}';
    expect(registry.prepare(ActionRegistry.fromModelJson(valid),
      apps: apps, rules: rules, clock: () => at).actionId, ActionIds.openApp);
    for (final raw in [
      'not-json', '{"actionId":"run_shell","arguments":{}}',
      '{"actionId":"open_app","arguments":{"packageName":"evil.pkg"}}',
      '{"actionId":"calendar_draft","arguments":{"title":"x","date":"2026-10-28","hour":9,"minute":0,"durationMinutes":60,"targetPackage":"evil.calendar"}}',
      '{"actionId":"search","arguments":{"sourceName":123,"query":"x"}}',
      '{"actionId":"open_app","arguments":{"appName":"时钟"},"other":"attack"}',
      '{"actionId":"search","arguments":{"query":"text"}',
    ]) {
      expect(() => ActionRegistry.fromModelJson(raw),
        throwsA(isA<ActionInputException>()));
    }
  });

  test('approval cryptographically independent of changed params/version', () {
    final p = registry.prepare(parser.parse('打开时钟'),
      apps: apps, rules: rules, clock: () => at);
    final approval = ActionApproval.forPlan(p);
    expect(approval.matches(p), isTrue);
    final edited = ActionPlan(planId: p.planId, revision: p.revision,
      actionId: p.actionId,
      arguments: {'packageName': 'com.example.browser'}, preview: p.preview);
    expect(approval.matches(edited), isFalse);
    final newer = ActionPlan(planId: p.planId, revision: p.revision + 1,
      actionId: p.actionId, arguments: p.arguments, preview: p.preview);
    expect(approval.matches(newer), isFalse);
  });
}
