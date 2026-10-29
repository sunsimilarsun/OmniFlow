import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_ai_planner.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/actions/action_engine.dart';
import 'package:omniflow/src/pages/action_hub_page.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/android_router.dart';
import 'package:omniflow/src/services/route_repository.dart';

Future<void> _showPageControl(WidgetTester tester, Finder finder) async {
  FocusManager.instance.primaryFocus?.unfocus();
  await tester.pump();
  await tester.scrollUntilVisible(
    finder,
    200,
    scrollable: find.byType(Scrollable).first,
  );
  await tester.pump();
  expect(finder.hitTestable(), findsOneWidget);
}

class _Platform implements ActionPlatform, ActionTargetPlatform {
  int count = 0;
  ActionPlan? lastPlan;
  @override
  Future<List<AndroidAppInfo>> listApps() async => [
    const AndroidAppInfo('时钟', 'example.clock'),
  ];
  @override
  Future<List<AndroidAppInfo>> listTargets(String actionId) async =>
      actionId == ActionIds.calendar
      ? [const AndroidAppInfo('日历', 'test.calendar')]
      : const [];
  @override
  Future<ActionOutcome> dispatch(ActionPlan plan) async {
    count++;
    lastPlan = plan;
    return const ActionOutcome(ActionStatus.launchedExternal, '已发起交接');
  }
}

class _DelayedPlanner extends ActionAiPlanner {
  final Completer<ActionDraft> response = Completer<ActionDraft>();
  String? requested;
  int cancelled = 0;

  @override
  Future<String> serviceDescription() async =>
      'https://example.invalid · test-model';

  @override
  Future<ActionDraft> generate(
    String instruction, {
    bool userConfirmed = false,
  }) {
    requested = instruction;
    return response.future;
  }

  @override
  void cancel() {
    cancelled++;
    super.cancel();
  }
}

class _Rules implements RuleStore {
  @override
  Future<List<RouteRule>> load() async => const [];
  @override
  Future<void> save(List<RouteRule> items) async {}
}

class _Store implements ActionAuditStore {
  List<ActionAuditRecord> items = [];
  @override
  Future<List<ActionAuditRecord>> load() async => List.of(items);
  @override
  Future<void> save(List<ActionAuditRecord> rows) async {
    items = List.of(rows);
  }

  @override
  Future<void> clear() async {
    items = [];
  }
}

