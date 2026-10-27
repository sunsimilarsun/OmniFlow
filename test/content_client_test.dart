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

  test('native revision errors keep machine-readable code', () async {
    messenger.setMockMethodCallHandler(channel, (call) async =>
        throw PlatformException(code: 'REVISION_CONFLICT', message: '内容操作失败'));
    await expectLater(ContentClient(channel: channel).delete(
      itemId: 'id', expectedRevision: 1, idempotencyKey: 'key-01234567'),
      throwsA(isA<PlatformException>().having((e) => e.code, 'code', 'REVISION_CONFLICT')));
  });
}
