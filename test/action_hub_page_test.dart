import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/actions/action_engine.dart';
import 'package:omniflow/src/pages/action_hub_page.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/android_router.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _Platform implements ActionPlatform {
  int count = 0;
  @override Future<List<AndroidAppInfo>> listApps() async =>
      [const AndroidAppInfo('时钟', 'example.clock')];
  @override Future<ActionOutcome> dispatch(ActionPlan plan) async {
    count++;
    return const ActionOutcome(ActionStatus.launchedExternal, '已发起交接');
  }
}
class _Rules implements RuleStore {
  @override Future<List<RouteRule>> load() async => const [];
  @override Future<void> save(List<RouteRule> items) async {}
}
class _Store implements ActionAuditStore {
  List<ActionAuditRecord> items = [];
  @override Future<List<ActionAuditRecord>> load() async => List.of(items);
  @override Future<void> save(List<ActionAuditRecord> rows) async {
    items = List.of(rows);
  }
  @override Future<void> clear() async { items = []; }
}
void main() {
  testWidgets('local parse -> preview -> confirmation -> handoff', (tester) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native), rules: _Rules(),
      store: _Store(), clock: () => DateTime(2026, 10, 27, 9));
    await tester.pumpWidget(MaterialApp(
      home: ActionHubPage(coordinator: hub, initialCommand: '打开时钟'),
    ));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('action-parse')));
    await tester.pumpAndSettle();
    expect(find.textContaining('打开 时钟'), findsWidgets);
    expect(find.byKey(const Key('action-confirm')), findsOneWidget);
    expect(native.count, 0);
    await tester.ensureVisible(find.byKey(const Key('action-confirm')));
    await tester.tap(find.byKey(const Key('action-confirm')));
    await tester.pumpAndSettle();
    expect(find.text('确认执行单个动作'), findsOneWidget);
    expect(native.count, 0);
    await tester.tap(find.text('确认并执行'));
    await tester.pumpAndSettle();
    expect(native.count, 1);
    expect(find.textContaining('launchedExternal'), findsWidgets);
    await tester.pumpWidget(const SizedBox());
    hub.dispose();
    expect(tester.takeException(), null);
  });

  testWidgets('parameter changes clear preview, cancel prevents execution', (tester) async {
    final native = _Platform();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: native), rules: _Rules(),
      store: _Store(), clock: () => DateTime(2026, 10, 27, 9));
    await tester.pumpWidget(MaterialApp(
      home: ActionHubPage(coordinator: hub, initialCommand: '打开时钟'),
    ));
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
