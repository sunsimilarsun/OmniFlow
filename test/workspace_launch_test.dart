import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/workspace/workspace_bridge.dart';
import 'package:omniflow/src/workspace/workspace_launch.dart';

class _Mailbox implements WorkspaceLaunchTransport {
  WorkspaceLaunch? pending;
  int revision = 0;
  final acknowledged = <String>[];
  bool readFails = false;
  bool ackFailsOnce = false;
  bool neverAcknowledges = false;
  void Function()? afterAck;

  WorkspaceLaunch offer(WorkspaceDestination target,
      {String? contentItemId, String? aiInput}) =>
      pending = WorkspaceLaunch(
      requestId: 'fixture:${++revision}', destination: target,
      contentItemId: contentItemId, aiInput: aiInput);

  @override
  Future<WorkspaceLaunch?> readPending() async {
    if (readFails) throw StateError('fixture');
    return pending;
  }

  @override
  Future<bool> acknowledge(String requestId) async {
    acknowledged.add(requestId);
    if (ackFailsOnce) {
      ackFailsOnce = false;
      throw StateError('lost reply');
    }
    if (neverAcknowledges) return false;
    final ok = pending?.requestId == requestId;
    if (ok) pending = null;
    afterAck?.call();
    return ok;
  }
}

void main() {
  test('known destinations match existing/native wire names', () {
    expect(WorkspaceDestination.fromWire(null), WorkspaceDestination.settings);
    expect(WorkspaceDestination.fromWire('search_config'), WorkspaceDestination.searchConfig);
    expect(WorkspaceDestination.fromWire('info_hub'), WorkspaceDestination.infoHub);
    expect(WorkspaceDestination.fromWire('action_hub'), WorkspaceDestination.actionHub);
    expect(WorkspaceDestination.fromWire('ai_handoff'), WorkspaceDestination.aiHandoff);
    expect(WorkspaceDestination.fromWire('content_detail'), WorkspaceDestination.contentDetail);
    expect(WorkspaceDestination.fromWire('todos'), WorkspaceDestination.todos);
    expect(WorkspaceDestination.fromWire('mail'), WorkspaceDestination.retiredMail);
    expect(WorkspaceDestination.fromWire('file:///x'), WorkspaceDestination.unsupported);
  });

  test('only versioned bounded request envelopes are accepted', () {
    final value = WorkspaceLaunch.parse({
      'schemaVersion': 1, 'requestId': 'abc-123:1', 'destination': 'search_config',
    });
    expect(value.destination, WorkspaceDestination.searchConfig);
    for (final raw in <Object?>[
      null, {}, {'schemaVersion': 2},
      {'schemaVersion': 1, 'requestId': ':1', 'destination': 'settings'},
      {'schemaVersion': 1, 'requestId': 'a:0', 'destination': 'settings'},
      {'schemaVersion': 1, 'requestId': 'a:1', 'destination': 1},
      {'schemaVersion': 1, 'requestId': '${List.filled(95, 'x').join()}:1', 'destination': 'settings'},
    ]) {
      expect(() => WorkspaceLaunch.parse(raw), throwsFormatException);
    }
  });

  test('content detail carries exact UUID, never a title or ambient search', () {
    const id = '123e4567-e89b-12d3-a456-426614174000';
    final launch = WorkspaceLaunch.parse({
      'schemaVersion': 1, 'requestId': 'content:1', 'destination': 'content_detail',
      'contentItemId': id,
    });
    expect(launch.destination, WorkspaceDestination.contentDetail);
    expect(launch.contentItemId, id);
    for (final raw in <Map<String, Object?>>[
      {'schemaVersion': 1, 'requestId': 'content:1', 'destination': 'content_detail'},
      {'schemaVersion': 1, 'requestId': 'content:1', 'destination': 'content_detail',
       'contentItemId': '../arbitrary'},
      {'schemaVersion': 1, 'requestId': 'content:1', 'destination': 'settings',
       'contentItemId': id},
    ]) {
      expect(() => WorkspaceLaunch.parse(raw), throwsFormatException);
    }
  });

  test('AI mailbox accepts only explicit bounded text on its own route', () {
    const text = '打开微信\n请解释这句话';
    final launch = WorkspaceLaunch.parse({
      'schemaVersion': 1, 'requestId': 'native:7',
      'destination': 'ai_handoff', 'aiInput': text,
    });
    expect(launch.destination, WorkspaceDestination.aiHandoff);
    expect(launch.aiInput, text);
    final empty = WorkspaceLaunch.parse({
      'schemaVersion': 1, 'requestId': 'native:8',
      'destination': 'ai_handoff',
    });
    expect(empty.aiInput, isNull);
    for (final raw in <Map<String, Object?>>[
      {'schemaVersion': 1, 'requestId': 'native:9', 'destination': 'settings',
       'aiInput': text},
      {'schemaVersion': 1, 'requestId': 'native:9', 'destination': 'ai_handoff',
       'aiInput': '  '},
      {'schemaVersion': 1, 'requestId': 'native:9', 'destination': 'ai_handoff',
       'aiInput': List.filled(16001, 'x').join()},
      {'schemaVersion': 1, 'requestId': 'native:9', 'destination': 'ai_handoff',
       'aiInput': 'abc\u0000def'},
    ]) {
      expect(() => WorkspaceLaunch.parse(raw), throwsFormatException);
    }
  });

  test('todo identity is optional but scoped and validated', () {
    const id = '123e4567-e89b-12d3-a456-426614174000';
    final envelope = <String, Object?>{
      'schemaVersion': 1, 'requestId': 'home:1', 'destination': 'todos',
      'todoItemId': id,
    };
    expect(WorkspaceLaunch.parse(envelope).todoItemId, id);
    expect(WorkspaceLaunch.parse({...envelope, 'todoItemId': null}).todoItemId, isNull);
    expect(() => WorkspaceLaunch.parse({...envelope, 'todoItemId': '../title'}), throwsFormatException);
    expect(() => WorkspaceLaunch.parse({...envelope, 'destination': 'settings'}), throwsFormatException);
  });

  test('AI launch delivers original text without duplicate navigation', () async {
    final transport = _Mailbox()..offer(
      WorkspaceDestination.aiHandoff, aiInput: '圆锥曲线是什么？');
    final delivered = <WorkspaceLaunch>[];
    final pump = WorkspaceLaunchPump(
      transport: transport, navigate: (_) async => false,
      navigateLaunch: (value) async { delivered.add(value); return true; },
      onFailure: () => fail('navigation failed'),
    );
    await pump.start(null);
    expect(delivered.single.aiInput, '圆锥曲线是什么？');
    expect(transport.pending, isNull);
  });

  test('latest content item is delivered atomically to workspace navigator', () async {
    const id = '123e4567-e89b-12d3-a456-426614174000';
    final transport = _Mailbox()..offer(WorkspaceDestination.contentDetail, contentItemId:id);
    final delivered = <WorkspaceLaunch>[];
    final pump = WorkspaceLaunchPump(
      transport: transport, navigate: (_) async => false,
      navigateLaunch: (value) async { delivered.add(value); return true; },
      onFailure: () => fail('navigation must not fail'),
    );
    await pump.start(null);
    expect(delivered.single.contentItemId, id);
    expect(transport.pending, isNull);
  });

  test('all native notifications have bounded destination mappings', () {
    expect(WorkspaceBridge.destinationForCallback('openSearchConfigFromNative'),
        WorkspaceDestination.searchConfig);
    expect(WorkspaceBridge.destinationForCallback('openMailFromNative'),
        WorkspaceDestination.retiredMail);
    expect(WorkspaceBridge.destinationForCallback('openActionHubFromNative'),
        WorkspaceDestination.actionHub);
    expect(WorkspaceBridge.destinationForCallback('openAiHandoffFromNative'),
        WorkspaceDestination.aiHandoff);
    expect(WorkspaceBridge.destinationForCallback('openContentDetailFromNative'),
        WorkspaceDestination.contentDetail);
    expect(WorkspaceBridge.destinationForCallback('openTodosFromNative'),
        WorkspaceDestination.todos);
    expect(WorkspaceBridge.destinationForCallback('runShell'), isNull);
  });

  test('rendered initial root is ACKed without navigation replay', () async {
    final transport = _Mailbox();
    final initial = transport.offer(WorkspaceDestination.searchConfig);
    final navigated = <WorkspaceDestination>[];
    final pump = WorkspaceLaunchPump(transport: transport,
      navigate: (d) async { navigated.add(d); return true; },
      onFailure: () => fail('unexpected failure'));
    await pump.start(initial);
    expect(navigated, isEmpty);
    expect(transport.pending, isNull);
    expect(transport.acknowledged, [initial.requestId]);
  });

  test('latest request before navigator attachment is retained', () async {
    final transport = _Mailbox();
    final initial = transport.offer(WorkspaceDestination.settings);
    final navigated = <WorkspaceDestination>[];
    final pump = WorkspaceLaunchPump(transport: transport,
      navigate: (d) async { navigated.add(d); return true; }, onFailure: () => fail('failure'));
    await pump.requestDrain(); // Early native notification: no attached root yet.
    transport.offer(WorkspaceDestination.infoHub);
    await pump.start(initial);
    expect(navigated, [WorkspaceDestination.infoHub]);
    expect(transport.pending, isNull);
  });

  test('request arriving during navigation survives stale ACK', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.settings);
    final navigated = <WorkspaceDestination>[];
    final pump = WorkspaceLaunchPump(transport: transport, navigate: (d) async {
      navigated.add(d);
      if (navigated.length == 1) transport.offer(WorkspaceDestination.searchConfig);
      return true;
    }, onFailure: () => fail('failure'));
    await pump.start(null);
    expect(navigated, [WorkspaceDestination.settings, WorkspaceDestination.searchConfig]);
    expect(transport.pending, isNull);
  });

  test('concurrent wakeups share a drain and do not duplicate navigation', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.infoHub);
    final gate = Completer<bool>();
    final entered = Completer<void>();
    var count = 0;
    final pump = WorkspaceLaunchPump(transport: transport, navigate: (_) {
      count++;
      if (!entered.isCompleted) entered.complete();
      return gate.future;
    }, onFailure: () => fail('failure'));
    final start = pump.start(null);
    await entered.future;
    final first = pump.requestDrain();
    final second = pump.requestDrain();
    expect(identical(first, second), isTrue);
    gate.complete(true);
    await Future.wait([start, first, second]);
    expect(count, 1);
  });

  test('lost ACK can retry without navigating twice', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.searchConfig)..ackFailsOnce = true;
    var navigationCount = 0;
    var failures = 0;
    final pump = WorkspaceLaunchPump(transport: transport, navigate: (_) async {
      navigationCount++; return true;
    }, onFailure: () => failures++);
    await pump.start(null);
    expect(failures, 1);
    expect(transport.pending, isNotNull);
    await pump.requestDrain();
    expect(navigationCount, 1);
    expect(transport.pending, isNull);
  });

  test('navigation failure does not ACK or lose the pending request', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.searchConfig);
    var ready = false;
    var failures = 0;
    final pump = WorkspaceLaunchPump(transport: transport,
      navigate: (_) async => ready, onFailure: () => failures++);
    await pump.start(null);
    expect(failures, 1);
    expect(transport.acknowledged, isEmpty);
    ready = true;
    await pump.requestDrain();
    expect(transport.pending, isNull);
  });

  test('transport errors do not poll in a tight loop', () async {
    final transport = _Mailbox()..readFails = true;
    var failures = 0;
    final pump = WorkspaceLaunchPump(transport: transport,
      navigate: (_) async => true, onFailure: () => failures++);
    await pump.start(null);
    expect(failures, 1);
    transport.readFails = false;
    transport.offer(WorkspaceDestination.infoHub);
    await pump.requestDrain();
    expect(transport.pending, isNull);
  });

  test('broken host refusing every ACK is bounded', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.settings)..neverAcknowledges = true;
    var failures = 0;
    var navigationCount = 0;
    final pump = WorkspaceLaunchPump(transport: transport, navigate: (_) async {
      navigationCount++; return true;
    }, onFailure: () => failures++);
    await pump.start(null);
    expect(navigationCount, 1);
    expect(failures, 1);
    expect(transport.acknowledged.length, 16);
  });

  test('disposed pump never navigates or ACKs a new request', () async {
    final transport = _Mailbox()..offer(WorkspaceDestination.settings);
    final pump = WorkspaceLaunchPump(transport: transport,
      navigate: (_) async => throw StateError('must not navigate'),
      onFailure: () => fail('must not notify disposed UI'));
    pump.dispose();
    await pump.start(null);
    await pump.requestDrain();
    expect(transport.acknowledged, isEmpty);
  });
}
