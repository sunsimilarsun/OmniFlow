import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/ai/ai_context.dart';
import 'package:omniflow/src/ai/ai_history_store.dart';
import 'package:omniflow/src/ai/ai_models.dart';
import 'package:omniflow/src/ai/ai_source_purge_guard.dart';
import 'package:omniflow/src/ai/ai_trace_run.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_library_page.dart';

const source = '11111111-1111-1111-1111-111111111111';
const artifact = '33333333-3333-3333-3333-333333333333';

Map<String, Object?> envelope(MethodCall call, Map<String, Object?> data) => {
  'protocolVersion': 1,
  'requestId': (call.arguments as Map)['requestId'],
  'data': data,
};

AiTraceRun sample() => AiTraceRun(
  runId: 'privacy-page-run-123456',
  sourceItemId: source,
  sourceRevision: 1,
  sourceBodyHash: 'hash-v1',
  sourceTitle: 'Original',
  sourceKind: 'note',
  snapshotText: 'private body',
  rangeStart: 0,
  rangeEnd: 12,
  providerOrigin: 'https://example.com',
  model: 'test-model',
  templateId: 'summary',
  templateVersion: 'b07-p1-v1',
  createdAt: DateTime.utc(2026, 10, 27),
  status: AiTraceRunStatus.complete,
  output: 'Model output',
  artifactItemId: artifact,
);

Future<void> seed() async {
  final store = PreferencesAiTraceRunStore();
  await store.save(sample());
  await PreferencesAiHistoryStore().save(AiChatData(
    activeConversationId: 'source-linked',
    conversations: [
      AiConversation(
        id: 'source-linked',
        title: 'AI source chat',
        updatedAt: DateTime.utc(2026, 10, 27),
        messages: [
          AiChatMessage(
            id: 'message-1',
            role: AiRole.user,
            content: 'Summarize',
            contexts: [
              const AiChatContext(
                kind: 'content_snapshot',
                referenceId: 'content:$source:hash-v1:0-12',
                title: 'Original',
                excerpt: 'private body',
              ),
            ],
          ),
        ],
      ),
    ],
  ));
}

