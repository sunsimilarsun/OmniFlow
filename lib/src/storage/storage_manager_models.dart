/// B1-only read models for the future S00/S01-S08 status providers.
///
/// No SAF calls, Room reads, private cache or fabricated migration counts occur
/// here. A null fact means "not checked", not zero or success.
enum StorageGrantState {
  unchecked,
  loading,
  empty,
  unconfigured,
  available,
  readOnly,
  permissionLost,
  unsupported,
}

enum StorageMigrationStage {
  unchecked,
  legacyAuthority,
  staged,
  verified,
  activationPending,
  filePrimary,
  conflict,
  partial,
  permissionLost,
  missing,
  unsupported,
  unverified,
  tombstoned,
}

enum StorageAuthority { unchecked, legacy, file, none }

enum StorageIndexState { unchecked, ready, needsRebuild, rebuilding, failed }

/// Aligned with S03's complete/partial backup semantics.
enum StorageBackupState { unchecked, complete, partial, invalid }

enum MigrationGate { g0, g1, g2, g3, g4, g5 }

enum GateEvidence {
  unchecked,
  sourceOnly,
  blocked,
  notRun,
  passExecuted,
}

/// SAF reports may not expose capacity or write/rename flags.
class WorkspaceCapabilities {
  const WorkspaceCapabilities({
    this.canRead,
    this.canWrite,
    this.canCreate,
    this.canRename,
    this.usedBytes,
    this.availableBytes,
  });

  final bool? canRead;
  final bool? canWrite;
  final bool? canCreate;
  final bool? canRename;
  final int? usedBytes;
  final int? availableBytes;
}

/// Bounded existence observation, never a filesystem tree or permission grant.
class WorkspaceFolderObservation {
  const WorkspaceFolderObservation({required this.name, required this.exists});

  final String name;
  final bool exists;
}

/// Values must come from a domain-owned, consistent source snapshot/receipt;
/// legacy UI pagination, candidate filenames and cached search hits are NOT
/// valid sources of complete migration counts.
class MigrationAudit {
  MigrationAudit({
    this.sourceRecordCount,
    this.eligibleCount,
    this.stagedCount,
    this.verifiedCount,
    this.activatedCount,
    this.skippedCount,
    this.conflictedCount,
    this.tombstoneCount,
    this.relationCount,
    this.sourceWatermark,
    this.stableSourceSnapshot,
    this.relationsClosed,
    this.legacyWriterFrozen,
    this.independentFileRead,
    this.indexRebuildable,
    this.failureReasons = const [],
  }) {
    final counts = <int?>[
      sourceRecordCount, eligibleCount, stagedCount, verifiedCount,
      activatedCount, skippedCount, conflictedCount, tombstoneCount,
      relationCount,
    ];
    if (counts.any((count) => count != null && count < 0)) {
      throw ArgumentError.value(counts, 'counts', 'Counts cannot be negative');
    }
    if (sourceRecordCount != null && eligibleCount != null &&
        eligibleCount! > sourceRecordCount!) {
      throw ArgumentError('Eligible records exceed source records');
    }
    if (stagedCount != null && verifiedCount != null &&
        verifiedCount! > stagedCount!) {
      throw ArgumentError('Verified records exceed staged records');
    }
    if (verifiedCount != null && activatedCount != null &&
        activatedCount! > verifiedCount!) {
      throw ArgumentError('Activated records exceed verified records');
    }
  }

  final int? sourceRecordCount;
  final int? eligibleCount;
  final int? stagedCount;
  final int? verifiedCount;
  final int? activatedCount;
  final int? skippedCount;
  final int? conflictedCount;
  final int? tombstoneCount;
  final int? relationCount;
  final String? sourceWatermark;
  final bool? stableSourceSnapshot;
  final bool? relationsClosed;
  final bool? legacyWriterFrozen;
  final bool? independentFileRead;
  final bool? indexRebuildable;
  final List<String> failureReasons;

  /// A claim of file authority requires positive evidence, not a high count.
  /// Runtime/device G5 acceptance is tracked separately.
  bool get hasActivationEvidence =>
      sourceWatermark != null &&
      sourceWatermark!.isNotEmpty &&
      stableSourceSnapshot == true &&
      relationsClosed == true &&
      legacyWriterFrozen == true &&
      independentFileRead == true &&
      indexRebuildable == true &&
      sourceRecordCount != null &&
      eligibleCount != null &&
      verifiedCount != null &&
      activatedCount != null &&
      stagedCount != null &&
      skippedCount == 0 &&
      conflictedCount == 0 &&
      eligibleCount == activatedCount &&
      verifiedCount! >= activatedCount! &&
      stagedCount! >= verifiedCount! &&
      failureReasons.isEmpty;
}

