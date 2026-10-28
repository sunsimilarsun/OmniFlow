import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/workflows/operation_checkpoint.dart';

class _MemoryBackend implements CheckpointKeyValueStore {
  final values = <String, String>{};
  bool failWrites = false;

  @override
  Future<Set<String>> getKeys() async => values.keys.toSet();
  @override
  Future<String?> getString(String key) async => values[key];
  @override
  Future<void> setString(String key, String value) async {
    if (failWrites) throw StateError('disk unavailable');
    values[key] = value;
  }
  @override
  Future<void> remove(String key) async {
    values.remove(key);
  }
}

class _FailingFirstBackend extends _MemoryBackend {
  final firstWriteEntered = Completer<void>();
  final releaseFirstWrite = Completer<void>();
  final attemptedKeys = <String>[];

  @override
  Future<void> setString(String key, String value) async {
    attemptedKeys.add(key);
    if (attemptedKeys.length == 1) {
      firstWriteEntered.complete();
      await releaseFirstWrite.future;
      throw StateError('first write failed');
    }
    await super.setString(key, value);
  }
}

class _RunStore implements AiTraceRunStore {
  final runs = <String, AiTraceRun>{};
  @override Future<void> save(AiTraceRun run) async => runs[run.runId] = run;
  @override Future<AiTraceRun?> read(String id) async => runs[id];
  @override Future<List<AiTraceRun>> listForSource(String source) async =>
      runs.values.where((run) => run.sourceItemId == source).toList();
  @override Future<void> delete(String id) async => runs.remove(id);
}

AiTraceRun _sample({
  String id = 'trace-b11-1',
  AiTraceRunStatus status = AiTraceRunStatus.interrupted,
  String output = '已经得到的部分产物',
}) => AiTraceRun(
  runId: id,
  sourceItemId: '11111111-1111-1111-1111-111111111111',
  sourceRevision: 7,
  sourceBodyHash: 'body-v1-hash',
  sourceTitle: '测试正文',
  sourceKind: 'web',
  snapshotText: 'bcde',
  rangeStart: 1,
  rangeEnd: 5,
  providerOrigin: 'https://api.example.com',
  model: 'model-x',
  templateId: 'summary',
  templateVersion: 'b07-p1-v1',
  createdAt: DateTime.utc(2026, 10, 27),
  status: status,
  output: output,
);

ContentEntry _content({
  String body = 'abcdef',
  String hash = 'body-v1-hash',
}) => ContentEntry.fromWire({
  'itemId': _sample().sourceItemId,
  'revision': 8,
  'title': '测试正文',
  'kind': 'web',
  'body': body,
  'bodyHash': hash,
  'bodyState': 'extracted',
  'bodyCoverage': 'full',
  'tags': <String>[],
});

