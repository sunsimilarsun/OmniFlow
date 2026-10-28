import 'dart:convert';

import 'backup_digest.dart';
import 'backup_identity_ledger.dart';
import 'backup_manifest.dart';
import 'backup_zip_preflight.dart';

/// Read-only S03 <-> S00/S01-S08 integration contracts. These are adapter
/// input facts, NOT a new Storage API, provider, repository or restore engine.
class BackupB2Requirements {
  static const restoreOrder = <String>[
    's01', 's02', 's04', 's05r', 's05i',
    's06', 's07', 's08h', 's08m',
  ];
  // Actual S00 WorkspaceFilePort Kotlin signatures as observed in #92.
  // PR is still Draft and not a frozen/public Flutter MethodChannel API.
  static const workspaceOperations = <String>[
    'workspaceGrantStatus', 'workspaceListSnapshot',
    'workspaceStageImmutable', 'workspaceCommitObservedHead',
    'workspaceReadVerified', 'workspaceReconcile',
  ];
  // Newly available S00 Draft recovery/evidence surface (still not
  // frozen or connected to a S03 Flutter API). B2 must use this shared owner
  // instead of adding an alternative per-backup recovery journal.
  static const workspaceRecoveryOperations = <String>[
    'workspacePrepareNextEpoch',
    'workspaceListArchive',
    'workspaceReadHistoricalVersion',
    'workspaceInspectRecovery',
    'workspacePreserveEvidence',
    'workspaceRestoreStable',
    'workspaceDismissPending',
  ];

  static const domainOperations = <String>[
    'snapshotInSingleReadTransaction', 'sourceRevisionHash',
    'validateSchema', 'dryRunConflicts', 'stageRestore',
    'activateOrRollback', 'rebuildDerivedIndex',
  ];
  static const errorCodes = <String>[
    'S03_PERMISSION_REVOKED', 'S03_PERMISSION_READ_ONLY',
    'S03_WORKSPACE_CHANGED', 'S03_PROVIDER_UNSUPPORTED',
    'S03_SPACE_UNKNOWN', 'S03_INSUFFICIENT_SPACE',
    'S03_SOURCE_SNAPSHOT_UNVERIFIED', 'S03_SOURCE_CHANGED',
    'S03_SNAPSHOT_RECEIPT_MISMATCH', 'S03_WRITER_NOT_READY',
    'S03_OLD_WRITER_ACTIVE', 'S03_RESTORE_INTERRUPTED',
    'S03_IDENTITY_LEDGER_MISSING', 'S03_RECORD_CONFLICT',
    'S03_SCHEMA_UNSUPPORTED', 'S03_RELATION_NOT_CLOSED',
    'S03_S00_BLOB_TOO_LARGE', 'S03_STAGING_LENGTH_MISMATCH',
    'S03_STAGING_HASH_MISMATCH', 'S03_S00_UNMAPPED_ERROR',
  ];
}

/// Must originate from a real S00 grant/capability read, never from the ZIP.
/// The actual S00 method signatures are still owned/frozen by S00.
class BackupWorkspaceFacts {
  const BackupWorkspaceFacts({
    required this.grant,
    required this.workspaceId,
    required this.readbackSupported,
    required this.immutableStagingSupported,
    required this.commitSupported,
    required this.legacyWritersFrozen,
    this.availableFreeBytes,
  });
  final String grant; // available/read_only/permission_lost/unconfigured/...
  final String? workspaceId;
  final bool readbackSupported;
  final bool immutableStagingSupported;
  final bool commitSupported;
  final bool legacyWritersFrozen;
  final int? availableFreeBytes;
}

/// Domain-owner receipt from a stable snapshot, supplied OUTSIDE the ZIP.
/// The archive's untrusted self-declared sha256 is never enough on its own.
class BackupSourceSnapshotEvidence {
  const BackupSourceSnapshotEvidence({
    required this.moduleId,
    required this.schemaVersion,
    required this.sourceRevision,
    required this.sourceWatermark,
    required this.sourceCount,
    required this.includedCount,
    required this.relationCount,
    required this.snapshotReceiptSha256,
    required this.transactionStable,
    required this.sourceAuthority,
  });

