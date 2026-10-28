import 'dart:typed_data';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/s00_workspace_port_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const ch = MethodChannel('dev.omniflow/documents.v1');
  const target = S00WorkspaceTarget(
    module: 'info',
    nativeId: 'source-1',
    logicalPath: 'Config/info-sources.json',
    sourceRevision: 12,
    sourceHash:
        'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
    formatVersion: 'info.v1',
  );
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  const api = S00WorkspacePortClient();
  Map<String, Object?> receipt([String state = 'staged']) => {
    'protocolVersion': 1,
    'protocolFormat': s00WorkspaceProtocolFormat,
    'authorityActivated': false,
    'providerCasGuaranteed': false,
    'authorityState': 'staged',
    'state': state,
  };
  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(ch, (call) async {
      calls.add(call);
      return receipt();
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(ch, null));

  test('target preserves stable domain identity and source hash', () {
    final wire = target.toWire();
    expect(wire.keys.length, 6);
    expect(wire['nativeId'], 'source-1');
    expect(wire['sourceRevision'], 12);
    expect(wire['sourceHash'], 'a' * 64);
  });

  test('every frozen S00 v1 method has matching Dart caller', () async {
    expect(calls, isEmpty);
    await api.grantStatus();
    await api.inspect(target);
    await api.stage(target, Uint8List.fromList([0, 255, 3, 42]));
    await api.commitObservedHead(
      target,
      contentSha256: 'b' * 64,
      expectedParentSha256: 'c' * 64,
      confirmed: true,
    );
    await api.readVerified(target);
    await api.reconcile(target);
    await api.prepareNextEpoch(
      target,
      expectedHeadSha256: 'b' * 64,
      confirmed: true,
    );
    await api.listArchive(target, cursor: '20:${'d' * 64}', limit: 5);
    await api.readHistoricalVersion(target, epoch: 2, localGeneration: 1);
    await api.inspectRecovery(target);
    await api.preserveEvidence(
      target,
      kind: 'stable',
      expectedObservedSha256: 'a' * 64,
      confirmed: true,
    );
    await api.restoreStable(
      target,
      expectedHeadSha256: 'b' * 64,
      confirmed: true,
    );
    await api.dismissPending(
      target,
      kind: 'evidence',
      expectedPendingSha256: 'c' * 64,
      confirmed: true,
    );
    expect(calls.map((c) => c.method), [
      'workspaceGrantStatus',
      'workspaceListSnapshot',
      'workspaceStageImmutable',
      'workspaceCommitObservedHead',
      'workspaceReadVerified',
      'workspaceReconcile',
      'workspacePrepareNextEpoch',
      'workspaceListArchive',
      'workspaceReadHistoricalVersion',
      'workspaceInspectRecovery',
      'workspacePreserveEvidence',
      'workspaceRestoreStable',
      'workspaceDismissPending',
    ]);
    expect((calls[2].arguments as Map)['content'], isA<Uint8List>());
    expect(
      (calls[2].arguments as Map)['content'],
      orderedEquals([0, 255, 3, 42]),
    );
    expect((calls[3].arguments as Map)['contentSha256'], 'b' * 64);
    expect((calls[3].arguments as Map)['expectedParentSha256'], 'c' * 64);
    expect((calls[6].arguments as Map)['expectedHeadSha256'], 'b' * 64);
    expect((calls[7].arguments as Map)['cursor'], '20:${'d' * 64}');
    expect((calls[7].arguments as Map)['limit'], 5);
    expect((calls[8].arguments as Map)['epoch'], 2);
    expect((calls[8].arguments as Map)['localGeneration'], 1);
    expect((calls[10].arguments as Map)['confirmed'], true);
    for (final call in calls.skip(1)) {
      final args = call.arguments as Map;
      for (final field in target.toWire().entries) {
        expect(args[field.key], field.value, reason: call.method);
      }
    }
  });

  test('malformed source identity is refused before any native call', () {
    S00WorkspaceTarget source({
      String module = 'info',
      String nativeId = 'source-1',
      String logicalPath = 'Config/info-sources.json',
      int revision = 12,
      String? hash,
      String format = 'info.v1',
    }) => S00WorkspaceTarget(
      module: module,
      nativeId: nativeId,
      logicalPath: logicalPath,
      sourceRevision: revision,
      sourceHash: hash ?? 'a' * 64,
      formatVersion: format,
    );
    for (final invalid in [
      source(module: ''),
      source(nativeId: ''),
      source(logicalPath: ''),
      source(format: ''),
      source(revision: 0),
      source(revision: -1),
      source(hash: 'fnv123'),
      source(hash: 'A' * 64),
    ]) {
      expect(() => api.inspect(invalid), throwsFormatException);
    }
    expect(calls, isEmpty);
  });

  test(
    'every mutation requires confirmation before invoking native storage',
    () {
      final writes = <Future<Map<String, Object?>> Function()>[
        () => api.commitObservedHead(
          target,
          contentSha256: 'b' * 64,
          confirmed: false,
        ),
        () => api.prepareNextEpoch(
          target,
          expectedHeadSha256: 'b' * 64,
          confirmed: false,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'stable',
          expectedObservedSha256: 'a' * 64,
          confirmed: false,
        ),
        () => api.restoreStable(
          target,
          expectedHeadSha256: 'b' * 64,
          confirmed: false,
        ),
        () => api.dismissPending(
          target,
          kind: 'stage',
          expectedPendingSha256: 'c' * 64,
          confirmed: false,
        ),
      ];
      for (final write in writes) {
        expect(write, throwsStateError);
      }
      expect(calls, isEmpty);
    },
  );

  test(
    'all content and expected observation hashes must be full lowercase SHA',
    () {
      final invalidCalls = <Future<Map<String, Object?>> Function()>[
        () => api.commitObservedHead(
          target,
          contentSha256: 'short',
          confirmed: true,
        ),
        () => api.commitObservedHead(
          target,
          contentSha256: 'b' * 64,
          expectedParentSha256: 'short',
          confirmed: true,
        ),
        () => api.prepareNextEpoch(
          target,
          expectedHeadSha256: 'short',
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'stable',
          expectedObservedSha256: 'short',
          confirmed: true,
        ),
        () => api.restoreStable(
          target,
          expectedHeadSha256: 'short',
          confirmed: true,
        ),
        () => api.dismissPending(
          target,
          kind: 'evidence',
          expectedPendingSha256: 'C' * 64,
          confirmed: true,
        ),
      ];
      for (final invoke in invalidCalls) {
        expect(invoke, throwsFormatException);
      }
      expect(calls, isEmpty);
    },
  );

  test(
    'archive and historical positions respect frozen native bounds',
    () async {
      for (final limit in [0, 21]) {
        expect(
          () => api.listArchive(target, limit: limit),
          throwsFormatException,
        );
      }
      for (final epoch in [0, 513]) {
        expect(
          () => api.readHistoricalVersion(
            target,
            epoch: epoch,
            localGeneration: 1,
          ),
          throwsFormatException,
        );
      }
      for (final generation in [0, 257]) {
        expect(
          () => api.readHistoricalVersion(
            target,
            epoch: 2,
            localGeneration: generation,
          ),
          throwsFormatException,
        );
      }
      expect(calls, isEmpty);
      await api.readHistoricalVersion(target, epoch: 512, localGeneration: 256);
      expect((calls.single.arguments as Map)['epoch'], 512);
      expect((calls.single.arguments as Map)['localGeneration'], 256);
    },
  );

  test(
    'evidence selection distinguishes stable files from named epoch artifacts',
    () async {
      final invalidCalls = <Future<Map<String, Object?>> Function()>[
        () => api.preserveEvidence(
          target,
          kind: 'unknown',
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'stable',
          epoch: 1,
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'stable',
          sourceName: 'head-g1.json',
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'entity_artifact',
          sourceName: 'head-g1.json',
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'entity_artifact',
          epoch: 2,
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'entity_artifact',
          epoch: 513,
          sourceName: 'head-g1.json',
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
        () => api.preserveEvidence(
          target,
          kind: 'entity_artifact',
          epoch: 2,
          sourceName: 'data-../escape',
          expectedObservedSha256: 'a' * 64,
          confirmed: true,
        ),
      ];
      for (final invoke in invalidCalls) {
        expect(invoke, throwsFormatException);
      }
      expect(calls, isEmpty);
      final name = 'data-r257-${'d' * 64}.blob';
      await api.preserveEvidence(
        target,
        kind: 'entity_artifact',
        epoch: 2,
        sourceName: name,
        expectedObservedSha256: 'd' * 64,
        confirmed: true,
      );
      final args = calls.single.arguments as Map;
      expect(args['epoch'], 2);
      expect(args['sourceName'], name);
      expect(args['expectedObservedSha256'], 'd' * 64);
      expect(args['confirmed'], true);
    },
  );

  test('only stage and evidence hints can be dismissed', () async {
    for (final kind in ['archive', 'commit', 'restore', 'unknown']) {
      expect(
        () => api.dismissPending(
          target,
          kind: kind,
          expectedPendingSha256: 'c' * 64,
          confirmed: true,
        ),
        throwsFormatException,
      );
    }
    expect(calls, isEmpty);
    for (final kind in ['stage', 'evidence']) {
      await api.dismissPending(
        target,
        kind: kind,
        expectedPendingSha256: 'c' * 64,
        confirmed: true,
      );
    }
    expect(calls.map((c) => (c.arguments as Map)['kind']), [
      'stage',
      'evidence',
    ]);
  });

  test('wrong protocol or fake file_primary receipt fails closed', () async {
    for (final bad in [
      {'protocolVersion': 2},
      {'protocolFormat': 'not-v1'},
      {'authorityActivated': true},
      {'providerCasGuaranteed': true},
      {'authorityState': 'file_primary'},
    ]) {
      messenger.setMockMethodCallHandler(
        ch,
        (call) async => {...receipt(), ...bad},
      );
      await expectLater(
        const S00WorkspacePortClient().grantStatus(),
        throwsFormatException,
      );
    }
    for (final key in [
      'protocolVersion',
      'protocolFormat',
      'authorityActivated',
      'providerCasGuaranteed',
    ]) {
      messenger.setMockMethodCallHandler(
        ch,
        (call) async => receipt()..remove(key),
      );
      await expectLater(api.grantStatus(), throwsFormatException);
    }
    for (final invalid in <Object?>[
      null,
      [],
      <Object?, Object?>{1: 'bad-key'},
    ]) {
      messenger.setMockMethodCallHandler(ch, (call) async => invalid);
      await expectLater(api.grantStatus(), throwsFormatException);
    }
  });

  test('permission error is not hidden by adapter', () async {
    for (final code in [
      'PERMISSION_REVOKED',
      'ARCHIVE_ANCHOR_PENDING',
      'UNTRACKED_STABLE_FILE',
      'EVIDENCE_CHANGED',
    ]) {
      messenger.setMockMethodCallHandler(ch, (call) async {
        throw PlatformException(
          code: code,
          details: {'preserveOriginalFiles': true, 'retryAutomatically': false},
        );
      });
      await expectLater(
        api.inspectRecovery(target),
        throwsA(
          isA<PlatformException>()
              .having((error) => error.code, 'code', code)
              .having((error) => error.details, 'details', {
                'preserveOriginalFiles': true,
                'retryAutomatically': false,
              }),
        ),
      );
    }
  });
}
