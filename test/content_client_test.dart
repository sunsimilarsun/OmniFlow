import 'dart:async';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/content_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  Map<String, Object?> echo(MethodCall call, Map<String, Object?> data) {
    final args = call.arguments as Map;
    return {'protocolVersion': 1, 'requestId': args['requestId'], 'data': data};
  }
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('capabilities keep version; no writes', () async {
    final methods = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      methods.add(call.method);
      expect((call.arguments as Map)['protocolVersion'], 1);
      return echo(call, {'database': 'room', 'schemaVersion': 1});
    });
    final client = ContentClient(channel: channel);
    expect((await client.capabilities())['database'], 'room');
    expect(methods, ['capabilities']);
    client.dispose();
  });

  test('retries use durable caller key while transport request IDs change', () async {
    final seen = <String, String>{};
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      expect(call.method, 'create');
      expect(args['idempotencyKey'], 'same-durable-key');
      seen[args['requestId'] as String] = args['idempotencyKey'] as String;
      return echo(call, {'itemId': 'server-uuid', 'revision': 1, 'created': true});
    });
    final client = ContentClient(channel: channel);
    final data = <String, Object?>{'kind': 'note', 'title': 'Sample', 'body': 'body',
      'bodyState': 'user_authored', 'bodyCoverage': 'full'};
    final first = await client.create(content: data, idempotencyKey: 'same-durable-key');
    final second = await client.create(content: data, idempotencyKey: 'same-durable-key');
    expect(first.itemId, second.itemId);
    expect(first.created, true);
    expect(seen.length, 2);
  });

  test('page is a summary-only projection with cursor', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect((call.arguments as Map)['cursor'], 'abc');
      return echo(call, {'items': [{'itemId': 'a', 'revision': 1, 'title': 'note'}],
        'hasMore': true, 'nextCursor': 'def', 'snapshotStable': false});
    });
    final page = await ContentClient(channel: channel).list(cursor: 'abc');
    expect(page.items.first.containsKey('body'), false);
    expect(page.nextCursor, 'def');
    expect(page.snapshotStable, false);
  });

  test('full-text search preserves snippet, anchor and partial state', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'search');
      expect((call.arguments as Map)['query'], '正文关键词');
      return echo(call, {
        'items': [{
          'itemId': 'a', 'revision': 1, 'title': '标题',
          'snippet': '前文正文关键词后文',
          'anchor': {
            'bodyHash': 'hash', 'quote': '正文关键词',
            'start': 2, 'end': 7, 'unit': 'utf16',
            'before': '前文', 'after': '后文',
          },
        }],
        'hasMore': true, 'nextCursor': '20', 'snapshotStable': false,
        'partial': true, 'indexStatus': 'ready',
      });
    });
    final page = await ContentClient(channel: channel).search(query: '正文关键词');
    expect(page.items.single['snippet'], contains('正文关键词'));
    expect((page.items.single['anchor'] as Map)['quote'], '正文关键词');
    expect(page.partial, true);
    expect(page.nextCursor, '20');
  });

  test('inbox filtering and organizing use the existing bridge, not read/favorite', () async {
    final seen = <String, Map<String, Object?>>{};
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = Map<String, Object?>.from(call.arguments as Map);
      seen[call.method] = args;
      if (call.method == 'list') {
        return echo(call, {'items': [], 'hasMore': false,
          'nextCursor': null, 'snapshotStable': false});
      }
      if (call.method == 'search') {
        return echo(call, {'items': [], 'hasMore': false,
          'nextCursor': null, 'snapshotStable': false,
          'partial': false, 'indexStatus': 'ready'});
      }
      if (call.method == 'setFlags') {
        return echo(call, {'itemId': 'item', 'revision': 2, 'changed': true});
      }
      fail('Unexpected method ${call.method}');
    });
    final client = ContentClient(channel: channel);
    await client.list(inboxOnly: true);
    await client.search(query: '正文', inboxOnly: true);
    await client.setFlags(itemId: 'item', expectedRevision: 1,
      idempotencyKey: 'key-inbox-123456', inboxPending: false);
    expect(seen['list']?['inboxOnly'], true);
    expect(seen['search']?['inboxOnly'], true);
    expect(seen['setFlags']?['inboxPending'], false);
    expect(seen['setFlags']?.containsKey('read'), false);
    expect(seen['setFlags']?.containsKey('favorite'), false);
  });

  test('body query is explicit and keeps title-only callers compatible', () async {
    final seen = <Map>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      seen.add(Map.of(call.arguments as Map));
      return echo(call, {'items': [], 'hasMore': false,
        'nextCursor': null, 'snapshotStable': false});
    });
    final client = ContentClient(channel: channel);
    await client.list(textQuery: '非对称韦达');
    await client.list(titleQuery: '旧标题');
    expect(seen[0]['textQuery'], '非对称韦达');
    expect(seen[0].containsKey('titleQuery'), false);
    expect(seen[1]['titleQuery'], '旧标题');
    expect(seen[1].containsKey('textQuery'), false);
    client.dispose();
  });

  test('stale request ID is rejected', () async {
    messenger.setMockMethodCallHandler(channel, (call) async => {
      'protocolVersion': 1, 'requestId': 'old-reply', 'data': {'found': false},
    });
    await expectLater(ContentClient(channel: channel).receipt('key-01234567'),
        throwsA(isA<ContentProtocolException>()));
  });

  test('receipt after lost response can return original result', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'receipt');
      return echo(call, {'found': true, 'method': 'create',
        'result': {'itemId': 'original', 'revision': 1, 'created': true}});
    });
    final receipt = await ContentClient(channel: channel).receipt('key-01234567');
    expect(receipt.found, true);
    expect(receipt.result?['itemId'], 'original');
  });

  test('late reply after disposal is not consumed by old workspace', () async {
    final completer = Completer<Object?>();
    messenger.setMockMethodCallHandler(channel, (call) => completer.future);
    final client = ContentClient(channel: channel);
    final pending = client.capabilities();
    client.dispose();
    completer.complete({'protocolVersion': 1, 'requestId': 'stale', 'data': {}});
    await expectLater(pending, throwsA(isA<ContentClientDisposed>()));
  });

  test('note archive is an explicit CAS write and archived list is note-only', () async {
    final seen = <String, Map<String, Object?>>{};
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = Map<String, Object?>.from(call.arguments as Map);
      seen[call.method] = args;
      if (call.method == 'list') {
        return echo(call, {'items': [], 'hasMore': false,
          'nextCursor': null, 'snapshotStable': false});
      }
      if (call.method == 'setNoteArchived') {
        return echo(call, {'itemId': 'id', 'revision': 9, 'changed': true});
      }
      fail('Unexpected method ${call.method}');
    });
    final client = ContentClient(channel: channel);
    await client.list(kind: 'note', archivedOnly: true);
    final result = await client.setNoteArchived(
      itemId: 'id', expectedRevision: 8,
      idempotencyKey: 'key-note-archive-0009', archived: true);
    expect(result.revision, 9);
    expect(seen['list']?['kind'], 'note');
    expect(seen['list']?['archivedOnly'], true);
    expect(seen['setNoteArchived']?['expectedRevision'], 8);
    expect(seen['setNoteArchived']?['archived'], true);
    expect(seen['setNoteArchived']?['idempotencyKey'], 'key-note-archive-0009');
    expect(seen['setNoteArchived']?.containsKey('favorite'), false);
  });

  test('native revision errors keep machine-readable code', () async {
    messenger.setMockMethodCallHandler(channel, (call) async =>
        throw PlatformException(code: 'REVISION_CONFLICT', message: '内容操作失败'));
    await expectLater(ContentClient(channel: channel).delete(
      itemId: 'id', expectedRevision: 1, idempotencyKey: 'key-01234567'),
      throwsA(isA<PlatformException>().having((e) => e.code, 'code', 'REVISION_CONFLICT')));
  });
}
