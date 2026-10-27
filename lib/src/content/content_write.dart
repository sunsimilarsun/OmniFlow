import 'dart:async';

import 'package:flutter/services.dart';

import 'content_client.dart';

/// Executes one durable mutation. Retry always reuses the original arguments
/// and idempotency key; transport request IDs remain unique inside ContentClient.
/// Callers must retain the same key and draft while the outcome is uncertain.
class ContentWriteService {
  ContentWriteService(this.client, {this.timeout = const Duration(seconds: 20)});
  final ContentClient client;
  final Duration timeout;

  Future<ContentMutation> run({
    required String method,
    required String idempotencyKey,
    required Future<ContentMutation> Function() send,
  }) async {
    try {
      return await send().timeout(timeout);
    } on TimeoutException {
      return _recover(method, idempotencyKey, send);
    } on ContentProtocolException {
      return _recover(method, idempotencyKey, send);
    } on ContentClientDisposed {
      throw ContentWriteUncertain(idempotencyKey);
    } on PlatformException catch (error) {
      // A validation or revision failure is definitive. A detached bridge may
      // have committed before the reply was lost.
      if (error.code != 'BRIDGE_DETACHED') rethrow;
      return _recover(method, idempotencyKey, send);
    }
  }

  /// Resume an uncertain command by checking its original receipt BEFORE
  /// issuing another write. The original payload and key must remain unchanged.
  Future<ContentMutation> recover({
    required String method,
    required String idempotencyKey,
    required Future<ContentMutation> Function() send,
  }) => _recover(method, idempotencyKey, send);

  Future<ContentMutation> _recover(
    String method,
    String key,
    Future<ContentMutation> Function() send,
  ) async {
    ContentReceipt receipt;
    try {
      receipt = await client.receipt(key).timeout(timeout);
    } catch (_) {
      throw ContentWriteUncertain(key);
    }
    if (receipt.found) {
      if (receipt.method != method || receipt.result == null) {
        throw const ContentProtocolException();
      }
      return ContentMutation.fromWire(receipt.result!);
    }
    // No receipt was committed. One retry, using the SAME business payload/key.
    // If that reply is also lost, do not claim failure or generate a fresh key.
    try {
      return await send().timeout(timeout);
    } on TimeoutException {
      throw ContentWriteUncertain(key);
    } on ContentProtocolException {
      throw ContentWriteUncertain(key);
    } on ContentClientDisposed {
      throw ContentWriteUncertain(key);
    } on PlatformException catch (error) {
      if (error.code == 'BRIDGE_DETACHED') throw ContentWriteUncertain(key);
      rethrow;
    }
  }
}

/// No success/failure is inferred from an unknown transport outcome.
/// The UI keeps its draft and key so the same operation can be queried again.
class ContentWriteUncertain implements Exception {
  const ContentWriteUncertain(this.idempotencyKey);
  final String idempotencyKey;
  @override
  String toString() => '写入结果尚未确认；请保留草稿并用原幂等键重试';
}
