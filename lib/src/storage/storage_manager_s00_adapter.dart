import 'storage_manager_codec.dart';
import 'storage_manager_models.dart';

/// Read-only B1 adapter to the actual S00 Kotlin WorkspaceFilePort shapes
/// discovered on PR #92. The port is not yet a frozen Flutter MethodChannel.
/// No SAF read/write, ledger creation, user confirmation or cutover happens here.
class StorageManagerS00ObservationAdapter {
  const StorageManagerS00ObservationAdapter();

  String _str(Object? raw, String error, {int max = 512}) {
    if (raw is! String || raw.isEmpty || raw.length > max ||
        raw.runes.any((unit) => unit < 32 || unit == 127)) {
      throw FormatException(error);
    }
    return raw;
  }

  String? _strOrNull(Object? value, String error, {int max = 512}) =>
      value == null ? null : _str(value, error, max: max);

  int _positive(Object? raw, String error, {int max = 9000000000000}) {
    if (raw is! int || raw < 1 || raw > max) {
      throw FormatException(error);
    }
    return raw;
  }

  int? _countOrNull(Object? value, String error, {int max = 1000000000}) {
    if (value == null) return null;
    if (value is! int || value < 0 || value > max) {
      throw FormatException(error);
    }
    return value;
  }

  bool _requiredFlag(Object? raw, String error) {
    if (raw is! bool) throw FormatException(error);
    return raw;
  }

  bool? _maybeFlag(Object? raw, String error) {
    if (raw == null) return null;
    return _requiredFlag(raw, error);
  }

  /// Actual S00 workspaceGrantStatus: state, authority=none, workspaceId,
  /// directoryCanCreate, logicalRoots[{name,exists}], lazyCreation and
  /// providerCasGuaranteed=false. Neither file totals nor storage capacity
  /// can be inferred from this observation.
  StorageStatus fromWorkspaceGrant(Map<String, Object?> raw) {
    if (raw['authority'] != 'none' ||
        raw['providerCasGuaranteed'] != false ||
        raw['lazyCreation'] != true) {
      throw const FormatException('S09_S00_UNFROZEN_GRANT_CONTRACT');
    }
    final state = switch (raw['state']) {
      'available' => StorageGrantState.available,
      'read_only' => StorageGrantState.readOnly,
      'unsupported' => StorageGrantState.unsupported,
      _ => throw const FormatException('S09_S00_UNKNOWN_GRANT_STATE'),
    };
    final id = _str(raw['workspaceId'], 'S09_S00_INVALID_WORKSPACE_ID');
    final create = _requiredFlag(
        raw['directoryCanCreate'], 'S09_S00_INVALID_CREATE_FLAG');
    final roots = raw['logicalRoots'];
    if (roots is! List || roots.length > 32) {
      throw const FormatException('S09_S00_INVALID_LOGICAL_ROOTS');
    }
    final folders = <WorkspaceFolderObservation>[];
    final names = <String>{};
    for (final root in roots) {
      if (root is! Map) {
        throw const FormatException('S09_S00_INVALID_LOGICAL_ROOT');
      }
      final name = _str(root['name'], 'S09_S00_INVALID_FOLDER', max: 100);
      if (!names.add(name.toLowerCase())) {
        throw const FormatException('S09_S00_DUPLICATE_FOLDER');
      }
      final exists = _requiredFlag(
          root['exists'], 'S09_S00_INVALID_FOLDER_EXISTENCE');
      folders.add(WorkspaceFolderObservation(name: name, exists: exists));
    }
    final snapshot = StorageStatus(
      grant: state,
      workspaceId: id,
      folders: List<WorkspaceFolderObservation>.unmodifiable(folders),
      capabilities: WorkspaceCapabilities(
        canRead: true,
        // A create-capable tree does not prove safe replacement of old files.
        canWrite: state == StorageGrantState.readOnly ? false : null,
        canCreate: create,
        canRename: null,
      ),
    );
    // Reuse S09 codec validation, never duplicate S00 storage semantics.
    const StorageManagerReceiptCodec().encode(snapshot);
    return snapshot;
  }

