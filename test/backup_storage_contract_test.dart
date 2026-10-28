import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_storage_contract.dart';

const digest='aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';

BackupMigrationReceipt receipt({
  String stage='partial',
  String? error='S03_PERMISSION_REVOKED',
  bool readback=false,
  bool frozen=false,
  bool actionsSuppressed=true,
  String? destination,
  String? contentHash,
  String? archiveHash,
}) => BackupMigrationReceipt(
  operationId:'stable-operation-id',
  workspaceId:'work-a',
  moduleId:'s01',
  stage:stage,sourceRevision:'rev:7',sourceWatermark:'wm:7',
  sourceSnapshotHash:digest,
  archiveHash:archiveHash,
  destinationLogicalPath:destination,
  verifiedBytes:readback?512:0,
  verifiedContentHash:contentHash,
  sourceWritersFrozen:frozen,
  readbackVerified:readback,
  actionsSuppressed:actionsSuppressed,
  lastErrorCode:error,
);

void main() {
  test('staging request preserves retry ID, workspace head and exact hashes', () {
    final request=BackupImmutableStageRequest(
      operationId:'retry-stable',workspaceId:'work-a',
      logicalPath:'Backups/backup-v1.zip',
      expectedSha256:digest,expectedByteLength:1024,
      expectedWorkspaceHeadSha256:digest,
      sourceSnapshotReceiptSha256:digest,
    );
    final args=request.toParameters();
    expect(args['operationId'],'retry-stable');
    expect(args['expectedWorkspaceHeadSha256'],digest);
    expect(args['expectedByteLength'],1024);
    expect(args['overwriteExisting'],false);
    expect(args['logicalPath'],'Backups/backup-v1.zip');
  });

  test('stage forbids path traversal, non-Backups and invalid hash', () {
    for (final path in [
      '../private/file.zip','Notes/file.zip', 'Backups/../file.zip',
      'Backups/old/../../file.zip','/Backups/file.zip',
    ]) {
      expect(() => BackupImmutableStageRequest(
        operationId:'s',workspaceId:'w',logicalPath:path,
        expectedSha256:digest,expectedByteLength:1,
        expectedWorkspaceHeadSha256:null,
        sourceSnapshotReceiptSha256:digest,
      ).toParameters(),throwsFormatException,reason:path);
    }
    expect(() => BackupImmutableStageRequest(
      operationId:'s',workspaceId:'w',logicalPath:'Backups/a.zip',
      expectedSha256:'not-a-sha',expectedByteLength:1,
      expectedWorkspaceHeadSha256:null,
      sourceSnapshotReceiptSha256:digest,
    ).toParameters(),throwsFormatException);
  });

  test('snapshot contract requires stable operation and tombstone coverage', () {
    final request=BackupModuleSnapshotRequest(
      operationId:'request-1',moduleId:'s01',workspaceId:'workspace',
      expectedSourceRevision:'rv:100',
      expectedSourceWatermark:'wm:100',
    );
    expect(request.toParameters()['includeTombstones'],true);
    expect(request.toParameters()['expectedSourceRevision'],'rv:100');
    expect(() => const BackupModuleSnapshotRequest(
      operationId:'x',moduleId:'s01',workspaceId:'w',
      includeTombstones:false,
    ).toParameters(),throwsFormatException);
  });

  test('receipt encode/decode keeps error, watermark, counts and hashes', () {
    final original=receipt();
    final wire=original.toCanonicalUtf8();
    final decoded=BackupMigrationReceipt.fromCanonicalUtf8(wire);
    expect(decoded.toCanonicalUtf8(),wire);
    expect(decoded.stage,'partial');
    expect(decoded.sourceRevision,'rev:7');
    expect(decoded.sourceSnapshotHash,digest);
    expect(decoded.lastErrorCode,'S03_PERMISSION_REVOKED');
    expect(decoded.canActivateFromB1,isFalse);
    expect(decoded.hasReadbackEvidence,isFalse);
  });

  test('readback stage can contain exact byte evidence but is never B1 activation',
      () {
    final r=receipt(stage:'verified',error:null,
      readback:true,contentHash:digest,archiveHash:digest,
      destination:'Backups/file.zip');
    final decoded=BackupMigrationReceipt.fromCanonicalUtf8(
        r.toCanonicalUtf8());
    expect(decoded.hasReadbackEvidence,isTrue);
    expect(decoded.canActivateFromB1,isFalse);
  });

  test('false file_primary claim without independent gates is refused', () {
    final falseReceipt=receipt(stage:'file_primary',error:null,
        readback:true,contentHash:digest,
        destination:'Backups/file.zip',frozen:false);
    expect(falseReceipt.toCanonicalJson,throwsFormatException);
    final missingActions=receipt(stage:'file_primary',error:null,
        readback:true,contentHash:digest,archiveHash:digest,
        destination:'Backups/file.zip',frozen:true,actionsSuppressed:false);
    expect(missingActions.toCanonicalJson,throwsFormatException);
  });

  test('unknown schema, unknown fields and invalid stage fail closed', () {
    final value=jsonDecode(receipt().toCanonicalJson()) as Map<String,dynamic>;
    value['formatVersion']=3;
    expect(() => BackupMigrationReceipt.fromJson(value),throwsFormatException);
    final withUnknown=jsonDecode(receipt().toCanonicalJson())
        as Map<String,dynamic>;
    withUnknown['actionApproved']=true;
    expect(() => BackupMigrationReceipt.fromJson(withUnknown),
        throwsFormatException);
    final withStage=jsonDecode(receipt().toCanonicalJson())
        as Map<String,dynamic>;
    withStage['stage']='success';
    expect(() => BackupMigrationReceipt.fromJson(withStage),
        throwsFormatException);
  });

  test('missing readback hash/path and malformed error codes fail closed', () {
    final falseEvidence=receipt(readback:true,contentHash:null,
        destination:null);
    expect(falseEvidence.toCanonicalUtf8,throwsFormatException);
    final badError=receipt(error:'permission denied');
    expect(badError.toCanonicalJson,throwsFormatException);
  });

  test('tampered receipt bytes/duplicate fields are rejected', () {
    final s=receipt().toCanonicalJson();
    expect(() => BackupMigrationReceipt.fromCanonicalUtf8(
      utf8.encode(' $s')),throwsFormatException);
    final duplicate=s.replaceFirst(
        '"formatVersion":1','"formatVersion":1,"formatVersion":1');
    expect(() => BackupMigrationReceipt.fromCanonicalUtf8(
        utf8.encode(duplicate)),throwsFormatException);
  });

  test('permission loss and interruption remain failures with old data kept', () {
    final interruption=receipt(stage:'interrupted',
        error:'S03_RESTORE_INTERRUPTED');
    final loss=receipt(stage:'permission_lost',
        error:'S03_PERMISSION_REVOKED');
    expect(interruption.lastErrorCode,'S03_RESTORE_INTERRUPTED');
    expect(loss.canActivateFromB1,isFalse);
    expect(loss.toCanonicalUtf8(),isNotEmpty);
  });
}
