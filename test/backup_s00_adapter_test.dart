import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_digest.dart';
import 'package:omniflow/src/storage/backup_s00_adapter.dart';
import 'package:omniflow/src/storage/backup_storage_contract.dart';

const hash = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
const other = 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb'
    'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb';

BackupImmutableStageRequest request({
  int bytes = 4096,
  String path = 'Backups/backup-20261028.zip',
  String contentHash = hash,
  String snapshotHash = hash,
}) => BackupImmutableStageRequest(
  operationId: 'retry-id-for-archive',
  workspaceId: 'authoritative-workspace-id',
  logicalPath: path,
  expectedSha256: contentHash,
  expectedByteLength: bytes,
  expectedWorkspaceHeadSha256: null,
  sourceSnapshotReceiptSha256: snapshotHash,
);

BackupS00StageProposal proposal({
  BackupImmutableStageRequest? req,
  String id = 'backup-20261028',
  int revision = 3,
  String sourceHash = hash,
  bool receiptVerified = true,
}) => BackupS00StageAdapter.inspect(
  request: req ?? request(),
  nativeId: id,
  sourceRevision: revision,
  sourceHash: sourceHash,
  trustedSourceReceipt: receiptVerified,
);

void main() {
  test('adapts exactly to verified S00 Target fields but performs no IO', () {
    final result=proposal();
    expect(result.state,BackupS00StageState.candidate);
    expect(result.target, {
      'module': 'backup',
      'nativeId': 'backup-20261028',
      'logicalPath':'Backups/backup-20261028.zip',
      'sourceRevision':3,
      'sourceHash':hash,
      'formatVersion':'omniflow.backup.v1',
    });
    expect(result.operationId,'retry-id-for-archive');
    expect(result.expectedPayloadSha256,hash);
    expect(result.expectedByteLength,4096);
    expect(result.canWrite,isFalse);
    expect(result.canActivateAuthority,isFalse);
  });

  test('S00 6 MiB per-blob ceiling overrides S03 64 MiB ZIP limit', () {
    final boundary=proposal(req:request(bytes:6 * 1024 * 1024));
    expect(boundary.state,BackupS00StageState.candidate);
    final tooLarge=proposal(req:request(bytes:6 * 1024 * 1024+1));
    expect(tooLarge.state,BackupS00StageState.unsupported);
    expect(tooLarge.reason,'S03_S00_BLOB_TOO_LARGE');
    expect(tooLarge.target,isNull);
    expect(tooLarge.canWrite,isFalse);
  });

  test('no trusted domain receipt never becomes stage ready', () {
    final result=proposal(receiptVerified:false);
    expect(result.state,BackupS00StageState.blocked);
    expect(result.reason,'S03_SOURCE_SNAPSHOT_UNVERIFIED');
    expect(result.target,isNull);
  });

  test('invalid native revision, malformed hash and invalid source identifier '
      'are rejected without deriving substitute IDs', () {
    expect(proposal(revision:0).reason,'S03_S00_REVISION_REQUIRED');
    expect(proposal(revision:-1).reason,'S03_S00_REVISION_REQUIRED');
    expect(proposal(sourceHash:'bad').reason,'S03_S00_SOURCE_HASH_INVALID');
    expect(proposal(id:'bad\nid').reason,'S03_S00_ID_INVALID');
    expect(proposal(id:'bad\u0085id').reason,'S03_S00_ID_INVALID');
    expect(proposal(id:List.filled(161, 'a').join()).reason,'S03_S00_ID_INVALID');
  });

  test('source digest must not be silently replaced or normalized', () {
    expect(proposal(sourceHash:other).reason,
        'S03_SNAPSHOT_RECEIPT_MISMATCH');
    final bad=proposal(req:request(contentHash:'NOT-A-SHA'));
    expect(bad.reason,'S03_STAGE_REQUEST_INVALID');
  });

  test('stage logical path must satisfy S00 safePart and path-depth policy', () {
    for (final path in [
      'Backups/.hidden.zip',
      'Backups/bad..name.zip',
      'Backups/a/b/c/d/too-deep.zip',
      'Backups/' + (List.filled(101, 'x').join()) + '.zip',
      'Backups/bad name.zip',
      'Config/archive.zip',
      'Backups/archive.json',
      'Backups/folder/../attack.zip',
    ]) {
      final result=proposal(req:request(path:path));
      expect(result.state,isNot(BackupS00StageState.candidate),
          reason:path);
      expect(result.canWrite,isFalse);
    }
  });

  test('normalizes native S00 failures without leaking provider details', () {
    expect(BackupS00StageAdapter.normalizeErrorCode('PERMISSION_REVOKED'),
        'S03_PERMISSION_REVOKED');
    expect(BackupS00StageAdapter.normalizeErrorCode('READ_ONLY'),
        'S03_PERMISSION_READ_ONLY');
    expect(BackupS00StageAdapter.normalizeErrorCode('WORKSPACE_REPLACED'),
        'S03_WORKSPACE_UNAVAILABLE');
    expect(BackupS00StageAdapter.normalizeErrorCode('WRITE_UNCERTAIN'),
        'S03_RESTORE_INTERRUPTED');
    expect(BackupS00StageAdapter.normalizeErrorCode('STAGE_REVISION_CONFLICT'),
        'S03_SOURCE_CHANGED');
    expect(BackupS00StageAdapter.normalizeErrorCode('PASSWORD=private'),
        'S03_S00_UNMAPPED_ERROR');
  });

  test('stage candidate validates exact immutable bytes before B2 handoff', () {
    final bytes=[1,2,3,4,5];
    final p=proposal(req:request(
      bytes:bytes.length,contentHash:backupSha256(bytes)));
    expect(p.state,BackupS00StageState.candidate);
    expect(BackupS00StageAdapter.inspectExactBytes(p,bytes),
        'S03_S00_BYTES_MATCH_CANDIDATE');
    expect(BackupS00StageAdapter.inspectExactBytes(p,[1,2,3]),
        'S03_STAGING_LENGTH_MISMATCH');
    expect(BackupS00StageAdapter.inspectExactBytes(p,[1,2,3,4,6]),
        'S03_STAGING_HASH_MISMATCH');
    expect(p.canWrite,isFalse);
  });

  test('cannot accidentally suggest observed-head activation or script replay',
      () {
    final candidate=proposal();
    expect(candidate.canActivateAuthority,isFalse);
    expect(candidate.canWrite,isFalse);
    expect(BackupS00PortShape.commitMethod,'workspaceCommitObservedHead');
    expect(BackupS00PortShape.readMethod,'workspaceReadVerified');
    expect(BackupS00PortShape.maxStageBytes,6*1024*1024);
  });
}
