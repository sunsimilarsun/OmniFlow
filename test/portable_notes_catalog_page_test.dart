import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/portable_notes_catalog_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const id = '550e8400-e29b-41d4-a716-446655440000';
  final cursor = List<String>.filled(64, 'a').join() + ':$id';
  final calls = <String>[];

  tearDown(() {
    messenger.setMockMethodCallHandler(channel, null);
    calls.clear();
  });

  testWidgets('loads file-only candidate listing and previews without Room',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      return switch (call.method) {
        'listPortableNoteCatalog' => {
          'state': 'candidate_catalog_only', 'authority': 'none',
          'items': [
            {
              'itemId': id, 'title': '离线文件记录',
              'revision': 3, 'generation': 1,
              'archived': false, 'tags': ['数学'], 'authority': 'none',
            },
          ],
          'total': 1, 'hasMore': false, 'nextCursor': null,
        },
        'previewPortableNote' => {
          'state': 'file_preview_unverified', 'authority': 'none',
          'candidateHead': true, 'attested': true, 'title': '离线文件记录',
          'body': '# 来自文件的正文', 'revision': 3,
          'metadata': {'tags': ['数学']},
        },
        _ => throw PlatformException(code: 'NO_SUCH_METHOD'),
      };
    });
    await tester.pumpWidget(const MaterialApp(home: PortableNotesCatalogPage()));
    await tester.pumpAndSettle();
    expect(find.text('离线文件记录'), findsOneWidget);
    expect(calls, ['listPortableNoteCatalog']);
    await tester.tap(find.text('离线文件记录'));
    await tester.pumpAndSettle();
    expect(find.text('# 来自文件的正文'), findsOneWidget);
    expect(find.byType(LinearProgressIndicator), findsNothing);
    expect(calls, ['listPortableNoteCatalog', 'previewPortableNote']);
  });

  testWidgets('catalog change invalidates old rows instead of claiming completeness',
      (tester) async {
    var page = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method != 'listPortableNoteCatalog') {
        throw PlatformException(code: 'NO_SUCH_METHOD');
      }
      if (page++ == 0) {
        return {
          'state': 'candidate_catalog_only', 'authority': 'none',
          'items': [
            {'itemId': id, 'title': '原候选', 'revision': 1,
              'generation': 1, 'authority': 'none'},
          ],
          'total': 2, 'hasMore': true, 'nextCursor': cursor,
        };
      }
      throw PlatformException(code: 'CATALOG_CHANGED');
    });
    await tester.pumpWidget(const MaterialApp(home: PortableNotesCatalogPage()));
    await tester.pumpAndSettle();
    expect(find.text('原候选'), findsOneWidget);
    await tester.tap(find.text('继续读取下一批（最多 10 条）'));
    await tester.pumpAndSettle();
    expect(find.text('原候选'), findsNothing);
    expect(find.textContaining('文件夹在翻页期间发生变化'), findsOneWidget);
  });
}
