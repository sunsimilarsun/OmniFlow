import 'dart:typed_data';

import 'documents_workspace_client.dart';

/// S00 WorkspaceFilePort v1, the one existing SAF writer reached by its
/// explicit Documents MethodChannel. This is a thin typed caller, not a store.
class WorkspaceFileTargetV1 {
  const WorkspaceFileTargetV1({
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

  Map<String, Object?> get arguments => <String, Object?>{
        'module': module,
        'nativeId': nativeId,
        'logicalPath': logicalPath,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': formatVersion,
      };
}

/// No implicit directory grant, silent staging, background SAF read or write.
/// All operations are intentionally user-workspace initiated. All source
/// revisions/hashes must originate with the domain's true source owner.
class WorkspaceFilePortV1Client {
  const WorkspaceFilePortV1Client({
    DocumentsWorkspaceClient documents = const DocumentsWorkspaceClient(),
  }) : _documents = documents;

  final DocumentsWorkspaceClient _documents;

  Future<Map<String, Object?>> grantStatus() =>
      _documents.call('workspaceGrantStatus');

  Future<Map<String, Object?>> listSnapshot(WorkspaceFileTargetV1 target) =>
      _documents.call('workspaceListSnapshot', target.arguments);

  Future<Map<String, Object?>> reconcile(WorkspaceFileTargetV1 target) =>
      _documents.call('workspaceReconcile', target.arguments);

  Future<Map<String, Object?>> readVerified(WorkspaceFileTargetV1 target) =>
      _documents.call('workspaceReadVerified', target.arguments);

  Future<Map<String, Object?>> stageImmutable(
    WorkspaceFileTargetV1 target, Uint8List bytes,
  ) => _documents.call('workspaceStageImmutable', {
        ...target.arguments,
        'content': bytes,
      });

  /// Requires explicit user confirmation. Future App logic cannot infer
  /// confirmation from a previous screen or from being granted SAF access.
  Future<Map<String, Object?>> commitObservedHead(
    WorkspaceFileTargetV1 target, {
    required String contentSha256,
    required String? expectedParentSha256,
    required bool confirmed,
  }) => _documents.call('workspaceCommitObservedHead', {
        ...target.arguments,
        'contentSha256': contentSha256,
        'expectedParentSha256': expectedParentSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> orphanInventory(
    WorkspaceFileTargetV1 target, {int offset = 0},
  ) => _documents.call('workspaceOrphanInventory', {
        ...target.arguments,
        'offset': offset,
      });

  Future<Map<String, Object?>> inspectOrphan(
    WorkspaceFileTargetV1 target, String stageName,
  ) => _documents.call('workspaceInspectOrphan', {
        ...target.arguments,
        'stageName': stageName,
      });

  /// "retry_stage" re-verifies candidate bytes; "preserve_evidence" creates
  /// another hash-addressed copy and immutable review receipt. Neither method
  /// edits the stable user file, deletes an orphan, or activates authority.
  Future<Map<String, Object?>> reviewOrphan(
    WorkspaceFileTargetV1 target, {
    required String stageName,
    required String expectedSha256,
    required String? expectedHeadSha256,
    required String? expectedStableSha256,
    required String decision,
    required bool confirmed,
  }) => _documents.call('workspaceReviewOrphan', {
        ...target.arguments,
        'stageName': stageName,
        'expectedSha256': expectedSha256,
        'expectedHeadSha256': expectedHeadSha256,
        'expectedStableSha256': expectedStableSha256,
        'decision': decision,
        'confirmed': confirmed,
      });

  /// Replay exact pending head intent, with all current bytes verified again.
  Future<Map<String, Object?>> resumePendingHead(
    WorkspaceFileTargetV1 target, {
    required String expectedContentSha256,
    required String? expectedParentSha256,
    required bool confirmed,
  }) => _documents.call('workspaceResumePendingHead', {
        ...target.arguments,
        'expectedContentSha256': expectedContentSha256,
        'expectedParentSha256': expectedParentSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> archiveInventory(
    WorkspaceFileTargetV1 target,
  ) => _documents.call('workspaceArchiveInventory', target.arguments);

  /// Seals exactly one verified 256-head history page. Appends a receipt;
  /// does not compact, move or delete any previous bytes or user files.
  Future<Map<String, Object?>> sealHistorySegment(
    WorkspaceFileTargetV1 target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) => _documents.call('workspaceSealHistorySegment', {
        ...target.arguments,
        'expectedHeadSha256': expectedHeadSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> verifyArchivedSegment(
    WorkspaceFileTargetV1 target, int segment,
  ) => _documents.call('workspaceVerifyArchivedSegment', {
        ...target.arguments,
        'segment': segment,
      });
}
