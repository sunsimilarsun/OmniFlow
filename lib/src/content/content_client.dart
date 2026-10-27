import 'dart:convert';
import 'dart:math';
import 'package:flutter/services.dart';

/// Independent of Router navigation and UI lifecycle; native Room is sole writer.
class ContentClient {
  ContentClient({MethodChannel? channel}) : _channel = channel ?? const MethodChannel(channelName);
  static const channelName = 'dev.omniflow/content.v1';
  static const protocolVersion = 1;
  final MethodChannel _channel;
  bool _disposed = false;

  /// Keep this key for timeout recovery/retry; requestId is transport-only.
  static String newIdempotencyKey() => _newId('content-');
  static String _newId(String prefix) {
    final r = Random.secure();
    return prefix + base64Url.encode(List<int>.generate(18, (_) => r.nextInt(256))).replaceAll('=', '');
  }

  void dispose() { _disposed = true; }
  void _ensureActive() { if (_disposed) throw const ContentClientDisposed(); }

  Future<Map<String, Object?>> _call(String method, Map<String, Object?> data, {String? idempotencyKey}) async {
    _ensureActive();
    final requestId = _newId('req-');
    final raw = await _channel.invokeMethod<Object?>(method, <String, Object?>{
      'protocolVersion': protocolVersion, 'requestId': requestId, ...data,
      if (idempotencyKey != null) 'idempotencyKey': idempotencyKey,
    });
    _ensureActive(); // Ignore late responses after workspace disposal.
    if (raw is! Map || raw['protocolVersion'] != protocolVersion ||
        raw['requestId'] != requestId || raw['data'] is! Map) {
      throw const ContentProtocolException();
    }
    return Map<String, Object?>.from(raw['data'] as Map);
  }

  Future<Map<String, Object?>> capabilities() => _call('capabilities', {});

  Future<ContentEntry> get(String itemId) async =>
      ContentEntry.fromWire(await _call('get', {'itemId': itemId}));

  Future<ContentPage> list({int limit = 30, String? cursor, String? kind, String? tag,
      bool favoriteOnly = false, bool unreadOnly = false, bool inboxOnly = false,
      bool archivedOnly = false, String? titleQuery, String? textQuery}) async =>
      ContentPage.fromWire(await _call('list', {
        'limit': limit, if (cursor != null) 'cursor': cursor,
        if (kind != null) 'kind': kind, if (tag != null) 'tag': tag,
        'favoriteOnly': favoriteOnly, 'unreadOnly': unreadOnly,
        'inboxOnly': inboxOnly, 'archivedOnly': archivedOnly,
        if (titleQuery != null) 'titleQuery': titleQuery,
        if (textQuery != null) 'textQuery': textQuery,
      }));

  Future<ContentSearchPage> search({required String query, int limit = 30, String? cursor,
      String? kind, String? tag, bool favoriteOnly = false, bool unreadOnly = false, bool inboxOnly = false}) async =>
      ContentSearchPage.fromWire(await _call('search', {
        'query': query, 'limit': limit, if (cursor != null) 'cursor': cursor,
        if (kind != null) 'kind': kind, if (tag != null) 'tag': tag,
        'favoriteOnly': favoriteOnly, 'unreadOnly': unreadOnly,
        'inboxOnly': inboxOnly,
      }));

