import 'dart:typed_data';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/workspace_file_port_v1.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  const target = WorkspaceFileTargetV1(
    module: 'home', nativeId: 'home-layout',
    logicalPath: 'Config/home-layout.json',
    sourceRevision: 5,
    sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
    formatVersion: 'home.v1',
  );
  const port = WorkspaceFilePortV1Client();

  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return {
        'state': 'staged',
        'authorityState': 'legacy_authority',
        'providerCasGuaranteed': false,
      };
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('read-only inventory and source ID require no background SAF calls', () async {
    expect(calls, isEmpty);
    await port.grantStatus();
    await port.listSnapshot(target);
    await port.archiveInventory(target);
    await port.orphanInventory(target, offset: 24);
    expect(calls.map((c) => c.method), [
      'workspaceGrantStatus',
      'workspaceListSnapshot',
      'workspaceArchiveInventory',
      'workspaceOrphanInventory',
    ]);
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['nativeId'], 'home-layout');
    expect(args['offset'], 24);
    expect(args['sourceHash'], target.sourceHash);
  });

  test('stage sends bytes, original native ID and exact source revision', () async {
    final bytes = Uint8List.fromList([0, 1, 2, 255]);
    final result = await port.stageImmutable(target, bytes);
    expect(result['authorityState'], 'legacy_authority');
    expect(calls.single.method, 'workspaceStageImmutable');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['sourceRevision'], 5);
    expect((args['content'] as Uint8List), orderedEquals([0, 1, 2, 255]));
  });

  test('orphan inspection and preserve are explicit, no head action', () async {
    const name = 'data-r5-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.blob';
    await port.inspectOrphan(target, name);
    await port.reviewOrphan(target,
      stageName: name, expectedSha256: target.sourceHash,
      expectedHeadSha256: null, expectedStableSha256: null,
      decision: 'preserve_evidence', confirmed: true,
    );
    expect(calls.map((c) => c.method), [
      'workspaceInspectOrphan', 'workspaceReviewOrphan',
    ]);
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['decision'], 'preserve_evidence');
    expect(args['confirmed'], true);
    expect(args['expectedHeadSha256'], null);
  });

  test('head replay and archive seal require a new confirmation', () async {
    await port.resumePendingHead(target,
      expectedContentSha256: target.sourceHash,
      expectedParentSha256: null, confirmed: false);
    await port.sealHistorySegment(target,
      expectedHeadSha256: target.sourceHash, confirmed: true);
    expect(calls.map((c) => c.method), [
      'workspaceResumePendingHead', 'workspaceSealHistorySegment',
    ]);
    expect((calls.first.arguments as Map)['confirmed'], false);
    expect((calls.last.arguments as Map)['confirmed'], true);
  });

  test('archive page verification remains read-only', () async {
    await port.verifyArchivedSegment(target, 2);
    expect(calls.single.method, 'workspaceVerifyArchivedSegment');
    expect((calls.single.arguments as Map)['segment'], 2);
  });

  test('Provider failure is propagated, never rewritten as success', () async {
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(code: 'ARCHIVE_STAGE_CORRUPT');
    });
    await expectLater(port.archiveInventory(target),
      throwsA(isA<PlatformException>().having(
        (e) => e.code, 'code', 'ARCHIVE_STAGE_CORRUPT')));
  });
}
