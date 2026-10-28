import 'dart:typed_data';

import 'documents_workspace_client.dart';

/// Read-only identity carried by the already implemented S00 WorkspaceFilePort.
///
/// [sourceRevision] and [sourceHash] come from the domain's *consistent source
/// snapshot*, never from UI time or a SAF document ID. The native S00 writer
/// remains the sole authority for path, module, and Provider validation.
class WorkspacePortTargetV1 {
  WorkspacePortTargetV1({
    required this.module,
    required this.nativeId,
    required this.logicalPath,
    required this.sourceRevision,
    required this.sourceHash,
    required this.formatVersion,
  }) {
    if (module.isEmpty || nativeId.isEmpty || logicalPath.isEmpty ||
        formatVersion.isEmpty || sourceRevision <= 0 ||
        !RegExp(r'^[0-9a-f]{64}$').hasMatch(sourceHash)) {
      throw const FormatException('INVALID_TARGET');
    }
  }

  final String module;
  final String nativeId;
  final String logicalPath;
  final int sourceRevision;
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> get arguments => <String, Object?>{
        'module': module,
        'nativeId': nativeId,
        'logicalPath': logicalPath,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': formatVersion,
      };
}

/// Narrow typed caller for S00 v1's 13 real MethodChannel operations.
///
/// Calls only the existing documents.v1 worker through DocumentsWorkspaceClient.
/// No SAF/Room/SQLite access, no independent persistence or timer; caller must
/// invoke from an explicitly opened workspace/recovery UI, never Home/Router
/// first-frame code. Each method returns observation, never file_primary.
class WorkspaceStoragePortV1Client {
  const WorkspaceStoragePortV1Client({
    DocumentsWorkspaceClient documents = const DocumentsWorkspaceClient(),
  }) : _documents = documents;

  final DocumentsWorkspaceClient _documents;

  static const int protocolVersion = 1;
  static const String protocolFormat = 'omniflow.workspace-port.v1';

  Future<Map<String, Object?>> _invoke(String method,
      [Map<String, Object?> args = const {}]) async {
    final result = await _documents.call(method, args);
    if (result['protocolVersion'] != protocolVersion ||
        result['protocolFormat'] != protocolFormat ||
        result['authorityActivated'] != false ||
        result['providerCasGuaranteed'] != false ||
        result['authorityState'] == 'file_primary') {
      throw const FormatException('UNSUPPORTED_OR_UNSAFE_WORKSPACE_PROTOCOL');
    }
    return result;
  }

  static void _confirm(bool confirmed) {
    if (!confirmed) throw StateError('CONFIRMATION_REQUIRED');
  }