  Future<ContentMutation> create({required Map<String, Object?> content,
      required String idempotencyKey, Map<String, Object?>? source,
      List<Map<String, Object?>> relations = const []}) async =>
      ContentMutation.fromWire(await _call('create', {
        'content': content, if (source != null) 'source': source,
        if (relations.isNotEmpty) 'relations': relations,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> update({required String itemId, required int expectedRevision,
      required Map<String, Object?> content, required String idempotencyKey}) async =>
      ContentMutation.fromWire(await _call('update', {
        'itemId': itemId, 'expectedRevision': expectedRevision, 'content': content,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> setFlags({required String itemId, required int expectedRevision,
      required String idempotencyKey, bool? read, bool? favorite,
      bool? inboxPending}) async =>
      ContentMutation.fromWire(await _call('setFlags', {
        'itemId': itemId, 'expectedRevision': expectedRevision,
        if (read != null) 'read': read, if (favorite != null) 'favorite': favorite,
        if (inboxPending != null) 'inboxPending': inboxPending,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> setNoteArchived({required String itemId,
      required int expectedRevision, required String idempotencyKey,
      required bool archived}) async =>
      ContentMutation.fromWire(await _call('setNoteArchived', {
        'itemId': itemId, 'expectedRevision': expectedRevision,
        'archived': archived,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> delete({required String itemId, required int expectedRevision,
      required String idempotencyKey}) async =>
      ContentMutation.fromWire(await _call('delete', {
        'itemId': itemId, 'expectedRevision': expectedRevision,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> linkSource({required String itemId, required int expectedRevision,
      required String idempotencyKey, required Map<String, Object?> source}) async =>
      ContentMutation.fromWire(await _call('linkSource', {
        'itemId': itemId, 'expectedRevision': expectedRevision, 'source': source,
      }, idempotencyKey: idempotencyKey));

  Future<ContentMutation> relate({required String itemId, required int expectedRevision,
      required String idempotencyKey, required String toItemId,
      required String relationType}) async =>
      ContentMutation.fromWire(await _call('relate', {
        'itemId': itemId, 'expectedRevision': expectedRevision,
        'toItemId': toItemId, 'relationType': relationType,
      }, idempotencyKey: idempotencyKey));

  /// First recovery action after a timeout. Returns the committed original result.
  Future<ContentReceipt> receipt(String idempotencyKey) async =>
      ContentReceipt.fromWire(await _call('receipt', {'idempotencyKey': idempotencyKey}));
}

class ContentClientDisposed implements Exception {
  const ContentClientDisposed();
  @override
  String toString() => 'Content client disposed; use a new client to query the receipt';
}
class ContentProtocolException implements Exception {
  const ContentProtocolException();
  @override
  String toString() => 'Unsupported or stale content protocol response';
}
class ContentMutation {
  const ContentMutation(this.itemId, this.revision, this.payload);
  final String itemId;
  final int revision;
  final Map<String, Object?> payload;
  bool get created => payload['created'] == true;
  bool get changed => payload['changed'] == true;
  bool get sourceDuplicate => payload['sourceDuplicate'] == true;
  bool get deleted => payload['deleted'] == true;
  factory ContentMutation.fromWire(Map<String, Object?> wire) {
    if (wire['itemId'] is! String || wire['revision'] is! int) throw const ContentProtocolException();
    return ContentMutation(wire['itemId'] as String, wire['revision'] as int, wire);
  }
}
class ContentEntry {
  const ContentEntry(this.itemId, this.revision, this.title, this.body,
      this.bodyState, this.bodyCoverage, this.tags, this.fields);
  final String itemId;
  final int revision;
  final String title, body, bodyState, bodyCoverage;
  final List<String> tags;
  final Map<String, Object?> fields;
  String get kind => fields['kind'] as String;
  String get bodyFormat => fields['bodyFormat'] as String? ?? 'plain';
  bool get favorite => fields['favorite'] == true;
  bool get inboxPending => fields['inboxPending'] == true;
  factory ContentEntry.fromWire(Map<String, Object?> w) {
    final tags = w['tags'];
    if (w['itemId'] is! String || w['revision'] is! int || w['title'] is! String ||
        w['body'] is! String || w['bodyState'] is! String || w['bodyCoverage'] is! String ||
        tags is! List || tags.any((t) => t is! String)) throw const ContentProtocolException();
    return ContentEntry(w['itemId'] as String, w['revision'] as int, w['title'] as String,
        w['body'] as String, w['bodyState'] as String, w['bodyCoverage'] as String,
        List<String>.unmodifiable(tags.cast<String>()), w);
  }
}
class ContentPage {
  const ContentPage(this.items, this.nextCursor, this.hasMore, this.snapshotStable);
  /// Summaries do not contain body. Fetch it with get().
  final List<Map<String, Object?>> items;
  final String? nextCursor;
  final bool hasMore, snapshotStable;
  factory ContentPage.fromWire(Map<String, Object?> w) {
    final rows = w['items'], cursor = w['nextCursor'];
    if (rows is! List || rows.any((r) => r is! Map) ||
        (cursor != null && cursor is! String) ||
        w['hasMore'] is! bool || w['snapshotStable'] is! bool) throw const ContentProtocolException();
    return ContentPage(List<Map<String, Object?>>.unmodifiable(
        rows.map((row) => Map<String, Object?>.from(row as Map))),
        cursor as String?, w['hasMore'] as bool, w['snapshotStable'] as bool);
  }
}
class ContentSearchPage {
  const ContentSearchPage(this.items, this.nextCursor, this.hasMore,
      this.snapshotStable, this.partial, this.indexStatus);
  final List<Map<String, Object?>> items;
  final String? nextCursor;
  final bool hasMore, snapshotStable, partial;
  final String indexStatus;
  factory ContentSearchPage.fromWire(Map<String, Object?> w) {
    final rows = w['items'], cursor = w['nextCursor'];
    if (rows is! List || rows.any((r) => r is! Map) ||
        (cursor != null && cursor is! String) ||
        w['hasMore'] is! bool || w['snapshotStable'] is! bool ||
        w['partial'] is! bool || w['indexStatus'] is! String) {
      throw const ContentProtocolException();
    }
    return ContentSearchPage(
      List<Map<String, Object?>>.unmodifiable(
          rows.map((row) => Map<String, Object?>.from(row as Map))),
      cursor as String?, w['hasMore'] as bool, w['snapshotStable'] as bool,
      w['partial'] as bool, w['indexStatus'] as String,
    );
  }
}

class ContentReceipt {
  const ContentReceipt(this.found, this.method, this.result);
  final bool found;
  final String? method;
  final Map<String, Object?>? result;
  factory ContentReceipt.fromWire(Map<String, Object?> w) {
    if (w['found'] is! bool) throw const ContentProtocolException();
    if (w['found'] == false) return const ContentReceipt(false, null, null);
    if (w['method'] is! String || w['result'] is! Map) throw const ContentProtocolException();
    return ContentReceipt(true, w['method'] as String, Map<String, Object?>.from(w['result'] as Map));
  }
}
