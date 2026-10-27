import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/content_editor_page.dart';
import 'package:omniflow/src/content/notes_page.dart';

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

  testWidgets('notes page routes active full-text and archived title-only queries',
      (tester) async {
    final seen = <Map<String, Object?>>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = Map<String, Object?>.from(call.arguments as Map);
      seen.add({...args, 'method': call.method});
      if (call.method == 'search') {
        return envelope(call, {'items': [
          {'itemId': '11111111-1111-1111-1111-111111111111',
            'title': '中文复习', 'kind': 'note', 'revision': 1, 'updatedAt': 50,
            'snippet': '含正文检索的结果'}
        ], 'hasMore': false, 'nextCursor': null,
          'snapshotStable': false, 'partial': false, 'indexStatus': 'ready'});
      }
      if (call.method == 'list') {
        return envelope(call, {'items': <Object>[],
          'hasMore': false, 'nextCursor': null, 'snapshotStable': false});
      }
      fail('Unexpected method ${call.method}');
    });
    await tester.pumpWidget(MaterialApp(
      home: NotesPage(client: ContentClient(channel: channel))));
    await tester.pumpAndSettle();
    expect(seen.first['kind'], 'note');
    await tester.enterText(find.byType(TextField).first, '复习');
    await tester.tap(find.byTooltip('执行搜索'));
    await tester.pumpAndSettle();
    expect(seen.last['method'], 'search');
    expect(seen.last['kind'], 'note');
    expect(seen.last['query'], '复习');
    expect(find.text('中文复习'), findsOneWidget);

    await tester.tap(find.text('已归档'));
    await tester.pumpAndSettle();
    expect(seen.last['method'], 'list');
    expect(seen.last['archivedOnly'], true);
    expect(seen.last['titleQuery'], '复习');
    expect(find.textContaining('仅按标题查找'), findsOneWidget);
  });

  testWidgets('format conversion is explicit and toolbar persists Markdown source',
      (tester) async {
    await tester.binding.setSurfaceSize(const Size(1000, 1400));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    Map<String, Object?>? saved;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'create') {
        saved = Map<String, Object?>.from(
            ((call.arguments as Map)['content'] as Map));
        return envelope(call, {
          'itemId': '11111111-1111-1111-1111-111111111111',
          'revision': 1, 'created': true,
        });
      }
      fail('Unexpected method ${call.method}');
    });
    await tester.pumpWidget(MaterialApp(home: ContentEditorPage(
      client: ContentClient(channel: channel), captureKind: 'note',
    )));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).at(0), '数学备忘录');
    await tester.enterText(find.byType(TextField).at(1), '内容');
    await tester.tap(find.text('Markdown'));
    await tester.pumpAndSettle();
    expect(find.text('更改备忘录格式？'), findsOneWidget);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(find.text('加粗'), findsNothing);

    await tester.tap(find.text('Markdown'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认更改'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(ActionChip, '加粗'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('保存到内容库'));
    await tester.tap(find.text('保存到内容库'));
    await tester.pumpAndSettle();
    expect(saved?['bodyFormat'], 'markdown');
    expect(saved?['body'], contains('**文本**'));
    expect(saved?['title'], '数学备忘录');
  });
}
