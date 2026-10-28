import '../content/documents_workspace_client.dart';
import 'storage_manager_models.dart';
import 'storage_manager_s00_adapter.dart';

/// Identical six-field S00 WorkspaceFileLedger.Target. Never derive nativeId
/// from SAF documentId or replace a domain source revision with the clock.
class StorageRecoveryTarget {
  const StorageRecoveryTarget({
    required this.module, required this.nativeId, required this.logicalPath,
    required this.sourceRevision, required this.sourceHash,
    required this.formatVersion,
  });
  final String module;
  final String nativeId;
  final String logicalPath;
  final int sourceRevision;
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> get arguments => {
    'module': module, 'nativeId': nativeId, 'logicalPath': logicalPath,
    'sourceRevision': sourceRevision, 'sourceHash': sourceHash,
    'formatVersion': formatVersion,
  };
}

Map<String, Object?> _object(Object? raw, String message) {
  if (raw is! Map || raw.keys.any((key) => key is! String)) {
    throw FormatException(message);
  }
  return Map<String, Object?>.from(raw);
}

String _text(Object? raw, String message, {int max = 512}) {
  if (raw is! String || raw.isEmpty || raw.length > max ||
      raw.runes.any((unit) => unit < 32 || unit == 127)) {
    throw FormatException(message);
  }
  return raw;
}

String? _optional(Object? raw, String message, {int max = 512}) =>
    raw == null ? null : _text(raw, message, max: max);

int _integer(Object? raw, String message, {int min = 0, int max = 1000000000}) {
  if (raw is! int || raw < min || raw > max) throw FormatException(message);
  return raw;
}

bool _boolean(Object? raw, String message) {
  if (raw is! bool) throw FormatException(message);
  return raw;
}

bool _hash(String? value) =>
    value != null && RegExp(r'^[0-9a-f]{64}$').hasMatch(value);

String? _digest(Object? raw, String message) {
  if (raw == null) return null;
  final value = _text(raw, message, max: 64);
  if (!_hash(value)) throw FormatException(message);
  return value;
}

String _evidenceName(Object? raw) {
  final name = _text(raw, 'S09_INVALID_EVIDENCE_NAME', max: 120);
  if (!RegExp(r'^(data|head|anchor)-[a-zA-Z0-9._-]+$').hasMatch(name) ||
      name.contains('..')) {
    throw const FormatException('S09_INVALID_EVIDENCE_NAME');
  }
  return name;
}

/// Trust only one known S00 source-frozen protocol. The envelope is a schema
/// compatibility fence, not an authentication or G3 authority claim.
void _envelope(Map<String, Object?> raw) {
  if (raw['protocolVersion'] != 1 ||
      raw['protocolFormat'] != 'omniflow.workspace-port.v1' ||
      raw['providerCasGuaranteed'] != false ||
      raw['authorityActivated'] != false ||
      raw['authorityState'] == 'file_primary') {
    throw const FormatException('S09_UNSUPPORTED_S00_PORT_V1');
  }
}

class StorageRecoveryCandidate {
  const StorageRecoveryCandidate({
    required this.epoch, required this.name, required this.state,
    required this.observedSha256, required this.expectedSha256,
    required this.preservationAllowed, this.errorCode,
  });
  final int epoch;
  final String name;
  final String state;
  final String? observedSha256;
  final String? expectedSha256;
  final bool preservationAllowed;
  final String? errorCode;

  bool get canPreserve =>
      preservationAllowed && observedSha256 != null &&
      RegExp(r'^(data|head|anchor)-[a-zA-Z0-9._-]+$').hasMatch(name) &&
      !name.contains('..');

