import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';
import 'package:omniflow/src/storage/storage_manager_s00_adapter.dart';

final digestA = 'a'.padRight(64, 'a');
final digestB = 'b'.padRight(64, 'b');

Map<String, Object?> s00Grant() => {
  'state': 'available', 'authority': 'none', 'workspaceId': 'opaque:root-id',
  'directoryCanCreate': true,
  'logicalRoots': [
    {'name': 'Notes', 'exists': true},
    {'name': 'Media', 'exists': false},
  ],
  'internalLedgerExists': true,
  'lazyCreation': true, 'providerCasGuaranteed': false,
};

Map<String, Object?> s00Receipt() => {
  'module': 'b05', 'nativeId': 'unchanged-业务-ID',
  'sourceRevision': 7, 'sourceHash': digestA,
  'destinationLogicalPath': 'Notes/note-original.md',
  'destinationHash': digestB, 'fileFormatVersion': 'note.v2',
  'authorityState': 'staged', 'checkedAt': 1793120000000,
  'lastErrorCode': null, 'headSha256': digestA, 'generation': 1,
  'sourceRevisionChecked': false, 'authorityActivated': false,
  'providerCasGuaranteed': false, 'stableFilePresent': true,
  'stableObservedSha256': digestB,
  'pendingRecovery': false,
  'stageCount': 1, 'headCount': 1, 'truncated': false,
  'headCurrentSourceRevision': 7, 'fileObservationMatchesHead': true,
  'headEpoch': 2, 'globalGeneration': 257, 'epochCount': 2,
  'archivedEpochCount': 1, 'orphanCount': 1,
  'historyArchivedInPlace': true,
};

