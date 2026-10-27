import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/actions/action_engine.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/android_router.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _Platform implements ActionPlatform {
  int calls = 0;
  ActionOutcome? result;
  bool permissionDenied = false;
  bool uncertainHandoff = false;
  @override Future<List<AndroidAppInfo>> listApps() async =>
      [const AndroidAppInfo('时钟', 'test.clock')];
  @override Future<ActionOutcome> dispatch(ActionPlan plan) async {
    calls++;
    if (permissionDenied) throw PlatformException(code: 'SECURITY');
    if (uncertainHandoff) throw PlatformException(code: 'LAUNCH_UNCERTAIN');
    return result ?? const ActionOutcome(ActionStatus.launchedExternal, '已交接');
  }
}
class _Rules implements RuleStore {
  @override Future<List<RouteRule>> load() async => const [];
  @override Future<void> save(List<RouteRule> value) async {}
}
class _Audit implements ActionAuditStore {
  List<ActionAuditRecord> items = [];
  bool fail = false;
  @override Future<List<ActionAuditRecord>> load() async =>
    items.map((record) => ActionAuditRecord.fromJson(record.toJson())).toList();
  @override Future<void> save(List<ActionAuditRecord> value) async {
    if (fail) throw StateError('disk full');
    items = List.of(value);
  }
  @override Future<void> clear() async { items = []; }
}
void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final clock = () => DateTime(2026, 10, 27, 8, 40);

  test('one approval dispatches once under concurrent double taps', () async {
    final platform = _Platform(), audit = _Audit();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: platform),
      store: audit, rules: _Rules(), clock: clock);
    await hub.load();
    await hub.proposeText('打开时钟');
    final plan = hub.plan!;
    final approval = ActionApproval.forPlan(plan);
    final first = hub.executeApproved(approval);
    final second = hub.executeApproved(approval);
    expect(await first, true);
    expect(await second, false);
    expect(platform.calls, 1);
    expect(hub.outcome!.status, ActionStatus.launchedExternal);
    expect(audit.items.single.status, ActionStatus.launchedExternal);
    hub.dispose();
  });

  test('parameter edit/cancel invalidates old approval', () async {
    final platform = _Platform();
    final hub = ActionCoordinator(executor: ActionExecutor(platform: platform),
      store: _Audit(), rules: _Rules(), clock: clock);
    await hub.load();
    await hub.proposeText('打开时钟');
    final oldApproval = ActionApproval.forPlan(hub.plan!);
    hub.invalidatePlan();
    expect(await hub.executeApproved(oldApproval), false);
    await hub.proposeText('打开时钟');
    final pending = ActionApproval.forPlan(hub.plan!);
    await hub.cancelPlan();
    expect(await hub.executeApproved(pending), false);
    expect(platform.calls, 0);
    expect(hub.outcome!.status, ActionStatus.cancelled);
    hub.dispose();
  });

  test('cannot execute before durable audit reservation', () async {
    final platform = _Platform(), audit = _Audit()..fail = true;
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: platform),
      store: audit, rules: _Rules(), clock: clock);
    await hub.load();
    await hub.proposeText('打开时钟');
    expect(await hub.executeApproved(ActionApproval.forPlan(hub.plan!)), false);
    expect(platform.calls, 0);
    expect(hub.outcome!.status, ActionStatus.failed);
    hub.dispose();
  });

  test('process restart turns in-flight record unknown without replay', () async {
    final platform = _Platform(), audit = _Audit();
    audit.items = [ActionAuditRecord(planId: 'opaque', actionId: ActionIds.openApp,
      status: ActionStatus.executing, timestamp: DateTime.now())];
    final hub = ActionCoordinator(executor: ActionExecutor(platform: platform),
      store: audit, rules: _Rules(), clock: clock);
    await hub.load();
    expect(hub.history.single.status, ActionStatus.unknown);
    expect(platform.calls, 0);
    expect(hub.plan, null);
    await hub.clearHistory();
    expect(audit.items, isEmpty);
    hub.dispose();
  });

  test('native permission denied and unavailable target never succeed', () async {
    final platform = _Platform()..permissionDenied = true;
    final hub = ActionCoordinator(executor: ActionExecutor(platform: platform),
      store: _Audit(), rules: _Rules(), clock: clock);
    await hub.load();
    await hub.proposeText('打开时钟');
    await hub.executeApproved(ActionApproval.forPlan(hub.plan!));
    expect(hub.outcome!.status, ActionStatus.failed);
    expect(hub.outcome!.message, contains('权限'));
    hub.dispose();
  });

  test('uncertain native handoff stays unknown and does not replay', () async {
    final platform = _Platform()..uncertainHandoff = true;
    final audit = _Audit();
    final hub = ActionCoordinator(
      executor: ActionExecutor(platform: platform),
      store: audit, rules: _Rules(), clock: clock,
    );
    await hub.load();
    await hub.proposeText('打开时钟');
    final approved = ActionApproval.forPlan(hub.plan!);
    expect(await hub.executeApproved(approved), isTrue);
    expect(hub.outcome!.status, ActionStatus.unknown);
    expect(audit.items.single.status, ActionStatus.unknown);
    expect(await hub.executeApproved(approved), isFalse);
    expect(platform.calls, 1);
    hub.dispose();
  });

  test('content save checks original receipt after lost reply; no re-create', () async {
    const channel = MethodChannel(ContentClient.channelName);
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    var creates = 0;
    String? key;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      if (call.method == 'create') {
        creates++;
        key = args['idempotencyKey'] as String;
        throw PlatformException(code: 'TIMEOUT');
      }
      expect(call.method, 'receipt');
      expect(args['idempotencyKey'], key);
      return {
        'protocolVersion': 1, 'requestId': args['requestId'],
        'data': {
          'found': true, 'method': 'create',
          'result': {'itemId': 'persisted-uuid', 'revision': 1, 'created': true},
        },
      };
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse('把报告内容保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final executor = ActionExecutor(
      platform: _Platform(), content: ContentClient(channel: channel));
    final status = await executor.execute(plan);
    expect(status.status, ActionStatus.confirmed);
    expect(status.message, contains('persisted-uuid'));
    expect(key, 'action-' + plan.planId);
    expect(creates, 1);
    executor.dispose();
    messenger.setMockMethodCallHandler(channel, null);
  });
}