  factory StorageRecoveryCandidate.fromRaw(Object? raw) {
    final m = _object(raw, 'S09_INVALID_RECOVERY_CANDIDATE');
    final epoch = _integer(m['epoch'], 'S09_INVALID_RECOVERY_EPOCH',
        min: 1, max: 512);
    final name = _text(m['name'], 'S09_INVALID_RECOVERY_NAME', max: 120);
    final state = _text(m['state'], 'S09_INVALID_RECOVERY_STATE', max: 48);
    if (!const {
      'unreadable', 'invalid_stage_name', 'damaged_or_partial',
      'possibly_unlinked', 'orphan_unlinked', 'referenced_stage',
      'untrusted_marker', 'archive_anchor_inspect', 'committed_marker',
    }.contains(state)) {
      throw const FormatException('S09_UNKNOWN_RECOVERY_STATE');
    }
    final observed = _digest(m['observedSha256'], 'S09_BAD_OBSERVED_DIGEST');
    final expected = _digest(m['expectedSha256'], 'S09_BAD_EXPECTED_DIGEST');
    final allowed = m['preservationAllowed'] == null ? false :
        _boolean(m['preservationAllowed'], 'S09_BAD_PRESERVATION_FLAG');
    if (allowed && (observed == null ||
        !RegExp(r'^(data|head|anchor)-[a-zA-Z0-9._-]+$').hasMatch(name) ||
        name.contains('..'))) {
      throw const FormatException('S09_UNVERIFIED_RECOVERY_CANDIDATE');
    }
    return StorageRecoveryCandidate(
      epoch: epoch, name: name, state: state,
      observedSha256: observed, expectedSha256: expected,
      preservationAllowed: allowed,
      errorCode: _optional(m['errorCode'], 'S09_BAD_RECOVERY_ERROR', max: 120),
    );
  }
}

class StoragePendingProof {
  const StoragePendingProof({
    required this.kind, required this.pendingSha256,
    required this.canDismissWithoutFileChanges,
  });
  final String kind;
  final String? pendingSha256;
  final bool canDismissWithoutFileChanges;

  factory StoragePendingProof.fromRaw(Object? raw) {
    final m = _object(raw, 'S09_INVALID_PENDING_PROOF');
    final kind = _text(m['kind'], 'S09_INVALID_PENDING_KIND', max: 24);
    if (!{'stage','commit','archive','evidence','restore'}.contains(kind)) {
      throw const FormatException('S09_INVALID_PENDING_KIND');
    }
    final dismissible = _boolean(m['canDismissWithoutFileChanges'],
        'S09_INVALID_DISMISS_FLAG');
    if (dismissible && !{'stage','evidence'}.contains(kind)) {
      throw const FormatException('S09_UNSAFE_PENDING_DISMISS');
    }
    return StoragePendingProof(
      kind: kind,
      pendingSha256: _digest(m['pendingSha256'], 'S09_INVALID_PENDING_HASH'),
      canDismissWithoutFileChanges: dismissible,
    );
  }

  bool get canDismiss => canDismissWithoutFileChanges &&
      pendingSha256 != null && {'stage','evidence'}.contains(kind);
}

class StorageRecoveryInspection {
  const StorageRecoveryInspection({
    required this.receipt, required this.candidates, required this.candidateCount,
    required this.truncated, required this.stableObservedSha256,
    required this.actions, required this.pendingProofs,
    required this.archiveResumeHeadSha256,
  });
  final MigrationReceipt receipt;
  final List<StorageRecoveryCandidate> candidates;
  final int candidateCount;
  final bool truncated;
  final String? stableObservedSha256;
  final Set<String> actions;
  final List<StoragePendingProof> pendingProofs;
  final String? archiveResumeHeadSha256;

