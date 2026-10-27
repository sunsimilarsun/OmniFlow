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

class _MemoryHistory implements AiHistoryStore {
  AiChatData value = const AiChatData();
  @override
  Future<AiChatData> load() async => AiChatData.fromJson(value.toJson());
  @override
  Future<void> save(AiChatData data) async {
    value = AiChatData.fromJson(data.toJson());
  }
}

class _ImmediateApi implements AiChatApi {
  final List<List<AiPromptMessage>> calls = [];

  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String delta) onDelta,
  }) async {
    calls.add(messages);
    cancelToken.throwIfCancelled();
    onDelta('可追溯摘要结果');
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

class _MemoryTraceStore implements AiTraceRunStore {
  final values = <String, AiTraceRun>{};
  @override
  Future<void> save(AiTraceRun run) async => values[run.runId] = run;
  @override
  Future<AiTraceRun?> read(String runId) async => values[runId];
  @override
  Future<void> delete(String runId) async => values.remove(runId);
}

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

  testWidgets('saved article previews exact outbound snapshot, generates, saves and reopens citation',
      (tester) async {
    final api = _ImmediateApi();
    final controller = AiChatController(historyStore: _MemoryHistory(), api: api);
    await controller.load();
    await controller.saveSettings(
      const AiModelSettings(baseUrl: 'https://api.example.com/v1', model: 'model-x'),
      newApiKey: 'test-key',
    );
    final traceStore = _MemoryTraceStore();
    final source = ContentEntry.fromWire({
      'itemId': '11111111-1111-1111-1111-111111111111',
      'revision': 3,
      'kind': 'web',
      'title': '测试文章',
      'body': 'abcdefghij',
      'bodyHash': 'hash-v1',
      'bodyState': 'extracted',
      'bodyCoverage': 'full',
      'favorite': false,
      'tags': <String>[],
    });
    Map<String, Object?>? createdContent;
    List<Object?>? createdRelations;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      switch (call.method) {
        case 'get':
          return envelope(call, {
            ...source.fields,
            'itemId': source.itemId,
            'revision': source.revision,
            'title': source.title,
            'body': source.body,
            'bodyHash': 'hash-v1',
            'bodyState': source.bodyState,
            'bodyCoverage': source.bodyCoverage,
            'tags': <String>[],
          });
        case 'create':
          createdContent = Map<String, Object?>.from(args['content'] as Map);
          createdRelations = List<Object?>.from(args['relations'] as List);
          return envelope(call, {
            'itemId': '22222222-2222-2222-2222-222222222222',
            'revision': 1,
            'created': true,
          });
        default:
          fail('Unexpected bridge method ${call.method}');
      }
    });

    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source,
      contentClient: ContentClient(channel: channel),
      controller: controller,
      runStore: traceStore,
    )));
    await tester.pumpAndSettle();

    await tester.enterText(find.byKey(const Key('ai-trace-range-start')), '2');
    await tester.enterText(find.byKey(const Key('ai-trace-range-end')), '7');
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    expect(find.text('确认外发范围'), findsOneWidget);
    expect(find.textContaining('2–7 / 10'), findsOneWidget);
    expect(find.text('cdefg'), findsOneWidget);
    expect(find.textContaining('https://api.example.com'), findsOneWidget);

    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, hasLength(1));
    expect(api.calls.single.last.content, contains('cdefg'));
    expect(find.text('可追溯摘要结果'), findsOneWidget);
    final run = traceStore.values.values.single;
    expect(run.snapshotText, 'cdefg');
    expect(run.sourceBodyHash, 'hash-v1');
    expect(run.status, AiTraceRunStatus.complete);

    await tester.tap(find.byKey(const Key('ai-trace-save-artifact')));
    await tester.pumpAndSettle();
    expect(createdContent?['kind'], 'ai_summary');
    expect(createdContent?['body'], '可追溯摘要结果');
    expect((createdContent?['tags'] as List).whereType<String>()
        .any((tag) => tag.startsWith('ai-run-trace-')), isTrue);
    expect((createdRelations!.single as Map)['toItemId'], source.itemId);
    expect(traceStore.values.values.single.artifactItemId,
        '22222222-2222-2222-2222-222222222222');

    await tester.tap(find.text('查看当次输入引用'));
    await tester.pumpAndSettle();
    expect(find.text('当次输入快照（原文）'), findsOneWidget);
    expect(find.text('cdefg'), findsOneWidget);
    expect(find.textContaining('当前正文 hash 与当次输入一致'), findsOneWidget);

    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });

  testWidgets('body change after preview blocks the request and forces re-review',
      (tester) async {
    final api = _ImmediateApi();
    final controller = AiChatController(historyStore: _MemoryHistory(), api: api);
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'test-key');
    final source = ContentEntry.fromWire({
      'itemId': '33333333-3333-3333-3333-333333333333',
      'revision': 1,
      'kind': 'web',
      'title': '会变化的文章',
      'body': 'original',
      'bodyHash': 'hash-old',
      'bodyState': 'extracted',
      'bodyCoverage': 'full',
      'favorite': false,
      'tags': <String>[],
    });
    var reads = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method != 'get') fail('Unexpected ${call.method}');
      reads++;
      final changed = reads >= 2;
      return envelope(call, {
        ...source.fields,
        'itemId': source.itemId,
        'revision': changed ? 2 : 1,
        'title': source.title,
        'body': changed ? 'changed!' : 'original',
        'bodyHash': changed ? 'hash-new' : 'hash-old',
        'bodyState': source.bodyState,
        'bodyCoverage': source.bodyCoverage,
        'tags': <String>[],
      });
    });
    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source,
      contentClient: ContentClient(channel: channel),
      controller: controller,
      runStore: _MemoryTraceStore(),
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, isEmpty);
    expect(find.textContaining('原文在确认后发生变化'), findsOneWidget);
    controller.dispose();
  });
}
