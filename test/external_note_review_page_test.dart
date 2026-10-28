import 'dart:convert';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/content_client.dart';
import 'package:omniflow/src/content/documents_workspace_client.dart';
import 'package:omniflow/src/content/external_note_review_page.dart';
import 'package:omniflow/src/storage/backup_digest.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const noteId = '550e8400-e29b-41d4-a716-446655440000';
  const newId = '550e8400-e29b-41d4-a716-446655440099';
  const docs = MethodChannel('test/external-documents');
  const content = MethodChannel('test/external-content');
  const external = '外部原文\r\n---\nunknown_key: 保留\n';
  final hash = backupSha256(utf8.encode(external));
  final name = 'note-$noteId-external-$hash.md';
  final calls = <String>[];
  var state = 'external_only_changed';
  var canImport = true;
  var forgedAuthority = false;
  var contentUnknownAck = false;
  Map<Object?, Object?>? contentCreate;
  Map<String, Object?> observation() => {
    'itemId': noteId, 'authority': 'legacy_authority',
    'sourceRevisionChecked': false, 'state': 'external_edit_conflict',
    'observedSha256': hash, 'expectedSha256': 'a' * 64,
  };
  Map<String, Object?> review() => {
    'protocolFormat': 'omniflow.external-note-review.v1',
    'state': state, 'itemId': noteId,
    'snapshotName': name, 'snapshotSha256': hash,
    'reviewToken': 'c' * 64, 'canImportNewCopy': canImport,
    'rawBytesPreserved': true, 'sourceFreshnessChecked': false,
    'providerCasGuaranteed': false, 'authorityActivated': forgedAuthority,
    'canOverwriteOriginal': false, 'canAutoMerge': false,
    'threeWayBaseContentAvailable': false,
    'identityAndProtectedMetadataReadOnly': true,
    'externalContentHandling': 'raw_markdown_body',
    'previewExternal': external, 'previewRoom': '旧数据库正文',
    'suggestedTitle': '标题（外部副本）', 'bodyFormat': 'markdown',
    'importBody': external,
    'idempotencyKey': 'external-import:$noteId:$hash',
  };

  setUp(() {
    calls.clear();
    state = 'external_only_changed';
    canImport = true;
    forgedAuthority = false;
    contentUnknownAck = false;
    contentCreate = null;
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(docs, (call) async {
      calls.add('docs:${call.method}');
      switch (call.method) {
        case 'inspectStableExportRecovery':
          return observation();
        case 'captureExternalNoteSnapshot':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedObservedSha256'], hash);
          return {
            'state': 'snapshot_only', 'authority': 'legacy_authority',
            'sourceSha256': hash, 'snapshotName': name,
          };
        case 'inspectExternalNoteImport':
          return review();
        case 'openReviewedExternalNoteImport':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedReviewToken'], 'c' * 64);
          return review();
        default:
          throw PlatformException(code: 'UNKNOWN');
      }
    });
    messenger.setMockMethodCallHandler(content, (call) async {
      calls.add('content:${call.method}');
      final request = Map<Object?, Object?>.from(call.arguments as Map);
      if (call.method == 'create') {
        contentCreate = request;
        if (contentUnknownAck) {
          throw PlatformException(code: 'TRANSPORT_UNCERTAIN');
        }
        return {
          'protocolVersion': 1, 'requestId': request['requestId'],
          'data': {'itemId': newId, 'revision': 1, 'created': true},
        };
      }
      if (call.method == 'receipt') {
        return {
          'protocolVersion': 1, 'requestId': request['requestId'],
          'data': {
            'found': true, 'method': 'create',
            'result': {'itemId': newId, 'revision': 1, 'created': true},
          },
        };
      }
      throw PlatformException(code: 'UNEXPECTED_CONTENT_METHOD');
    });
  });
  tearDown(() {
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(docs, null);
    messenger.setMockMethodCallHandler(content, null);
  });

  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(MaterialApp(home: ExternalNoteReviewPage(
      itemId: noteId, title: '标题',
      documents: const DocumentsWorkspaceClient(channel: docs),
      client: ContentClient(channel: content),
    )));
    await tester.pumpAndSettle();
  }
  Future<void> tap(WidgetTester tester, String text) async {
    final item = find.text(text);
    await tester.ensureVisible(item);
    await tester.tap(item);
    await tester.pumpAndSettle();
  }
  Future<void> preserve(WidgetTester tester) async {
    await tap(tester, '1. 保全原文并审阅');
    expect(calls, ['docs:inspectStableExportRecovery']);
    await tap(tester, '确认');
  }

  testWidgets('default read is safe, cancel does not copy or import', (tester) async {
    await open(tester);
    expect(calls, ['docs:inspectStableExportRecovery']);
    await tap(tester, '1. 保全原文并审阅');
    await tap(tester, '取消');
    expect(calls, ['docs:inspectStableExportRecovery']);
    expect(contentCreate, isNull);
  });

  testWidgets('preserve exact snapshot before verified user-confirmed independent import',
      (tester) async {
    await open(tester);
    await preserve(tester);
    expect(calls, [
      'docs:inspectStableExportRecovery',
      'docs:captureExternalNoteSnapshot',
      'docs:inspectExternalNoteImport',
    ]);
    expect(find.textContaining('数据库原文预览'), findsOneWidget);
    expect(contentCreate, isNull);
    await tap(tester, '2. 导入为全新笔记副本');
    await tap(tester, '确认');
    expect(calls.last, 'content:create');
    expect(calls, contains('docs:openReviewedExternalNoteImport'));
    final args = contentCreate!;
    expect(args['idempotencyKey'], 'external-import:$noteId:$hash');
    expect((args['content'] as Map)['body'], external);
    expect((args['content'] as Map)['bodyFormat'], 'markdown');
    expect((args['content'] as Map).containsKey('itemId'), isFalse);
    expect(find.textContaining('新笔记已创建'), findsOneWidget);
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('both changed is manual only and unknown ACK queries stable key',
      (tester) async {
    state = 'both_changed';
    contentUnknownAck = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('不能自动三方合并'), findsOneWidget);
    expect(calls, isNot(contains('content:create')));
    await tap(tester, '2. 导入为全新笔记副本');
    await tap(tester, '确认');
    expect(calls.where((x) => x == 'content:create').length, 1);
    expect(calls.last, 'content:receipt');
    expect(find.textContaining('新笔记已创建'), findsOneWidget);
  });

  testWidgets('invalid or unimportable snapshot never runs Content create',
      (tester) async {
    state = 'raw_only';
    canImport = false;
    await open(tester);
    await preserve(tester);
    final button = tester.widget<FilledButton>(
      find.widgetWithText(FilledButton, '2. 导入为全新笔记副本'));
    expect(button.onPressed, isNull);
    expect(contentCreate, isNull);
  });

  testWidgets('forged authority receipt is refused before showing import', (tester) async {
    forgedAuthority = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('操作未确认'), findsOneWidget);
    expect(contentCreate, isNull);
    expect(calls, isNot(contains('docs:openReviewedExternalNoteImport')));
  });
}