/// A portable identity *reference*, not another domain record codec.
/// Existing IDs, kinds and revision strings remain unchanged across devices.
class StorageRecordReference {
  const StorageRecordReference({
    required this.module,
    required this.nativeId,
    this.kind,
    this.revision,
    this.contentHash,
    this.relationType,
  });

  final String module;
  final String nativeId;
  final String? kind;
  final String? revision;
  final String? contentHash;
  final String? relationType;
}

/// Record-level evidence for a specific pre-existing domain identity.
/// A checkedAt timestamp never decides a conflict or promotes authority.
class MigrationReceipt {
  const MigrationReceipt({
    required this.module,
    required this.nativeId,
    required this.stage,
    this.sourceRevision,
    this.sourceHash,
    this.sourceOwner,
    this.sourceKey,
    this.sourceSnapshotWatermark,
    this.relatedRecords = const [],
    this.attachmentReferences = const [],
    this.relationsVerified,
    this.attachmentsVerified,
    this.destinationLogicalPath,
    this.destinationHash,
    this.expectedFileHash,
    this.observedFileHash,
    this.fileFormatVersion,
    this.checkedAt,
    this.lastErrorCode,
    this.headSha256,
    this.headGeneration,
    this.headEpoch,
    this.globalGeneration,
    this.epochCount,
    this.archivedEpochCount,
    this.orphanFileCount,
    this.historyArchivedInPlace,
    this.headSourceRevision,
    this.sourceRevisionChecked,
    this.authorityActivated,
    this.providerCasGuaranteed,
    this.pendingRecovery,
    this.stableFilePresent,
    this.stagedFileCount,
    this.headMarkerCount,
    this.observationTruncated,
    this.fileObservationMatchesHead,
  });

  final String module;
  final String nativeId;
  final StorageMigrationStage stage;
  final String? sourceRevision;
  final String? sourceHash;
  /// Source tuple is kept for in-process reconciliation, never UI display/ZIP.
  final String? sourceOwner;
  final String? sourceKey;
  final String? sourceSnapshotWatermark;
  final List<StorageRecordReference> relatedRecords;
  final List<StorageRecordReference> attachmentReferences;
  final bool? relationsVerified;
  final bool? attachmentsVerified;
  final String? destinationLogicalPath;
  final String? destinationHash;
  final String? expectedFileHash;
  final String? observedFileHash;
  final String? fileFormatVersion;
  final DateTime? checkedAt;
  final String? lastErrorCode;
  /// S00 observed marker metadata: none of these are an Authority grant.
  final String? headSha256;
  /// Local g1..g256 marker; global generation can reach 131072.
  final int? headGeneration;
  final int? headEpoch;
  final int? globalGeneration;
  final int? epochCount;
  final int? archivedEpochCount;
  final int? orphanFileCount;
  final bool? historyArchivedInPlace;
  final String? headSourceRevision;
  final bool? sourceRevisionChecked;
  final bool? authorityActivated;
  final bool? providerCasGuaranteed;
  final bool? pendingRecovery;
  final bool? stableFilePresent;
  final int? stagedFileCount;
  final int? headMarkerCount;
  final bool? observationTruncated;
  final bool? fileObservationMatchesHead;

  bool get fileChangedExternally =>
      expectedFileHash != null &&
      observedFileHash != null &&
      expectedFileHash != observedFileHash;
}

/// Describes both sides without selecting a winner or copying raw text.
class ConflictDescriptor {
  const ConflictDescriptor({
    required this.id,
    required this.module,
    required this.nativeId,
    required this.reason,
    this.legacyRevision,
    this.legacyHash,
    this.fileRevision,
    this.fileHash,
    this.fileLogicalPath,
  });

  final String id;
  final String module;
  final String nativeId;
  final String reason;
  final String? legacyRevision;
  final String? legacyHash;
  final String? fileRevision;
  final String? fileHash;
  final String? fileLogicalPath;
}

/// Read-only plan; no restore executor is provided by S09 B1.
class RecoveryPlan {
  const RecoveryPlan({
    this.lastRecoverableStage = StorageMigrationStage.unchecked,
    this.summary,
    this.lastErrorCode,
    this.needsDryRun = true,
    this.needsDiffReview = true,
    this.needsExplicitConfirmation = true,
    this.backupState = StorageBackupState.unchecked,
  });

  final StorageMigrationStage lastRecoverableStage;
  final String? summary;
  final String? lastErrorCode;
  final bool needsDryRun;
  final bool needsDiffReview;
  final bool needsExplicitConfirmation;
  final StorageBackupState backupState;
}