  final String moduleId;
  final int schemaVersion;
  final String sourceRevision;
  final String sourceWatermark;
  final int sourceCount;
  final int includedCount;
  final int relationCount;
  final String snapshotReceiptSha256;
  final bool transactionStable;
  final String sourceAuthority;

  bool matches(ModuleBackupManifest manifest) {
    return transactionStable &&
        moduleId == manifest.moduleId &&
        schemaVersion == manifest.schemaVersion &&
        sourceRevision == manifest.sourceRevision &&
        sourceWatermark == manifest.sourceWatermark &&
        sourceCount == manifest.sourceCount &&
        includedCount == manifest.includedCount &&
        relationCount == manifest.relationCount &&
        snapshotReceiptSha256 == manifest.snapshotReceiptSha256 &&
        sourceAuthority == manifest.authorityState &&
        RegExp(r'^[0-9a-f]{64}$').hasMatch(snapshotReceiptSha256);
  }
}

/// Live entity fingerprints are domain-owned read-only observations.
/// sourceGraphSha256 must include ordered source tuples, relationship
/// types/destinations and attachment refs; do not compare only body hashes.
class BackupLiveEntityFingerprint {
  const BackupLiveEntityFingerprint({
    required this.nativeId,
    required this.sourceRevision,
    required this.payloadSha256,
    required this.sourceGraphSha256,
    required this.lifecycle,
  });
  final String nativeId;
  final String sourceRevision;
  final String payloadSha256;
  final String sourceGraphSha256;
  final String lifecycle;
}

enum BackupRestoreDifference {
  createCandidate,
  skipIdentical,
  conflict,
  tombstoneHold,
  liveStateNotRead,
}

class BackupEntityDifference {
  const BackupEntityDifference({
    required this.moduleId,
    required this.nativeId,
    required this.kind,
    required this.difference,
  });
  final String moduleId;
  final String nativeId;
  final String kind;
  final BackupRestoreDifference difference;
}

class BackupModuleImpact {
  const BackupModuleImpact({
    required this.moduleId,
    required this.incoming,
    required this.createCandidates,
    required this.skipIdentical,
    required this.conflicts,
    required this.tombstoneHold,
    required this.unknown,
  });
  final String moduleId;
  final int incoming;
  final int createCandidates;
  final int skipIdentical;
  final int conflicts;
  final int tombstoneHold;
  final int unknown;
}

/// Audit counters distinguish imported archive claims, verified archive bytes
/// and genuine source/activation receipts. Unknown B2 counts remain null,
/// never 0 and never a synthetic "100% complete".
class BackupModuleCoverageAudit {
  const BackupModuleCoverageAudit({
    required this.moduleId,
    required this.claimedSourceCount,
    required this.claimedIncludedCount,
    required this.claimedOmittedCount,
    required this.claimedRelationCount,
    required this.archiveLedgerEntityCount,
    required this.claimedTombstoneCount,
    required this.trustedSourceReceiptMatches,
    this.eligibleCount,
    this.stagedCount,
    this.verifiedCount,
    this.activatedCount,
    this.skippedCount,
    this.conflictedCount,
  });
  final String moduleId;
  final int claimedSourceCount;
  final int claimedIncludedCount;
  final int claimedOmittedCount;
  final int claimedRelationCount;
  final int? archiveLedgerEntityCount;
  final int? claimedTombstoneCount;
  final bool trustedSourceReceiptMatches;
  final int? eligibleCount;
  final int? stagedCount;
  final int? verifiedCount;
  final int? activatedCount;
  final int? skippedCount;
  final int? conflictedCount;

