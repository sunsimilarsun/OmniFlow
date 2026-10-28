import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/actions/action_core.dart';
import 'package:omniflow/src/actions/action_engine.dart';
import 'package:omniflow/src/content/documents_workspace_client.dart';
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

  test('file save verifies the same identity after a lost reply', () async {
    const channel = MethodChannel('dev.omniflow/documents.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    var writes = 0, reads = 0;
    Map<dynamic, dynamic>? attempted;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      if (call.method == 'createPrimaryNote') {
        writes++;
        attempted = args;
        throw PlatformException(code: 'WRITE_UNCERTAIN');
      }
      expect(call.method, 'readPrimaryNote');
      reads++;
      expect(args['itemId'], attempted!['itemId']);
      return {
        'state': 'file_primary', 'authority': 'file',
        'itemId': attempted!['itemId'], 'revision': 1,
        'commitSha256': 'verified-head-sha',
      };
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse('把报告内容保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final executor = ActionExecutor(platform: _Platform(),
        documents: const DocumentsWorkspaceClient(channel: channel));
    final status = await executor.execute(plan, createdAt: 1793180000000);
    final id = attempted!['itemId'] as String;
    expect(RegExp(
      r'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$',
    ).hasMatch(id), isTrue);
    expect(attempted!['createdAt'], 1793180000000);
    expect(attempted!['title'], '报告内容');
    expect(attempted!['body'], '报告内容');
    expect(attempted!['tags'], isEmpty);
    expect(status.status, ActionStatus.confirmed);
    expect(status.receiptKey, 'file-note:$id');
    expect((await executor.recoverFileNoteReceipt(status.receiptKey!)).status,
        ActionStatus.confirmed);
    expect(writes, 1);
    expect(reads, 2);
    executor.dispose();
  });

  test('missing file grant is an explicit failure, not an old Room fallback', () async {
    const channel = MethodChannel('dev.omniflow/documents.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    var writes = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      writes++;
      expect(call.method, 'createPrimaryNote');
      throw PlatformException(code: 'UNCONFIGURED');
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse('把报告内容保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final status = await ActionExecutor(
      documents: const DocumentsWorkspaceClient(channel: channel),
    ).execute(plan);
    expect(status.status, ActionStatus.failed);
    expect(status.message, contains('授权'));
    expect(writes, 1);
  });

  test('uncertain file save never automatically retries', () async {
    const channel = MethodChannel('dev.omniflow/documents.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    var writes = 0, reads = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'createPrimaryNote') {
        writes++;
        throw PlatformException(code: 'WRITE_UNCERTAIN');
      }
      expect(call.method, 'readPrimaryNote');
      reads++;
      throw PlatformException(code: 'PRIMARY_NOTE_MISSING');
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse('把报告内容保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final executor = ActionExecutor(
      documents: const DocumentsWorkspaceClient(channel: channel));
    final status = await executor.execute(plan);
    expect(status.status, ActionStatus.unknown);
    expect(status.receiptKey, startsWith('file-note:'));
    expect((await executor.recoverFileNoteReceipt(status.receiptKey!)).status,
        ActionStatus.unknown);
    expect(writes, 1);
    expect(reads, 2);
  });

  test('web link save writes literal Markdown link, not a B05 WEB row', () async {
    const channel = MethodChannel('dev.omniflow/documents.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    var writes = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'createPrimaryNote');
      final args = call.arguments as Map;
      writes++;
      expect(args['title'], 'example.com');
      expect(args['body'], 'https://example.com/a');
      expect(args['tags'], ['saved-link']);
      return {
        'state': 'file_primary', 'authority': 'file',
        'itemId': args['itemId'], 'revision': 1,
        'commitSha256': 'sha-value',
      };
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse(
          '把https://example.com/a保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final status = await ActionExecutor(
        documents: const DocumentsWorkspaceClient(channel: channel))
        .execute(plan);
    expect(status.status, ActionStatus.confirmed);
    expect(status.receiptKey, startsWith('file-note:'));
    expect(writes, 1);
  });

  test('empty provider SHA cannot be reported as confirmed', () async {
    const channel = MethodChannel('dev.omniflow/documents.v1');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'createPrimaryNote');
      final args = call.arguments as Map;
      return {
        'state': 'file_primary', 'authority': 'file',
        'itemId': args['itemId'], 'revision': 1,
        'commitSha256': '',
      };
    });
    final plan = ActionRegistry().prepare(
      const DeterministicActionParser().parse('把报告内容保存为笔记'),
      apps: const [], rules: const [], clock: clock);
    final status = await ActionExecutor(
        documents: const DocumentsWorkspaceClient(channel: channel))
        .execute(plan);
    expect(status.status, ActionStatus.unknown);
    expect(status.receiptKey, startsWith('file-note:'));
  });


}
