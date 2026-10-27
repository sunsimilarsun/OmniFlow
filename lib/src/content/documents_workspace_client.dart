import 'package:flutter/services.dart';

/// SAF is a projection, not another content database.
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
    required String title, required String body,
  }) => call('stageNoteMigration', {
    'itemId': itemId, 'revision': revision, 'title': title, 'body': body,
  });

  /// Rechecks a previously staged file; never promotes it to primary storage.
  Future<Map<String, Object?>> inspectNoteMigration(String id) =>
      call('inspectNoteMigration', {'itemId': id});

  Future<Map<String, Object?>> inspectNote(String id) =>
      call('inspectNote', {'itemId': id});

  Future<Map<String, Object?>> publishCopy({
    required String itemId, required String format, required String body,
  }) => call('publishCopy', {
    'itemId': itemId, 'format': format, 'body': body,
  });
}