  static BackupModuleCoverageAudit fromArchive(
    ModuleBackupManifest m, BackupIdentityLedger? ledger,
    BackupSourceSnapshotEvidence? evidence,
  ) => BackupModuleCoverageAudit(
    moduleId:m.moduleId,
    claimedSourceCount:m.sourceCount,
    claimedIncludedCount:m.includedCount,
    claimedOmittedCount:m.omittedCount,
    claimedRelationCount:m.relationCount,
    archiveLedgerEntityCount:ledger?.entities.length,
    claimedTombstoneCount:ledger?.entities
        .where((e) => e.state == 'tombstoned').length,
    trustedSourceReceiptMatches:evidence?.matches(m) == true,
  );
}

class BackupRestoreReview {
  const BackupRestoreReview({
    required this.errors,
    required this.differences,
    required this.impacts,
    required this.restoreOrder,
    this.coverage = const [],
    required this.requiresExplicitConfirmation,
    required this.keepOriginalArchive,
    required this.keepLegacyStores,
  });
  final List<String> errors;
  final List<BackupEntityDifference> differences;
  final List<BackupModuleImpact> impacts;
  final List<String> restoreOrder;
  final List<BackupModuleCoverageAudit> coverage;
  final bool requiresExplicitConfirmation;
  final bool keepOriginalArchive;
  final bool keepLegacyStores;

  /// B1 cannot activate external files or import entities, by construction.
  bool get canRestore => false;
}

/// Constructs an EXPLANATORY diff; never touches SAF/Room/SQLite/Media3.
/// A caller may omit live records or actual S00/owner facts; UNKNOWN is not
/// silently treated as a create or an already-restored record.
class BackupRestoreReviewer {
  static BackupRestoreReview preview(
    BackupPreflightReport report, {
    BackupWorkspaceFacts? workspace,
    Map<String, BackupSourceSnapshotEvidence> sourceEvidence = const {},
    Map<String, Map<String, BackupLiveEntityFingerprint>>? liveRecords,
  }) {
    final errors = <String>[];
    if (report.state == BackupPreflightState.rejected ||
        report.manifest == null) {
      errors.add('S03_PREFLIGHT_REJECTED');
      return _result(errors, const [], const [], const []);
    }
    final manifest = report.manifest!;
    if (report.state == BackupPreflightState.partial) {
      errors.add('S03_PARTIAL_ARCHIVE');
    }
    if (workspace == null) {
      errors.add('S03_WORKSPACE_UNVERIFIED');
    } else {
      if (workspace.grant == 'permission_lost') {
        errors.add('S03_PERMISSION_REVOKED');
      } else if (workspace.grant == 'read_only') {
        errors.add('S03_PERMISSION_READ_ONLY');
      } else if (workspace.grant != 'available') {
        errors.add('S03_PROVIDER_UNSUPPORTED');
      }
      if (workspace.workspaceId != manifest.workspaceId) {
        errors.add('S03_WORKSPACE_CHANGED');
      }
      if (!workspace.readbackSupported ||
          !workspace.immutableStagingSupported ||
          !workspace.commitSupported) {
        errors.add('S03_PROVIDER_UNSUPPORTED');
      }
      if (!workspace.legacyWritersFrozen) {
        errors.add('S03_OLD_WRITER_ACTIVE');
      }
      if (workspace.availableFreeBytes == null) {
        errors.add('S03_SPACE_UNKNOWN');
      } else if (workspace.availableFreeBytes! < report.requiredFreeBytes) {
        errors.add('S03_INSUFFICIENT_SPACE');
      }
    }
    final differences = <BackupEntityDifference>[];
    final impacts = <BackupModuleImpact>[];
    for (final id in BackupB2Requirements.restoreOrder) {
      final matching = manifest.modules.where((m) => m.moduleId == id);
      if (matching.isEmpty) continue;
      final module = matching.single;
      if (!sourceEvidence.containsKey(id)) {
        errors.add('S03_SOURCE_SNAPSHOT_UNVERIFIED:$id');
      } else if (!sourceEvidence[id]!.matches(module)) {
        errors.add('S03_SNAPSHOT_RECEIPT_MISMATCH:$id');
      }
      final ledger = report.identityLedgers[id];
      if (ledger == null && module.includedCount != 0) {
        errors.add('S03_IDENTITY_LEDGER_MISSING:$id');
      }
      var creates = 0, identical = 0, conflicts = 0, tombstones = 0, unknown = 0;
      if (ledger != null) {
        for (final entity in ledger.entities) {
          final current = liveRecords?[id];
          final live = current?[entity.nativeId];
          final BackupRestoreDifference difference;
          if (entity.state == 'tombstoned') {
            difference = BackupRestoreDifference.tombstoneHold;
            tombstones++;
          } else if (current == null) {
            difference = BackupRestoreDifference.liveStateNotRead;
            unknown++;
          } else if (live == null) {
            difference = BackupRestoreDifference.createCandidate;
            creates++;
          } else if (_same(live, entity)) {
            difference = BackupRestoreDifference.skipIdentical;
            identical++;
          } else {
            difference = BackupRestoreDifference.conflict;
            conflicts++;
          }
          differences.add(BackupEntityDifference(
            moduleId: id, nativeId: entity.nativeId,
            kind: entity.kind, difference: difference,
          ));
        }
      } else {
        unknown = module.includedCount;
      }
      if (conflicts > 0) errors.add('S03_RECORD_CONFLICT:$id');
      impacts.add(BackupModuleImpact(
        moduleId: id, incoming: module.includedCount,
        createCandidates: creates, skipIdentical: identical,
        conflicts: conflicts, tombstoneHold: tombstones, unknown: unknown,
      ));
    }
    // Even a fact-consistent B1 review cannot prove the S00 restore executor,
    // post-write readback, immutable commits or rollback exist.
    errors.add('S03_WRITER_NOT_READY');
    final coverage = manifest.modules.map((m) =>
        BackupModuleCoverageAudit.fromArchive(
            m, report.identityLedgers[m.moduleId], sourceEvidence[m.moduleId]))
        .toList();
    return _result(errors, differences, impacts,
        BackupB2Requirements.restoreOrder.where(
            (id) => manifest.modules.any((m) => m.moduleId == id)).toList(),
        coverage);
  }

