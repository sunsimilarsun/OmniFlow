import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_trace_artifact_writer.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_write.dart';

class _MemoryStore implements AiTraceRunStore {
  final values = <String, AiTraceRun>{};

  @override
  Future<void> save(AiTraceRun run) async => values[run.runId] = run;
  @override
  Future<AiTraceRun?> read(String runId) async => values[runId];
  @override
  Future<List<AiTraceRun>> listForSource(String id) async =>
      values.values.where((run) => run.sourceItemId == id).toList();
  @override
  Future<void> delete(String runId) async => values.remove(runId);
}

AiTraceRun _sample({AiTraceRunStatus status = AiTraceRunStatus.complete}) =>
    AiTraceRun(
      runId: 'trace-receipt-test-1234567',
      sourceItemId: '11111111-1111-1111-1111-111111111111',
      sourceRevision: 1,
      sourceBodyHash: 'some-sha256',
      sourceTitle: '测试来源',
      sourceKind: 'note',
      snapshotText: '待处理的正文',
      rangeStart: 0,
      rangeEnd: 6,
      providerOrigin: 'https://api.example.com',
      model: 'example-model',
      templateId: 'summary',
      templateVersion: 'b07-p1-v1',
      createdAt: DateTime.utc(2026, 10, 27),
      status: status,
      output: '真实流结果',
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Map<String, Object?> envelope(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': 1,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };

  test('write identity is persisted before B05 create and saved only after real receipt', () async {
    final store = _MemoryStore();
    var creates = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'create');
      creates++;
      final args = call.arguments as Map;
      final pending = store.values[_sample().runId]!;
      expect(pending.artifactWriteKey, args['idempotencyKey']);
      expect(pending.artifactItemId, isNull);
      final content = args['content'] as Map;
      expect(content['kind'], 'ai_summary');
      expect(content['bodyState'], 'generated');
      expect((args['relations'] as List).single, {
        'toItemId': _sample().sourceItemId,
        'relationType': 'derived_from',
      });
      return envelope(call, {
        'itemId': '22222222-2222-2222-2222-222222222222',
        'revision': 1,
        'created': true,
      });
    });
    final writer = AiTraceArtifactWriter(
      contentClient: ContentClient(channel: channel), runStore: store);
    final saved = await writer.save(_sample());
    expect(creates, 1);
    expect(saved.artifactItemId, '22222222-2222-2222-2222-222222222222');
    expect(store.values[_sample().runId]!.artifactItemId, saved.artifactItemId);
    final again = await writer.save(saved);
    expect(again.artifactItemId, saved.artifactItemId);
    expect(creates, 1);
  });

  test('lost create reply is recovered by receipt-first after reopening', () async {
    final store = _MemoryStore();
    var createCount = 0;
    var receiptCount = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'create') {
        createCount++;
        throw PlatformException(code: 'BRIDGE_DETACHED');
      }
      if (call.method == 'receipt') {
        receiptCount++;
        if (receiptCount == 1) {
          throw PlatformException(code: 'DATABASE_UNAVAILABLE');
        }
        expect((call.arguments as Map)['idempotencyKey'],
            store.values[_sample().runId]!.artifactWriteKey);
        return envelope(call, {
          'found': true,
          'method': 'create',
          'result': {
            'itemId': '33333333-3333-3333-3333-333333333333',
            'revision': 1,
            'created': true,
          },
        });
      }
      fail('Unexpected bridge method ${call.method}');
    });
    final writer = AiTraceArtifactWriter(
      contentClient: ContentClient(channel: channel), runStore: store);
    await expectLater(writer.save(_sample()), throwsA(isA<ContentWriteUncertain>()));
    final pending = await store.read(_sample().runId);
    expect(pending?.artifactWriteKey, isNotNull);
    expect(pending?.artifactItemId, isNull);

    // Represents process/page re-entry: the original durable key survives.
    final restored = AiTraceRun.fromJson(pending!.toJson());
    final recovered = await writer.save(restored);
    expect(recovered.artifactItemId, '33333333-3333-3333-3333-333333333333');
    expect(recovered.artifactWriteKey, pending.artifactWriteKey);
    expect(createCount, 1);
    expect(receiptCount, 2);
  });

  test('interrupted model response is explicitly marked incomplete', () async {
    final store = _MemoryStore();
    Map? submitted;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'create');
      submitted = (call.arguments as Map)['content'] as Map;
      return envelope(call, {
        'itemId': '44444444-4444-4444-4444-444444444444',
        'revision': 1, 'created': true,
      });
    });
    final saved = await AiTraceArtifactWriter(
      contentClient: ContentClient(channel: channel), runStore: store)
        .save(_sample(status: AiTraceRunStatus.interrupted));
    expect(saved.artifactIncomplete, isTrue);
    expect((submitted!['tags'] as List).contains('ai-incomplete'), isTrue);
    expect(submitted!['title'], contains('[不完整]'));
  });
}
