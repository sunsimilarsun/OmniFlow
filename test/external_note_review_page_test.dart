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
  var beforeExternalEdit = false;
  var baseAvailable = false;
  var badBaselineReceipt = false;
  var malformedDiff = false;
  var safeYaml = false;
  var conflictingYamlId = false;
  var mergeAvailable = false;
  var malformedMerge = false;
  var driftAfterMergePreview = false;
  Map<Object?, Object?>? contentCreate;
  Map<String, Object?> observation() => {
    'itemId': noteId, 'authority': 'legacy_authority',
    'sourceRevisionChecked': false,
    'state': beforeExternalEdit ? 'matching_export' : 'external_edit_conflict',
    'observedSha256': beforeExternalEdit ? 'a' * 64 : hash,
    'expectedSha256': 'a' * 64,
  };
  Map<String, Object?> review() => {
    'protocolFormat': 'omniflow.external-note-review.v1',
    'state': state, 'itemId': noteId,
    'snapshotName': name, 'snapshotSha256': hash,
    'reviewToken': 'c' * 64, 'canImportNewCopy': canImport,
    'rawBytesPreserved': true, 'sourceFreshnessChecked': false,
    'providerCasGuaranteed': false, 'authorityActivated': forgedAuthority,
    'canOverwriteOriginal': false, 'canAutoMerge': false,
    'threeWayBaseContentAvailable': baseAvailable,
    'baselineEvidenceVerified': baseAvailable,
    if (baseAvailable) 'baseBodySha256': 'a' * 64,
    if (baseAvailable) 'basePreview': '原版正文',
    if (baseAvailable) 'roomDiffFromBase': {
      'complete': true,
      'hunks': malformedDiff ? <Object?>['forged'] : <Object?>[
        {'baseStartLine': 1, 'removed': ['原版正文'], 'added': ['数据库修改']}
      ],
    },
    if (baseAvailable) 'externalDiffFromBase': {
      'complete': true,
      'hunks': <Object?>[
        {'baseStartLine': 1, 'removed': ['原版正文'], 'added': [external]}
      ],
    },
    'identityAndProtectedMetadataReadOnly': true,
    if (safeYaml) 'yamlReview': {
      'state': 'partial',
      'safeTitle': '编辑器标题',
      'safeTags': ['教材', '备课'],
      'protectedKeys': conflictingYamlId ? ['id'] : ['source_links'],
      'unknownKeys': ['user_extra'],
      'identityConflict': conflictingYamlId,
      'canUseSafeFields': !conflictingYamlId,
      'rawTextPreserved': true,
      'protectedFieldsApplied': false,
    },
    if (mergeAvailable) 'manualMergePlan': {
      'format': 'omniflow.external-manual-line-merge.v1',
      'eligible': !malformedMerge,
      'reason': malformedMerge ? 'LINE_INSERT_OR_DELETE' : 'EXPLICIT_SELECTION_REQUIRED',
      'canAutoMerge': false,
      'requiresEverySelection': true,
      'lines': malformedMerge ? <Object?>[] : <Object?>[
        {'index': 0, 'lineNumber': 1,
         'baseline': '旧版本', 'room': '数据库修改', 'external': '外部修改'}
      ],
    },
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
    beforeExternalEdit = false;
    baseAvailable = false;
    badBaselineReceipt = false;
    malformedDiff = false;
    safeYaml = false;
    conflictingYamlId = false;
    mergeAvailable = false;
    malformedMerge = false;
    driftAfterMergePreview = false;
    contentCreate = null;
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(docs, (call) async {
      calls.add('docs:${call.method}');
      switch (call.method) {
        case 'inspectStableExportRecovery':
          return observation();
        case 'captureExternalNoteBaseline':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedExportSha256'], 'a' * 64);
          return {
            'protocolFormat': 'omniflow.external-baseline.v1',
            'itemId': noteId, 'state': 'baseline_saved',
            'baseSha256': 'a' * 64,
            'baselineEvidenceVerified': !badBaselineReceipt,
            'authorityActivated': false,
            'providerCasGuaranteed': false,
          };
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
        case 'composeReviewedExternalManualMerge':
          expect(call.arguments['expectedReviewToken'], 'c' * 64);
          final choices = call.arguments['choices'] as List;
          expect(choices, ['EXTERNAL']);
          final body = driftAfterMergePreview && call.arguments['confirmed'] == true
              ? '后续变更' : '外部修改';
          final sha = backupSha256(utf8.encode(body));
          return {
            ...review(),
            'mergeConfirmed': call.arguments['confirmed'] == true,
            'mergeCandidateOnly': true,
            'mergeBody': body,
            'mergeBodySha256': sha,
            'mergeIdempotencyKey': 'external-merge:$noteId:${sha.substring(0, 32)}',
          };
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

  testWidgets('baseline must be explicitly saved before editor changes file',
      (tester) async {
    beforeExternalEdit = true;
    await open(tester);
    expect(calls, ['docs:inspectStableExportRecovery']);
    await tap(tester, '外部编辑前：保存三方对照基准');
    await tap(tester, '取消');
    expect(calls, ['docs:inspectStableExportRecovery']);
    await tap(tester, '外部编辑前：保存三方对照基准');
    await tap(tester, '确认');
    expect(calls.last, 'docs:captureExternalNoteBaseline');
    expect(contentCreate, isNull);
    expect(find.textContaining('基准正文与校验清单已保存'), findsOneWidget);
  });

  testWidgets('both-changed review shows two independent base diffs', (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('已核验的上次导出基准正文'), findsOneWidget);
    expect(find.textContaining('基准 → 当前数据库的行差异'), findsOneWidget);
    expect(find.textContaining('基准 → 外部文件的行差异'), findsOneWidget);
    expect(find.textContaining('不自动合并'), findsWidgets);
    expect(contentCreate, isNull);
  });

  testWidgets('forged or truncated diff receipt cannot enable import', (tester) async {
    baseAvailable = true;
    malformedDiff = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('操作未确认'), findsOneWidget);
    expect(contentCreate, isNull);
  });

  testWidgets('unverified baseline save receipt is rejected', (tester) async {
    beforeExternalEdit = true;
    badBaselineReceipt = true;
    await open(tester);
    await tap(tester, '外部编辑前：保存三方对照基准');
    await tap(tester, '确认');
    expect(find.textContaining('操作未确认'), findsOneWidget);
    expect(contentCreate, isNull);
  });


  testWidgets('safe external YAML title and tags require separate user opt-in',
      (tester) async {
    safeYaml = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('保护字段不导入'), findsOneWidget);
    expect(find.textContaining('新笔记采用外部标题'), findsOneWidget);
    expect(find.textContaining('新笔记采用外部标签'), findsOneWidget);
    await tap(tester, '新笔记采用外部标题：编辑器标题');
    await tap(tester, '新笔记采用外部标签：教材, 备课');
    await tap(tester, '2. 导入为全新笔记副本');
    await tap(tester, '确认');
    final args = contentCreate!;
    final content = args['content'] as Map;
    expect(content['title'], '编辑器标题（外部副本）');
    expect(content['tags'], ['教材', '备课']);
    expect(content['body'], external);
    expect(args['idempotencyKey'] as String, startsWith('external-import-opt:'));
    expect((content as Map).containsKey('id'), isFalse);
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('foreign YAML identity blocks opt-in but retains raw text',
      (tester) async {
    safeYaml = true;
    conflictingYamlId = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('外部 ID'), findsOneWidget);
    expect(find.textContaining('新笔记采用外部标题'), findsNothing);
    await tap(tester, '2. 导入为全新笔记副本');
    await tap(tester, '确认');
    final draft = contentCreate!['content'] as Map;
    expect(draft['title'], '标题（外部副本）');
    expect(draft['tags'], isEmpty);
  });

  testWidgets('every changed line must be chosen before independent merge copy',
      (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    mergeAvailable = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('逐行人工合并'), findsOneWidget);
    var preview = tester.widget<OutlinedButton>(
      find.widgetWithText(OutlinedButton, '预览人工合并草稿'));
    expect(preview.onPressed, isNull);
    await tap(tester, '外部');
    preview = tester.widget<OutlinedButton>(
      find.widgetWithText(OutlinedButton, '预览人工合并草稿'));
    expect(preview.onPressed, isNotNull);
    await tap(tester, '预览人工合并草稿');
    expect(calls, contains('docs:composeReviewedExternalManualMerge'));
    expect(contentCreate, isNull);
    await tap(tester, '另存独立合并草稿');
    await tap(tester, '确认');
    expect(calls.where((x) => x == 'docs:composeReviewedExternalManualMerge').length, 2);
    final content = contentCreate!['content'] as Map;
    expect(content['body'], '外部修改');
    expect(content['title'], '标题（合并草稿）');
    expect(contentCreate!['idempotencyKey'] as String, startsWith('external-merge:'));
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('changed native merge result after preview cannot create note',
      (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    mergeAvailable = true;
    await open(tester);
    await preserve(tester);
    await tap(tester, '外部');
    await tap(tester, '预览人工合并草稿');
    driftAfterMergePreview = true;
    await tap(tester, '另存独立合并草稿');
    await tap(tester, '确认');
    expect(contentCreate, isNull);
    expect(find.textContaining('操作未完成'), findsOneWidget);
  });

  testWidgets('structurally changed Markdown rejects automatic or forced merge',
      (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    mergeAvailable = true;
    malformedMerge = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('人工逐行合并不可用'), findsOneWidget);
    expect(find.text('预览人工合并草稿'), findsNothing);
    expect(calls, isNot(contains('docs:composeReviewedExternalManualMerge')));
    expect(contentCreate, isNull);
  });

}