  static String _graph(BackupEntityIdentity record) {
    return backupSha256(utf8.encode(jsonEncode({
      'sourceLinks': record.sourceLinks.map((s) => s.toJson()).toList(),
      'relations': record.relations.map((r) => r.toJson()).toList(),
      'attachmentPaths': record.attachmentPaths,
    })));
  }

  static bool _same(BackupLiveEntityFingerprint live,
      BackupEntityIdentity incoming) {
    return live.nativeId == incoming.nativeId &&
        live.sourceRevision == incoming.sourceRevision &&
        live.payloadSha256 == incoming.payloadSha256 &&
        live.sourceGraphSha256 == _graph(incoming) &&
        live.lifecycle == incoming.state;
  }

  /// B2 owner uses this to fingerprint its independently-read live entity,
  /// retaining exact tuple/relation order. This is a digest, not a secret key.
  static String incomingSourceGraphSha256(BackupEntityIdentity record) =>
      _graph(record);

  static BackupRestoreReview _result(
    List<String> errors,
    List<BackupEntityDifference> differences,
    List<BackupModuleImpact> impacts,
    List<String> order,
    [List<BackupModuleCoverageAudit> coverage = const []]
  ) => BackupRestoreReview(
    errors: List.unmodifiable(errors.toSet()),
    differences: List.unmodifiable(differences),
    impacts: List.unmodifiable(impacts),
    restoreOrder: List.unmodifiable(order),
    coverage: List.unmodifiable(coverage),
    requiresExplicitConfirmation: true,
    keepOriginalArchive: true,
    keepLegacyStores: true,
  );
}