class ModuleStorageStatus {
  ModuleStorageStatus({
    required this.module,
    required this.label,
    this.stage = StorageMigrationStage.unchecked,
    this.legacyAuthority = StorageAuthority.unchecked,
    this.fileAuthority = StorageAuthority.unchecked,
    this.audit,
    this.indexState = StorageIndexState.unchecked,
    this.snapshotStale,
    this.filesOpenable,
    this.lastErrorCode,
    this.receipts = const [],
    this.conflicts = const [],
    this.gates = const {},
    this.recovery,
  });

  final String module;
  final String label;
  final StorageMigrationStage stage;
  final StorageAuthority legacyAuthority;
  final StorageAuthority fileAuthority;
  final MigrationAudit? audit;
  final StorageIndexState indexState;
  final bool? snapshotStale;
  final bool? filesOpenable;
  final String? lastErrorCode;
  final List<MigrationReceipt> receipts;
  final List<ConflictDescriptor> conflicts;
  final Map<MigrationGate, GateEvidence> gates;
  final RecoveryPlan? recovery;

  bool get hasConflict =>
      conflicts.isNotEmpty ||
      (audit?.conflictedCount ?? 0) > 0 ||
      receipts.any((receipt) =>
          receipt.stage == StorageMigrationStage.conflict ||
          receipt.fileChangedExternally);

  bool get hasUnverifiedLinks => receipts.any((receipt) =>
      (receipt.relatedRecords.isNotEmpty && receipt.relationsVerified != true) ||
      (receipt.attachmentReferences.isNotEmpty &&
          receipt.attachmentsVerified != true));

  /// Fail closed: a reported filePrimary claim without full activation
  /// evidence is shown as partial, not a completed migration.
  StorageMigrationStage get visibleStage {
    if (hasConflict) return StorageMigrationStage.conflict;
    if (snapshotStale == true && stage != StorageMigrationStage.unchecked) {
      return StorageMigrationStage.partial;
    }
    if (stage == StorageMigrationStage.filePrimary &&
        (hasUnverifiedLinks ||
            receipts.any((receipt) =>
                receipt.authorityActivated != true ||
                receipt.sourceRevisionChecked != true ||
                receipt.pendingRecovery == true ||
                receipt.observationTruncated == true) ||
            audit?.hasActivationEvidence != true ||
            fileAuthority != StorageAuthority.file ||
            filesOpenable != true)) {
      return StorageMigrationStage.partial;
    }
    if ((stage == StorageMigrationStage.verified ||
         stage == StorageMigrationStage.activationPending) &&
        (filesOpenable == false || hasUnverifiedLinks)) {
      return StorageMigrationStage.partial;
    }
    return stage;
  }

  GateEvidence evidenceFor(MigrationGate gate) =>
      gates[gate] ?? GateEvidence.unchecked;
}

/// S00 is the sole eventual source of grant/provider facts. A missing reader
/// results in unchecked, not "available" or a fake completed migration.
class StorageStatus {
  const StorageStatus({
    this.grant = StorageGrantState.unchecked,
    this.workspaceId,
    this.snapshotId,
    this.snapshotStale,
    this.partialReasons = const [],
    this.directory,
    this.capabilities = const WorkspaceCapabilities(),
    this.folders = const [],
    this.modules = const [],
    this.backupState = StorageBackupState.unchecked,
    this.recovery,
    this.checkedAt,
    this.lastErrorCode,
  });

  final StorageGrantState grant;
  /// Workspace IDs are opaque SAF context, never replacement business IDs.
  final String? workspaceId;
  final String? snapshotId;
  final bool? snapshotStale;
  final List<String> partialReasons;
  final String? directory;
  final WorkspaceCapabilities capabilities;
  final List<WorkspaceFolderObservation> folders;
  final List<ModuleStorageStatus> modules;
  final StorageBackupState backupState;
  final RecoveryPlan? recovery;
  final DateTime? checkedAt;
  final String? lastErrorCode;

  bool get accessible =>
      grant == StorageGrantState.available ||
      grant == StorageGrantState.readOnly;

  bool get hasPartialMigration =>
      snapshotStale == true ||
      partialReasons.isNotEmpty ||
      backupState == StorageBackupState.partial ||
      backupState == StorageBackupState.invalid ||
      modules.any((module) =>
          module.visibleStage == StorageMigrationStage.partial ||
          module.visibleStage == StorageMigrationStage.conflict ||
          module.visibleStage == StorageMigrationStage.permissionLost ||
          module.visibleStage == StorageMigrationStage.missing ||
          module.visibleStage == StorageMigrationStage.unsupported ||
          module.visibleStage == StorageMigrationStage.unverified ||
          module.audit?.failureReasons.isNotEmpty == true);
}

/// B10/S00 will inject a real on-demand reader after port freeze.
/// This type intentionally does not create a second SAF client/provider.
typedef StorageStatusReader = Future<StorageStatus> Function();