  factory StorageRecoveryInspection.fromRaw(
      Map<String, Object?> raw, StorageManagerS00ObservationAdapter adapter) {
    _envelope(raw);
    final receipt = adapter.fromWorkspaceObservation(raw);
    final list = raw['candidates'];
    if (list is! List || list.length > 32) {
      throw const FormatException('S09_RECOVERY_PREVIEW_LIMIT');
    }
    final candidates = List<StorageRecoveryCandidate>.unmodifiable(
        list.map(StorageRecoveryCandidate.fromRaw));
    final count = _integer(raw['candidateCount'],
        'S09_INVALID_RECOVERY_COUNT', max: 1000000);
    final truncated = _boolean(raw['truncated'], 'S09_INVALID_TRUNCATION');
    if (count < candidates.length ||
        (count > candidates.length && !truncated)) {
      throw const FormatException('S09_RECOVERY_COUNT_MISMATCH');
    }
    final actionsRaw = raw['actions'];
    if (actionsRaw is! List || actionsRaw.length > 8) {
      throw const FormatException('S09_INVALID_RECOVERY_ACTIONS');
    }
    final actions = actionsRaw.map((x) => _text(
        x, 'S09_INVALID_RECOVERY_ACTION', max: 50)).toSet();
    if (actions.length != actionsRaw.length ||
        !const {
          'preserve_evidence','restore_missing_stable','retry_observed_commit',
          'prepare_next_epoch','reauthorize_workspace','manual_review',
        }.containsAll(actions)) {
      throw const FormatException('S09_UNSUPPORTED_RECOVERY_ACTION');
    }
    final pendingRaw = raw['pendingProofs'];
    if (pendingRaw is! List || pendingRaw.length > 5) {
      throw const FormatException('S09_INVALID_PENDING_LIST');
    }
    final pending = List<StoragePendingProof>.unmodifiable(
        pendingRaw.map(StoragePendingProof.fromRaw));
    if (pending.map((x) => x.kind).toSet().length != pending.length ||
        raw['needsUserConfirmation'] != true ||
        raw['automaticAdoption'] == true || raw['deletedFileCount'] != 0) {
      throw const FormatException('S09_UNSAFE_RECOVERY_INSPECTION');
    }
    return StorageRecoveryInspection(
      receipt: receipt, candidates: candidates, candidateCount: count,
      truncated: truncated,
      stableObservedSha256: _digest(raw['stableObservedSha256'],
          'S09_INVALID_STABLE_DIGEST'),
      actions: Set<String>.unmodifiable(actions),
      pendingProofs: pending,
      archiveResumeHeadSha256: _digest(
          raw['archiveResumeExpectedHeadSha256'], 'S09_BAD_ARCHIVE_PARENT'),
    );
  }

  bool get canPreserveStable =>
      actions.contains('preserve_evidence') &&
      stableObservedSha256 != null &&
      receipt.stage == StorageMigrationStage.conflict &&
      const {
        'STABLE_CHANGED_CONFLICT', 'UNTRACKED_STABLE_FILE',
        'STABLE_CHANGED_DURING_READ', 'STABLE_CHANGED_DURING_COMMIT',
      }.contains(receipt.lastErrorCode);
}

class StorageArchiveEpoch {
  const StorageArchiveEpoch({
    required this.epoch, required this.committedVersions,
    required this.headSha256, required this.archived,
    required this.stagedFiles, required this.orphanFiles,
  });
  final int epoch;
  final int committedVersions;
  final String? headSha256;
  final bool archived;
  final int stagedFiles;
  final int orphanFiles;

  factory StorageArchiveEpoch.fromRaw(Object? raw) {
    final m = _object(raw, 'S09_INVALID_ARCHIVE_EPOCH');
    final epoch = _integer(m['epoch'], 'S09_INVALID_EPOCH', min: 1, max: 512);
    final committed = _integer(m['committedVersions'],
        'S09_INVALID_COMMITTED_COUNT', max: 256);
    final archived = _boolean(m['archived'], 'S09_INVALID_ARCHIVED_FLAG');
    if (archived && committed != 256) {
      throw const FormatException('S09_INCOMPLETE_ARCHIVED_EPOCH');
    }
    return StorageArchiveEpoch(
      epoch: epoch, committedVersions: committed,
      headSha256: _digest(m['headSha256'], 'S09_BAD_ARCHIVE_HEAD'),
      archived: archived,
      stagedFiles: _integer(m['stagedFiles'], 'S09_INVALID_STAGED_COUNT', max: 2000),
      orphanFiles: _integer(m['orphanFiles'], 'S09_INVALID_ORPHAN_COUNT', max: 2000),
    );
  }
}

class StorageArchivePage {
  const StorageArchivePage({
    required this.items, required this.nextCursor,
    required this.snapshotDigest, required this.totalSegments,
    required this.totalCommittedVersions,
  });
  final List<StorageArchiveEpoch> items;
  final String? nextCursor;
  final String snapshotDigest;
  final int totalSegments;
  final int totalCommittedVersions;

