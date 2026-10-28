import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_library_page.dart';
import 'package:omniflow/src/excerpts/excerpt_anchor.dart';
import 'package:omniflow/src/excerpts/excerpts_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel(ContentClient.channelName);
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  const sourceId = '11111111-1111-4111-8111-111111111111';
  const noteId = '22222222-2222-4222-8222-222222222222';
  final hash = List.filled(64, 'a').join();
  final changedHash = List.filled(64, 'b').join();

  ContentEntry source(String body, {String? overrideHash}) => ContentEntry.fromWire({
    'itemId': sourceId, 'kind': 'note', 'revision': 1,
    'title': '原文', 'body': body, 'bodyHash': overrideHash ?? hash,
    'bodyState': 'user_authored', 'bodyCoverage': 'full',
    'tags': <String>[], 'favorite': false, 'readAt': null,
  });

  Map<String, Object?> note(ExcerptAnchor anchor, {bool linked = true}) => {
    'itemId': noteId, 'kind': 'note', 'revision': 1,
    'title': '摘录：原文', 'body': anchor.noteDraft('原文', '我的批注')['body'],
    'bodyHash': hash, 'bodyState': 'user_authored', 'bodyCoverage': 'full',
    'tags': [ExcerptAnchor.tag], 'favorite': false, 'readAt': null,
    'sources': [anchor.sourceLink],
    'relations': linked ? anchor.relations : <Object>[],
  };

  Map<String, Object?> envelope(MethodCall call, Map<String, Object?> data) => {
    'protocolVersion': 1,
    'requestId': (call.arguments as Map)['requestId'],
    'data': data,
  };

  test('UTF-16 selection including emoji survives source_link round-trip', () {
    final original = source('甲😀甲😀甲');
    final anchor = ExcerptAnchor.capture(
      original, const TextSelection(baseOffset: 1, extentOffset: 3),
    );
    expect(anchor.quote, '😀');
    expect(anchor.start, 1);
    expect(anchor.end, 3);
    final parsed = ExcerptAnchor.parse(anchor.sourceKey);
    expect(parsed.sourceKey, anchor.sourceKey);
    expect(parsed.matches(original), true);
    expect(parsed.detailAnchor['requireExactHash'], true);
    expect(parsed.relations.single['toItemId'], sourceId);
    expect(parsed.sourceLink['sourceRevision'], hash);
    expect(parsed.noteDraft('原文', '批注')['body'], contains('【批注】'));
  });

  test('repeated quotes are identified by exact offset, not text search', () {
    final original = source('相同相同');
    final first = ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 0, extentOffset: 2));
    final second = ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 2, extentOffset: 4));
    expect(first.quote, second.quote);
    expect(first.sourceKey, isNot(second.sourceKey));
    expect(first.matches(original), true);
    expect(second.matches(original), true);
    expect(second.matches(source('相同相同', overrideHash: changedHash)), false);
    expect(ExcerptAnchor.fromNote(ContentEntry.fromWire(note(second)))?.start, 2);
  });

  test('surrogate split and malformed citation are rejected', () {
    final original = source('a😀b');
    expect(() => ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 2, extentOffset: 3)),
        throwsFormatException);
    expect(() => ExcerptAnchor.parse('b10:excerpt:v1:not-valid-json'),
        throwsFormatException);
    final valid = ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 1, extentOffset: 3));
    expect(valid.linkedFrom(ContentEntry.fromWire(note(valid))), true);
    expect(valid.linkedFrom(ContentEntry.fromWire(note(valid, linked: false))), false);
  });

  testWidgets('independent excerpt list uses native tag filter and verified jump',
      (tester) async {
    final original = source('这里有关键原文，还可以继续阅读');
    final anchor = ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 3, extentOffset: 7));
    Map<String, Object?>? openedAnchor;
    String? openedId;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      switch (call.method) {
        case 'list':
          expect(args['kind'], 'note');
          expect(args['tag'], ExcerptAnchor.tag);
          return envelope(call, {
            'items': [{
              'itemId': noteId, 'title': '摘录：原文',
              'kind': 'note', 'snippet': '关键原文',
            }],
            'hasMore': false, 'nextCursor': null, 'snapshotStable': false,
          });
        case 'get':
          return envelope(call, args['itemId'] == noteId
              ? note(anchor)
              : {
                  'itemId': original.itemId, 'kind': original.kind,
                  'revision': original.revision, 'title': original.title,
                  'body': original.body, 'bodyHash': hash,
                  'bodyState': original.bodyState, 'bodyCoverage': original.bodyCoverage,
                  'tags': <String>[], 'favorite': false, 'readAt': null,
                });
        default:
          fail('Unexpected method ${call.method}');
      }
    });
    await tester.pumpWidget(MaterialApp(home: ContentExcerptsPage(
      client: ContentClient(channel: channel),
      onOpenSource: (context, id, citation) async {
        openedId = id;
        openedAnchor = citation;
      },
    )));
    await tester.pumpAndSettle();
    await tester.tap(find.text('摘录：原文').first);
    await tester.pumpAndSettle();
    expect(find.textContaining('引用有效'), findsOneWidget);
    await tester.tap(find.byKey(const Key('b10-open-source')));
    await tester.pumpAndSettle();
    expect(openedId, sourceId);
    expect(openedAnchor?['requireExactHash'], true);
    expect(openedAnchor?['start'], 3);
  });

  testWidgets('source body changed: original can open but no guessed highlight',
      (tester) async {
    final original = source('这里有关键原文，还可以继续阅读');
    final anchor = ExcerptAnchor.capture(
        original, const TextSelection(baseOffset: 3, extentOffset: 7));
    Map<String, Object?>? openedAnchor;
    var opened = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      if (call.method != 'get') fail('Unexpected ${call.method}');
      return envelope(call, args['itemId'] == noteId
          ? note(anchor)
          : {
              'itemId': sourceId, 'kind': 'note', 'revision': 2,
              'title': '修改后的原文', 'body': original.body,
              'bodyHash': changedHash, 'bodyState': 'user_authored',
              'bodyCoverage': 'full', 'tags': <String>[],
              'favorite': false, 'readAt': null,
            });
    });
    await tester.pumpWidget(MaterialApp(home: ExcerptDetailPage(
      itemId: noteId, client: ContentClient(channel: channel),
      onOpenSource: (context, id, citation) async {
        opened = true;
        openedAnchor = citation;
      },
    )));
    await tester.pumpAndSettle();
    expect(find.textContaining('引用已过期'), findsOneWidget);
    await tester.tap(find.byKey(const Key('b10-open-source')));
    await tester.pumpAndSettle();
    expect(opened, true);
    expect(openedAnchor, isNull);
  });

  testWidgets('legacy B05 hit may relocate but strict B10 anchor cannot',
      (tester) async {
    final original = source('改动后这里仍有唯一的关键原文。', overrideHash: changedHash);
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'get');
      return envelope(call, {
        'itemId': sourceId, 'revision': 2, 'kind': 'note',
        'title': original.title, 'body': original.body,
        'bodyHash': changedHash, 'bodyState': original.bodyState,
        'bodyCoverage': original.bodyCoverage, 'tags': <String>[],
        'favorite': false, 'readAt': null,
      });
    });
    await tester.pumpWidget(MaterialApp(home: ContentDetailPage(
      itemId: sourceId, client: ContentClient(channel: channel),
      anchor: {
        'bodyHash': hash, 'start': 0, 'end': 4,
        'quote': '关键原文', 'requireExactHash': true,
      },
    )));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.textContaining('保存的命中位置已失效'), 180,
      scrollable: find.descendant(
        of: find.byType(ListView), matching: find.byType(Scrollable)).first,
    );
    expect(find.textContaining('保存的命中位置已失效'), findsOneWidget);
  });

  testWidgets('read-only selection and annotation create one linked B05 note',
      (tester) async {
    final original = source('甲😀原文后续内容');
    final originalWire = {
      'itemId': original.itemId, 'kind': original.kind,
      'revision': original.revision, 'title': original.title,
      'body': original.body, 'bodyHash': hash,
      'bodyState': original.bodyState, 'bodyCoverage': original.bodyCoverage,
      'tags': <String>[], 'favorite': false, 'readAt': null,
    };
    ContentMutation? result;
    var writes = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = call.arguments as Map;
      switch (call.method) {
        case 'get':
          expect(args['itemId'], sourceId);
          return envelope(call, originalWire);
        case 'create':
          writes++;
          final draft = args['content'] as Map;
          expect(draft['kind'], 'note');
          expect(draft['body'], contains('😀'));
          expect(draft['body'], contains('读后批注'));
          expect(draft['tags'], contains(ExcerptAnchor.tag));
          final link = args['source'] as Map;
          expect(link['owner'], ExcerptAnchor.owner);
          final anchor = ExcerptAnchor.parse(link['sourceKey'] as String);
          expect(anchor.start, 1);
          expect(anchor.end, 3);
          expect((args['relations'] as List).single['toItemId'], sourceId);
          expect(args['idempotencyKey'], isNotEmpty);
          return envelope(call, {'itemId': noteId, 'revision': 1, 'created': true});
        default:
          fail('Unexpected method ${call.method}');
      }
    });
    await tester.pumpWidget(MaterialApp(home: Builder(builder: (context) =>
      Scaffold(body: TextButton(
        onPressed: () async {
          result = await Navigator.of(context).push<ContentMutation>(
            MaterialPageRoute(builder: (_) => ExcerptCapturePage(
              client: ContentClient(channel: channel),
              sourceItemId: sourceId,
            )),
          );
        },
        child: const Text('打开摘录'),
      )),
    )));
    await tester.tap(find.text('打开摘录'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('b10-annotation')), '读后批注');
    final field = tester.widget<TextField>(find.byKey(const Key('b10-source-text')));
    field.controller!.selection =
        const TextSelection(baseOffset: 1, extentOffset: 3);
    await tester.pump();
    await tester.ensureVisible(find.byKey(const Key('b10-save-excerpt')));
    await tester.tap(find.byKey(const Key('b10-save-excerpt')));
    await tester.pumpAndSettle();
    expect(result?.created, true);
    expect(writes, 1);
  });
}
