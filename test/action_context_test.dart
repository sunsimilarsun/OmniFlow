import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_context.dart';
import 'package:omniflow/src/actions/action_core.dart';

void main() {
  const actions = DeterministicContextActions();

  test('meeting selection becomes editable local calendar draft', () {
    const context = ActionContext(
      selectedText: '会议通知\n主题：产品评审\n时间：2026-10-28 15:30\n'
          '地点：A301\n时长：90分钟',
      sourceScope: 'external_process_text',
      readOnly: true,
    );
    final draft = actions.meetingDraft(
      context,
      clock: () => DateTime(2026, 10, 27, 10),
    );
    expect(draft, isNotNull);
    expect(draft!.actionId, ActionIds.calendar);
    expect(draft.arguments['title'], '产品评审');
    expect(draft.arguments['date'], '2026-10-28');
    expect(draft.arguments['hour'], 15);
    expect(draft.arguments['minute'], 30);
    expect(draft.arguments['durationMinutes'], 90);
    expect(draft.arguments['location'], 'A301');
    expect(draft.arguments.containsKey('targetPackage'), isFalse);

    final suggestions = actions.suggestions(
      context,
      clock: () => DateTime(2026, 10, 27, 10),
    );
    expect(suggestions.first.id, 'calendar');
    expect(suggestions.map((item) => item.id),
        containsAll(<String>['copy', 'save', 'ai']));
  });

  test('relative date and Chinese clock use injected local time', () {
    const context = ActionContext(
      selectedText: '教研会\n时间：明天下午三点半\n地点：二楼会议室',
    );
    final draft = actions.meetingDraft(
      context,
      clock: () => DateTime(2026, 10, 27, 23, 50),
    );
    expect(draft!.arguments['date'], '2026-10-28');
    expect(draft.arguments['hour'], 15);
    expect(draft.arguments['minute'], 30);
  });

  test('two different meeting dates or times require clarification', () {
    const dateAmbiguous = ActionContext(
      selectedText: '会议通知\n主题：版本评审\n'
          '日期：2026-10-28，候选日期：2026-10-29\n时间：15:30',
    );
    const timeAmbiguous = ActionContext(
      selectedText: '会议通知\n主题：版本评审\n日期：2026-10-28\n'
          '时间：15:30-16:30',
    );
    expect(actions.meetingDraft(dateAmbiguous), isNull);
    expect(actions.meetingDraft(timeAmbiguous), isNull);
    final suggestions = actions.suggestions(dateAmbiguous);
    expect(suggestions.first.id, 'calendar_review');
    expect(suggestions.first.enabled, isTrue);
    expect(suggestions.first.draft!.actionId, ActionIds.calendar);
    expect(suggestions.first.draft!.arguments['date'], isEmpty);
    expect(suggestions.first.draft!.arguments['hour'], isNull);
    expect(suggestions.first.draft!.arguments['durationMinutes'], isEmpty);
    expect(() => ActionRegistry().prepare(
      suggestions.first.draft!,
      apps: const [], rules: const [],
      calendarApps: const [],
      clock: () => DateTime(2026, 10, 27),
    ), throwsA(isA<ActionInputException>()));
  });

  test('repeated equivalent meeting date/time remains unambiguous', () {
    const context = ActionContext(
      selectedText: '会议通知\n主题：安全检查\n'
          '日期：2030年10月28日\n确认日期：2030-10-28\n'
          '时间：15:30（下午三点半）\n地点：会议室',
    );
    final draft = actions.meetingDraft(
      context, clock: () => DateTime(2026, 10, 27),
    );
    expect(draft, isNotNull);
    expect(draft!.arguments['date'], '2030-10-28');
    expect(draft.arguments['hour'], 15);
    expect(draft.arguments['minute'], 30);
  });

  test('venue conflicts and unsafe durations never auto-create calendar plans', () {
    const places = ActionContext(
      selectedText: '会议通知\n时间：2026-10-28 15:30\n'
          '地点：一楼\n地点：二楼',
    );
    expect(actions.meetingDraft(places), isNull);
    for (final duration in ['0分钟', '2000分钟', '999小时', '未知']) {
      final text = '会议通知\n时间：2026-10-28 15:30\n'
          '时长：$duration';
      expect(actions.meetingDraft(ActionContext(selectedText: text)),
          isNull, reason: duration);
    }
  });

  test('explicit nonlocal time zone requires clarification', () {
    for (final zone in ['UTC', '北京时间', 'PDT', 'GMT+08:00']) {
      final text = '会议通知\n时间：2030-10-28 15:30 $zone';
      final draft = actions.meetingDraft(
        ActionContext(selectedText: text),
        clock: () => DateTime(2026, 10, 27),
      );
      expect(draft, isNull, reason: zone);
    }
  });

  test('malformed time does not silently fall back to another time', () {
    const context = ActionContext(
      selectedText: '会议通知\n日期：2026-10-28\n'
          '时间：15:30\n候选时间：25:90',
    );
    expect(actions.meetingDraft(context), isNull);
  });

  test('native context rejects empty or oversized untrusted fields', () {
    expect(() => ActionContext.fromNative({
      'schemaVersion': 1,
      'selectedText': '测试',
      'sourceScope': 'external_process_text',
      'readOnly': true,
    }), returnsNormally);
    expect(() => ActionContext.fromNative({
      'schemaVersion': 1,
      'readOnly': true,
    }), throwsFormatException);
    expect(() => ActionContext.fromNative({
      'schemaVersion': 1,
      'selectedText': List<String>.filled(60001, 'x').join(),
    }), throwsFormatException);
  });

  test('URL action is visibly unavailable instead of simulated', () {
    const context = ActionContext(selectedText: 'https://example.com/a');
    final suggestions = actions.suggestions(context);
    final open = suggestions.singleWhere((item) => item.id == 'open_url');
    expect(open.enabled, isFalse);
    expect(open.draft, isNull);
    expect(suggestions.singleWhere((item) => item.id == 'save').enabled, isTrue);
  });
}
