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

  /// Inspects exact source bytes of an untracked legacy Markdown candidate.
  Future<Map<String, Object?>> inspectNoteOrphan(
    String id, String candidateName,
  ) => call('inspectNoteOrphan', {
        'itemId': id, 'candidateName': candidateName,
      });

  /// User-confirmed copy to the existing S00 recovery bucket; never deletes.
  Future<Map<String, Object?>> preserveNoteOrphan(
    String id, String candidateName, {
    required String expectedObservedSha256,
    required bool confirmed,
  }) => call('preserveNoteOrphan', {
        'itemId': id,
        'candidateName': candidateName,
        'expectedObservedSha256': expectedObservedSha256,
        'confirmed': confirmed,
      });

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

  /// Bounded file-only listing of verified candidate heads. Does not query B05
  /// or activate Markdown as the Notes source of truth.
  Future<Map<String, Object?>> listPortableNoteCatalog({
    String? cursor, int limit = 10,
  }) => call('listPortableNoteCatalog', {
    'limit': limit, if (cursor != null) 'cursor': cursor,
  });

  /// New notes write directly to user-owned Markdown and immutable version
  /// markers. Reuse itemId and createdAt if retrying after an uncertain result.
  Future<Map<String, Object?>> createPrimaryNote({
    required String itemId, required int createdAt,
    required String title, required String body,
    required List<String> tags,
  }) => call('createPrimaryNote', {
    'itemId': itemId, 'createdAt': createdAt,
    'title': title, 'body': body, 'tags': tags,
  });

  /// Read an active file-primary note using only the granted SAF folder.
  Future<Map<String, Object?>> readPrimaryNote(String itemId) =>
      call('readPrimaryNote', {'itemId': itemId});

  Future<Map<String, Object?>> listPrimaryNotes({
    String? cursor, int limit = 10,
  }) => call('listPrimaryNotes', {
    'limit': limit, if (cursor != null) 'cursor': cursor,
  });

  /// Optimistic file-first version append; no Room mutation.
  Future<Map<String, Object?>> updatePrimaryNote({
    required String itemId, required int expectedRevision,
    required String expectedCommitSha256, required int updatedAt,
    required String title, required String body, required List<String> tags,
    bool? archived,
  }) => call('updatePrimaryNote', {
    'itemId': itemId,
    'expectedRevision': expectedRevision,
    'expectedCommitSha256': expectedCommitSha256,
    'updatedAt': updatedAt, 'title': title, 'body': body, 'tags': tags,
    if (archived != null) 'archived': archived,
  });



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

  /// Inspect existing mapped legacy export, without writing original files.
  Future<Map<String, Object?>> inspectStableExportRecovery(String itemId) =>
      call('inspectStableExportRecovery', {'itemId': itemId});

  /// Explicit opt-in before editing the previously exported Markdown.
  /// Writes immutable body + proof-last; the legacy Room NOTE stays authoritative.
  Future<Map<String, Object?>> captureExternalNoteBaseline(String itemId, {
    required String expectedExportSha256, required bool confirmed,
  }) => call('captureExternalNoteBaseline', {
    'itemId': itemId, 'expectedExportSha256': expectedExportSha256,
    'confirmed': confirmed,
  });

  /// User-confirmed, byte-identical SAF snapshot of the external editor output.
  Future<Map<String, Object?>> captureExternalNoteSnapshot(String itemId, {
    required String expectedObservedSha256, required bool confirmed,
  }) => call('captureExternalNoteSnapshot', {
    'itemId': itemId, 'expectedObservedSha256': expectedObservedSha256,
    'confirmed': confirmed,
  });

  Future<Map<String, Object?>> inspectExternalNoteImport(String itemId, {
    required String snapshotName, required String expectedSnapshotSha256,
  }) => call('inspectExternalNoteImport', {
    'itemId': itemId, 'snapshotName': snapshotName,
    'expectedSnapshotSha256': expectedSnapshotSha256,
  });

  /// Explicit user selections for bounded insert/delete hunks. Native checks
  /// the same immutable snapshot/Room review token again before returning a
  /// *new-copy-only* Markdown candidate; it never overwrites the source.
  Future<Map<String, Object?>> composeReviewedExternalHunkMerge(String itemId, {
    required String snapshotName, required String expectedSnapshotSha256,
    required String expectedReviewToken, required List<String> choices,
    required bool confirmed,
  }) => call('composeReviewedExternalHunkMerge', {
    'itemId': itemId, 'snapshotName': snapshotName,
    'expectedSnapshotSha256': expectedSnapshotSha256,
    'expectedReviewToken': expectedReviewToken,
    'choices': choices, 'confirmed': confirmed,
  });

  /// Bounded, read-only history page. Cursor is tied to the complete
  /// discovered filename inventory and invalidates on changes.
  Future<Map<String, Object?>> inspectExternalNoteSnapshots(String itemId, {
    String? cursor, int limit = 16,
  }) => call('inspectExternalNoteSnapshots', {
    'itemId': itemId, 'limit': limit,
    if (cursor != null) 'cursor': cursor,
  });

  /// Assess a corrupt hash-named snapshot, its immutable isolated evidence,
  /// and whether the mapped stable .md still contains reconstructible bytes.
  Future<Map<String, Object?>> inspectExternalSnapshotRecovery(
      String itemId, String snapshotName) =>
      call('inspectExternalSnapshotRecovery', {
        'itemId': itemId, 'snapshotName': snapshotName,
      });

  /// User-confirmed, create-only corrupt-byte quarantine, not file repair.
  Future<Map<String, Object?>> preserveDamagedExternalSnapshot(
      String itemId, String snapshotName, {
        required String expectedObservedSha256, required bool confirmed,
      }) => call('preserveDamagedExternalSnapshot', {
        'itemId': itemId, 'snapshotName': snapshotName,
        'expectedObservedSha256': expectedObservedSha256, 'confirmed': confirmed,
      });

  /// User-approved proof-last redundant copy of a currently intact, SHA
  /// verified external Markdown snapshot. The original is never written.
  Future<Map<String, Object?>> preserveVerifiedExternalSnapshotReplica(
      String itemId, String snapshotName, {
        required String expectedSha256, required bool confirmed,
      }) => call('preserveVerifiedExternalSnapshotReplica', {
        'itemId': itemId, 'snapshotName': snapshotName,
        'expectedSha256': expectedSha256, 'confirmed': confirmed,
      });

  /// An isolated reconstruction requires prior corrupt-byte quarantine.
  /// "stable" reads the current mapped stable file (legacy default); "replica"
  /// uses a separately preserved and verified SAME-SHA external snapshot copy.
  Future<Map<String, Object?>> reconstructExternalSnapshotCopy(
      String itemId, String snapshotName, {
        required String expectedObservedSha256, required bool confirmed,
        String sourceKind = 'stable',
      }) => call('reconstructExternalSnapshotCopy', {
        'itemId': itemId, 'snapshotName': snapshotName,
        'expectedObservedSha256': expectedObservedSha256,
        'confirmed': confirmed, 'sourceKind': sourceKind,
      });

  /// Native reconstructs merged content from verified sources and line choices.
  /// No stable file or existing Room NOTE is modified by this call.
  Future<Map<String, Object?>> composeReviewedExternalManualMerge(String itemId, {
    required String snapshotName, required String expectedSnapshotSha256,
    required String expectedReviewToken, required List<String> choices,
    required bool confirmed,
  }) => call('composeReviewedExternalManualMerge', {
    'itemId': itemId, 'snapshotName': snapshotName,
    'expectedSnapshotSha256': expectedSnapshotSha256,
    'expectedReviewToken': expectedReviewToken,
    'choices': choices, 'confirmed': confirmed,
  });

  Future<Map<String, Object?>> openReviewedExternalNoteImport(String itemId, {
    required String snapshotName, required String expectedSnapshotSha256,
    required String expectedReviewToken, required bool confirmed,
  }) => call('openReviewedExternalNoteImport', {
    'itemId': itemId, 'snapshotName': snapshotName,
    'expectedSnapshotSha256': expectedSnapshotSha256,
    'expectedReviewToken': expectedReviewToken, 'confirmed': confirmed,
  });
}
