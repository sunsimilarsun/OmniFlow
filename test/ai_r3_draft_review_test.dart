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

Future<void> _showPageControl(WidgetTester tester, Finder finder) async {
  FocusManager.instance.primaryFocus?.unfocus();
  await tester.pump();
  await tester.scrollUntilVisible(finder, 200,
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
  final calls = <List<AiPromptMessage>>[];
  @override
  Future<void> complete({
    required AiModelSettings settings,
    required String apiKey,
    required List<AiPromptMessage> messages,
    required AiCancelToken cancelToken,
    required void Function(String) onDelta,
  }) async {
    calls.add(messages);
    cancelToken.throwIfCancelled();
    onDelta('- [ ] 待确认日程');
  }

  @override
  Future<void> testConnection({
    required AiModelSettings settings,
    required String apiKey,
    required AiCancelToken cancelToken,
  }) async {}
}

class _MemoryTrace implements AiTraceRunStore {
  final data = <String, AiTraceRun>{};
  @override
  Future<void> save(AiTraceRun run) async => data[run.runId] = run;
  @override
  Future<AiTraceRun?> read(String runId) async => data[runId];
  @override
  Future<List<AiTraceRun>> listForSource(String itemId) async =>
      data.values.where((item) => item.sourceItemId == itemId).toList();
  @override
  Future<void> delete(String runId) async => data.remove(runId);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    // AiTraceSnapshotPage initializes the B11 async checkpoint store even
    // when its trace-run repository is injected for widget testing.
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Map<String, Object?> envelope(MethodCall call, Map<String, Object?> value) =>
      <String, Object?>{
        'protocolVersion': 1,
        'requestId': (call.arguments as Map)['requestId'],
        'data': value,
      };

  testWidgets('planning draft needs outbound confirmation AND separate B05 save review',
      (tester) async {
    final api = _ImmediateApi();
    final controller = AiChatController(
      historyStore: _MemoryHistory(),
      api: api,
    );
    await controller.load();
    await controller.saveSettings(
      const AiModelSettings(baseUrl: 'https://api.example.com/v1', model: 'model-x'),
      newApiKey: 'test-key',
    );
    final source = ContentEntry.fromWire({
      'itemId': '11111111-1111-1111-1111-111111111111',
      'revision': 3,
      'kind': 'note',
      'title': '用户备忘录',
      'body': '明天十点交报告',
      'bodyHash': 'hash-v1',
      'bodyState': 'extracted',
      'bodyCoverage': 'full',
      'favorite': false,
      'tags': <String>[],
    });
    final traceStore = _MemoryTrace();
    var saves = 0;
    Map? savedContent;
    messenger.setMockMethodCallHandler(channel, (call) async {
      switch (call.method) {
        case 'get':
          return envelope(call, {
            ...source.fields,
            'itemId': source.itemId,
            'revision': source.revision,
            'kind': source.kind,
            'title': source.title,
            'body': source.body,
            'bodyHash': 'hash-v1',
            'bodyState': source.bodyState,
            'bodyCoverage': source.bodyCoverage,
          });
        case 'create':
          saves++;
          savedContent = (call.arguments as Map)['content'] as Map;
          return envelope(call, {
            'itemId': '22222222-2222-2222-2222-222222222222',
            'revision': 1,
            'created': true,
          });
        default:
          fail('Unexpected native bridge operation ${call.method}');
      }
    });

    await tester.pumpWidget(MaterialApp(home: AiContentProcessPage(
      source: source,
      contentClient: ContentClient(channel: channel),
      controller: controller,
      runStore: traceStore,
    )));
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('ai-trace-template')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('生成行动项草稿').last);
    await tester.pumpAndSettle();
    expect(find.textContaining('不会直接创建待办'), findsOneWidget);

    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    expect(find.text('确认外发范围'), findsOneWidget);
    expect(api.calls, isEmpty);
    await tester.tap(find.text('取消').last);
    await tester.pumpAndSettle();
    expect(api.calls, isEmpty);

    await _showPageControl(tester, find.byKey(const Key('ai-trace-preview')));
    await tester.tap(find.byKey(const Key('ai-trace-preview')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-trace-confirm-send')));
    await tester.pumpAndSettle();
    expect(api.calls, hasLength(1));
    expect(api.calls.single.last.content, contains('Markdown 待办清单'));
    expect(traceStore.data.values.single.templateId, 'action_items');

    await _showPageControl(tester, find.byKey(const Key('ai-trace-save-artifact')));
    await tester.tap(find.byKey(const Key('ai-trace-save-artifact')));
    await tester.pumpAndSettle();
    expect(find.text('核对 AI 草稿后另存'), findsOneWidget);
    expect(find.text('- [ ] 待确认日程'), findsWidgets);
    expect(saves, 0);
    await tester.tap(find.text('取消').last);
    await tester.pumpAndSettle();
    expect(saves, 0);

    await _showPageControl(tester, find.byKey(const Key('ai-trace-save-artifact')));
    await tester.tap(find.byKey(const Key('ai-trace-save-artifact')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('ai-draft-confirm-save')));
    await tester.pumpAndSettle();
    expect(saves, 1);
    expect(savedContent!['kind'], 'note');
    expect(savedContent!['bodyState'], 'user_authored');
    expect((savedContent!['tags'] as List), contains('ai-draft'));
    expect(traceStore.data.values.single.artifactItemId, isNotNull);

    await tester.pumpWidget(const SizedBox.shrink());
    controller.dispose();
  });
}
