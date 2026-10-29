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
    await tester.enterText(find.descendant(
        of: find.byType(AlertDialog), matching: find.byType(TextField)).at(0), '文件优先测试');
    await tester.enterText(find.descendant(
        of: find.byType(AlertDialog), matching: find.byType(TextField)).at(1), '# Markdown');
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
    await tester.enterText(find.descendant(
        of: find.byType(AlertDialog), matching: find.byType(TextField)).at(0), '冲突草稿');
    await tester.enterText(find.descendant(
        of: find.byType(AlertDialog), matching: find.byType(TextField)).at(1), '需要保留的正文');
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
    await tester.enterText(find.descendant(
        of: find.byType(AlertDialog), matching: find.byType(TextField)).at(0), '未保存草稿');
    await tester.tap(find.text('取消'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 50));
    expect(tester.takeException(), isNull);
    await tester.pumpAndSettle();
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.byType(TextField), findsOneWidget); // Page search remains.
    expect(tester.takeException(), isNull);
  });

  testWidgets('file search continues after an empty matching page and never reads Room',
      (tester) async {
    final calls = <String>[];
    final pages = <String?>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      final args = Map<String, Object?>.from(call.arguments as Map);
      if (call.method == 'listPrimaryNotes') {
        return <String, Object?>{
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        };
      }
      if (call.method == 'searchPrimaryNotes') {
        expect(args['query'], '函数');
        expect(args['limit'], 10);
        pages.add(args['cursor'] as String?);
        final first = pages.length == 1;
        return <String, Object?>{
          'state': 'file_primary_search_page', 'authority': 'file',
          'matchMode': 'literal_unicode',
          'items': first ? <Map<String, Object?>>[] :
              <Map<String, Object?>>[
                {'itemId': '550e8400-e29b-41d4-a716-446655440012',
                  'title': '函数知识笔记', 'revision': 1,
                  'commitSha256': 'a' * 64, 'authority': 'file',
                  'snippet': '函数单调性与导数', 'archived': false,
                }
              ],
          'hasMore': first, 'nextCursor': first ? 'search-cursor' : null,
          'totalCandidates': 11, 'scannedThisPage': first ? 10 : 1,
          'complete': !first, 'sourceFreshnessChecked': true,
        };
      }
      fail('Unexpected Documents method: ${call.method}');
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '函数');
    await tester.tap(find.byTooltip('搜索新文件笔记'));
    await tester.pumpAndSettle();
    expect(find.textContaining('已检查 10 / 11'), findsOneWidget);
    expect(find.textContaining('当前批次没有匹配项'), findsOneWidget);
    expect(find.textContaining('结果尚未完整'), findsOneWidget);
    await tester.tap(find.text('继续搜索下一批文件（最多10条）'));
    await tester.pumpAndSettle();
    expect(find.text('函数知识笔记'), findsOneWidget);
    expect(find.textContaining('已检查 11 / 11'), findsOneWidget);
    expect(pages, [null, 'search-cursor']);
    expect(calls, ['listPrimaryNotes', 'searchPrimaryNotes', 'searchPrimaryNotes']);
  });

  testWidgets('fresh Notes asks for explicit SAF grant without showing old Room',
      (tester) async {
    var granted = false;
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'listPrimaryNotes') {
        if (!granted) throw PlatformException(code: 'UNCONFIGURED');
        return <String, Object?>{
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        };
      }
      if (call.method == 'chooseTree') {
        return <String, Object?>{'state': 'picker_opened'};
      }
      fail('Unexpected method ${call.method}');
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    expect(find.text('需要文件工作区授权'), findsOneWidget);
    expect(find.text('选择文件夹'), findsOneWidget);
    expect(tester.widget<FloatingActionButton>(
      find.byType(FloatingActionButton)).onPressed, isNull);
    await tester.tap(find.text('选择文件夹'));
    await tester.pumpAndSettle();
    expect(calls, ['listPrimaryNotes', 'chooseTree']);
    granted = true;
    await tester.tap(find.byTooltip('重新扫描文件'));
    await tester.pumpAndSettle();
    expect(find.text('需要文件工作区授权'), findsNothing);
    expect(find.text('尚无文件优先笔记'), findsOneWidget);
    expect(calls.last, 'listPrimaryNotes');
  });

  testWidgets('failed file search never falls back to Room notes',
      (tester) async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'listPrimaryNotes') {
        return <String, Object?>{
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        };
      }
      throw PlatformException(code: 'PRIMARY_FILE_CONFLICT');
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, '历史旧库');
    await tester.tap(find.byTooltip('搜索新文件笔记'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Markdown 文件被外部修改'), findsOneWidget);
    expect(calls, ['listPrimaryNotes', 'searchPrimaryNotes']);
  });

  testWidgets('RSS/external seed does not write unless user edits and confirms',
      (tester) async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'listPrimaryNotes') {
        return <String, Object?>{
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        };
      }
      if (call.method == 'createPrimaryNote') {
        final args = Map<String, Object?>.from(call.arguments as Map);
        expect(args['title'], '外部 RSS 文章');
        expect(args['body'], '文章链接：https://example.org/a');
        return <String, Object?>{
          'state': 'file_primary', 'authority': 'file',
          'itemId': args['itemId'], 'revision': 1,
          'commitSha256': 'a' * 64,
        };
      }
      fail('Unexpected old/extra method: ${call.method}');
    });
    await tester.pumpWidget(const MaterialApp(
      home: PrimaryMarkdownNotesPage(
        draftTitle: '外部 RSS 文章',
        draftBody: '文章链接：https://example.org/a',
      ),
    ));
    await tester.pumpAndSettle();
    expect(calls, ['listPrimaryNotes']);
    await tester.tap(find.text('待保存的外部链接 / 摘录'));
    await tester.pumpAndSettle();
    final inputs = find.descendant(of: find.byType(AlertDialog),
        matching: find.byType(TextField));
    expect(tester.widget<TextField>(inputs.at(0)).controller?.text,
        '外部 RSS 文章');
    expect(tester.widget<TextField>(inputs.at(1)).controller?.text,
        '文章链接：https://example.org/a');
    expect(calls, ['listPrimaryNotes']);
    await tester.tap(find.text('保存到 Markdown'));
    await tester.pumpAndSettle();
    expect(calls, ['listPrimaryNotes', 'createPrimaryNote', 'listPrimaryNotes']);
  });


  testWidgets('Fresh backup export requires confirmation and verified readback',
      (tester) async {
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'listPrimaryNotes') {
        return <String, Object?>{
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        };
      }
      if (call.method == 'exportFreshNotesBackup') {
        final args = Map<String, Object?>.from(call.arguments as Map);
        expect(args['confirmed'], true);
        return <String, Object?>{
          'state': 'fresh_backup_exported',
          'backupName': 'fresh-notes-' + ('a' * 64) + '.zip',
          'readBackVerified': true, 'noteCount': 0,
        };
      }
      fail('Unexpected Documents RPC: ' + call.method);
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('笔记备份与工作区'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('导出并验证 ZIP 备份'));
    await tester.pumpAndSettle();
    expect(find.text('导出新版 Markdown 笔记'), findsOneWidget);
    expect(calls, ['listPrimaryNotes']);
    await tester.tap(find.text('确认导出'));
    await tester.pumpAndSettle();
    expect(calls, ['listPrimaryNotes', 'exportFreshNotesBackup']);
  });

  testWidgets('external edit is previewed and explicitly confirmed before import',
      (tester) async {
    const id = '550e8400-e29b-41d4-a716-446655440333';
    final calls = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      switch (call.method) {
        case 'listPrimaryNotes':
          return <String, Object?>{
            'state': 'file_primary_catalog', 'authority': 'file',
            'items': <Map<String, Object?>>[
              {'itemId': id, 'title': '外部笔记',
                'revision': 1, 'commitSha256': 'a' * 64,
                'archived': false, 'authority': 'file'}
            ],
            'total': 1, 'hasMore': false, 'nextCursor': null,
          };
        case 'openExternalPrimaryNote':
          return <String, Object?>{
            'state': 'external_editor_opened',
            'fileName': 'note-$id-external.md',
          };
        case 'inspectExternalPrimaryNote':
          return <String, Object?>{
            'state': 'external_body_changed',
            'itemId': id, 'revision': 1,
            'commitSha256': 'a' * 64,
            'externalSha256': 'b' * 64,
            'currentBody': '应用正文', 'externalBody': '外部正文',
          };
        case 'readPrimaryNote':
          return <String, Object?>{
            'state': 'file_primary', 'authority': 'file',
            'itemId': id, 'revision': 1,
            'commitSha256': 'a' * 64,
            'title': '外部笔记', 'body': '应用正文',
            'metadata': <String, Object?>{'updatedAt': 10, 'tags': <String>[]},
          };
        case 'importExternalPrimaryNote':
          final args = Map<String, Object?>.from(call.arguments as Map);
          expect(args['confirmed'], true);
          expect(args['expectedRevision'], 1);
          expect(args['expectedExternalSha256'], 'b' * 64);
          return <String, Object?>{
            'state': 'file_primary', 'authority': 'file',
            'itemId': id, 'externalImported': true,
          };
        default:
          fail('Unexpected Documents RPC: ' + call.method);
      }
    });
    await tester.pumpWidget(const MaterialApp(home: PrimaryMarkdownNotesPage()));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('笔记操作'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('用外部编辑器打开工作副本'));
    await tester.pumpAndSettle();
    expect(calls, ['listPrimaryNotes', 'openExternalPrimaryNote']);
    await tester.tap(find.byTooltip('笔记操作'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('检查并处理外部修改'));
    await tester.pumpAndSettle();
    expect(find.textContaining('发现外部 Markdown 正文修改'), findsOneWidget);
    expect(find.text('应用正文'), findsOneWidget);
    expect(find.text('外部正文'), findsOneWidget);
    expect(calls, ['listPrimaryNotes', 'openExternalPrimaryNote',
      'inspectExternalPrimaryNote', 'readPrimaryNote']);
    await tester.tap(find.text('将外部正文追加为新版本'));
    await tester.pumpAndSettle();
    expect(calls.last, 'listPrimaryNotes');
    expect(calls.contains('importExternalPrimaryNote'), true);
  });

}