void main() {
  // Each testWidgets body has a distinct FakeAsync zone. Idle shared queues
  // must let a new store run without scheduling work into a finished zone.
  for (var zoneNumber = 1; zoneNumber <= 2; zoneNumber++) {
    testWidgets('idle checkpoint queue reopens in widget zone $zoneNumber',
        (tester) async {
      final backend = _MemoryBackend();
      final store = OperationCheckpointStore(backend: backend);
      final value = OperationCheckpoint.fromAiRun(_sample());
      var completed = false;
      Object? failure;
      unawaited(store.save(value).then<void>((_) => completed = true,
          onError: (Object error) { failure = error; completed = true; }));
      await tester.pump();
      expect(failure, isNull);
      expect(completed, isTrue,
          reason: 'idle queue retained a previous widget test async context');
      expect(backend.values, contains(OperationCheckpointStore.prefix + value.operationId));
    });
  }

  test('queued failure reaches its caller and the next store still writes in order', () async {
    final backend = _FailingFirstBackend();
    final a = OperationCheckpointStore(backend: backend);
    final b = OperationCheckpointStore(backend: backend);
    final first = OperationCheckpoint.fromAiRun(_sample(id: 'trace-first'));
    final second = OperationCheckpoint.fromAiRun(_sample(id: 'trace-second'));
    final failed = expectLater(a.save(first), throwsStateError);
    final succeeding = b.save(second);
    await backend.firstWriteEntered.future;
    expect(backend.attemptedKeys,
        [OperationCheckpointStore.prefix + first.operationId]);
    backend.releaseFirstWrite.complete();
    await failed;
    await succeeding;
    expect(backend.attemptedKeys, [
      OperationCheckpointStore.prefix + first.operationId,
      OperationCheckpointStore.prefix + second.operationId,
    ]);
    expect(await b.read(first.operationId), isNull);
    expect((await b.read(second.operationId))?.operationId, second.operationId);
  });

  test('run checkpoint has pointers only, without prompt, output or approval', () {
    final source = _sample(output: '敏感的部分输出');
    final checkpoint = OperationCheckpoint.fromAiRun(source);
    final serialized = jsonEncode(checkpoint.toJson());
    expect(checkpoint.sourceFingerprint, source.sourceBodyHash);
    expect(checkpoint.artifactRefs, ['b07-run:' + source.runId]);
    expect(serialized, isNot(contains(source.snapshotText)));
    expect(serialized, isNot(contains(source.output)));
    expect(serialized, isNot(contains(source.providerOrigin)));
    expect(serialized, isNot(contains('approval')));
    expect(checkpoint.canReplayAutomatically, isFalse);
    expect(checkpoint.canContinueManually, isTrue);
  });

  test('app restart maps running to interrupted while primary B07 output survives', () async {
    final backend = _MemoryBackend();
    final original = _sample(status: AiTraceRunStatus.running);
    final primary = _RunStore();
    final writer = CheckpointingAiTraceRunStore(
      delegate: primary, checkpoints: OperationCheckpointStore(backend: backend),
    );
    await writer.save(original);
    expect(primary.runs[original.runId]?.output, '已经得到的部分产物');

    // New repository object simulates a process reopening the same storage.
    final reopened = OperationCheckpointStore(backend: backend);
    final checkpoint = await reopened.read(OperationCheckpoint.idForAiRun(original.runId));
    expect(checkpoint?.stage, OperationStage.interrupted);
    expect(checkpoint?.canContinueManually, isTrue);
    expect((await primary.read(original.runId))?.output, original.output);
    expect(checkpoint?.canReplayAutomatically, isFalse);
  });

  test('concurrent writes and repeated upserts are serialized and bounded', () async {
    final backend = _MemoryBackend();
    final a = OperationCheckpointStore(backend: backend, capacity: 12);
    final b = OperationCheckpointStore(backend: backend, capacity: 12);
    final writes = List.generate(10, (i) =>
        OperationCheckpoint.fromAiRun(_sample(id: 'trace-' + i.toString())));
    await Future.wait([
      for (var i = 0; i < writes.length; i++)
        (i.isEven ? a : b).save(writes[i]),
    ]);
    expect((await a.list()).length, 10);

    final textBefore = Map<String, String>.of(backend.values);
    await a.save(writes.first);
    expect(backend.values, textBefore);
    final finished = OperationCheckpoint.fromAiRun(
      _sample(id: 'trace-0', status: AiTraceRunStatus.complete),
    );
    await a.save(finished);
    expect((await b.read(finished.operationId))?.stage, OperationStage.complete);
    await a.save(writes.first); // stale interrupted write must not reopen it.
    expect((await a.read(finished.operationId))?.stage, OperationStage.complete);
  });

  test('capacity rejects pending overflow and evicts only oldest completed record', () async {
    final backend = _MemoryBackend();
    final storage = OperationCheckpointStore(backend: backend, capacity: 2);
    final one = OperationCheckpoint.fromAiRun(_sample(id: 'trace-1'));
    final two = OperationCheckpoint.fromAiRun(_sample(id: 'trace-2'));
    final three = OperationCheckpoint.fromAiRun(_sample(id: 'trace-3'));
    await storage.save(one);
    await storage.save(two);
    await expectLater(storage.save(three), throwsStateError);
    expect((await storage.list()).map((c) => c.operationId),
        containsAll([one.operationId, two.operationId]));

    await storage.save(OperationCheckpoint.fromAiRun(
        _sample(id: 'trace-1', status: AiTraceRunStatus.complete)));
    await storage.save(three);
    expect(await storage.read(one.operationId), isNull);
    expect((await storage.list()).length, 2);
    expect(await storage.read(two.operationId), isNotNull);
  });

  test('corrupt entry remains intact and does not hide valid peers', () async {
    final backend = _MemoryBackend();
    final storage = OperationCheckpointStore(backend: backend);
    final good = OperationCheckpoint.fromAiRun(_sample());
    await storage.save(good);
    const brokenKey = OperationCheckpointStore.prefix + 'ai-broken';
    backend.values[brokenKey] = '{bad-json';
    expect((await storage.list()).single.operationId, good.operationId);
    expect(backend.values[brokenKey], '{bad-json');
    await expectLater(storage.read('ai-broken'), throwsFormatException);
    await expectLater(storage.save(OperationCheckpoint(
      operationId: 'ai-broken',
      sourceItemId: good.sourceItemId,
      sourceRevision: good.sourceRevision,
      sourceFingerprint: good.sourceFingerprint,
      traceRunId: 'trace-broken',
      stage: OperationStage.interrupted,
      updatedAt: DateTime.utc(2026, 10, 27),
    )), throwsFormatException);
    expect(backend.values[brokenKey], '{bad-json');
  });

  test('unknown schema and implicit approval flags cannot be restored', () {
    final payload = OperationCheckpoint.fromAiRun(_sample()).toJson();
    payload['schemaVersion'] = 99;
    expect(() => OperationCheckpoint.fromJson(payload), throwsFormatException);
    payload['schemaVersion'] = 1;
    payload['resumePolicy'] = 'auto';
    expect(() => OperationCheckpoint.fromJson(payload), throwsFormatException);

    payload['resumePolicy'] = OperationCheckpoint.resumePolicy;
    payload['stage'] = OperationStage.externalResultUnknown.name;
    final recovered = OperationCheckpoint.fromJson(payload);
    expect(recovered.canContinueManually, isFalse);
    expect(recovered.canReplayAutomatically, isFalse);
  });

  test('input changes require range reselection; metadata-only revision does not', () {
    final run = _sample();
    expect(AiResumePolicy.inspect(run, _content()), AiResumeInputState.ready);
    expect(AiResumePolicy.inspect(run, _content(hash: 'v2')),
        AiResumeInputState.needsReselection);
    expect(AiResumePolicy.inspect(run, _content(body: 'aBcdef')),
        AiResumeInputState.needsReselection);
    expect(AiResumePolicy.inspect(run, null), AiResumeInputState.unavailable);
  });

  test('secondary checkpoint error cannot erase the primary B07 run', () async {
    final backend = _MemoryBackend()..failWrites = true;
    final delegate = _RunStore();
    final writer = CheckpointingAiTraceRunStore(
      delegate: delegate, checkpoints: OperationCheckpointStore(backend: backend),
    );
    final interrupted = _sample();
    await writer.save(interrupted);
    expect(writer.checkpointWriteFailed, isTrue);
    expect((await delegate.read(interrupted.runId))?.output, interrupted.output);
    expect(backend.values, isEmpty);
  });
}