Future<void> openDetail(WidgetTester tester, ContentClient client) async {
  await tester.pumpWidget(MaterialApp(
    home: Builder(builder: (context) => Scaffold(
      body: TextButton(
        onPressed: () => Navigator.push<void>(context, MaterialPageRoute(
            builder: (_) => ContentDetailPage(itemId: source, client: client))),
        child: const Text('Open detail'),
      ),
    )),
  ));
  await tester.tap(find.text('Open detail'));
  await tester.pumpAndSettle();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('cancel keeps all data; confirmed B05 deletion purges B07 copies',
      (tester) async {
    await seed();
    var deletedCount = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') {
        return envelope(call, {
          'itemId': source,
          'revision': 1,
          'title': 'Original',
          'kind': 'note',
          'body': 'private body',
          'bodyHash': 'hash-v1',
          'bodyState': 'user_authored',
          'bodyCoverage': 'full',
          'tags': <String>[],
          'favorite': false,
        });
      }
      if (call.method == 'delete') {
        deletedCount++;
        expect((call.arguments as Map)['itemId'], source);
        return envelope(call, {
          'itemId': source, 'revision': 2, 'deleted': true,
        });
      }
      fail('Unexpected ${call.method}');
    });

    await openDetail(tester, ContentClient(channel: channel));
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    expect(find.textContaining('1 条 AI 输入快照'), findsOneWidget);
    expect(find.textContaining('1 个关联 AI 对话'), findsOneWidget);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(deletedCount, 0);
    expect(await PreferencesAiTraceRunStore().read(sample().runId), isNotNull);
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除').last);
    await tester.pumpAndSettle();
    expect(deletedCount, 1);
    expect(await PreferencesAiTraceRunStore().read(sample().runId), isNull);
    expect((await PreferencesAiHistoryStore().load()).conversations, isEmpty);
    // B07 must not silently issue a native delete for the saved B05 artifact.
  });

  testWidgets('failed post-commit purge retains the original B05 receipt for retry',
      (tester) async {
    await seed();
    final prefs = SharedPreferencesAsync();
    var deletes = 0;
    String? originalKey;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') {
        return envelope(call, {
          'itemId': source, 'revision': 1, 'title': 'Original',
          'kind': 'note', 'body': 'private body', 'bodyHash': 'hash-v1',
          'bodyState': 'user_authored', 'bodyCoverage': 'full',
          'tags': <String>[], 'favorite': false,
        });
      }
      if (call.method == 'delete') {
        deletes++;
        originalKey = (call.arguments as Map)['idempotencyKey'] as String;
        // Inject an unreadable record after confirmation, but before purge.
        await prefs.setString(
          '${PreferencesAiTraceRunStore.runKeyPrefix}corrupt', '{invalid');
        return envelope(call, {
          'itemId': source, 'revision': 2, 'deleted': true,
        });
      }
      if (call.method == 'receipt') {
        expect((call.arguments as Map)['idempotencyKey'], originalKey);
        return envelope(call, {
          'found': true, 'method': 'delete',
          'result': {'itemId': source, 'revision': 2, 'deleted': true},
        });
      }
      fail('Unexpected ${call.method}');
    });

    await openDetail(tester, ContentClient(channel: channel));
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除').last);
    await tester.pumpAndSettle();
    expect(deletes, 1);
    expect(find.textContaining('关联 AI 快照清理未完成'), findsOneWidget);
    expect(await PreferencesAiTraceRunStore().read(sample().runId), isNotNull);

    await prefs.remove(
        '${PreferencesAiTraceRunStore.runKeyPrefix}corrupt');
    await tester.tap(find.text('查询上次回执并重试'));
    await tester.pumpAndSettle();
    expect(deletes, 1);
    expect(await PreferencesAiTraceRunStore().read(sample().runId), isNull);
    expect((await PreferencesAiHistoryStore().load()).conversations, isEmpty);
  });

  testWidgets('uncertain delete receipt retry still purges linked AI copies',
      (tester) async {
    await seed();
    final prefs = SharedPreferencesAsync();
    var deletes = 0;
    var receiptQueries = 0;
    String? originalKey;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'get') {
        return envelope(call, {
          'itemId': source, 'revision': 1, 'title': 'Original',
          'kind': 'note', 'body': 'private body', 'bodyHash': 'hash-v1',
          'bodyState': 'user_authored', 'bodyCoverage': 'full',
          'tags': <String>[], 'favorite': false,
        });
      }
      if (call.method == 'delete') {
        deletes++;
        originalKey = (call.arguments as Map)['idempotencyKey'] as String;
        // Native deletion committed, but its response was lost on detach.
        throw PlatformException(code: 'BRIDGE_DETACHED');
      }
      if (call.method == 'receipt') {
        receiptQueries++;
        expect((call.arguments as Map)['idempotencyKey'], originalKey);
        if (receiptQueries == 1) {
          // Initial automatic receipt lookup also fails; the UI must retain
          // the original write AND its post-delete privacy callback for retry.
          throw PlatformException(code: 'BRIDGE_DETACHED');
        }
        return envelope(call, {
          'found': true, 'method': 'delete',
          'result': {'itemId': source, 'revision': 2, 'deleted': true},
        });
      }
      fail('Unexpected ${call.method}');
    });

    await openDetail(tester, ContentClient(channel: channel));
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('删除').last);
    await tester.pumpAndSettle();
    expect(deletes, 1);
    expect(receiptQueries, 1);
    expect(await PreferencesAiTraceRunStore().read(sample().runId), isNotNull);
    expect(await AiSourcePurgeGuard(prefs).isPurged(source), false);

    await tester.tap(find.text('查询上次回执并重试'));
    await tester.pumpAndSettle();

    expect(deletes, 1);
    expect(receiptQueries, 2);
    expect(await AiSourcePurgeGuard(prefs).isPurged(source), true);
    expect(await prefs.getString(
        '${PreferencesAiTraceRunStore.runKeyPrefix}${sample().runId}'), isNull);
    expect((await PreferencesAiHistoryStore().load()).conversations, isEmpty);
  });
}
