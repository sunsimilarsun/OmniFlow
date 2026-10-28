import 'dart:typed_data';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/workspace_storage_port_v1_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  final digest = List<String>.filled(64, 'a').join();
  final secondDigest = List<String>.filled(64, 'b').join();
  late WorkspacePortTargetV1 target;
  const client = WorkspaceStoragePortV1Client();

  Map<String, Object?> validReceipt([String state = 'staged']) => {
        'protocolVersion': 1,
        'protocolFormat': 'omniflow.workspace-port.v1',
        'authorityState': state,
        'authorityActivated': false,
        'providerCasGuaranteed': false,
        'state': 'observed_only',
      };

  setUp(() {
    calls.clear();
    target = WorkspacePortTargetV1(
      module: 'home',
      nativeId: 'home-layout',
      logicalPath: 'Config/home-layout.json',
      sourceRevision: 5,
      sourceHash: digest,
      formatVersion: 'home.v1',
    );
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return validReceipt();
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('target keeps all six source fields, rejects malformed revision/hash', () {
    expect(target.arguments.keys.toSet(), {
      'module', 'nativeId', 'logicalPath',
      'sourceRevision', 'sourceHash', 'formatVersion',
    });
    expect(target.arguments['sourceRevision'], 5);
    expect(target.arguments['sourceHash'], digest);
    expect(
      () => WorkspacePortTargetV1(
        module: 'home', nativeId: 'home-layout',
        logicalPath: 'Config/home-layout.json',
        sourceRevision: 0, sourceHash: digest, formatVersion: 'home.v1',
      ), throwsFormatException,
    );
    expect(
      () => WorkspacePortTargetV1(
        module: 'home', nativeId: 'home-layout',
        logicalPath: 'Config/home-layout.json',
        sourceRevision: 1, sourceHash: 'wrong', formatVersion: 'home.v1',
      ), throwsFormatException,
    );
  });

  test('read-only methods do not run until explicitly invoked', () async {
    expect(calls, isEmpty);
    await client.grantStatus();
    await client.listSnapshot(target);
    await client.reconcile(target);
    await client.readVerified(target);
    await client.inspectRecovery(target);
    expect(calls.map((e) => e.method), [
      'workspaceGrantStatus',
      'workspaceListSnapshot',
      'workspaceReconcile',
      'workspaceReadVerified',
      'workspaceInspectRecovery',
    ]);
    expect((calls.last.arguments as Map)['nativeId'], 'home-layout');
  });

  test('stage sends byte-accurate Uint8List, not text or JSON guess', () async {
    final bytes = Uint8List.fromList([0, 255, 3, 42]);
    final result = await client.stageImmutable(target, bytes);
    expect(result['authorityActivated'], false);
    expect(calls.single.method, 'workspaceStageImmutable');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['sourceRevision'], 5);
    expect(args['content'], isA<Uint8List>());
    expect(args['content'], orderedEquals([0, 255, 3, 42]));
  });

  test('head commit requires explicit confirmation and both hashes', () async {
    expect(
      () => client.commitObservedHead(
        target, contentSha256: digest, expectedParentSha256: null,
        confirmed: false),
      throwsStateError,
    );
    expect(calls, isEmpty);
    await client.commitObservedHead(target,
      contentSha256: digest, expectedParentSha256: secondDigest,
      confirmed: true);
    expect(calls.single.method, 'workspaceCommitObservedHead');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['expectedParentSha256'], secondDigest);
    expect(args['contentSha256'], digest);
    expect(args['confirmed'], true);
  });

  test('prepare epoch 257 remains confirmation-gated', () async {
    await client.prepareNextEpoch(
      target, expectedHeadSha256: digest, confirmed: true);
    expect(calls.single.method, 'workspacePrepareNextEpoch');
    expect((calls.single.arguments as Map)['expectedHeadSha256'], digest);
    expect((calls.single.arguments as Map)['confirmed'], true);
  });

  test('archive paging transmits snapshot-bound cursor untouched', () async {
    await client.listArchive(target, cursor: '20:$digest', limit: 20);
    expect(calls.single.method, 'workspaceListArchive');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['cursor'], '20:$digest');
    expect(args['limit'], 20);
    expect(
      () => client.listArchive(target, limit: 21), throwsFormatException);
    expect(calls.length, 1);
  });

  test('historical version read keeps epoch and local generation distinct', () async {
    await client.readHistoricalVersion(target, epoch: 2, localGeneration: 1);
    expect(calls.single.method, 'workspaceReadHistoricalVersion');
    final args = calls.single.arguments as Map;
    expect(args['epoch'], 2);
    expect(args['localGeneration'], 1);
    expect((2 - 1) * 256 + 1, 257);
    expect(() => client.readHistoricalVersion(
      target, epoch: 513, localGeneration: 1), throwsFormatException);
  });

  test('evidence preservation carries exact observed SHA and consent', () async {
    await client.preserveEvidence(target,
      kind: 'entity_artifact', epoch: 2,
      sourceName: 'data-r257-$digest.blob',
      expectedObservedSha256: digest, confirmed: true);
    expect(calls.single.method, 'workspacePreserveEvidence');
    final args = calls.single.arguments as Map;
    expect(args['sourceName'], 'data-r257-$digest.blob');
    expect(args['expectedObservedSha256'], digest);
    expect(args['epoch'], 2);
    expect(args['confirmed'], true);
  });

  test('stable-preserve forbids passing artifact names and auto-confirm', () async {
    expect(() => client.preserveEvidence(
      target, kind: 'stable', epoch: 1,
      sourceName: 'head-g1.json',
      expectedObservedSha256: digest, confirmed: true),
      throwsFormatException);
    expect(() => client.preserveEvidence(
      target, kind: 'stable', epoch: null, sourceName: null,
      expectedObservedSha256: digest, confirmed: false),
      throwsStateError);
    expect(calls, isEmpty);
  });

  test('restore creates only a missing stable path, never blind overwrite', () async {
    await client.restoreStable(
      target, expectedHeadSha256: digest, confirmed: true);
    expect(calls.single.method, 'workspaceRestoreStable');
    expect((calls.single.arguments as Map)['expectedHeadSha256'], digest);
    expect(() => client.restoreStable(
      target, expectedHeadSha256: digest, confirmed: false),
      throwsStateError);
    expect(calls.length, 1);
  });

  test('dismissPending allows only stage/evidence private hints', () async {
    expect(() => client.dismissPending(
      target, kind: 'archive', expectedPendingSha256: digest,
      confirmed: true), throwsFormatException);
    await client.dismissPending(target,
      kind: 'stage', expectedPendingSha256: digest, confirmed: true);
    expect(calls.single.method, 'workspaceDismissPending');
    final args = calls.single.arguments as Map;
    expect(args['kind'], 'stage');
    expect(args['expectedPendingSha256'], digest);
    expect(args['confirmed'], true);
  });

  test('native version mismatch and false success are refused', () async {
    for (final bad in <Map<String, Object?>>[
      {...validReceipt(), 'protocolVersion': 2},
      {...validReceipt(), 'protocolFormat': 'omniflow.workspace-port.v2'},
      {...validReceipt(), 'authorityActivated': true},
      {...validReceipt(), 'authorityState': 'file_primary'},
      {...validReceipt(), 'providerCasGuaranteed': true},
      {...validReceipt()}..remove('protocolVersion'),
    ]) {
      calls.clear();
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        return bad;
      });
      await expectLater(client.reconcile(target), throwsFormatException);
      expect(calls.single.method, 'workspaceReconcile');
    }
  });

  test('SAF and interrupted-write PlatformException remain untouched', () async {
    for (final code in ['PERMISSION_REVOKED', 'ARCHIVE_ANCHOR_PENDING',
      'UNTRACKED_STABLE_FILE', 'EVIDENCE_CHANGED']) {
      messenger.setMockMethodCallHandler(channel, (_) async {
        throw PlatformException(
          code: code, message: 'SAF failed',
          details: {'retryAutomatically': false, 'preserveOriginalFiles': true},
        );
      });
      await expectLater(client.inspectRecovery(target),
        throwsA(isA<PlatformException>().having((e) => e.code, 'code', code)));
    }
  });
}