  factory StorageArchivePage.fromRaw(Map<String, Object?> raw) {
    _envelope(raw);
    if (!{'archive_inventory','archive_empty'}.contains(raw['state']) ||
        raw['noDelete'] != true) {
      throw const FormatException('S09_UNSAFE_ARCHIVE_STATUS');
    }
    final entries = raw['items'];
    if (entries is! List || entries.length > 20) {
      throw const FormatException('S09_ARCHIVE_PAGE_LIMIT');
    }
    final items = List<StorageArchiveEpoch>.unmodifiable(
        entries.map(StorageArchiveEpoch.fromRaw));
    for (var i = 1; i < items.length; i++) {
      if (items[i - 1].epoch >= items[i].epoch) {
        throw const FormatException('S09_ARCHIVE_EPOCH_ORDER');
      }
    }
    final total = _integer(raw['totalSegments'],
        'S09_INVALID_EPOCH_TOTAL', max: 512);
    final committed = _integer(raw['totalCommittedVersions'],
        'S09_INVALID_VERSION_TOTAL', max: 131072);
    final cursor = _optional(raw['nextCursor'], 'S09_INVALID_ARCHIVE_CURSOR', max: 96);
    final digest = _text(raw['snapshotDigest'],
        'S09_INVALID_SNAPSHOT_DIGEST', max: 64);
    if (!_hash(digest) ||
        (cursor != null &&
         !RegExp(r'^[0-9]+:[0-9a-f]{64}$').hasMatch(cursor)) ||
        (cursor != null && !cursor.endsWith(digest)) ||
        items.length > total || committed > total * 256 ||
        (raw['state'] == 'archive_empty' && (total != 0 || committed != 0))) {
      throw const FormatException('S09_INVALID_ARCHIVE_PAGINATION');
    }
    return StorageArchivePage(
      items: items, nextCursor: cursor, snapshotDigest: digest,
      totalSegments: total, totalCommittedVersions: committed,
    );
  }
}

class StorageRecoveryOverview {
  const StorageRecoveryOverview({
    required this.workspace, required this.inspection, required this.archive,
  });
  final StorageStatus workspace;
  final StorageRecoveryInspection inspection;
  final StorageArchivePage archive;
}

class StorageRecoveryEffect {
  const StorageRecoveryEffect({
    required this.state, required this.description,
  });
  final String state;
  final String description;
}

/// User-opened only. Uses S00's existing Flutter channel/sole SAF writer.
/// S01–S08 migration audits and S03 restore data are NOT synthesized here.
class StorageManagerRecoveryPort {
  const StorageManagerRecoveryPort({
    this.client = const DocumentsWorkspaceClient(),
    this.adapter = const StorageManagerS00ObservationAdapter(),
  });
  final DocumentsWorkspaceClient client;
  final StorageManagerS00ObservationAdapter adapter;

  Future<Map<String, Object?>> _invoke(String name,
      [Map<String, Object?> args = const {}]) async {
    final response = await client.call(name, args);
    _envelope(response);
    return response;
  }

  Future<StorageRecoveryOverview> inspect(StorageRecoveryTarget target) async {
    final workspace = adapter.fromWorkspaceGrant(
        await _invoke('workspaceGrantStatus'));
    final raw = await _invoke('workspaceInspectRecovery', target.arguments);
    final inspection = StorageRecoveryInspection.fromRaw(raw, adapter);
    final archive = await inspectArchive(target);
    if (inspection.receipt.headSha256 != null &&
        archive.items.isNotEmpty &&
        archive.nextCursor == null &&
        archive.items.last.headSha256 != null &&
        archive.items.last.headSha256 != inspection.receipt.headSha256) {
      // Current epoch may have no head after explicit archive preparation;
      // a competing source refresh must force another inspection.
      throw const FormatException('S09_RECOVERY_ARCHIVE_CHANGED');
    }
    return StorageRecoveryOverview(
      workspace: workspace, inspection: inspection, archive: archive,
    );
  }

  Future<StorageArchivePage> inspectArchive(StorageRecoveryTarget target,
      {String? cursor}) async {
    final response = await _invoke('workspaceListArchive', {
      ...target.arguments, 'limit': 20,
      if (cursor != null) 'cursor': cursor,
    });
    return StorageArchivePage.fromRaw(response);
  }

