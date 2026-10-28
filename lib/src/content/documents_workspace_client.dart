
/// Existing S00 workspace identity. No local storage or secondary SAF service.
class WorkspaceFileTarget {
  const WorkspaceFileTarget({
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

  Map<String, Object?> toArguments() => {
    'module': module,
    'nativeId': nativeId,
    'logicalPath': logicalPath,
    'sourceRevision': sourceRevision,
    'sourceHash': sourceHash,
    'formatVersion': formatVersion,
  };
}

import 'package:flutter/services.dart';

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

  Future<Map<String, Object?>> status() => call('status');

  /// Only the explicit user-opened Documents workspace calls these methods.
  Future<Map<String, Object?>> workspacePortContract() =>
      call('workspacePortContract');

  Future<Map<String, Object?>> workspaceGrantStatus() =>
      call('workspaceGrantStatus');

  Future<Map<String, Object?>> workspaceHistoryPage(
      WorkspaceFileTarget target, {
      int afterGeneration = 0, int limit = 32, String? expectedHeadSha256}) =>
      call('workspaceHistoryPage', {
        ...target.toArguments(),
        'afterGeneration': afterGeneration,
        'limit': limit,
        if (expectedHeadSha256 != null)
          'expectedHeadSha256': expectedHeadSha256,
      });

  Future<Map<String, Object?>> workspaceInspectOrphans(
      WorkspaceFileTarget target, {
      int offset = 0, int limit = 20, String? expectedInventoryId}) =>
      call('workspaceInspectOrphans', {
        ...target.toArguments(),
        'offset': offset,
        'limit': limit,
        if (expectedInventoryId != null)
          'expectedInventoryId': expectedInventoryId,
      });

  /// PRESERVE ONLY: creates an independent verified evidence copy. Never
  /// imports, deletes, overwrites stable files or activates authority.
  Future<Map<String, Object?>> workspacePreserveEvidence(
      WorkspaceFileTarget target, {
      required String kind,
      required String expectedSha256,
      required bool confirmed,
      int? segment, String? filename,
      String? expectedHeadSha256, String? expectedInventoryId}) =>
      call('workspacePreserveEvidence', {
        ...target.toArguments(),
        'kind': kind, 'expectedSha256': expectedSha256,
        'confirmed': confirmed,
        if (segment != null) 'segment': segment,
        if (filename != null) 'filename': filename,
        if (expectedHeadSha256 != null)
          'expectedHeadSha256': expectedHeadSha256,
        if (expectedInventoryId != null)
          'expectedInventoryId': expectedInventoryId,
      });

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