void main() {
  const adapter = StorageManagerS00ObservationAdapter();

  test('actual S00 grant retains folder existence but no assumed safe overwrite',
      () {
    final snapshot = adapter.fromWorkspaceGrant(s00Grant());
    expect(snapshot.grant, StorageGrantState.available);
    expect(snapshot.workspaceId, 'opaque:root-id');
    expect(snapshot.folders.length, 2);
    expect(snapshot.folders.first.name, 'Notes');
    expect(snapshot.folders.first.exists, true);
    expect(snapshot.folders.last.exists, false);
    expect(snapshot.capabilities.canCreate, true);
    expect(snapshot.capabilities.canWrite, isNull);
    expect(snapshot.capabilities.canRename, isNull);
    expect(snapshot.modules, isEmpty);
  });

  test('S00 read-only and unsupported are not upgraded to available', () {
    final readOnly = adapter.fromWorkspaceGrant(
        s00Grant()..['state'] = 'read_only');
    expect(readOnly.grant, StorageGrantState.readOnly);
    expect(readOnly.capabilities.canWrite, false);
    final unsupported = adapter.fromWorkspaceGrant(
        s00Grant()..['state'] = 'unsupported');
    expect(unsupported.grant, StorageGrantState.unsupported);
  });

  test('rejected unsafe authority/grant flags and invalid duplicate folders',
      () {
    for (final invalid in [
      s00Grant()..['authority'] = 'file_primary',
      s00Grant()..['providerCasGuaranteed'] = true,
      s00Grant()..['lazyCreation'] = false,
      s00Grant()..['workspaceId'] = '',
      s00Grant()..['directoryCanCreate'] = 'yes',
      s00Grant()..['logicalRoots'] = [
        {'name': 'Notes', 'exists': true},
        {'name': 'notes', 'exists': false},
      ],
    ]) {
      expect(() => adapter.fromWorkspaceGrant(invalid), throwsFormatException);
    }
  });

  test('real S00 observed-head preserves identity, hashes, revisions and flags',
      () {
    final receipt = adapter.fromWorkspaceObservation(s00Receipt());
    expect(receipt.module, 'b05');
    expect(receipt.nativeId, 'unchanged-业务-ID');
    expect(receipt.sourceRevision, '7');
    expect(receipt.sourceHash, digestA);
    expect(receipt.destinationLogicalPath, 'Notes/note-original.md');
    expect(receipt.destinationHash, digestB);
    expect(receipt.headSha256, digestA);
    expect(receipt.headGeneration, 1);
    expect(receipt.headEpoch, 2);
    expect(receipt.globalGeneration, 257);
    expect(receipt.archivedEpochCount, 1);
    expect(receipt.orphanFileCount, 1);
    expect(receipt.historyArchivedInPlace, true);
    expect(receipt.headSourceRevision, '7');
    expect(receipt.sourceRevisionChecked, false);
    expect(receipt.authorityActivated, false);
    expect(receipt.providerCasGuaranteed, false);
    expect(receipt.pendingRecovery, false);
    expect(receipt.stagedFileCount, 1);
    expect(receipt.observedFileHash, digestB);
    expect(receipt.expectedFileHash, isNull);
    expect(receipt.stage, StorageMigrationStage.staged);
  });

  test('file primary claims from nonactivated S00 port downgrade to partial',
      () {
    final value = s00Receipt()..['authorityState'] = 'file_primary';
    final receipt = adapter.fromWorkspaceObservation(value);
    expect(receipt.stage, StorageMigrationStage.partial);
    expect(receipt.authorityActivated, false);
  });

  test('changed source revision cannot be reported as verified', () {
    final value = s00Receipt()
      ..['authorityState'] = 'verified'
      ..['headCurrentSourceRevision'] = 6;
    final receipt = adapter.fromWorkspaceObservation(value);
    expect(receipt.stage, StorageMigrationStage.unverified);
    expect(receipt.sourceRevision, '7');
    expect(receipt.headSourceRevision, '6');
  });

  test('pending or truncated observation is partial and retains both sides',
      () {
    final pending = adapter.fromWorkspaceObservation(
        s00Receipt()..['pendingRecovery'] = true);
    expect(pending.stage, StorageMigrationStage.partial);
    expect(pending.pendingRecovery, true);
    final truncated = adapter.fromWorkspaceObservation(
        s00Receipt()..['truncated'] = true);
    expect(truncated.stage, StorageMigrationStage.partial);
    expect(truncated.observationTruncated, true);
  });

  test('conflict, missing and permission loss never become successful stages',
      () {
    final conflict = adapter.fromWorkspaceObservation(s00Receipt()
      ..['authorityState'] = 'conflict'
      ..['lastErrorCode'] = 'STABLE_CHANGED_CONFLICT');
    expect(conflict.stage, StorageMigrationStage.conflict);
    final missing = adapter.fromWorkspaceObservation(s00Receipt()
      ..['authorityState'] = 'missing'
      ..['lastErrorCode'] = 'STABLE_MISSING');
    expect(missing.stage, StorageMigrationStage.missing);
    final revoked = adapter.fromWorkspaceObservation(s00Receipt()
      ..['authorityState'] = 'permission_lost'
      ..['lastErrorCode'] = 'PERMISSION_REVOKED');
    expect(revoked.stage, StorageMigrationStage.permissionLost);
  });

  test('invalid digest, source and path cannot be quietly accepted', () {
    for (final invalid in [
      s00Receipt()..['sourceHash'] = 'bad',
      s00Receipt()..['destinationLogicalPath'] = '../Notes/bad.md',
      s00Receipt()..['destinationHash'] = digestA.toUpperCase(),
      s00Receipt()..['sourceRevision'] = -2,
      s00Receipt()..['checkedAt'] = 'today',
      s00Receipt()..['providerCasGuaranteed'] = true,
      s00Receipt()..['authorityActivated'] = true,
      s00Receipt()..['fileObservationMatchesHead'] = 'yes',
    ]) {
      expect(() => adapter.fromWorkspaceObservation(invalid),
          throwsFormatException);
    }
  });
}