  Future<StorageRecoveryEffect> preserve(
      StorageRecoveryTarget target,
      StorageRecoveryInspection inspection, {
      required bool userConfirmed, required String kind,
      int? epoch, String? sourceName, String? expectedObservedSha256,
  }) async {
    if (!userConfirmed) throw const FormatException('S09_CONFIRMATION_REQUIRED');
    if (!{'stable','entity_artifact'}.contains(kind) ||
        (kind == 'stable' && (epoch != null || sourceName != null)) ||
        (kind == 'entity_artifact' && (epoch == null || sourceName == null))) {
      throw const FormatException('S09_BAD_PRESERVATION_SOURCE');
    }
    final freshRaw = await _invoke('workspaceInspectRecovery', target.arguments);
    final fresh = StorageRecoveryInspection.fromRaw(freshRaw, adapter);
    if (fresh.receipt.headSha256 != inspection.receipt.headSha256 ||
        fresh.receipt.sourceRevision != inspection.receipt.sourceRevision) {
      throw const FormatException('S09_RECOVERY_HEAD_CHANGED');
    }
    final observed = kind == 'stable' ? fresh.stableObservedSha256 :
        fresh.candidates.where((c) =>
          c.epoch == epoch && c.name == sourceName && c.canPreserve
        ).map((c) => c.observedSha256).firstOrNull;
    if (!_hash(expectedObservedSha256) ||
        observed != expectedObservedSha256 ||
        (kind == 'stable' && !fresh.canPreserveStable)) {
      throw const FormatException('S09_RECOVERY_CANDIDATE_CHANGED');
    }
    final response = await _invoke('workspacePreserveEvidence', {
      ...target.arguments,
      'kind': kind, if (epoch != null) 'epoch': epoch,
      if (sourceName != null) 'sourceName': sourceName,
      'expectedObservedSha256': expectedObservedSha256,
      'confirmed': true,
    });
    if (response['state'] != 'evidence_preserved' ||
        response['authorityState'] != 'staged' ||
        response['sourceKind'] != kind ||
        response['sourceSha256'] != expectedObservedSha256 ||
        response['copySha256'] != expectedObservedSha256 ||
        response['deletedSources'] != 0 ||
        response['resolvedConflict'] != false ||
        response['sourceEpoch'] != epoch ||
        response['sourceName'] !=
          (kind == 'stable' ? target.logicalPath.split('/').last : sourceName)) {
      throw const FormatException('S09_RECOVERY_EVIDENCE_UNVERIFIED');
    }
    final copy = _text(response['copyName'], 'S09_BAD_EVIDENCE_NAME', max: 120);
    if (copy != 'preserved-' + expectedObservedSha256! + '.blob') {
      throw const FormatException('S09_BAD_EVIDENCE_NAME');
    }
    return StorageRecoveryEffect(
      state: 'evidence_preserved',
      description: '已核验独立副本 recovery/' + copy +
          '；原文件、旧库和历史保留，冲突仍需人工审阅',
    );
  }

  Future<StorageRecoveryEffect> restoreMissingStable(
      StorageRecoveryTarget target, StorageRecoveryInspection inspection,
      {required bool userConfirmed}) async {
    if (!userConfirmed) throw const FormatException('S09_CONFIRMATION_REQUIRED');
    if (!inspection.actions.contains('restore_missing_stable') ||
        inspection.receipt.headSha256 == null) {
      throw const FormatException('S09_RESTORE_NOT_ELIGIBLE');
    }
    final fresh = StorageRecoveryInspection.fromRaw(
        await _invoke('workspaceInspectRecovery', target.arguments), adapter);
    if (fresh.receipt.headSha256 != inspection.receipt.headSha256 ||
        !fresh.actions.contains('restore_missing_stable')) {
      throw const FormatException('S09_RESTORE_HEAD_CHANGED');
    }
    final resp = await _invoke('workspaceRestoreStable', {
      ...target.arguments, 'expectedHeadSha256': inspection.receipt.headSha256,
      'confirmed': true,
    });
    if (resp['state'] != 'stable_restored_observation' ||
        resp['authorityState'] != 'staged' ||
        resp['headSha256'] != inspection.receipt.headSha256 ||
        resp['destinationLogicalPath'] != target.logicalPath ||
        resp['originalHistoryRetained'] != true ||
        resp['deletedSources'] != 0 ||
        !_hash(resp['contentSha256'] as String?)) {
      throw const FormatException('S09_RESTORE_RESULT_UNVERIFIED');
    }
    return const StorageRecoveryEffect(
      state: 'stable_restored_observation',
      description: '已从校验历史新建缺失稳定文件；未覆盖现存文件，未切换业务权威',
    );
  }

