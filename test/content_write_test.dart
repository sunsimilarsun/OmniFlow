import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_write.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Map<String, Object?> envelope(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': 1,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };

  const draft = <String, Object?>{
    'kind': 'note', 'title': '草稿', 'body': '实际内容',
    'bodyState': 'user_authored', 'bodyCoverage': 'full',
  };

  test('lost create reply is recovered by receipt without a duplicate write', () async {
    var sends = 0;
    final pending = Completer<Object?>();
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'create') {
        ++sends;
        expect((call.arguments as Map)['idempotencyKey'], 'stable-key-01');
        return pending.future;
      }
      expect(call.method, 'receipt');
      return envelope(call, {
        'found': true, 'method': 'create',
        'result': {'itemId': 'id-1', 'revision': 1, 'created': true},
      });
    });
    final client = ContentClient(channel: channel);
    final result = await ContentWriteService(client,
        timeout: const Duration(milliseconds: 10)).run(
      method: 'create', idempotencyKey: 'stable-key-01',
      send: () => client.create(content: draft, idempotencyKey: 'stable-key-01'),
    );
    expect(result.itemId, 'id-1');
    expect(sends, 1);
  });

  test('missing receipt retries exactly once with original key and arguments', () async {
    var sends = 0;
    final pending = Completer<Object?>();
    final observed = <Map>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'receipt') return envelope(call, {'found': false});
      observed.add(Map.of(call.arguments as Map));
      ++sends;
      if (sends == 1) return pending.future;
      return envelope(call, {'itemId': 'id-2', 'revision': 1, 'created': true});
    });
    final client = ContentClient(channel: channel);
    final result = await ContentWriteService(client,
        timeout: const Duration(milliseconds: 10)).run(
      method: 'create', idempotencyKey: 'stable-key-02',
      send: () => client.create(content: draft, idempotencyKey: 'stable-key-02'),
    );
    expect(result.itemId, 'id-2');
    expect(sends, 2);
    expect(observed[0]['content'], observed[1]['content']);
    expect(observed[0]['idempotencyKey'], observed[1]['idempotencyKey']);
    expect(observed[0]['requestId'], isNot(observed[1]['requestId']));
  });

  test('resuming an uncertain command checks receipt before any write', () async {
    var writes = 0;
    final seen = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      seen.add(call.method);
      if (call.method == 'receipt') {
        return envelope(call, {
          'found': true, 'method': 'create',
          'result': {'itemId': 'original-id', 'revision': 1, 'created': true},
        });
      }
      ++writes;
      return envelope(call, {'itemId': 'unexpected', 'revision': 1, 'created': true});
    });
    final client = ContentClient(channel: channel);
    final result = await ContentWriteService(client).recover(
      method: 'create', idempotencyKey: 'stable-key-05',
      send: () => client.create(content: draft, idempotencyKey: 'stable-key-05'),
    );
    expect(result.itemId, 'original-id');
    expect(writes, 0);
    expect(seen, ['receipt']);
  });

  test('a revision conflict does not silently retry or change the command key', () async {
    var sends = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      ++sends;
      throw PlatformException(code: 'REVISION_CONFLICT');
    });
    final client = ContentClient(channel: channel);
    await expectLater(ContentWriteService(client).run(
      method: 'update', idempotencyKey: 'stable-key-03',
      send: () => client.update(itemId: 'id-3', expectedRevision: 2,
          content: draft, idempotencyKey: 'stable-key-03'),
    ), throwsA(isA<PlatformException>()
        .having((error) => error.code, 'code', 'REVISION_CONFLICT')));
    expect(sends, 1);
  });

  test('unknown outcome does not create a fresh key or claim save success', () async {
    var writes = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'receipt') {
        throw PlatformException(code: 'BRIDGE_DETACHED');
      }
      ++writes;
      return Completer<Object?>().future;
    });
    final client = ContentClient(channel: channel);
    await expectLater(ContentWriteService(client,
        timeout: const Duration(milliseconds: 10)).run(
      method: 'create', idempotencyKey: 'stable-key-04',
      send: () => client.create(content: draft, idempotencyKey: 'stable-key-04'),
    ), throwsA(isA<ContentWriteUncertain>()
        .having((error) => error.idempotencyKey, 'key', 'stable-key-04')));
    expect(writes, 1);
  });
}
