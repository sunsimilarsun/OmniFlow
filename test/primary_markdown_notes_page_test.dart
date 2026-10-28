import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/primary_markdown_notes_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('new file-first note is saved through SAF without Room calls',
      (tester) async {
    var created = false;
    String? savedId;
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      return switch (call.method) {
        'listPrimaryNotes' => {
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': created
            ? [<String, Object?>{
                'itemId': savedId!, 'title': '文件优先测试',
                'revision': 1, 'commitSha256': List<String>.filled(64, 'a').join(),
                'archived': false, 'authority': 'file',
              }]
            : <Map<String, Object?>>[],
          'total': created ? 1 : 0, 'hasMore': false, 'nextCursor': null,
        },
        'createPrimaryNote' => (() {
          final args = Map<String, Object?>.from(call.arguments as Map);
          savedId = args['itemId'] as String;
          created = true;
          return {
            'state': 'file_primary', 'authority': 'file',
            'itemId': savedId, 'revision': 1,
            'commitSha256': List<String>.filled(64, 'a').join(),
          };
        })(),
        _ => throw PlatformException(code: 'NO_SUCH_METHOD'),
      };
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    expect(find.text('尚无文件优先笔记'), findsOneWidget);
    await tester.tap(find.text('新建文件笔记'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).at(0), '文件优先测试');
    await tester.enterText(find.byType(TextField).at(1), '# Markdown');
    await tester.tap(find.text('保存到 Markdown'));
    await tester.pumpAndSettle();
    expect(savedId, matches(RegExp(
      r'^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$')));
    expect(find.text('文件优先测试'), findsOneWidget);
    expect(calls, ['listPrimaryNotes', 'createPrimaryNote', 'listPrimaryNotes']);
  });

  testWidgets('file-source error keeps the submitted draft rather than silently losing it',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'listPrimaryNotes') {
        return {
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[],
          'total': 0, 'hasMore': false, 'nextCursor': null,
        };
      }
      throw PlatformException(code: 'PRIMARY_CHAIN_CONFLICT');
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.tap(find.text('新建文件笔记'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).at(0), '冲突草稿');
    await tester.enterText(find.byType(TextField).at(1), '需要保留的正文');
    await tester.tap(find.text('保存到 Markdown'));
    await tester.pumpAndSettle();
    expect(find.textContaining('版本链已损坏或出现分叉'), findsOneWidget);
    expect(find.text('冲突草稿'), findsOneWidget);
    expect(find.text('保存到 Markdown'), findsOneWidget);
  });

  testWidgets('cancelling the editor keeps controllers alive through dismissal',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async => {
      'state': 'file_primary_catalog', 'authority': 'file',
      'items': <Map<String, Object?>>[],
      'total': 0, 'hasMore': false, 'nextCursor': null,
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.tap(find.text('新建文件笔记'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).at(0), '未保存草稿');
    await tester.tap(find.text('取消'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 50));
    expect(tester.takeException(), isNull);
    await tester.pumpAndSettle();
    expect(find.byType(TextField), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
