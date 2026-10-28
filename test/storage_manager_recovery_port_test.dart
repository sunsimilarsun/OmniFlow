import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_recovery_port.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';

const channel = MethodChannel('dev.omniflow/documents.v1');
const target = StorageRecoveryTarget(
  module: 'notes', nativeId: 'legacy-stable-id',
  logicalPath: 'Notes/note-legacy-stable-id.md',
  sourceRevision: 257, formatVersion: 'note.v2',
  sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
);
final a = List<String>.filled(64, 'a').join();
final b = List<String>.filled(64, 'b').join();
final c = List<String>.filled(64, 'c').join();

Map<String, Object?> wrapped(Map<String, Object?> fields) => {
  'protocolVersion': 1, 'protocolFormat': 'omniflow.workspace-port.v1',
  'authorityActivated': false, 'providerCasGuaranteed': false, ...fields,
};

Map<String, Object?> grant() => wrapped({
  'state': 'available', 'authority': 'none', 'workspaceId': 'root',
  'directoryCanCreate': true,
  'logicalRoots': [{'name': 'Notes', 'exists': true}],
  'lazyCreation': true, 'internalLedgerExists': true,
});

Map<String, Object?> inspection() => wrapped({
  'state': 'conflict', 'authorityState': 'conflict',
  'module': 'notes', 'nativeId': 'legacy-stable-id',
  'sourceRevision': 257, 'sourceHash': a,
  'destinationLogicalPath': 'Notes/note-legacy-stable-id.md',
  'destinationHash': b, 'fileFormatVersion': 'note.v2',
  'checkedAt': 1793120000000,
  'lastErrorCode': 'STABLE_CHANGED_CONFLICT',
  'headSha256': a, 'generation': 1,
  'headCurrentSourceRevision': 257,
  'sourceRevisionChecked': false, 'stableFilePresent': true,
  'stableObservedSha256': b,
  'pendingRecovery': false, 'stageCount': 257, 'headCount': 257,
  'truncated': false, 'fileObservationMatchesHead': false,
  'actions': [
    'preserve_evidence', 'manual_review',
  ],
  'candidates': [{
    'epoch': 2, 'name': 'data-r258-' + c + '.blob',
    'state': 'orphan_unlinked',
    'observedSha256': c, 'expectedSha256': c,
    'sourceRevision': 258, 'preservationAllowed': true,
  }],
  'candidateCount': 1, 'orphanPreviewCount': 1,
  'malformedPreviewCount': 0,
  'pendingKinds': <String>[],
  'pendingProofs': <Object?>[],
  'archiveResumeExpectedHeadSha256': null,
  'needsUserConfirmation': true, 'automaticAdoption': false,
  'deletedFileCount': 0,
});

Map<String, Object?> archive() => wrapped({
  'state': 'archive_inventory', 'authorityState': 'staged',
  'noDelete': true, 'snapshotDigest': b,
  'totalSegments': 2, 'totalCommittedVersions': 257,
  'nextCursor': null,
  'items': <Map<String, Object?>>[
    {'epoch': 1, 'committedVersions': 256, 'headSha256': c,
      'archived': true, 'stagedFiles': 256, 'orphanFiles': 0},
    {'epoch': 2, 'committedVersions': 1, 'headSha256': a,
      'archived': false, 'stagedFiles': 2, 'orphanFiles': 1},
  ],
});

Map<String, Object?> evidence({
    String kind = 'entity_artifact', String? file, int? epoch}) =>
  wrapped({
    'state': 'evidence_preserved', 'authorityState': 'staged',
    'sourceKind': kind,
    'sourceName': file ?? (kind == 'stable'
        ? 'note-legacy-stable-id.md' : 'data-r258-' + c + '.blob'),
    'sourceEpoch': epoch,
    'sourceSha256': kind == 'stable' ? b : c,
    'copyName': 'preserved-' + (kind == 'stable' ? b : c) + '.blob',
    'copySha256': kind == 'stable' ? b : c,
    'unchanged': false, 'deletedSources': 0,
    'resolvedConflict': false,
  });

Map<String, Object?> restored() => wrapped({
  'state': 'stable_restored_observation', 'authorityState': 'staged',
  'headSha256': a, 'contentSha256': c,
  'destinationLogicalPath': 'Notes/note-legacy-stable-id.md',
  'originalHistoryRetained': true, 'deletedSources': 0,
});

Map<String, Object?> epochPrepared() => wrapped({
  'state': 'archive_prepared', 'authorityState': 'staged',
  'epoch': 3, 'archivedHeadSha256': a,
  'anchorSha256': c, 'archivedFilesRemoved': 0,
  'unchanged': false,
});

