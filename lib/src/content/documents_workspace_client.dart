import 'package:flutter/services.dart';

/// Immutable cross-module identity. S00 does not invent a Room/SAF local ID.
class WorkspaceFileTarget {
  const WorkspaceFileTarget({
    required this.module, required this.nativeId,
    required this.logicalPath, required this.sourceRevision,
    required this.sourceHash, required this.formatVersion,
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

/// SAF migration candidates are not authoritative until a verified cutover.
class DocumentsWorkspaceClient {
  const DocumentsWorkspaceClient({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel('dev.omniflow/documents.v1');
  final MethodChannel _channel;

  Future<Map<String, Object?>> call(String method,
      [Map<String, Object?> arguments = const {}]) async {
    final raw = await _channel.invokeMethod<Object?>(method, arguments);
    if (raw is! Map) throw const FormatException('Documents protocol error');
    return Map<String, Object?>.from(raw);
  }

  /// Read-only classification of staging, head, conflicts, orphans and seals.
  Future<Map<String, Object?>> workspaceInspectRecovery(
      WorkspaceFileTarget target) =>
      call('workspaceInspectRecovery', target.arguments);

  Future<Map<String, Object?>> workspaceListSnapshot(
      WorkspaceFileTarget target) =>
      call('workspaceListSnapshot', target.arguments);

  Future<Map<String, Object?>> workspaceReconcile(
      WorkspaceFileTarget target) =>
      call('workspaceReconcile', target.arguments);

  /// SHA-bound raw-byte evidence copy. Original source is never removed.
  Future<Map<String, Object?>> workspacePreserveEvidence(
    WorkspaceFileTarget target, {
    required String sourceKind, required String sourceName,
    required String expectedObservedSha256,
    String? expectedHeadSha256, required bool confirmed,
  }) => call('workspacePreserveEvidence', {
    ...target.arguments,
    'sourceKind': sourceKind, 'sourceName': sourceName,
    'expectedObservedSha256': expectedObservedSha256,
    if (expectedHeadSha256 != null) 'expectedHeadSha256': expectedHeadSha256,
    'confirmed': confirmed,
  });

  /// Read-back checked; cannot clear mismatching or uncommitted intents.
  Future<Map<String, Object?>> workspaceAcknowledgePending(
    WorkspaceFileTarget target, {
    required String expectedHeadSha256, required bool confirmed,
  }) => call('workspaceAcknowledgePending', {
    ...target.arguments, 'expectedHeadSha256': expectedHeadSha256,
    'confirmed': confirmed,
  });

  /// Append-only seal after a complete 256-generation archive segment.
  Future<Map<String, Object?>> workspaceSealHistory(
    WorkspaceFileTarget target, {
    required String expectedHeadSha256, required bool confirmed,
  }) => call('workspaceSealHistory', {
    ...target.arguments, 'expectedHeadSha256': expectedHeadSha256,
    'confirmed': confirmed,
  });

  Future<Map<String, Object?>> workspaceGrantStatus() =>
      call('workspaceGrantStatus');

  Future<Map<String, Object?>> status() => call('status');
  Future<void> chooseTree() async { await call('chooseTree'); }

  Future<Map<String, Object?>> publishNote({
    required String itemId, required int revision,
    required String format, required String body,
  }) => call('publishNote', {
    'itemId': itemId, 'revision': revision, 'format': format, 'body': body,
  });

  /// Creates a verified immutable .md candidate; does not switch the Room writer.
  Future<Map<String, Object?>> stageNoteMigration({
    required String itemId, required int revision,
    required String title, required String body, String? expectedBodyHash,
    Map<String, Object?>? metadata,
  }) => call('stageNoteMigration', {
    'itemId': itemId, 'revision': revision, 'title': title, 'body': body,
    if (expectedBodyHash != null) 'expectedBodyHash': expectedBodyHash,
    if (metadata != null) 'metadata': metadata,
  });

  /// Rechecks a previously staged file; never promotes it to primary storage.
  Future<Map<String, Object?>> inspectNoteMigration(String id, {
      int? currentRevision, String? currentBodyHash}) =>
      call('inspectNoteMigration', {
        'itemId': id,
        if (currentRevision != null) 'currentRevision': currentRevision,
        if (currentBodyHash != null) 'currentBodyHash': currentBodyHash,
      });

  /// Filename-only bounded enumeration; no orphan is adopted or deleted.
  Future<Map<String, Object?>> scanNoteMigrationCandidates(String id) =>
      call('scanNoteMigrationCandidates', {'itemId': id});

  /// Reconstructs a complete note.v2 directly from the user-authorized file
  /// without consulting Room. Read-only preview, NOT an authority cutover.
  Future<Map<String, Object?>> previewPortableNote(String id) =>
      call('previewPortableNote', {'itemId': id});

  /// Creates an immutable verified receipt alongside the Markdown file.
  /// Not a writable active-head pointer or an authoritative cutover.
  Future<Map<String, Object?>> attestNoteCandidate(String id, {
    required int currentRevision, required String currentBodyHash,
  }) => call('attestNoteCandidate', {
    'itemId': id, 'currentRevision': currentRevision,
    'currentBodyHash': currentBodyHash,
  });

  /// Append an immutable candidate version marker, never activate file CRUD.
  Future<Map<String, Object?>> commitNoteCandidate(String id, {
    required int currentRevision, required String currentBodyHash,
  }) => call('commitNoteCandidate', {
    'itemId': id, 'currentRevision': currentRevision,
    'currentBodyHash': currentBodyHash,
  });

  /// Resolve the portable candidate history from SAF, without Room/private index.
  Future<Map<String, Object?>> inspectCandidateCommit(String id) =>
      call('inspectCandidateCommit', {'itemId': id});

  /// Completes an interrupted mapping without writing file or Room contents.
  /// The native side requires an exact current B05 revision and body hash.
  Future<Map<String, Object?>> recoverStagedNoteMigration(String id, {
    required int currentRevision, required String currentBodyHash,
  }) => call('recoverStagedNoteMigration', {
    'itemId': id,
    'currentRevision': currentRevision, 'currentBodyHash': currentBodyHash,
  });

  Future<Map<String, Object?>> inspectNote(String id) =>
      call('inspectNote', {'itemId': id});

  Future<Map<String, Object?>> publishCopy({
    required String itemId, required String format, required String body,
  }) => call('publishCopy', {
    'itemId': itemId, 'format': format, 'body': body,
  });
}