  Future<StorageRecoveryEffect> prepareNextEpoch(
      StorageRecoveryTarget target, StorageRecoveryInspection inspection,
      {required bool userConfirmed}) async {
    if (!userConfirmed) throw const FormatException('S09_CONFIRMATION_REQUIRED');
    final expected = inspection.archiveResumeHeadSha256 ??
        inspection.receipt.headSha256;
    if (expected == null ||
        !inspection.actions.contains('prepare_next_epoch') &&
        inspection.archiveResumeHeadSha256 == null) {
      throw const FormatException('S09_ARCHIVE_NOT_READY');
    }
    final fresh = StorageRecoveryInspection.fromRaw(
        await _invoke('workspaceInspectRecovery', target.arguments), adapter);
    if (fresh.receipt.headSha256 != inspection.receipt.headSha256 ||
        !(fresh.actions.contains('prepare_next_epoch') ||
          fresh.archiveResumeHeadSha256 == expected)) {
      throw const FormatException('S09_ARCHIVE_HEAD_CHANGED');
    }
    final resp = await _invoke('workspacePrepareNextEpoch', {
      ...target.arguments, 'expectedHeadSha256': expected,
      'confirmed': true,
    });
    if (resp['state'] != 'archive_prepared' ||
        resp['authorityState'] != 'staged' ||
        resp['archivedHeadSha256'] != expected ||
        resp['archivedFilesRemoved'] != 0 ||
        _integer(resp['epoch'], 'S09_BAD_NEW_EPOCH', min: 2, max: 512) < 2 ||
        !_hash(resp['anchorSha256'] as String?)) {
      throw const FormatException('S09_ARCHIVE_RESULT_UNVERIFIED');
    }
    return StorageRecoveryEffect(
      state: 'archive_prepared',
      description: '已建立归档 epoch ' + (resp['epoch'] as int).toString() +
          ' 的不可变锚点；旧历史仍在原位，未激活文件权威',
    );
  }

  Future<StorageRecoveryEffect> dismissPending(
      StorageRecoveryTarget target, StorageRecoveryInspection inspection,
      StoragePendingProof pending, {required bool userConfirmed}) async {
    if (!userConfirmed) throw const FormatException('S09_CONFIRMATION_REQUIRED');
    if (!pending.canDismiss) throw const FormatException('S09_PENDING_PROTECTED');
    final fresh = StorageRecoveryInspection.fromRaw(
        await _invoke('workspaceInspectRecovery', target.arguments), adapter);
    if (fresh.receipt.headSha256 != inspection.receipt.headSha256 ||
        !fresh.pendingProofs.any((p) =>
          p.kind == pending.kind && p.pendingSha256 == pending.pendingSha256 &&
          p.canDismiss)) {
      throw const FormatException('S09_PENDING_CHANGED');
    }
    final resp = await _invoke('workspaceDismissPending', {
      ...target.arguments, 'kind': pending.kind,
      'expectedPendingSha256': pending.pendingSha256,
      'confirmed': true,
    });
    if (resp['state'] != 'pending_hint_dismissed' ||
        resp['authorityState'] != 'partial' ||
        resp['kind'] != pending.kind ||
        resp['droppedUserFiles'] != 0 ||
        resp['originalArtifactsRetained'] != true ||
        resp['stillRequiresManualReview'] != true) {
      throw const FormatException('S09_PENDING_RESULT_UNVERIFIED');
    }
    return const StorageRecoveryEffect(
      state: 'pending_hint_dismissed',
      description: '已清理匹配的旧私有待办标记；任何用户文件均未删除，仍需人工审阅',
    );
  }
}
