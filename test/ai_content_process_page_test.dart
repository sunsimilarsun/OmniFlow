import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/ai/ai_api_client.dart';
import 'package:omniflow/src/ai/ai_chat_controller.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/pages/ai_content_process_page.dart';

Future<void> _showPageControl(WidgetTester tester, Finder finder,
    {bool above = false}) async {
  FocusManager.instance.primaryFocus?.unfocus();
  await tester.pump();
  await tester.scrollUntilVisible(finder, above ? -200 : 200,
      scrollable: find.byType(Scrollable).first);
  await tester.pump();
  expect(finder.hitTestable(), findsOneWidget);
}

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
  Future<List<AiTraceRun>> listForSource(String sourceItemId) async {
    final runs = values.values.where((run) => run.sourceItemId == sourceItemId).toList();
    runs.sort((a, b) => b.createdAt.compareTo(a.createdAt));
    return runs;
  }
  @override
  Future<void> delete(String runId) async => values.remove(runId);
}

class _PausedApi implements AiChatApi {
  final emitted = Completer<void>();
  final release = Completer<void>();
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
    onDelta('部分结果');
    emitted.complete();
    await release.future;
    cancelToken.throwIfCancelled();
    onDelta('多余的后续文本');
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    // AiTraceSnapshotPage initializes the B11 async checkpoint store even
    // when its trace-run repository is injected for widget testing.
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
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
    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    expect(find.text('确认外发范围'), findsOneWidget);
    expect(find.textContaining('2–7 / 10'), findsOneWidget);
    expect(find.textContaining('cdefg'), findsOneWidget);
    expect(find.textContaining('请基于引用材料生成准确'), findsOneWidget);
    expect(find.descendant(of: find.byType(AlertDialog),
        matching: find.textContaining('https://api.example.com')), findsOneWidget);
    final outboundPreview = tester.widget<SelectableText>(find.descendant(
      of: find.byType(AlertDialog), matching: find.byType(SelectableText),
    )).data;

    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, hasLength(1));
    expect(api.calls.single.last.content, outboundPreview);
    expect(api.calls.single.last.content, contains('cdefg'));
    expect(find.text('可追溯摘要结果'), findsOneWidget);
    final run = traceStore.values.values.single;
    expect(run.snapshotText, 'cdefg');
    expect(run.sourceBodyHash, 'hash-v1');
    expect(run.status, AiTraceRunStatus.complete);

    await _showPageControl(tester, find.byKey(const Key('ai-trace-save-artifact')));
    await tester.tap(find.byKey(const Key('ai-trace-save-artifact')));
    await tester.pumpAndSettle();
    expect(createdContent?['kind'], 'ai_summary');
    expect(createdContent?['body'], '可追溯摘要结果');
    expect((createdContent?['tags'] as List).whereType<String>()
        .any((tag) => tag.startsWith('ai-run-trace-')), isTrue);
    expect((createdRelations!.single as Map)['toItemId'], source.itemId);
    expect(traceStore.values.values.single.artifactItemId,
        '22222222-2222-2222-2222-222222222222');

    await _showPageControl(tester, find.text('查看当次输入引用'));
    await tester.tap(find.text('查看当次输入引用'));
    await tester.pumpAndSettle();
    expect(find.text('当次输入快照（原文）'), findsOneWidget);
    expect(find.text('cdefg'), findsOneWidget);
    expect(find.textContaining('当前正文 hash 与当次输入一致'), findsOneWidget);

    await tester.pageBack();
    await tester.pumpAndSettle();
    await _showPageControl(tester,
        find.byKey(const Key('ai-trace-open-history')), above: true);
    await tester.tap(find.byKey(const Key('ai-trace-open-history')));
    await tester.pumpAndSettle();
    expect(find.text('本篇 AI 处理记录'), findsOneWidget);
    expect(find.byKey(ValueKey('ai-trace-run-${run.runId}')), findsOneWidget);
    await tester.tap(find.byKey(ValueKey('ai-trace-run-${run.runId}')));
    await tester.pumpAndSettle();
    expect(find.text('cdefg'), findsOneWidget);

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
    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, isEmpty);
    expect(find.textContaining('原文在确认后发生变化'), findsOneWidget);
    controller.dispose();
  });
  testWidgets('title change after confirmation blocks sending even with same body hash',
      (tester) async {
    final api = _ImmediateApi();
    final controller = AiChatController(historyStore: _MemoryHistory(), api: api);
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    final source = ContentEntry.fromWire({
      'itemId': '44444444-4444-4444-4444-444444444444',
      'revision': 1, 'kind': 'note', 'title': '原始标题', 'body': '正文不变',
      'bodyHash': 'same-hash', 'bodyState': 'user_authored',
      'bodyCoverage': 'full', 'tags': <String>[],
    });
    var reads = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      reads++;
      expect(call.method, 'get');
      return envelope(call, {
        ...source.fields,
        'title': reads == 1 ? '原始标题' : '新版标题',
        'revision': reads == 1 ? 1 : 2,
      });
    });
    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source, contentClient: ContentClient(channel: channel),
      controller: controller, runStore: _MemoryTraceStore(),
    )));
    await tester.pumpAndSettle();
    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, isEmpty);
    expect(find.textContaining('原文在确认后发生变化'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });

  testWidgets('preview lock prevents overlapping requests while source read is pending',
      (tester) async {
    final api = _ImmediateApi();
    final controller = AiChatController(historyStore: _MemoryHistory(), api: api);
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    final source = ContentEntry.fromWire({
      'itemId': '55555555-5555-5555-5555-555555555555',
      'revision': 1, 'kind': 'note', 'title': '并发测试', 'body': 'abcdef',
      'bodyHash': 'same', 'bodyState': 'user_authored',
      'bodyCoverage': 'full', 'tags': <String>[],
    });
    final gate = Completer<void>();
    var calls = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls++;
      expect(call.method, 'get');
      if (calls == 1) await gate.future;
      return envelope(call, {...source.fields});
    });
    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source, contentClient: ContentClient(channel: channel),
      controller: controller, runStore: _MemoryTraceStore(),
    )));
    await tester.pumpAndSettle();
    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pump();
    expect(tester.widget<FilledButton>(
        find.byKey(const Key('ai-trace-preview'))).onPressed, isNull);
    expect(calls, 1);
    gate.complete();
    await tester.pumpAndSettle();
    expect(find.text('确认外发范围'), findsOneWidget);
    expect(calls, 1);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });

  testWidgets('stopped stream retains partial result only when explicitly saved',
      (tester) async {
    final api = _PausedApi();
    final controller = AiChatController(historyStore: _MemoryHistory(), api: api);
    await controller.load();
    await controller.saveSettings(const AiModelSettings(), newApiKey: 'key');
    final source = ContentEntry.fromWire({
      'itemId': '66666666-6666-6666-6666-666666666666',
      'revision': 1, 'kind': 'note', 'title': '等待中断的正文', 'body': 'abcdef',
      'bodyHash': 'same', 'bodyState': 'user_authored',
      'bodyCoverage': 'full', 'tags': <String>[],
    });
    Map<String, Object?>? saved;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') return envelope(call, {...source.fields});
      if (call.method == 'create') {
        saved = Map<String, Object?>.from((call.arguments as Map)['content'] as Map);
        return envelope(call, {'itemId':'77777777-7777-7777-7777-777777777777',
          'revision':1, 'created':true});
      }
      fail('Unexpected method: ${call.method}');
    });
    final traceStore = _MemoryTraceStore();
    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source, contentClient: ContentClient(channel: channel),
      controller: controller, runStore: traceStore,
    )));
    await tester.pumpAndSettle();
    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    // Advance fake time while the UI schedules the first outbound call.
    // Do not wait on a never-completing Future inside a widget test.
    for (var frame = 0; frame < 30 && !api.emitted.isCompleted; frame++) {
      await tester.pump(const Duration(milliseconds: 10));
    }
    expect(api.emitted.isCompleted, isTrue,
        reason: 'explicitly approved AI streaming call did not start');
    await tester.pump();
    expect(find.byKey(const Key('ai-trace-stop')), findsOneWidget);
    await _showPageControl(tester, find.byKey(const Key('ai-trace-stop')));
    await tester.tap(find.byKey(const Key('ai-trace-stop')));
    api.release.complete();
    await tester.pumpAndSettle();
    expect(traceStore.values.values.single.status, AiTraceRunStatus.interrupted);
    expect(saved, isNull);
    await _showPageControl(tester, find.byKey(const Key('ai-trace-save-artifact')));
    await tester.tap(find.byKey(const Key('ai-trace-save-artifact')));
    await tester.pumpAndSettle();
    expect(saved?['body'], '部分结果');
    expect((saved?['tags'] as List).contains('ai-incomplete'), isTrue);
    await tester.pumpWidget(const SizedBox());
    controller.dispose();
  });
  testWidgets('unsaved output can be reopened and saved from its history reference',
      (tester) async {
    final store = _MemoryTraceStore();
    final run = AiTraceRun(
      runId: 'trace-reopen-test-1234567',
      sourceItemId: '88888888-8888-8888-8888-888888888888',
      sourceRevision: 1,
      sourceBodyHash: 'unchanged',
      sourceTitle: '原始笔记',
      sourceKind: 'note',
      snapshotText: '原文',
      rangeStart: 0, rangeEnd: 2,
      providerOrigin: 'https://api.example.com',
      model: 'model-x',
      templateId: 'summary', templateVersion: 'b07-p1-v1',
      createdAt: DateTime.utc(2026, 10, 27),
      status: AiTraceRunStatus.interrupted,
      output: '断流前的部分结果',
    );
    await store.save(run);
    Map? submitted;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') {
        return envelope(call, {
          'itemId': run.sourceItemId, 'revision': 1,
          'kind': 'note', 'title': '原始笔记', 'body': '原文',
          'bodyHash': 'unchanged',
          'bodyState': 'user_authored', 'bodyCoverage': 'full',
          'tags': <String>[],
        });
      }
      if (call.method == 'create') {
        submitted = (call.arguments as Map)['content'] as Map;
        return envelope(call, {
          'itemId': '99999999-9999-9999-9999-999999999999',
          'revision': 1, 'created': true,
        });
      }
      fail('Unexpected bridge method ${call.method}');
    });
    await tester.pumpWidget(MaterialApp(home: AiTraceSnapshotPage(
      runId: run.runId,
      contentClient: ContentClient(channel: channel),
      runStore: store,
    )));
    await tester.pumpAndSettle();
    expect(find.text('断流前的部分结果'), findsOneWidget);
    await _showPageControl(tester, find.byKey(const Key('ai-trace-restore-artifact')));
    await tester.tap(find.byKey(const Key('ai-trace-restore-artifact')));
    await tester.pumpAndSettle();
    expect(submitted?['body'], '断流前的部分结果');
    expect((submitted?['tags'] as List).contains('ai-incomplete'), isTrue);
    expect((await store.read(run.runId))?.artifactItemId,
      '99999999-9999-9999-9999-999999999999');
    await tester.pumpWidget(const SizedBox());
  });

}