  /// Actual S00 workspaceListSnapshot / workspaceReconcile observation.
  /// Ignores untrusted stageNames/headNames when constructing user-visible UI.
  /// No per-item observation can prove a complete module authority switch.
  MigrationReceipt fromWorkspaceObservation(Map<String, Object?> raw) {
    final module = _str(raw['module'], 'S09_S00_INVALID_MODULE', max: 40);
    final id = _str(raw['nativeId'], 'S09_S00_INVALID_NATIVE_ID');
    final revision = _positive(
        raw['sourceRevision'], 'S09_S00_INVALID_SOURCE_REVISION');
    final checkedMs = _positive(raw['checkedAt'], 'S09_S00_INVALID_CHECKED_AT',
        max: 253402300799999);
    final sourceChecked = _requiredFlag(
        raw['sourceRevisionChecked'], 'S09_S00_INVALID_SOURCE_CHECK');
    final activated = _requiredFlag(
        raw['authorityActivated'], 'S09_S00_INVALID_AUTHORITY_FLAG');
    final cas = _requiredFlag(
        raw['providerCasGuaranteed'], 'S09_S00_INVALID_PROVIDER_FLAG');
    if (activated || cas) {
      // S00 PR #92 explicitly reports false for both. A new authority
      // protocol requires a reviewed v2 adapter, never silent promotion.
      throw const FormatException('S09_S00_AUTHORITY_CONTRACT_CHANGED');
    }
    final error = _strOrNull(
        raw['lastErrorCode'], 'S09_S00_INVALID_ERROR', max: 120);
    final pending = _maybeFlag(raw['pendingRecovery'], 'S09_S00_BAD_PENDING');
    final truncated = _maybeFlag(raw['truncated'], 'S09_S00_BAD_TRUNCATION');
    final match = _maybeFlag(raw['fileObservationMatchesHead'],
        'S09_S00_BAD_HEAD_MATCH');
    final headRevision = _countOrNull(
        raw['headCurrentSourceRevision'], 'S09_S00_BAD_HEAD_REVISION',
        max: 9000000000000);
    final headGen = _countOrNull(
        raw['generation'], 'S09_S00_BAD_HEAD_GENERATION', max: 256);
    var stage = switch (raw['authorityState']) {
      'legacy_authority' => StorageMigrationStage.legacyAuthority,
      'staged' => StorageMigrationStage.staged,
      'verified' => StorageMigrationStage.verified,
      'activation_pending' => StorageMigrationStage.activationPending,
      'file_primary' => StorageMigrationStage.partial,
      'conflict' => StorageMigrationStage.conflict,
      'partial' => StorageMigrationStage.partial,
      'permission_lost' => StorageMigrationStage.permissionLost,
      'missing' => StorageMigrationStage.missing,
      'unsupported' => StorageMigrationStage.unsupported,
      'unverified' => StorageMigrationStage.unverified,
      'tombstoned' => StorageMigrationStage.tombstoned,
      _ => throw const FormatException('S09_S00_UNKNOWN_AUTHORITY_STATE'),
    };
    if (stage == StorageMigrationStage.verified &&
        (!sourceChecked || match != true)) {
      stage = StorageMigrationStage.unverified;
    }
    if (headRevision != null && headRevision != revision &&
        stage != StorageMigrationStage.conflict &&
        stage != StorageMigrationStage.permissionLost &&
        stage != StorageMigrationStage.missing) {
      stage = StorageMigrationStage.unverified;
    }
    if ((pending == true || truncated == true) &&
        stage != StorageMigrationStage.conflict &&
        stage != StorageMigrationStage.permissionLost &&
        stage != StorageMigrationStage.missing) {
      stage = StorageMigrationStage.partial;
    }
    if (error != null) {
      if (error == 'PERMISSION_REVOKED') {
        stage = StorageMigrationStage.permissionLost;
      } else if (error == 'STABLE_MISSING' ||
          error == 'WORKSPACE_MISSING' || error == 'STAGE_MISSING') {
        stage = StorageMigrationStage.missing;
      } else if (error.contains('CONFLICT') ||
          error == 'UNTRACKED_STABLE_FILE' ||
          error == 'ARCHIVE_GAP_OR_FORK' ||
          error == 'ARCHIVE_ANCHOR_CONFLICT') {
        stage = StorageMigrationStage.conflict;
      } else if (stage != StorageMigrationStage.permissionLost) {
        stage = StorageMigrationStage.partial;
      }
    }
    final receipt = MigrationReceipt(
      module: module, nativeId: id, stage: stage,
      sourceRevision: revision.toString(),
      sourceHash: _str(raw['sourceHash'], 'S09_S00_INVALID_SOURCE_HASH',
          max: 64),
      destinationLogicalPath: _str(raw['destinationLogicalPath'],
          'S09_S00_INVALID_LOGICAL_PATH'),
      destinationHash: _strOrNull(raw['destinationHash'],
          'S09_S00_INVALID_CONTENT_HASH', max: 64),
      observedFileHash: _strOrNull(raw['stableObservedSha256'],
          'S09_S00_INVALID_STABLE_HASH', max: 64),
      fileFormatVersion: _str(raw['fileFormatVersion'],
          'S09_S00_INVALID_FORMAT_VERSION', max: 80),
      checkedAt: DateTime.fromMillisecondsSinceEpoch(checkedMs, isUtc: true),
      lastErrorCode: error,
      headSha256: _strOrNull(raw['headSha256'], 'S09_S00_BAD_HEAD_SHA',
          max: 64),
      headGeneration: headGen,
      headEpoch: _countOrNull(
          raw['headEpoch'], 'S09_S00_BAD_HEAD_EPOCH', max: 512),
      globalGeneration: _countOrNull(
          raw['globalGeneration'], 'S09_S00_BAD_GLOBAL_GENERATION',
          max: 131072),
      epochCount: _countOrNull(
          raw['epochCount'], 'S09_S00_BAD_EPOCH_COUNT', max: 512),
      archivedEpochCount: _countOrNull(
          raw['archivedEpochCount'], 'S09_S00_BAD_ARCHIVED_COUNT', max: 512),
      orphanFileCount: _countOrNull(
          raw['orphanCount'], 'S09_S00_BAD_ORPHAN_COUNT'),
      historyArchivedInPlace: _maybeFlag(
          raw['historyArchivedInPlace'], 'S09_S00_BAD_ARCHIVE_FLAG'),
      headSourceRevision: headRevision?.toString(),
      sourceRevisionChecked: sourceChecked,
      authorityActivated: activated,
      providerCasGuaranteed: cas,
      pendingRecovery: pending,
      stableFilePresent: _maybeFlag(
          raw['stableFilePresent'], 'S09_S00_BAD_STABLE_FLAG'),
      stagedFileCount: _countOrNull(
          raw['stageCount'], 'S09_S00_BAD_STAGE_COUNT'),
      headMarkerCount: _countOrNull(
          raw['headCount'], 'S09_S00_BAD_HEAD_COUNT'),
      observationTruncated: truncated,
      fileObservationMatchesHead: match,
    );
    // Both the primary identity and every optional digest/path are checked
    // by our shared, strict status projection; no extra filesystem calls.
    const StorageManagerReceiptCodec().encode(StorageStatus(modules: [
      ModuleStorageStatus(module: module, label: module, receipts: [receipt]),
    ]));
    return receipt;
  }
}
