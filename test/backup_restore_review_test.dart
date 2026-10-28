import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_identity_ledger.dart';
import 'package:omniflow/src/storage/backup_manifest.dart';
import 'package:omniflow/src/storage/backup_restore_review.dart';
import 'package:omniflow/src/storage/backup_zip_preflight.dart';

const sha = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
const otherSha = 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb'
    'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb';

Map<String, Object?> incoming({
  String id = 'note-id',
  String revision = '7',
  String state = 'active',
}) => {
  'nativeId':id, 'kind':'NOTE', 'sourceRevision':revision, 'state':state,
  'payloadPath':'payload/s01/note.json',
  'payloadSha256':sha, 'payloadByteLength':10,
  'sourceLinks':<Object?>[],
  'relations':<Object?>[],
  'attachmentPaths':<Object?>[],
};

BackupIdentityLedger ledger({String state='active'}) =>
    BackupIdentityLedger.fromJson({
      'formatId':BackupIdentityFormat.id, 'formatVersion':1,
      'moduleId':'s01','sourceRevision':'rv:22',
      'sourceWatermark':'wm:22','entities':[incoming(state:state)],
    });

BackupManifest manifest() => BackupManifest.fromJson({
  'formatId':BackupFormat.id,'formatVersion':BackupFormat.version,
  'workspaceId':'workspace-A','createdAt':'2026-10-28T00:00:00Z',
  'modules':[{
    'moduleId':'s01','schemaVersion':1,
    'sourceRevision':'rv:22','sourceWatermark':'wm:22',
    'snapshotReceiptSha256':sha,
    'authorityState':'legacy_authority','coverage':'complete',
    'sourceCount':1,'includedCount':1,'omittedCount':0,'relationCount':0,
    'entityIds':['note-id'],'relations':[],
    'requires':['s00'],'privacyFlags':[],
    'files':[{
      'path':'payload/s01/note.json','byteLength':10,'sha256':sha,
    },{
      'path':BackupIdentityFormat.pathFor('s01'),
      'byteLength': 200, 'sha256':otherSha,
    }],
  }],
  'partialReasons':['selected_subset_only'],
});

BackupPreflightReport inspected({BackupIdentityLedger? source}) =>
    BackupPreflightReport(
      state:BackupPreflightState.partial,
      issues:const [BackupPreflightIssue(
          'S03_PARTIAL_ARCHIVE','Selected modules only.')],
      expandedBytes:123, requiredFreeBytes:123456,
      impacts:const [], manifest:manifest(),
      identityLedgers:source == null ? const {} : {'s01':source},
    );

BackupSourceSnapshotEvidence receipt({bool stable=true,String revision='rv:22'}) =>
    BackupSourceSnapshotEvidence(
      moduleId:'s01',schemaVersion:1,
      sourceRevision:revision,sourceWatermark:'wm:22',
      sourceCount:1,includedCount:1,relationCount:0,
      snapshotReceiptSha256:sha,transactionStable:stable,
      sourceAuthority:'legacy_authority',
    );

BackupWorkspaceFacts workspace({
  String grant='available',
  String workspaceId='workspace-A',
  bool frozen=true,
  int? space=20000000,
  bool staging=true,
}) => BackupWorkspaceFacts(
  grant:grant, workspaceId:workspaceId,
  readbackSupported:true,immutableStagingSupported:staging,
  commitSupported:true,legacyWritersFrozen:frozen,
  availableFreeBytes:space,
);

BackupLiveEntityFingerprint live(
  BackupIdentityLedger l, {
  String revision='7',
  String digest=sha,
  String? graph,
}) => BackupLiveEntityFingerprint(
  nativeId:'note-id',sourceRevision:revision,payloadSha256:digest,
  sourceGraphSha256:graph ??
    BackupRestoreReviewer.incomingSourceGraphSha256(l.entities.single),
  lifecycle:'active',
);

