import 'documents_workspace_client.dart';

/// The existing S00 WorkspaceStorageContractV1 (protocolVersion=1).
///
/// This is a typed consumer of the ONE DocumentsWorkspace worker, not
/// another SAF writer, file authority, database, or Android service.
class WorkspaceRecoveryTarget {
  const WorkspaceRecoveryTarget({
    required this.module,
    required this.nativeId,
    required this.logicalPath,
    required this.sourceRevision,
    required this.sourceHash,
    required this.formatVersion,
  });

  final String module;
  final String nativeId;
  final String logicalPath;
  final int sourceRevision;
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> get arguments {
    if (nativeId.isEmpty || sourceRevision <= 0 ||
        !RegExp(r'^[a-f0-9]{64}$').hasMatch(sourceHash) ||
        module.isEmpty || logicalPath.isEmpty || formatVersion.isEmpty) {
      throw const FormatException('Invalid source-bound recovery target');
    }
    return {
      'module': module, 'nativeId': nativeId,
      'logicalPath': logicalPath,
      'sourceRevision': sourceRevision,
      'sourceHash': sourceHash,
      'formatVersion': formatVersion,
    };
  }
}

class WorkspaceRecoveryClient {
  const WorkspaceRecoveryClient({
    this.documents = const DocumentsWorkspaceClient(),
  });

  final DocumentsWorkspaceClient documents;

  Future<Map<String, Object?>> _invoke(String method,
      [Map<String, Object?> params = const {}]) async {
    final result = await documents.call(method, params);
    if (result['protocolVersion'] != 1 ||
        result['protocolFormat'] != 'omniflow.workspace-port.v1' ||
        result['authorityActivated'] != false ||
        result['providerCasGuaranteed'] != false) {
      throw const FormatException('Unsupported or unsafe S00 recovery receipt');
    }
    if (result['authorityState'] == 'file_primary') {
      throw const FormatException('S00 recovery cannot activate file authority');
    }
    return result;
  }

  Future<Map<String, Object?>> inspect(
      WorkspaceRecoveryTarget target) =>
      _invoke('workspaceInspectRecovery', target.arguments);

  Future<Map<String, Object?>> reconcile(
      WorkspaceRecoveryTarget target) =>
      _invoke('workspaceReconcile', target.arguments);

  Future<Map<String, Object?>> archive(
    WorkspaceRecoveryTarget target, {
    String? cursor,
    int limit = 10,
  }) {
    if (limit < 1 || limit > 20) {
      throw const FormatException('Archive page size must be 1–20');
    }
    return _invoke('workspaceListArchive', {
      ...target.arguments,
      if (cursor != null) 'cursor': cursor,
      'limit': limit,
    });
  }

  Future<Map<String, Object?>> prepareNextEpoch(
    WorkspaceRecoveryTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) => _invoke('workspacePrepareNextEpoch', {
    ...target.arguments,
    'expectedHeadSha256': _digest(expectedHeadSha256),
    'confirmed': confirmed,
  });

  /// Preserve the exact original bytes, never delete/overwrite the source.
  /// kind=stable forbids epoch/sourceName. kind=entity_artifact requires both.
  Future<Map<String, Object?>> preserveEvidence(
    WorkspaceRecoveryTarget target, {
    required String kind,
    int? epoch,
    String? sourceName,
    required String expectedObservedSha256,
    required bool confirmed,
  }) {
    if ((kind != 'stable' && kind != 'entity_artifact') ||
        (kind == 'stable' && (epoch != null || sourceName != null)) ||
        (kind == 'entity_artifact' &&
            (epoch == null || epoch < 1 || sourceName == null ||
                sourceName.isEmpty))) {
      throw const FormatException('Invalid source selector for evidence');
    }
    return _invoke('workspacePreserveEvidence', {
      ...target.arguments,
      'kind': kind,
      if (epoch != null) 'epoch': epoch,
      if (sourceName != null) 'sourceName': sourceName,
      'expectedObservedSha256': _digest(expectedObservedSha256),
      'confirmed': confirmed,
    });
  }

  /// Create only when stable is genuinely absent; never overwrite it.
  Future<Map<String, Object?>> restoreStable(
    WorkspaceRecoveryTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) => _invoke('workspaceRestoreStable', {
    ...target.arguments,
    'expectedHeadSha256': _digest(expectedHeadSha256),
    'confirmed': confirmed,
  });

  /// Dismiss ONLY an exact obsolete stage/evidence *private hint*.
  /// Existing orphan stages, copies, user stable files and heads remain.
  Future<Map<String, Object?>> dismissPending(
    WorkspaceRecoveryTarget target, {
    required String kind,
    required String expectedPendingSha256,
    required bool confirmed,
  }) {
    if (kind != 'stage' && kind != 'evidence') {
      throw const FormatException('Only stage/evidence hints are dismissible');
    }
    return _invoke('workspaceDismissPending', {
      ...target.arguments,
      'kind': kind,
      'expectedPendingSha256': _digest(expectedPendingSha256),
      'confirmed': confirmed,
    });
  }

  static String _digest(String value) {
    if (!RegExp(r'^[a-f0-9]{64}$').hasMatch(value)) {
      throw const FormatException('Expected full lowercase SHA-256');
    }
    return value;
  }
}
