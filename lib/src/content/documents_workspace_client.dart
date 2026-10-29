import 'package:flutter/services.dart';

/// File-primary Notes transport. Retired Room migration RPCs are not exposed.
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
  Future<void> chooseTree({bool freshSwitch = false}) async {
    await call('chooseTree', {'freshSwitch': freshSwitch});
  }

  Future<Map<String, Object?>> exportFreshNotesBackup() =>
      call('exportFreshNotesBackup', {'confirmed': true});

  Future<Map<String, Object?>> listFreshNotesBackups() =>
      call('listFreshNotesBackups');

  Future<Map<String, Object?>> restoreFreshNotesBackup({
    required String backupName, required String archiveSha256,
  }) => call('restoreFreshNotesBackup', {
    'backupName': backupName, 'archiveSha256': archiveSha256,
    'confirmed': true,
  });

  Future<Map<String, Object?>> openExternalPrimaryNote(String itemId) =>
      call('openExternalPrimaryNote', {'itemId': itemId});

  Future<Map<String, Object?>> inspectExternalPrimaryNote(String itemId) =>
      call('inspectExternalPrimaryNote', {'itemId': itemId});

  Future<Map<String, Object?>> importExternalPrimaryNote({
    required String itemId,
    required int expectedRevision,
    required String expectedCommitSha256,
    required String expectedExternalSha256,
    required int updatedAt,
  }) => call('importExternalPrimaryNote', {
    'itemId': itemId, 'expectedRevision': expectedRevision,
    'expectedCommitSha256': expectedCommitSha256,
    'expectedExternalSha256': expectedExternalSha256,
    'updatedAt': updatedAt, 'confirmed': true,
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

  /// Search NEW file-primary Markdown notes only. Each request reads and
  /// verifies a bounded page of at most 10 SAF notes; empty results with
  /// hasMore=true require explicit continuation. No legacy Room fallback.
  Future<Map<String, Object?>> searchPrimaryNotes({
    required String query, String? cursor, int limit = 10,
  }) => call('searchPrimaryNotes', {
    'query': query, 'limit': limit,
    if (cursor != null) 'cursor': cursor,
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
}
