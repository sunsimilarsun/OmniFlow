import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/workspace_recovery_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  final a = List<String>.filled(64, 'a').join();
  final b = List<String>.filled(64, 'b').join();
  final target = WorkspaceRecoveryTarget(
    module: 'b05',
    nativeId: '550e8400-e29b-41d4-a716-446655440000',
    logicalPath: 'Notes/note-550e8400-e29b-41d4-a716-446655440000.md',
    sourceRevision: 256, sourceHash: a, formatVersion: 'note.v2',
  );

  Map<String, Object?> safeResponse(String state) => {
    'protocolVersion': 1,
    'protocolFormat': 'omniflow.workspace-port.v1',
    'authorityState': 'staged',
    'authorityActivated': false,
    'providerCasGuaranteed': false,
    'state': state,
  };

  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return safeResponse(call.method);
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('inspect and paged archive are read-only, bounded and identity-stable', () async {
    const api = WorkspaceRecoveryClient();
    await api.inspect(target);
    await api.archive(target, cursor: '5:' + b, limit: 20);
    expect(calls.map((c) => c.method), [
      'workspaceInspectRecovery', 'workspaceListArchive',
    ]);
    final req = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(req['nativeId'], target.nativeId);
    expect(req['sourceHash'], a);
    expect(req['cursor'], '5:' + b);
    expect(req['limit'], 20);
    expect(() => api.archive(target, limit: 21), throwsFormatException);
  });

  test('no user approval means confirmed false, never implicitly true', () async {
    const api = WorkspaceRecoveryClient();
    await api.prepareNextEpoch(target,
      expectedHeadSha256: b, confirmed: false,
    );
    expect(calls.single.method, 'workspacePrepareNextEpoch');
    expect((calls.single.arguments as Map)['confirmed'], isFalse);
  });

  test('prepare archive and restore stable carry exact expected SHA', () async {
    const api = WorkspaceRecoveryClient();
    await api.prepareNextEpoch(target,
      expectedHeadSha256: b, confirmed: true,
    );
    await api.restoreStable(target,
      expectedHeadSha256: b, confirmed: true,
    );
    expect(calls.map((x) => x.method), [
      'workspacePrepareNextEpoch', 'workspaceRestoreStable',
    ]);
    for (final call in calls) {
      expect((call.arguments as Map)['expectedHeadSha256'], b);
      expect((call.arguments as Map)['confirmed'], isTrue);
    }
  });

  test('raw evidence uses native stable and entity_artifact selectors', () async {
    const api = WorkspaceRecoveryClient();
    await api.preserveEvidence(target,
        kind: 'stable', expectedObservedSha256: b, confirmed: true);
    await api.preserveEvidence(target,
        kind: 'entity_artifact', epoch: 2,
        sourceName: 'data-r257-' + b + '.blob',
        expectedObservedSha256: b, confirmed: true);
    expect(calls.map((x) => x.method), [
      'workspacePreserveEvidence', 'workspacePreserveEvidence',
    ]);
    final stable = (calls.first.arguments as Map);
    expect(stable.containsKey('epoch'), isFalse);
    expect(stable.containsKey('sourceName'), isFalse);
    expect(stable['kind'], 'stable');
    final file = (calls.last.arguments as Map);
    expect(file['epoch'], 2);
    expect(file['kind'], 'entity_artifact');
    expect(file['sourceName'], 'data-r257-' + b + '.blob');
    expect(file['expectedObservedSha256'], b);
  });

  test('only stage/evidence hints can be dismissed; source never deleted', () async {
    const api = WorkspaceRecoveryClient();
    await api.dismissPending(target,
        kind: 'stage', expectedPendingSha256: b, confirmed: true);
    expect((calls.single.arguments as Map)['kind'], 'stage');
    expect(() => api.dismissPending(target,
        kind: 'archive', expectedPendingSha256: b, confirmed: true),
        throwsFormatException);
    expect(calls.length, 1);
  });

  test('rejects forged success, unsupported schema and invalid hashes', () async {
    const api = WorkspaceRecoveryClient();
    messenger.setMockMethodCallHandler(channel, (_) async => {
      ...safeResponse('observed_head'),
      'authorityActivated': true,
      'authorityState': 'file_primary',
    });
    await expectLater(api.inspect(target), throwsFormatException);
    messenger.setMockMethodCallHandler(channel, (_) async => {
      ...safeResponse('staged'), 'protocolVersion': 2,
    });
    await expectLater(api.inspect(target), throwsFormatException);
    expect(() => api.restoreStable(target,
      expectedHeadSha256: 'not-a-sha', confirmed: true),
      throwsFormatException);
  });

  test('typed API never swallows native SAF permission failures', () async {
    const api = WorkspaceRecoveryClient();
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(code: 'PERMISSION_REVOKED', details: {
        'errorGroup': 'permission', 'retryAutomatically': false,
      });
    });
    await expectLater(api.inspect(target),
        throwsA(isA<PlatformException>()
            .having((e) => e.code, 'code', 'PERMISSION_REVOKED')));
  });
}