void main() {
  testWidgets('missing AI leaves deterministic actions usable and reports absence',
      (tester) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native), rules: _Rules(),
      store: _Store(), clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(MaterialApp(home:
      ActionHubPage(coordinator: hub, initialCommand: '打开时钟')));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await tester.tap(find.text('AI 生成草稿'));
    await tester.pumpAndSettle();
    expect(find.text('AI 模块未安装、已停用或未提供指令解析服务'), findsOneWidget);
    expect(find.text('向 AI 服务提交本次指令？'), findsNothing);
    await tester.tap(find.byKey(const Key('action-parse')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNotNull);
    expect(native.count, 0);
    await tester.pumpWidget(const SizedBox());
    hub.dispose();
  });

  testWidgets('local parse -> preview -> confirmation -> handoff', (
    tester,
  ) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(
      MaterialApp(
        home: ActionHubPage(coordinator: hub, initialCommand: '打开时钟'),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('action-parse')));
    await tester.pumpAndSettle();
    expect(find.textContaining('打开 时钟'), findsWidgets);
    expect(find.byKey(const Key('action-confirm')), findsOneWidget);
    expect(native.count, 0);
    await _showPageControl(tester, find.byKey(const Key('action-confirm')));
    await tester.tap(find.byKey(const Key('action-confirm')));
    await tester.pumpAndSettle();
    expect(find.text('确认执行单个动作'), findsOneWidget);
    expect(native.count, 0);
    await tester.tap(find.text('确认并执行'));
    await tester.pumpAndSettle();
    expect(native.count, 1);
    expect(find.textContaining('已打开，等待你在目标应用继续'), findsWidgets);
    await tester.pumpWidget(const SizedBox());
    hub.dispose();
    expect(tester.takeException(), null);
  });

  testWidgets('PROCESS_TEXT meeting -> edit target -> confirm -> handoff', (
    tester,
  ) async {
    const channel = MethodChannel('dev.omniflow/actions.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'takeContext') {
        return {
          'schemaVersion': 1,
          'selectedText':
              '会议通知\n主题：产品评审\n时间：2026-10-28 15:30\n'
              '地点：A301\n时长：90分钟',
          'sourceScope': 'external_process_text',
          'readOnly': true,
        };
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));

    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(MaterialApp(home: ActionHubPage(coordinator: hub)));
    await tester.pumpAndSettle();

    expect(find.text('当前选区快捷动作'), findsOneWidget);
    expect(find.textContaining('只读选区'), findsOneWidget);
    expect(find.textContaining('产品评审'), findsWidgets);
    expect(hub.plan, isNull);

    // Keep the finder empty until lazy scrolling builds the calendar field.
    // Calling .first before that field exists would throw before any scroll.
    final target = find.byType(DropdownButtonFormField<String>);
    await _showPageControl(tester, target);
    await tester.tap(target);
    await tester.pumpAndSettle();
    await tester.tap(find.text('日历 · test.calendar').last);
    await tester.pumpAndSettle();

    await _showPageControl(tester, find.byKey(const Key('action-preview')));
    await tester.tap(find.byKey(const Key('action-preview')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNotNull);
    expect(hub.plan!.arguments['targetPackage'], 'test.calendar');
    expect(hub.plan!.arguments['location'], 'A301');
    expect(
      hub.plan!.arguments['startMillis'],
      DateTime(2026, 10, 28, 15, 30).millisecondsSinceEpoch,
    );

    await _showPageControl(tester, find.byKey(const Key('action-confirm')));
    await tester.tap(find.byKey(const Key('action-confirm')));
    await tester.pumpAndSettle();
    expect(native.count, 0);
    await tester.tap(find.text('确认并执行'));
    await tester.pumpAndSettle();

    expect(native.count, 1);
    expect(native.lastPlan!.arguments['targetPackage'], 'test.calendar');
    expect(find.textContaining('已打开，等待你在目标应用继续'), findsWidgets);
    expect(find.textContaining('不代表保存成功'), findsNothing);

    await tester.pumpWidget(const SizedBox());
    hub.dispose();
    expect(tester.takeException(), null);
  });

  testWidgets('ambiguous meeting opens editable form but cannot dispatch', (
    tester,
  ) async {
    const channel = MethodChannel('dev.omniflow/actions.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'takeContext') {
        return {
          'schemaVersion': 1,
          'selectedText':
              '会议通知\n主题：排期讨论\n'
              '日期：2026-10-28，候选：2026-10-29\n时间：15:30',
          'readOnly': true,
        };
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));

    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(MaterialApp(home: ActionHubPage(coordinator: hub)));
    await tester.pumpAndSettle();
    expect(find.text('手动核对日历草稿'), findsOneWidget);
    final row = find.ancestor(
      of: find.text('手动核对日历草稿'),
      matching: find.byType(ListTile),
    );
    await tester.tap(find.descendant(of: row, matching: find.text('使用')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNull);

    await _showPageControl(tester, find.byKey(const Key('action-preview')));
    await tester.tap(find.byKey(const Key('action-preview')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNull);
    expect(find.byKey(const Key('action-confirm')), findsNothing);
    expect(native.count, 0);

    await tester.pumpWidget(const SizedBox());
    hub.dispose();
  });

  testWidgets('editing command revokes prepared approval', (tester) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(
      MaterialApp(
        home: ActionHubPage(coordinator: hub, initialCommand: '打开时钟'),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('action-parse')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNotNull);
    final approval = ActionApproval.forPlan(hub.plan!);

    await tester.enterText(find.byKey(const Key('action-command')), '复制新的指令');
    await tester.pumpAndSettle();
    expect(hub.plan, isNull);
    expect(find.byKey(const Key('action-confirm')), findsNothing);
    expect(await hub.executeApproved(approval), isFalse);
    expect(native.count, 0);
    await tester.pumpWidget(const SizedBox());
    hub.dispose();
  });

  testWidgets('editing command cancels pending AI and discards late draft', (
    tester,
  ) async {
    final native = _Platform(), planner = _DelayedPlanner();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(
      MaterialApp(
        home: ActionHubPage(
          coordinator: hub,
          planner: planner,
          initialCommand: '打开时钟',
        ),
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('action-ai')));
    await tester.pumpAndSettle();
    expect(find.text('向 AI 服务提交本次指令？'), findsOneWidget);
    await tester.tap(find.text('允许解析'));
    await tester.pump();
    expect(planner.requested, '打开时钟');

    await tester.enterText(find.byKey(const Key('action-command')), '复制新的指令');
    await tester.pump();
    expect(planner.cancelled, greaterThanOrEqualTo(1));
    planner.response.complete(
      ActionDraft(ActionIds.openApp, {'appName': '时钟'}),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('action-confirm')), findsNothing);
    expect(native.count, 0);

    await tester.pumpWidget(const SizedBox());
    hub.dispose();
    expect(tester.takeException(), null);
  });

  testWidgets('parameter changes clear preview, cancel prevents execution', (
    tester,
  ) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native),
      rules: _Rules(),
      store: _Store(),
      clock: () => DateTime(2026, 10, 27, 9),
    );
    await tester.pumpWidget(
      MaterialApp(
        home: ActionHubPage(coordinator: hub, initialCommand: '打开时钟'),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('action-parse')));
    await tester.pumpAndSettle();
    expect(hub.plan, isNotNull);
    final fields = find.byType(TextField);
    await tester.enterText(fields.last, '不存在的应用');
    await tester.pump();
    expect(hub.plan, null);
    await tester.tap(find.byKey(const Key('action-preview')));
    await tester.pumpAndSettle();
    expect(hub.plan, null);
    expect(native.count, 0);
    await tester.pumpWidget(const SizedBox());
    hub.dispose();
  });
}
