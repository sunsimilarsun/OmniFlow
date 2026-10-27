import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';
import 'package:omniflow/src/storage/storage_manager_policy.dart';

void main() {
  test('unknown differs from a verified zero and negative totals are rejected',
      () {
    final unknown = ModuleStorageStatus(module: 'notes', label: '笔记');
    expect(unknown.audit, isNull);
    expect(unknown.visibleStage, StorageMigrationStage.unchecked);
    expect(unknown.evidenceFor(MigrationGate.g5), GateEvidence.unchecked);
    expect(MigrationAudit(sourceRecordCount: 0).hasActivationEvidence, isFalse);
    expect(() => MigrationAudit(eligibleCount: -1), throwsArgumentError);
    expect(() => MigrationAudit(sourceRecordCount: 1, eligibleCount: 2),
        throwsArgumentError);
  });

  test('a fake file-primary claim cannot bypass full audit proof', () {
    final module = ModuleStorageStatus(
      module: 'notes',
      label: '笔记',
      stage: StorageMigrationStage.filePrimary,
      legacyAuthority: StorageAuthority.legacy,
      fileAuthority: StorageAuthority.file,
      filesOpenable: true,
      audit: MigrationAudit(sourceRecordCount: 2, activatedCount: 2),
    );
    expect(module.visibleStage, StorageMigrationStage.partial);
  });

  test('complete backend proof still requires separate G5 evidence', () {
    final module = ModuleStorageStatus(
      module: 'notes',
      label: '笔记',
      stage: StorageMigrationStage.filePrimary,
      fileAuthority: StorageAuthority.file,
      filesOpenable: true,
      audit: MigrationAudit(
        sourceRecordCount: 2, eligibleCount: 2,
        stagedCount: 2, verifiedCount: 2, activatedCount: 2,
        skippedCount: 0, conflictedCount: 0,
        sourceWatermark: 'source-transaction-7',
        stableSourceSnapshot: true, relationsClosed: true,
        legacyWriterFrozen: true, independentFileRead: true,
        indexRebuildable: true,
      ),
    );
    expect(module.visibleStage, StorageMigrationStage.filePrimary);
    expect(module.evidenceFor(MigrationGate.g5), GateEvidence.unchecked);
  });

  test('external file hash change is a conflict even with optimistic stages',
      () {
    final receipt = MigrationReceipt(
      module: 'notes', nativeId: 'stable-id-1',
      stage: StorageMigrationStage.verified,
      expectedFileHash: 'aaa', observedFileHash: 'bbb',
      sourceRevision: '7', destinationLogicalPath: 'Notes/note.md',
    );
    final module = ModuleStorageStatus(
      module: 'notes', label: '笔记',
      stage: StorageMigrationStage.filePrimary,
      receipts: [receipt],
    );
    expect(receipt.fileChangedExternally, isTrue);
    expect(module.hasConflict, isTrue);
    expect(module.visibleStage, StorageMigrationStage.conflict);
  });

  test('partial and invalid backups are never treated as full', () {
    const partial = StorageStatus(backupState: StorageBackupState.partial);
    const invalid = StorageStatus(backupState: StorageBackupState.invalid);
    expect(partial.hasPartialMigration, isTrue);
    expect(invalid.hasPartialMigration, isTrue);
    final conflict = ConflictDescriptor(
      id: 'c-1', module: 'notes', nativeId: 'original-id',
      reason: 'external edit', legacyHash: 'a', fileHash: 'b',
    );
    expect(conflict.legacyHash, isNot(conflict.fileHash));
  });

  test('all risky actions remain blocked and require explicit safeguards', () {
    const available = StorageStatus(grant: StorageGrantState.available);
    const lost = StorageStatus(grant: StorageGrantState.permissionLost);
    for (final action in StorageManagerAction.values) {
      expect(StorageActionPolicy.forAction(action, available).canExecute,
          isFalse);
      expect(StorageActionPolicy.forAction(action, lost).canExecute, isFalse);
    }
    final restore = StorageActionPolicy.forAction(
        StorageManagerAction.restoreBackup, available);
    expect(restore.requirements, contains(StorageActionRequirement.backupPreflight));
    expect(restore.requirements, contains(StorageActionRequirement.compareBothSides));
    expect(restore.requirements, contains(StorageActionRequirement.explicitConfirmation));
    final rollback = StorageActionPolicy.forAction(
        StorageManagerAction.rollback, lost);
    expect(rollback.requirements, contains(StorageActionRequirement.compareBothSides));
  });
}