void main() {
  test('matching live revision, payload and source graph is idempotent skip '
      'rather than conflict', () {
    final l = ledger();
    final ids = <String, Map<String, BackupLiveEntityFingerprint>>{
      's01':{'note-id':live(l)},
    };
    final plan = BackupRestoreReviewer.preview(
      inspected(source:l), workspace:workspace(),
      sourceEvidence:{'s01':receipt()}, liveRecords:ids,
    );
    expect(plan.differences.single.difference,
        BackupRestoreDifference.skipIdentical);
    expect(plan.impacts.single.skipIdentical, 1);
    expect(plan.impacts.single.conflicts, 0);
    expect(plan.canRestore, isFalse);
    expect(plan.keepOriginalArchive, isTrue);
    expect(plan.keepLegacyStores, isTrue);
    expect(ids['s01']!.length, 1);
  });

  test('same ID and same payload but changed source graph is a conflict', () {
    final l = ledger();
    final result = BackupRestoreReviewer.preview(
      inspected(source:l), workspace:workspace(),
      sourceEvidence:{'s01':receipt()},
      liveRecords:{'s01':{'note-id':live(l,graph:otherSha)}},
    );
    expect(result.impacts.single.conflicts, 1);
    expect(result.errors, contains('S03_RECORD_CONFLICT:s01'));
  });

  test('stale business revision conflicts even with matching body bytes', () {
    final l = ledger();
    final result = BackupRestoreReviewer.preview(
      inspected(source:l), workspace:workspace(),
      sourceEvidence:{'s01':receipt()},
      liveRecords:{'s01':{'note-id':live(l,revision:'8')}},
    );
    expect(result.impacts.single.conflicts, 1);
  });

  test('absent live ID becomes create candidate but never an executed create', () {
    final l = ledger();
    final plan = BackupRestoreReviewer.preview(
      inspected(source:l),workspace:workspace(),
      sourceEvidence:{'s01':receipt()},
      liveRecords:{'s01':{}},
    );
    expect(plan.differences.single.difference,
        BackupRestoreDifference.createCandidate);
    expect(plan.impacts.single.createCandidates, 1);
    expect(plan.canRestore, isFalse);
  });

  test('unqueried domain live state remains unknown, not a create', () {
    final l = ledger();
    final plan = BackupRestoreReviewer.preview(
      inspected(source:l),workspace:workspace(),
      sourceEvidence:{'s01':receipt()},
    );
    expect(plan.impacts.single.unknown, 1);
    expect(plan.impacts.single.createCandidates, 0);
    expect(plan.canRestore, isFalse);
  });

  test('tombstone is never resurrected after importing selected subset', () {
    final l = ledger(state:'tombstoned');
    final plan = BackupRestoreReviewer.preview(
      inspected(source:l), workspace:workspace(),
      sourceEvidence:{'s01':receipt()},liveRecords:{'s01':{}},
    );
    expect(plan.differences.single.difference,
        BackupRestoreDifference.tombstoneHold);
    expect(plan.impacts.single.tombstoneHold, 1);
    expect(plan.canRestore, isFalse);
  });

  test('permission revoked, read-only and workspace change block preview', () {
    final l = ledger();
    final revoke = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(grant:'permission_lost'),
      sourceEvidence:{'s01':receipt()});
    expect(revoke.errors, contains('S03_PERMISSION_REVOKED'));
    final readonly = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(grant:'read_only'),
      sourceEvidence:{'s01':receipt()});
    expect(readonly.errors, contains('S03_PERMISSION_READ_ONLY'));
    final moved = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(workspaceId:'different'),
      sourceEvidence:{'s01':receipt()});
    expect(moved.errors, contains('S03_WORKSPACE_CHANGED'));
    expect(moved.canRestore, isFalse);
  });

  test('unknown disk capacity, insufficient capacity and provider without '
      'staging are distinct blockers', () {
    final l = ledger();
    final noBudget = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(space:null),sourceEvidence:{'s01':receipt()});
    expect(noBudget.errors, contains('S03_SPACE_UNKNOWN'));
    final fullDisk = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(space:1),sourceEvidence:{'s01':receipt()});
    expect(fullDisk.errors, contains('S03_INSUFFICIENT_SPACE'));
    final provider = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(staging:false),sourceEvidence:{'s01':receipt()});
    expect(provider.errors, contains('S03_PROVIDER_UNSUPPORTED'));
  });

  test('unfrozen legacy writers and changed transactional watermark block', () {
    final l = ledger();
    final plan = BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(frozen:false),
      sourceEvidence:{'s01':receipt(stable:false,revision:'stale')});
    expect(plan.errors, contains('S03_OLD_WRITER_ACTIVE'));
    expect(plan.errors, contains('S03_SNAPSHOT_RECEIPT_MISMATCH:s01'));
    expect(plan.canRestore, isFalse);
  });

  test('missing live domain receipt is not inferred from self-signed manifest',
      () {
    final l=ledger();
    final plan=BackupRestoreReviewer.preview(inspected(source:l),
        workspace:workspace());
    expect(plan.errors, contains('S03_SOURCE_SNAPSHOT_UNVERIFIED:s01'));
    expect(plan.errors, contains('S03_WRITER_NOT_READY'));
  });

  test('coverage differentiates archive claims from unexecuted migration '
      'counts, preserving UNKNOWN rather than treating them as zeros', () {
    final l=ledger();
    final plan=BackupRestoreReviewer.preview(inspected(source:l),
      workspace:workspace(),sourceEvidence:{'s01':receipt()});
    final c=plan.coverage.single;
    expect(c.moduleId,'s01');
    expect(c.claimedSourceCount,1);
    expect(c.claimedIncludedCount,1);
    expect(c.claimedOmittedCount,0);
    expect(c.archiveLedgerEntityCount,1);
    expect(c.claimedTombstoneCount,0);
    expect(c.trustedSourceReceiptMatches,isTrue);
    expect(c.eligibleCount,isNull);
    expect(c.stagedCount,isNull);
    expect(c.verifiedCount,isNull);
    expect(c.activatedCount,isNull);
    expect(c.skippedCount,isNull);
    expect(c.conflictedCount,isNull);
  });

  test('missing identity ledger remains explicitly unknown for whole module', () {
    final plan=BackupRestoreReviewer.preview(inspected(),
        workspace:workspace(),sourceEvidence:{'s01':receipt()});
    expect(plan.errors, contains('S03_IDENTITY_LEDGER_MISSING:s01'));
    expect(plan.impacts.single.unknown, 1);
  });

  test('rejected preflight produces no actionable plan', () {
    final r=BackupRestoreReviewer.preview(const BackupPreflightReport(
      state:BackupPreflightState.rejected,issues:[],
      expandedBytes:0,requiredFreeBytes:0,impacts:[],
    ));
    expect(r.errors, ['S03_PREFLIGHT_REJECTED']);
    expect(r.impacts, isEmpty);
    expect(r.canRestore, isFalse);
  });

  test('B2 required storage and domain interfaces are explicit, not mock API',
      () {
    expect(BackupB2Requirements.workspaceOperations, contains('workspaceReadVerified'));
    expect(BackupB2Requirements.workspaceOperations, contains('workspaceCommitObservedHead'));
    expect(BackupB2Requirements.errorCodes, contains('S03_S00_BLOB_TOO_LARGE'));
    expect(BackupB2Requirements.domainOperations, contains('stageRestore'));
    expect(BackupB2Requirements.workspaceRecoveryOperations,
        contains('workspaceInspectRecovery'));
    expect(BackupB2Requirements.workspaceRecoveryOperations,
        contains('workspacePreserveEvidence'));
    expect(BackupB2Requirements.workspaceRecoveryOperations,
        contains('workspaceRestoreStable'));
    expect(BackupB2Requirements.restoreOrder.first, 's01');
    expect(BackupB2Requirements.restoreOrder.last, 's08m');
    expect(BackupB2Requirements.errorCodes, contains('S03_PERMISSION_REVOKED'));
    expect(BackupB2Requirements.errorCodes, contains('S03_RESTORE_INTERRUPTED'));
  });
}
