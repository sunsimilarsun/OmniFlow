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