Map<String, Object?> dismissed() => wrapped({
  'state': 'pending_hint_dismissed', 'authorityState': 'partial',
  'kind': 'stage', 'droppedUserFiles': 0,
  'originalArtifactsRetained': true, 'stillRequiresManualReview': true,
});

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  final overrides = <String, Map<String, Object?>>{};

  setUp(() {
    calls.clear();
    overrides.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return overrides[call.method] ?? switch (call.method) {
        'workspaceGrantStatus' => grant(),
        'workspaceInspectRecovery' => inspection(),
        'workspaceListArchive' => archive(),
        'workspacePreserveEvidence' => evidence(
          kind: (call.arguments as Map)['kind'] as String,
          epoch: (call.arguments as Map)['epoch'] as int?,
          file: (call.arguments as Map)['sourceName'] as String?,
        ),
        'workspaceRestoreStable' => restored(),
        'workspacePrepareNextEpoch' => epochPrepared(),
        'workspaceDismissPending' => dismissed(),
        _ => throw PlatformException(code: 'NO_SUCH_METHOD'),
      };
    });
  });

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('actual S00 v1 recovery and epoch 257 inspect without mutation', () async {
    final result = await const StorageManagerRecoveryPort().inspect(target);
    expect(result.workspace.grant, StorageGrantState.available);
    expect(result.inspection.receipt.stage, StorageMigrationStage.conflict);
    expect(result.inspection.candidates.single.state, 'orphan_unlinked');
    expect(result.archive.totalCommittedVersions, 257);
    expect(result.archive.items.last.epoch, 2);
    expect(result.archive.items.last.committedVersions, 1);
    expect(calls.map((e) => e.method).toList(), [
      'workspaceGrantStatus', 'workspaceInspectRecovery',
      'workspaceListArchive',
    ]);
  });

  test('unknown S00 version, authority escalation or CAS claim rejected',
      () async {
    overrides['workspaceGrantStatus'] = grant()..['protocolVersion'] = 2;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
    overrides['workspaceGrantStatus'] = grant()
      ..['authorityActivated'] = true;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
    overrides['workspaceGrantStatus'] = grant()
      ..['providerCasGuaranteed'] = true;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
  });

  test('orphan snapshot exposes only bounded candidates, not full file bytes',
      () async {
    final report = await const StorageManagerRecoveryPort().inspect(target);
    final orphan = report.inspection.candidates.single;
    expect(orphan.epoch, 2);
    expect(orphan.canPreserve, true);
    expect(orphan.observedSha256, c);
    expect(report.inspection.truncated, isFalse);
    expect(report.inspection.receipt.sourceKey, isNull);
  });

  test('consent required before even re-inspecting a candidate', () async {
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    calls.clear();
    await expectLater(const StorageManagerRecoveryPort().preserve(
      target, inspect, kind: 'entity_artifact', epoch: 2,
      sourceName: 'data-r258-' + c + '.blob',
      expectedObservedSha256: c, userConfirmed: false,
    ), throwsFormatException);
    expect(calls, isEmpty);
  });

  test('fresh orphan recheck and exact SHA are forwarded to sole S00 writer',
      () async {
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    calls.clear();
    final result = await const StorageManagerRecoveryPort().preserve(
      target, inspect, kind: 'entity_artifact', epoch: 2,
      sourceName: 'data-r258-' + c + '.blob',
      expectedObservedSha256: c, userConfirmed: true,
    );
    expect(result.state, 'evidence_preserved');
    expect(result.description, contains('原文件、旧库和历史保留'));
    expect(result.description, contains('冲突仍需人工审阅'));
    expect(calls.map((e) => e.method),
        ['workspaceInspectRecovery', 'workspacePreserveEvidence']);
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['kind'], 'entity_artifact');
    expect(args['epoch'], 2);
    expect(args['sourceName'], 'data-r258-' + c + '.blob');
    expect(args['expectedObservedSha256'], c);
    expect(args['confirmed'], true);
  });

  test('stable conflict is eligible only with source filename and hash', () async {
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    final result = await const StorageManagerRecoveryPort().preserve(
      target, inspect, kind: 'stable',
      expectedObservedSha256: b, userConfirmed: true,
    );
    expect(result.state, 'evidence_preserved');
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['kind'], 'stable');
    expect(args.containsKey('sourceName'), false);
    expect(args.containsKey('epoch'), false);
  });

  test('changed candidate or forged evidence success fails closed', () async {
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    overrides['workspaceInspectRecovery'] = inspection()
      ..['headSha256'] = b;
    await expectLater(const StorageManagerRecoveryPort().preserve(
      target, inspect, kind: 'entity_artifact', epoch: 2,
      sourceName: 'data-r258-' + c + '.blob',
      expectedObservedSha256: c, userConfirmed: true,
    ), throwsFormatException);
    overrides['workspaceInspectRecovery'] = inspection();
    overrides['workspacePreserveEvidence'] = evidence()
      ..['copySha256'] = a;
    await expectLater(const StorageManagerRecoveryPort().preserve(
      target, inspect, kind: 'entity_artifact', epoch: 2,
      sourceName: 'data-r258-' + c + '.blob',
      expectedObservedSha256: c, userConfirmed: true,
    ), throwsFormatException);
  });

  test('more than 32 anomalies cannot hide as complete inventory', () async {
    final bad = inspection()
      ..['candidateCount'] = 33
      ..['truncated'] = true;
    overrides['workspaceInspectRecovery'] = bad;
    final inspected = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    expect(inspected.truncated, true);
    final impossible = inspection()..['candidateCount'] = 33;
    overrides['workspaceInspectRecovery'] = impossible;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
  });

  test('archive with 512 epochs and 131072 possible versions bounded', () {
    final raw = archive()
      ..['totalSegments'] = 512
      ..['totalCommittedVersions'] = 131072
      ..['nextCursor'] = '20:' + b;
    final page = StorageArchivePage.fromRaw(raw);
    expect(page.totalCommittedVersions, 131072);
    expect(page.nextCursor, '20:' + b);
    final invalid = archive()..['totalCommittedVersions'] = 131073;
    expect(() => StorageArchivePage.fromRaw(invalid),
        throwsFormatException);
  });

  test('digest-bound pagination rejects bad cursor or unordered epochs', () {
    final raw = archive()..['nextCursor'] = '2:' + c;
    expect(() => StorageArchivePage.fromRaw(raw),
        throwsFormatException);
    final duplicate = archive();
    (duplicate['items'] as List).add(
        Map<String, Object?>.from((duplicate['items'] as List).last as Map));
    expect(() => StorageArchivePage.fromRaw(duplicate),
        throwsFormatException);
  });

  test('fresh confirmation can prepare next archive anchor without deleting',
      () async {
    overrides['workspaceInspectRecovery'] = inspection()
      ..['actions'] = ['prepare_next_epoch'];
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    final action = await const StorageManagerRecoveryPort().prepareNextEpoch(
      target, inspect, userConfirmed: true,
    );
    expect(action.state, 'archive_prepared');
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['expectedHeadSha256'], a);
    expect(args['confirmed'], true);
  });

  test('missing stable restore creates only; false output rejected', () async {
    overrides['workspaceInspectRecovery'] = inspection()
      ..['actions'] = ['restore_missing_stable']
      ..['lastErrorCode'] = 'STABLE_MISSING'
      ..['authorityState'] = 'conflict'
      ..['stableObservedSha256'] = null;
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    final success = await const StorageManagerRecoveryPort()
        .restoreMissingStable(target, inspect, userConfirmed: true);
    expect(success.state, 'stable_restored_observation');
    final changed = restored()..['deletedSources'] = 1;
    overrides['workspaceRestoreStable'] = changed;
    await expectLater(const StorageManagerRecoveryPort()
        .restoreMissingStable(target, inspect, userConfirmed: true),
        throwsFormatException);
  });

  test('only stage/evidence pending hints dismissible, never commit/archive',
      () async {
    overrides['workspaceInspectRecovery'] = inspection()
      ..['pendingKinds'] = ['stage']
      ..['pendingProofs'] = [{
        'kind': 'stage', 'pendingSha256': c,
        'canDismissWithoutFileChanges': true,
      }];
    final inspect = (await const StorageManagerRecoveryPort()
        .inspect(target)).inspection;
    final effect = await const StorageManagerRecoveryPort().dismissPending(
      target, inspect, inspect.pendingProofs.single,
      userConfirmed: true,
    );
    expect(effect.state, 'pending_hint_dismissed');
    final protected = StoragePendingProof.fromRaw({
      'kind': 'commit', 'pendingSha256': c,
      'canDismissWithoutFileChanges': false,
    });
    calls.clear();
    await expectLater(const StorageManagerRecoveryPort().dismissPending(
      target, inspect, protected, userConfirmed: true,
    ), throwsFormatException);
    expect(calls, isEmpty);
  });

  test('revoked SAF permission propagates without fallback', () async {
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(code: 'PERMISSION_REVOKED');
    });
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
      throwsA(isA<PlatformException>().having(
        (e) => e.code, 'code', 'PERMISSION_REVOKED')),
    );
  });

  test('malformed preview path and untrusted candidate hash block preservation',
      () {
    final candidate = {
      'epoch': 2, 'name': '../private',
      'state': 'orphan_unlinked', 'observedSha256': c,
      'expectedSha256': c, 'preservationAllowed': true,
    };
    expect(() => StorageRecoveryCandidate.fromRaw(candidate),
        throwsFormatException);
    candidate['name'] = 'data-r258-' + c + '.blob';
    candidate['observedSha256'] = 'bad';
    expect(() => StorageRecoveryCandidate.fromRaw(candidate),
        throwsFormatException);
  });
}