  static void _sha(String value) {
    if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(value)) {
      throw const FormatException('INVALID_HASH');
    }
  }

  Future<Map<String, Object?>> grantStatus() =>
      _invoke('workspaceGrantStatus');

  Future<Map<String, Object?>> listSnapshot(WorkspacePortTargetV1 target) =>
      _invoke('workspaceListSnapshot', target.arguments);

  Future<Map<String, Object?>> reconcile(WorkspacePortTargetV1 target) =>
      _invoke('workspaceReconcile', target.arguments);

  Future<Map<String, Object?>> readVerified(WorkspacePortTargetV1 target) =>
      _invoke('workspaceReadVerified', target.arguments);

  Future<Map<String, Object?>> stageImmutable(
    WorkspacePortTargetV1 target, Uint8List bytes,
  ) => _invoke('workspaceStageImmutable', <String, Object?>{
        ...target.arguments,
        'content': bytes,
      });

  /// For later revisions S00 only *observes* manually edited stable bytes.
  /// It never truncates or overwrites an existing user-visible document.
  Future<Map<String, Object?>> commitObservedHead(
    WorkspacePortTargetV1 target, {
    required String contentSha256,
    required String? expectedParentSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _sha(contentSha256);
    if (expectedParentSha256 != null) _sha(expectedParentSha256);
    return _invoke('workspaceCommitObservedHead', <String, Object?>{
      ...target.arguments,
      'contentSha256': contentSha256,
      'expectedParentSha256': expectedParentSha256,
      'confirmed': true,
    });
  }

  /// Archives in place; requires a previously complete 256-head epoch.
  /// Does not delete any version, change stable contents or activate authority.
  Future<Map<String, Object?>> prepareNextEpoch(
    WorkspacePortTargetV1 target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _sha(expectedHeadSha256);
    return _invoke('workspacePrepareNextEpoch', <String, Object?>{
      ...target.arguments,
      'expectedHeadSha256': expectedHeadSha256,
      'confirmed': true,
    });
  }

  /// Page cursor is bound to the native snapshot hash; it must not be
  /// synthesized by the UI or carried across a changed version history.
  Future<Map<String, Object?>> listArchive(
    WorkspacePortTargetV1 target, {
    String? cursor,
    int limit = 10,
  }) {
    if (limit < 1 || limit > 20) {
      throw const FormatException('INVALID_ARCHIVE_PAGE_LIMIT');
    }
    return _invoke('workspaceListArchive', <String, Object?>{
      ...target.arguments,
      'cursor': cursor,
      'limit': limit,
    });
  }

  /// Inspect one prior epoch and segment-local head without restoring it.
  Future<Map<String, Object?>> readHistoricalVersion(
    WorkspacePortTargetV1 target, {
    required int epoch,
    required int localGeneration,
  }) {
    if (epoch < 1 || epoch > 512 ||
        localGeneration < 1 || localGeneration > 256) {
      throw const FormatException('INVALID_HISTORY_POSITION');
    }
    return _invoke('workspaceReadHistoricalVersion', <String, Object?>{
      ...target.arguments,
      'epoch': epoch,
      'localGeneration': localGeneration,
    });
  }

  /// Read-only anomaly inventory. The native port bounds preview to 32 items.
  Future<Map<String, Object?>> inspectRecovery(
    WorkspacePortTargetV1 target,
  ) => _invoke('workspaceInspectRecovery', target.arguments);

  /// Writes only a new full-hash-addressed evidence copy. The source is never
  /// renamed, deleted, normalized, silently imported or used to replace a head.
  Future<Map<String, Object?>> preserveEvidence(
    WorkspacePortTargetV1 target, {
    required String kind,
    required int? epoch,
    required String? sourceName,
    required String expectedObservedSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _sha(expectedObservedSha256);
    if (kind != 'stable' && kind != 'entity_artifact') {
      throw const FormatException('INVALID_EVIDENCE_KIND');
    }
    if (kind == 'stable' && (sourceName != null || epoch != null)) {
      throw const FormatException('INVALID_EVIDENCE_SOURCE');
    }
    if (kind == 'entity_artifact' &&
        (sourceName == null || sourceName.isEmpty)) {
      throw const FormatException('INVALID_EVIDENCE_SOURCE');
    }
    return _invoke('workspacePreserveEvidence', <String, Object?>{
      ...target.arguments,
      'kind': kind,
      'epoch': epoch,
      'sourceName': sourceName,
      'expectedObservedSha256': expectedObservedSha256,
      'confirmed': true,
    });
  }

  /// Creates stable bytes only if missing. Existing/partial files are
  /// protected by the native S00 fail-closed rule.
  Future<Map<String, Object?>> restoreStable(
    WorkspacePortTargetV1 target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _sha(expectedHeadSha256);
    return _invoke('workspaceRestoreStable', <String, Object?>{
      ...target.arguments,
      'expectedHeadSha256': expectedHeadSha256,
      'confirmed': true,
    });
  }

  /// Can dismiss only exact *private* stage/evidence hints after inspection.
  /// Does not delete or hide an orphan file, pending head or archive intent.
  Future<Map<String, Object?>> dismissPending(
    WorkspacePortTargetV1 target, {
    required String kind,
    required String expectedPendingSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _sha(expectedPendingSha256);
    if (kind != 'stage' && kind != 'evidence') {
      throw const FormatException('PENDING_KIND_BLOCKED');
    }
    return _invoke('workspaceDismissPending', <String, Object?>{
      ...target.arguments,
      'kind': kind,
      'expectedPendingSha256': expectedPendingSha256,
      'confirmed': true,
    });
  }
}
