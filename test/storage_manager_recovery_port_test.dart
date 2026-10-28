import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/documents_workspace_client.dart';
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

Map<String, Object?> contract() => {
  'contractId': 'omniflow.workspace-recovery-port', 'contractVersion': 1,
  'authorityProtocol': 'observed_head_only',
  'providerCasGuaranteed': false, 'historyWindow': 256,
  'maxArchiveWindows': 64, 'orphanPageLimit': 20,
  'historyPageLimit': 32, 'recoveryModes': [
    'orphan_stage','stable_conflict','committed_history'
  ], 'mutatingRecovery': 'append_verified_copy_only',
  'statusCompleteness': 'single_record_observation',
  'requiresExplicitConfirmation': true, 'legacyAuthorityPreserved': true,
};
Map<String, Object?> grant() => {
  'state': 'available', 'authority': 'none', 'workspaceId': 'provider-root',
  'directoryCanCreate': true, 'logicalRoots': [
    {'name':'Notes','exists':true}
  ], 'internalLedgerExists':true, 'lazyCreation':true,
  'providerCasGuaranteed':false,
};
Map<String, Object?> receipt() => {
  'module':'notes', 'nativeId':'legacy-stable-id',
  'sourceRevision':257, 'sourceHash':a,
  'destinationLogicalPath':'Notes/note-legacy-stable-id.md',
  'destinationHash':a, 'fileFormatVersion':'note.v2',
  'authorityState':'conflict', 'checkedAt':1793120000000,
  'lastErrorCode':'STABLE_CHANGED_CONFLICT',
  'headSha256':a, 'generation':257,
  'sourceRevisionChecked':false,'authorityActivated':false,
  'providerCasGuaranteed':false,'stableObservedSha256':b,
  'headCurrentSourceRevision':257,'pendingRecovery':false,
  'stageCount':1,'headCount':1,'truncated':false,
  'fileObservationMatchesHead':false,
};
Map<String, Object?> orphans() => {
  'state':'inventory_only','authority':'none',
  'headSha256':a,'inventoryId':c,'totalOrphans':1,
  'offset':0,'hasMore':false,'nextOffset':null,'archiveWindows':2,
  'items':[{
    'segment':2,'filename':'data-r258-' + b + '.blob',
    'declaredSha256':b,'observedSha256':b,'state':'orphan_verified',
    'canPreserveCopy':true,'sourceRevision':258,
  }],
};
Map<String, Object?> history() => {
  'state':'history_only','authority':'none',
  'module':'notes','nativeId':'legacy-stable-id',
  'headSha256':a,'totalGenerations':257,
  'archiveWindows':2,'hasMore':false,'nextGeneration':null,
  'items':[{
    'generation':257,'segment':2,'sourceRevision':257,
    'stageName':'data-r257-' + a + '.blob',
    'contentSha256':a,'commitSha256':a,
    'fileFormatVersion':'note.v2','sourceHash':a,
    'parentCommitSha256':b,
  }],
};
Map<String, Object?> copyReply() => {
  'state':'preserved_copy','authority':'none',
  'module':'notes','nativeId':'legacy-stable-id',
  'sourceKind':'orphan_stage','sourceReference':'2:data-r258-' + b + '.blob',
  'sourceSha256':b,'copySha256':b,
  'preservedRelativePath':'Preserved/preserved-' + b + '.blob',
  'idempotent':false, 'requiresManualReview':true,
  'authorityActivated':false,
};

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
      final found = overrides[call.method];
      if (found != null) return found;
      return switch (call.method) {
        'workspacePortContract' => contract(),
        'workspaceGrantStatus' => grant(),
        'workspaceReconcile' => receipt(),
        'workspaceInspectOrphans' => orphans(),
        'workspaceHistoryPage' => history(),
        'workspacePreserveEvidence' => copyReply(),
        _ => throw PlatformException(code:'NO_SUCH_METHOD'),
      };
    });
  });

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('on-demand inspection negotiates then queries S00 without writes',
      () async {
    const port = StorageManagerRecoveryPort();
    final report = await port.inspect(target);
    expect(report.workspace.grant, StorageGrantState.available);
    expect(report.receipt.stage, StorageMigrationStage.conflict);
    expect(report.history.total, 257);
    expect(report.history.items.single.generation, 257);
    expect(report.orphans.items.single.canPreserveCopy, true);
    expect(calls.map((e) => e.method).toList(), [
      'workspacePortContract','workspaceGrantStatus','workspaceReconcile',
      'workspaceInspectOrphans','workspaceHistoryPage',
    ]);
  });

  test('incompatible recovery contract refuses all inspection', () async {
    overrides['workspacePortContract'] = contract()..['contractVersion'] = 2;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
    expect(calls.map((e) => e.method), ['workspacePortContract']);
  });

  test('forged writer permission and skipped confirmation rejected', () async {
    overrides['workspacePortContract'] = contract()
      ..['authorityProtocol'] = 'file_primary';
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
    calls.clear();
    await expectLater(const StorageManagerRecoveryPort().preserve(target,
      kind:'orphan_stage', expectedSha256:b, expectedHeadSha256:a,
      userConfirmed:false, segment:2,
      filename:'data-r258-' + b + '.blob', expectedInventoryId:c,
    ), throwsFormatException);
    expect(calls, isEmpty);
  });

  test('explicit preservation sends exact hash, inventory and confirmed=true',
      () async {
    final copy = await const StorageManagerRecoveryPort().preserve(target,
      kind:'orphan_stage', expectedSha256:b, expectedHeadSha256:a,
      segment:2, filename:'data-r258-' + b + '.blob',
      expectedInventoryId:c, userConfirmed:true,
    );
    expect(copy.sha256, b);
    expect(copy.path, 'Preserved/preserved-' + b + '.blob');
    expect(calls.map((e) => e.method),
        ['workspacePortContract','workspacePreserveEvidence']);
    final args = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(args['nativeId'],'legacy-stable-id');
    expect(args['sourceRevision'],257);
    expect(args['kind'],'orphan_stage');
    expect(args['expectedInventoryId'],c);
    expect(args['expectedHeadSha256'],a);
    expect(args['confirmed'],true);
  });

  test('platform copy false success cannot become user-visible completion',
      () async {
    overrides['workspacePreserveEvidence'] = copyReply()
      ..['copySha256'] = a;
    await expectLater(const StorageManagerRecoveryPort().preserve(target,
      kind:'orphan_stage', expectedSha256:b, expectedHeadSha256:a,
      userConfirmed:true,
    ), throwsFormatException);
  });

  test('revoked SAF grant propagates rather than selecting a fallback',
      () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'workspacePortContract') return contract();
      throw PlatformException(code:'PERMISSION_REVOKED');
    });
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsA(isA<PlatformException>().having(
          (e) => e.code, 'code', 'PERMISSION_REVOKED')));
  });

  test('mismatched head across observations blocks recovery', () async {
    overrides['workspaceHistoryPage'] = history()..['headSha256'] = b;
    await expectLater(const StorageManagerRecoveryPort().inspect(target),
        throwsFormatException);
  });

  test('unverified orphan cannot claim it is recoverable', () {
    final forged = orphans();
    final items = forged['items'] as List;
    (items.first as Map)['observedSha256'] = a;
    expect(() => StorageOrphanPage.fromRaw(forged),
        throwsFormatException);
  });

  test('history generation 257 is accepted, duplicates and mismatched segments fail',
      () {
    expect(StorageHistoryPage.fromRaw(history()).items.single.generation, 257);
    final duplicated = history();
    (duplicated['items'] as List).add(
        Map<String, Object?>.from((duplicated['items'] as List).first as Map));
    expect(() => StorageHistoryPage.fromRaw(duplicated),
        throwsFormatException);
    final badSegment = history();
    ((badSegment['items'] as List).first as Map)['segment'] = 1;
    expect(() => StorageHistoryPage.fromRaw(badSegment),
        throwsFormatException);
  });

  test('malformed orphan name and refused page limits fail closed', () {
    final p = orphans();
    ((p['items'] as List).first as Map)['filename'] = '../escape.blob';
    expect(() => StorageOrphanPage.fromRaw(p), throwsFormatException);
    final q = history()..['totalGenerations'] = 16385;
    expect(() => StorageHistoryPage.fromRaw(q), throwsFormatException);
  });

  test('exposing raw sensitive identity via port never returns content', () async {
    final report = await const StorageManagerRecoveryPort().inspect(target);
    expect(report.orphans.items.single.filename,
        startsWith('data-r258-'));
    expect(report.orphans.items.single.observedSha256, b);
    // No raw file bytes, Room detail or external URL is in the typed results.
    expect(report.receipt.sourceKey, isNull);
  });
}
