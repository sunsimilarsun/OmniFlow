import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_chat_controller.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/pages/ai_content_process_page.dart';
import 'package:omniflow/src/workflows/operation_checkpoint.dart';

class _MemoryHistory implements AiHistoryStore {
  AiChatData value = const AiChatData();
  @override Future<AiChatData> load() async => AiChatData.fromJson(value.toJson());
  @override Future<void> save(AiChatData data) async => value = data;
}

class _MemoryRuns implements AiTraceRunStore {
  final entries = <String, AiTraceRun>{};
  @override Future<void> save(AiTraceRun run) async => entries[run.runId] = run;
  @override Future<AiTraceRun?> read(String id) async => entries[id];
  @override Future<List<AiTraceRun>> listForSource(String id) async =>
      entries.values.where((r) => r.sourceItemId == id).toList();
  @override Future<void> delete(String id) async => entries.remove(id);
}

class _MemoryCheckpoints implements CheckpointKeyValueStore {
  final data = <String, String>{};
  @override Future<Set<String>> getKeys() async => data.keys.toSet();
  @override Future<String?> getString(String key) async => data[key];
  @override Future<void> setString(String key, String value) async => data[key] = value;
  @override Future<void> remove(String key) async => data.remove(key);
}

class _NoNetworkUntilApprovalApi implements AiChatApi {
  int calls = 0;
  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    calls++;
    onDelta('新的一次生成');
  }
  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

AiTraceRun _interrupted() => AiTraceRun(
  runId: 'trace-b11-old-001',
  sourceItemId: '11111111-1111-1111-1111-111111111111',
  sourceRevision: 3,
  sourceBodyHash: 'body-hash-v1',
  sourceTitle: '已提取正文',
  sourceKind: 'web',
  snapshotText: 'cdef',
  rangeStart: 2,
  rangeEnd: 6,
  providerOrigin: 'https://api.example.com',
  model: 'model-x',
  templateId: 'summary',
  templateVersion: 'b07-p1-v1',
  createdAt: DateTime.utc(2026, 10, 27),
  status: AiTraceRunStatus.interrupted,
  output: '旧生成中断前的部分结果',
);

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Map<String, Object?> response(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': ContentClient.protocolVersion,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };

  Future<AiChatController> controller(_NoNetworkUntilApprovalApi api) async {
    final result = AiChatController(historyStore: _MemoryHistory(), api: api);
    await result.load();
    await result.saveSettings(
      const AiModelSettings(baseUrl: 'https://api.example.com/v1',
          model: 'model-x'),
      newApiKey: 'test-only-key',
    );
    return result;
  }

  testWidgets('reopen interrupted trace, retain old output, and re-confirm before resend',
      (tester) async {
    final api = _NoNetworkUntilApprovalApi();
    final ai = await controller(api);
    final runs = _MemoryRuns()..entries[_interrupted().runId] = _interrupted();
    final checkpointStore = OperationCheckpointStore(
        backend: _MemoryCheckpoints());
    var gets = 0;
    var contentCreates = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') {
        gets++;
        return response(call, {
          'itemId': _interrupted().sourceItemId,
          'revision': 4, // a metadata-only revision must not stale bodyHash
          'kind': 'web',
          'title': '已提取正文',
          'body': 'abcdefgh',
          'bodyHash': 'body-hash-v1',
          'bodyState': 'extracted',
          'bodyCoverage': 'full',
          'tags': <String>[],
        });
      }
      if (call.method == 'create') {
        contentCreates++;
      }
      fail('Unexpected content bridge call: ' + call.method);
    });

    await tester.pumpWidget(MaterialApp(home: AiTraceSnapshotPage(
      runId: _interrupted().runId,
      contentClient: ContentClient(channel: channel),
      runStore: runs,
      checkpointStore: checkpointStore,
      resumeController: ai,
    )));
    await tester.pumpAndSettle();
    expect(find.text('旧生成中断前的部分结果'), findsOneWidget);
    expect(api.calls, 0);
    expect(contentCreates, 0);

    await tester.tap(find.byKey(const Key('ai-resume-manual')));
    await tester.pumpAndSettle();
    expect(find.text('AI 处理已保存内容'), findsOneWidget);
    expect(api.calls, 0);
    expect(contentCreates, 0);
    expect(tester.widget<TextField>(
      find.byKey(const Key('ai-trace-range-start'))).controller?.text, '2');
    expect(tester.widget<TextField>(
      find.byKey(const Key('ai-trace-range-end'))).controller?.text, '6');

    await tester.ensureVisible(find.byKey(const Key('ai-resume-previous-output')));
    await tester.tap(find.byKey(const Key('ai-resume-previous-output')));
    await tester.pumpAndSettle();
    expect(find.text('旧生成中断前的部分结果'), findsOneWidget);
    expect(api.calls, 0);

    await tester.ensureVisible(find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    expect(find.text('确认外发范围'), findsOneWidget);
    expect(api.calls, 0); // Preview itself does not send.

    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, 1);
    expect(contentCreates, 0); // A new run is NOT a duplicate B05 save.
    expect(runs.entries.length, 2);
    expect(runs.entries[_interrupted().runId]?.output, '旧生成中断前的部分结果');
    expect(runs.entries[_interrupted().runId]?.status,
        AiTraceRunStatus.interrupted);
    expect((await checkpointStore.list()).length, 2);
    expect(gets, greaterThanOrEqualTo(3));
  });

  testWidgets('changed input must reselect; old range and output are not silently reused',
      (tester) async {
    final api = _NoNetworkUntilApprovalApi();
    final ai = await controller(api);
    final runs = _MemoryRuns()..entries[_interrupted().runId] = _interrupted();
    final store = OperationCheckpointStore(backend: _MemoryCheckpoints());
    var bodyHash = 'body-hash-v1';
    var body = 'abcdefgh';
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'get');
      return response(call, {
        'itemId': _interrupted().sourceItemId,
        'revision': 10,
        'kind': 'web',
        'title': '已提取正文',
        'body': body,
        'bodyHash': bodyHash,
        'bodyState': 'extracted',
        'bodyCoverage': 'full',
        'tags': <String>[],
      });
    });
    await tester.pumpWidget(MaterialApp(home: AiTraceSnapshotPage(
      runId: _interrupted().runId,
      contentClient: ContentClient(channel: channel),
      runStore: runs,
      checkpointStore: store,
      resumeController: ai,
    )));
    await tester.pumpAndSettle();

    // Source is edited between snapshot read and the explicit Continue click.
    bodyHash = 'body-hash-v2';
    body = 'aBCDEfgh';
    await tester.scrollUntilVisible(find.byKey(const Key('ai-resume-manual')),
        200, scrollable: find.byType(Scrollable).first);
    await tester.tap(find.byKey(const Key('ai-resume-manual')));
    await tester.pumpAndSettle();
    expect(find.text('AI 处理已保存内容'), findsOneWidget);
    expect(tester.widget<TextField>(
      find.byKey(const Key('ai-trace-range-start'))).controller?.text, '0');
    expect(tester.widget<TextField>(
      find.byKey(const Key('ai-trace-range-end'))).controller?.text, '8');
    expect(find.byKey(const Key('ai-resume-previous-output')), findsNothing);
    expect(api.calls, 0);
    expect(runs.entries.length, 1);
    expect((await store.list()).single.stage, OperationStage.interrupted);
  });
}
