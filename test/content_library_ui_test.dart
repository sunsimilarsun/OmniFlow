import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_editor_page.dart';
import 'package:omniflow/src/content/content_library_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  Map<String, Object?> envelope(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': 1,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };

  testWidgets('note creates, lists, reopens and can be deleted through the bridge', (tester) async {
    Map<String, Object?>? saved;
    var calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      final args = call.arguments as Map;
      switch (call.method) {
        case 'list':
          return envelope(call, {
            'items': saved == null ? [] : [{
              'itemId': saved!['itemId'], 'title': saved!['title'],
              'kind': 'note', 'sourceLabel': '', 'bodyState': 'user_authored',
              'bodyCoverage': 'full', 'revision': saved!['revision'],
              'favorite': saved!['favorite'], 'readAt': saved!['readAt'],
              'updatedAt': 1,
            }],
            'hasMore': false, 'nextCursor': null, 'snapshotStable': false,
          });
        case 'create':
          final draft = Map<String, Object?>.from(args['content'] as Map);
          saved = {...draft, 'itemId': '11111111-1111-1111-1111-111111111111',
            'revision': 1, 'readAt': null, 'favorite': false,
            'sources': <Object>[], 'relations': <Object>[]};
          return envelope(call, {'itemId': saved!['itemId'],
            'revision': 1, 'created': true});
        case 'get':
          return envelope(call, {...saved!, 'tags': saved!['tags'] ?? []});
        case 'setFlags':
          saved!['readAt'] = args['read'] == true ? 1 : null;
          saved!['favorite'] = args['favorite'] ?? saved!['favorite'];
          saved!['revision'] = (saved!['revision'] as int) + 1;
          return envelope(call, {'itemId': saved!['itemId'],
            'revision': saved!['revision'], 'changed': true});
        case 'delete':
          final id = saved!['itemId'];
          saved = null;
          return envelope(call, {'itemId': id, 'revision': 3, 'deleted': true});
        default:
          fail('Unexpected bridge method ${call.method}');
      }
    });
    Future<void> mount() async {
      await tester.pumpWidget(MaterialApp(
        home: ContentLibraryPage(client: ContentClient(channel: channel)),
      ));
      await tester.pumpAndSettle();
    }
    await mount();
    expect(find.text('没有符合条件的内容'), findsOneWidget);
    await tester.tap(find.text('新建').last);
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).at(0), '复习笔记');
    await tester.enterText(find.byType(TextField).at(1), '这是一条需保存的正文');
    await tester.tap(find.text('保存到内容库'));
    await tester.pumpAndSettle();
    expect(saved!['title'], '复习笔记');
    expect(find.text('复习笔记'), findsOneWidget);
    expect((saved!['body'] as String), '这是一条需保存的正文');

    await tester.pumpWidget(const SizedBox());
    await mount();
    await tester.tap(find.text('复习笔记'));
    await tester.pumpAndSettle();
    expect(find.textContaining('这是一条需保存的正文'), findsOneWidget);
    await tester.tap(find.text('收藏'));
    await tester.pumpAndSettle();
    expect(saved!['favorite'], true);
    expect(saved!['readAt'], isNull);
    await tester.tap(find.byTooltip('删除'));
    await tester.pumpAndSettle();
    expect(saved, isNotNull);
    await tester.tap(find.text('删除').last);
    await tester.pumpAndSettle();
    expect(saved, isNull);
    expect(calls, containsAllInOrder(['create', 'list', 'get', 'setFlags', 'delete']));
  });

  testWidgets('inbox tab and organize flag are independent of favorite and read', (tester) async {
    var pending = true;
    var revision = 1;
    final commands = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      commands.add(call.method);
      final args = call.arguments as Map;
      switch (call.method) {
        case 'list':
          return envelope(call, {
            'items': args['inboxOnly'] == true && !pending ? <Object>[] : [{
              'itemId': '77777777-7777-7777-7777-777777777777',
              'title': '待整理网页', 'kind': 'web',
              'bodyState': 'unavailable', 'bodyCoverage': 'none',
              'sourceLabel': '外部分享', 'favorite': true, 'readAt': 111,
              'revision': revision, 'updatedAt': 12, 'inboxPending': pending,
            }],
            'hasMore': false, 'nextCursor': null, 'snapshotStable': false,
          });
        case 'get':
          return envelope(call, {
            'itemId': '77777777-7777-7777-7777-777777777777',
            'title': '待整理网页', 'kind': 'web', 'body': '',
            'bodyState': 'unavailable', 'bodyCoverage': 'none',
            'originUrl': 'https://example.org/article',
            'sourceLabel': '外部分享', 'favorite': true, 'readAt': 111,
            'revision': revision, 'inboxPending': pending, 'tags': <String>[],
          });
        case 'setFlags':
          expect(args['inboxPending'], false);
          expect(args.containsKey('read'), false);
          expect(args.containsKey('favorite'), false);
          pending = false;
          revision++;
          return envelope(call, {
            'itemId': '77777777-7777-7777-7777-777777777777',
            'revision': revision, 'changed': true,
          });
        default:
          fail('Unexpected bridge call ${call.method}');
      }
    });
    await tester.pumpWidget(MaterialApp(
      home: ContentLibraryPage(client: ContentClient(channel: channel))));
    await tester.pumpAndSettle();
    await tester.tap(find.text('待整理').first);
    await tester.pumpAndSettle();
    expect(find.text('待整理网页'), findsOneWidget);
    expect(find.textContaining('正文提取失败'), findsOneWidget);
    await tester.tap(find.text('待整理网页'));
    await tester.pumpAndSettle();
    expect(find.text('正文提取失败，没有保存离线正文。'), findsOneWidget);
    await tester.tap(find.byKey(const Key('content-inbox-flag')));
    await tester.pumpAndSettle();
    expect(pending, false);
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.text('没有符合条件的内容'), findsOneWidget);
    expect(commands, containsAllInOrder(['list', 'get', 'setFlags', 'get', 'list']));
  });

  testWidgets('index backfill is not shown as zero search results', (tester) async {
    var calls = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'list') {
        return envelope(call, {
          'items': [], 'hasMore': false, 'nextCursor': null,
          'snapshotStable': false,
        });
      }
      expect(call.method, 'search');
      calls++;
      return envelope(call, {
        'items': [],
        'hasMore': true,
        'nextCursor': 'i:$calls',
        'snapshotStable': false,
        'partial': true,
        'indexStatus': 'building',
      });
    });
    await tester.pumpWidget(MaterialApp(
      home: ContentLibraryPage(client: ContentClient(channel: channel))));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '正文特征词');
    await tester.tap(find.byTooltip('搜索'));
    await tester.pumpAndSettle();
    expect(calls, greaterThanOrEqualTo(1));
    expect(find.text('没有符合条件的内容'), findsNothing);
    expect(find.text('继续建立索引'), findsOneWidget);
  });

  testWidgets('changed body relocates only a unique quoted hit', (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'get');
      return envelope(call, {
        'itemId': '33333333-3333-3333-3333-333333333333',
        'revision': 2, 'kind': 'note', 'title': '标题',
        'body': '新段落：关键原文词；这里仍然匹配。',
        'bodyHash': 'new-hash', 'bodyState': 'user_authored',
        'bodyCoverage': 'full', 'tags': <String>[],
        'favorite': false, 'readAt': null,
      });
    });
    await tester.pumpWidget(MaterialApp(
      home: ContentDetailPage(itemId: '33333333-3333-3333-3333-333333333333',
        client: ContentClient(channel: channel),
        anchor: {
          'bodyHash': 'old-hash', 'start': 0, 'end': 5,
          'quote': '关键原文词',
        },
      )));
    await tester.pumpAndSettle();
    expect(find.text('命中位置（按引用重新定位）'), findsOneWidget);
    expect(find.textContaining('无法可靠'), findsNothing);
  });

  testWidgets('ambiguous stale quote is not highlighted', (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async => envelope(call, {
      'itemId': '44444444-4444-4444-4444-444444444444',
      'revision': 2, 'kind': 'note', 'title': '标题',
      'body': '匹配片段 前文 匹配片段',
      'bodyHash': 'new-hash', 'bodyState': 'user_authored',
      'bodyCoverage': 'full', 'tags': <String>[],
      'favorite': false, 'readAt': null,
    }));
    await tester.pumpWidget(MaterialApp(
      home: ContentDetailPage(itemId: '44444444-4444-4444-4444-444444444444',
        client: ContentClient(channel: channel),
        anchor: {'bodyHash': 'old-hash', 'quote': '匹配片段',
                 'start': 0, 'end': 4},
      )));
    await tester.pumpAndSettle();
    expect(find.textContaining('无法可靠地在当前正文中重新定位'), findsOneWidget);
  });

  testWidgets('body-only hit opens real bridge detail, not a fake list body', (tester) async {
    final queries = <Object?>[];
    const id = '33333333-3333-3333-3333-333333333333';
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      if (call.method == 'list' || call.method == 'search') {
        queries.add(args['query']);
        return envelope(call, {
          'items': args['query'] == '非对称韦达' ? [{
            'itemId': id, 'title': '无关键字标题', 'kind': 'note',
            'sourceLabel': '系统分享', 'bodyState': 'user_authored',
            'bodyCoverage': 'full', 'revision': 1, 'updatedAt': 1,
            'favorite': false, 'readAt': null,
          }] : [],
          'hasMore': false, 'nextCursor': null, 'snapshotStable': false,
          'partial': false, 'indexStatus': 'ready',
        });
      }
      if (call.method == 'get') {
        expect(args['itemId'], id);
        return envelope(call, {
          'itemId': id, 'revision': 1, 'kind': 'note',
          'title': '无关键字标题', 'body': '学习非对称韦达的笔记',
          'bodyState': 'user_authored', 'bodyCoverage': 'full',
          'favorite': false, 'readAt': null, 'tags': <String>[],
        });
      }
      fail('unexpected content method: ' + call.method);
    });
    final client = ContentClient(channel: channel);
    await tester.pumpWidget(MaterialApp(home: ContentLibraryPage(client: client)));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '非对称韦达');
    await tester.tap(find.byTooltip('搜索'));
    await tester.pumpAndSettle();
    expect(queries, contains('非对称韦达'));
    expect(find.text('无关键字标题'), findsOneWidget);
    await tester.tap(find.text('无关键字标题'));
    await tester.pumpAndSettle();
    expect(find.textContaining('学习非对称韦达的笔记'), findsOneWidget);
    client.dispose();
  });

  testWidgets('revision conflicts preserve the edited title and body', (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'update') {
        throw PlatformException(code: 'REVISION_CONFLICT');
      }
      fail('Unexpected ${call.method}');
    });
    final entry = ContentEntry.fromWire({
      'itemId': '22222222-2222-2222-2222-222222222222', 'revision': 3,
      'kind': 'note', 'title': '旧标题', 'body': '旧正文',
      'bodyState': 'user_authored', 'bodyCoverage': 'full',
      'favorite': false, 'tags': ['旧标签'],
    });
    await tester.pumpWidget(MaterialApp(home:
      ContentEditorPage(client: ContentClient(channel: channel), entry: entry)));
    await tester.enterText(find.byType(TextField).at(0), '未保存的新标题');
    await tester.enterText(find.byType(TextField).at(1), '未保存的新正文');
    await tester.tap(find.text('保存到内容库'));
    await tester.pumpAndSettle();
    expect(find.textContaining('记录已被其他操作修改'), findsOneWidget);
    expect(find.text('未保存的新标题'), findsOneWidget);
    expect(find.text('未保存的新正文'), findsOneWidget);
  });
}
