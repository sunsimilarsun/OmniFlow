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

  Future<Map<String, Object?>> inspectNote(String id) =>
      call('inspectNote', {'itemId': id});

  Future<Map<String, Object?>> publishCopy({
    required String itemId, required String format, required String body,
  }) => call('publishCopy', {
    'itemId': itemId, 'format': format, 'body': body,
  });
}
