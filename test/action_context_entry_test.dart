import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/actions/action_context.dart';
import 'package:omniflow/src/actions/action_context_adapter.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_library_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('explicit content snapshot binds identity/revision/generation', () {
    final context = ActionContextAdapter.fromContentDetail(
      itemId: 'content-1', revision: 4, navigationGeneration: 12,
      body: '会议通知\n日期：2030-10-28\n时间：15:30',
      bodyState: 'extracted', bodyCoverage: 'excerpt',
      originUrl: 'https://example.org/article',
    );
    expect(context.contentRef, 'content-1');
    expect(context.sourceId, 'content-1');
    expect(context.sourceRevision, 4);
    expect(context.navigationGeneration, 12);
    expect(context.sourceScope, 'content_library');
    expect(context.readOnly, isTrue);
    expect(context.primaryText, contains('会议通知'));
    expect(ActionContextAdapter.isCurrent(
      context, sourceId: 'content-1', sourceRevision: 4,
      navigationGeneration: 12,
    ), isTrue);
    expect(ActionContextAdapter.isCurrent(
      context, sourceId: 'content-1', sourceRevision: 5,
      navigationGeneration: 12,
    ), isFalse);
    expect(ActionContextAdapter.isCurrent(
      context, sourceId: 'content-1', sourceRevision: 4,
      navigationGeneration: 13,
    ), isFalse);
    expect(ActionContextAdapter.isCurrent(
      context, sourceId: 'other', sourceRevision: 4,
      navigationGeneration: 12,
    ), isFalse);

    final suggestions = const DeterministicContextActions().suggestions(
      context, clock: () => DateTime(2026, 10, 27),
    );
    expect(suggestions.map((item) => item.id), contains('calendar'));
    expect(suggestions.map((item) => item.id), contains('copy'));
    // Already stored B05 content must not be re-saved through another action.
    expect(suggestions.map((item) => item.id), isNot(contains('save')));
    // Referenced content is data, not an implicit AI command.
    expect(suggestions.map((item) => item.id), isNot(contains('ai')));
  });

  test('link-only is a URL, not invented article text', () {
    final context = ActionContextAdapter.fromContentDetail(
      itemId: 'content-2', revision: 1, navigationGeneration: 0,
      body: 'bogus cached body',
      bodyState: 'link_only', bodyCoverage: 'none',
      originUrl: 'https://example.com/news',
    );
    expect(context.selectedText, isNull);
    expect(context.primaryText, 'https://example.com/news');
    expect(const DeterministicContextActions().suggestions(context)
        .singleWhere((item) => item.id == 'open_url').enabled, isFalse);
  });

  test('too-long/unavailable content is rejected, never truncated', () {
    expect(() => ActionContextAdapter.fromContentDetail(
      itemId: 'c', revision: 1, navigationGeneration: 1,
      body: List<String>.filled(60001, 'x').join(), bodyState: 'user_authored',
      bodyCoverage: 'full',
    ), throwsFormatException);
    expect(() => ActionContextAdapter.fromContentDetail(
      itemId: 'c', revision: 1, navigationGeneration: 1,
      body: 'unknown', bodyState: 'unavailable', bodyCoverage: 'full',
    ), throwsFormatException);
    expect(() => ActionContextAdapter.fromContentDetail(
      itemId: 'c', revision: 0, navigationGeneration: 1,
      body: 'text', bodyState: 'user_authored', bodyCoverage: 'full',
    ), throwsFormatException);
  });

  test('browser adapter rejects stale navigation, invalid URL and oversized selection', () {
    final captured = ActionContextAdapter.fromBrowserSelection(
      pageId: 'tab:123', navigationGeneration: 9, selectedText: '标题',
      url: 'https://example.org',
    );
    expect(ActionContextAdapter.isCurrent(
      captured, sourceId: 'tab:123', navigationGeneration: 9,
    ), isTrue);
    expect(ActionContextAdapter.isCurrent(
      captured, sourceId: 'tab:123', navigationGeneration: 10,
    ), isFalse);
    expect(() => ActionContextAdapter.fromBrowserSelection(
      pageId: 'tab:123', navigationGeneration: 9, url: 'javascript:alert(1)',
    ), throwsFormatException);
    expect(() => ActionContextAdapter.fromBrowserSelection(
      pageId: 'tab:123', navigationGeneration: 9,
      selectedText: List<String>.filled(60001, 'x').join(),
    ), throwsFormatException);
  });

  test('native envelope accepts old PROCESS_TEXT and validates optional generations', () {
    final older = ActionContext.fromNative({
      'schemaVersion': 1,
      'selectedText': '正文',
      'sourceScope': 'external_process_text',
    });
    expect(older.navigationGeneration, isNull);
    final newer = ActionContext.fromNative({
      'schemaVersion': 1,
      'selectedText': '正文',
      'sourceScope': 'browser_selection',
      'sourceId': 'tab:123',
      'navigationGeneration': 3,
    });
    expect(newer.sourceId, 'tab:123');
    expect(() => ActionContext.fromNative({
      'schemaVersion': 1, 'selectedText': '正文',
      'sourceScope': 'browser_selection', 'sourceId': 'tab:123',
      'navigationGeneration': -1,
    }), throwsFormatException);
    expect(() => ActionContext.fromNative({
      'schemaVersion': 1, 'selectedText': '正文',
      'sourceScope': 'browser_selection', 'sourceId': 'tab:123',
    }), throwsFormatException);
  });

  const contentChannel = MethodChannel(ContentClient.channelName);
  const actionChannel = MethodChannel('dev.omniflow/actions.v1');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    SharedPreferences.setMockInitialValues(<String, Object>{});
    // ContentDetailPage creates the async-backed AI privacy guard on init.
    // The legacy mock alone leaves that platform interface uninitialized.
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
  tearDown(() {
    messenger.setMockMethodCallHandler(contentChannel, null);
    messenger.setMockMethodCallHandler(actionChannel, null);
  });

  Map<String, Object?> reply(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': 1,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };
  Map<String, Object?> record({int revision = 1}) => {
    'itemId': '11111111-1111-1111-1111-111111111111',
    'revision': revision,
    'kind': 'note', 'title': '会议通知',
    'body': '会议通知\n主题：讨论\n日期：2030-10-28\n时间：15:30',
    'bodyState': 'user_authored', 'bodyCoverage': 'full',
    'favorite': false, 'readAt': null, 'tags': <String>[],
  };

  testWidgets('content detail explicit button reaches existing Action Hub without native seed', (tester) async {
    var getCount = 0, seedCount = 0, dispatchCount = 0;
    messenger.setMockMethodCallHandler(contentChannel, (call) async {
      expect(call.method, 'get');
      getCount++;
      return reply(call, record());
    });
    messenger.setMockMethodCallHandler(actionChannel, (call) async {
      if (call.method == 'takeContext' || call.method == 'takeCommand') {
        seedCount++;
        return null;
      }
      if (call.method == 'dispatch') dispatchCount++;
      return <Map<String, String>>[];
    });

    await tester.pumpWidget(MaterialApp(home: ContentDetailPage(
      itemId: '11111111-1111-1111-1111-111111111111',
      client: ContentClient(channel: contentChannel),
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('content-context-action')));
    await tester.pumpAndSettle();
    expect(getCount, 2); // Initial read + fresh revision/body check.
    expect(find.text('已保存内容快捷动作'), findsOneWidget);
    expect(find.textContaining('内容 ID：11111111'), findsOneWidget);
    expect(find.text('建立日历草稿'), findsOneWidget);
    expect(find.text('复制'), findsOneWidget);
    expect(find.text('AI 生成草稿'), findsOneWidget); // Generic manual button only.
    expect(seedCount, 0);
    expect(dispatchCount, 0);
    expect(find.byKey(const Key('action-confirm')), findsNothing);
  });

  testWidgets('changed revision refuses stale content detail action', (tester) async {
    var getCount = 0;
    messenger.setMockMethodCallHandler(contentChannel, (call) async {
      getCount++;
      return reply(call, record(revision: getCount));
    });
    await tester.pumpWidget(MaterialApp(home: ContentDetailPage(
      itemId: '11111111-1111-1111-1111-111111111111',
      client: ContentClient(channel: contentChannel),
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('content-context-action')));
    await tester.pumpAndSettle();
    expect(getCount, 2);
    expect(find.textContaining('内容在打开动作前已发生变化'), findsOneWidget);
    expect(find.text('已保存内容快捷动作'), findsNothing);
  });
}
