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
  var hunkAvailable = false;
  var hunkPreviewDrift = false;
  var evidenceCorrupted = false;
  var evidencePending = false;
  var quarantineSaved = false;
  var reconstructionSaved = false;
  var replicaSaved = false;
  var replicaInvalidReceipt = false;
  var currentStableReconstructible = true;
  var historyCount = 1;
  var historyDigestChanged = false;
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
    if (hunkAvailable) 'manualHunkPlan': {
      'format': 'omniflow.external-manual-hunk-merge.v1',
      'eligible': true, 'reason': 'EXPLICIT_HUNK_SELECTION_REQUIRED',
      'commonAnchors': 4,
      'canAutoMerge': false, 'requiresEverySelection': true,
      'canOverwriteOriginal': false,
      'hunks': <Object?>[
        {'index': 0, 'baseStartLine': 2,
          'baseline': <String>[], 'room': ['room-extra'],
          'external': <String>[]},
        {'index': 1, 'baseStartLine': 4,
          'baseline': ['C'], 'room': ['C'],
          'external': <String>[]},
      ],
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
    hunkAvailable = false;
    hunkPreviewDrift = false;
    evidenceCorrupted = false;
    evidencePending = false;
    quarantineSaved = false;
    reconstructionSaved = false;
    replicaSaved = false;
    replicaInvalidReceipt = false;
    currentStableReconstructible = true;
    historyCount = 1;
    historyDigestChanged = false;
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
        case 'inspectExternalNoteSnapshots':
          final requestedCursor = call.arguments['cursor'];
          final start = requestedCursor == null ? 0 : 16;
          final count = historyCount;
          final digests = count == 1
              ? <String>[hash]
              : List<String>.generate(count,
                  (i) => i.toRadixString(16).padLeft(64, '0'));
          final end = start + 16 < count ? start + 16 : count;
          final rows = <Object?>[];
          for (var n = start; n < end; n++) {
            final rowHash = digests[n];
            final single = count == 1;
            rows.add({
              'name': single ? name : 'note-$noteId-external-$rowHash.md',
              'expectedSha256': rowHash,
              'observedSha256':
                  single && evidenceCorrupted ? 'd' * 64 : rowHash,
              'state': single && evidenceCorrupted
                  ? 'conflict' : 'verified_snapshot',
            });
          }
          final pageHash = historyDigestChanged && requestedCursor != null
              ? 'e' * 64 : 'b' * 64;
          return {
            'protocolFormat': 'omniflow.external-snapshot-history.v1',
            'state': evidenceCorrupted ? 'conflict'
                : evidencePending ? 'pending_recovery'
                : count > 16 ? 'paged_evidence' : 'snapshots_only',
            'authority': 'none', 'itemId': noteId,
            'snapshotCount': count, 'truncated': false,
            'pendingRecovery': evidencePending,
            'verificationScope': 'selected_page_only',
            'allHistoryVerified': false,
            'historyDigest': pageHash,
            'hasMore': end < count,
            'nextCursor': end < count ? '$pageHash:$end' : null,
            'pageEntryCount': rows.length,
            'snapshots': rows,
          };
        case 'inspectExternalSnapshotRecovery':
          return {
            'protocolFormat': 'omniflow.external-snapshot-evidence.v1',
            'state': quarantineSaved ? 'isolated_evidence' : 'needs_quarantine',
            'itemId': noteId, 'snapshotName': name,
            'expectedSha256': hash, 'observedSha256': 'd' * 64,
            'damagedByteLength': 0,
            'quarantineVerified': quarantineSaved,
            'reconstructedVerified': reconstructionSaved,
            'replicaVerified': replicaSaved,
            'canReconstructFromStable':
                quarantineSaved && currentStableReconstructible,
            'canReconstructFromReplica': quarantineSaved && replicaSaved,
            'availableReconstructionSources': <String>[
              if (quarantineSaved && currentStableReconstructible) 'stable',
              if (quarantineSaved && replicaSaved) 'replica',
            ],
            'attemptCount': quarantineSaved
                ? (reconstructionSaved ? 3 : replicaSaved ? 2 : 1)
                : replicaSaved ? 1 : 0,
            'attempts': <Object?>[],
            'authorityActivated': false, 'originalsModified': false,
            'providerCasGuaranteed': false, 'isolatedOnly': true,
          };
        case 'preserveDamagedExternalSnapshot':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedObservedSha256'], 'd' * 64);
          quarantineSaved = true;
          return {
            'protocolFormat': 'omniflow.external-snapshot-evidence.v1',
            'state': 'isolated_verified', 'kind': 'damaged',
            'itemId': noteId, 'expectedSha256': hash,
            'observedSha256': 'd' * 64,
            'unchanged': false, 'originalsModified': false,
            'providerCasGuaranteed': false, 'authorityActivated': false,
            'isolatedOnly': true,
          };
        case 'preserveVerifiedExternalSnapshotReplica':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedSha256'], hash);
          replicaSaved = true;
          return {
            'protocolFormat': 'omniflow.external-snapshot-evidence.v1',
            'state': 'isolated_verified', 'kind': 'replica',
            'itemId': noteId, 'expectedSha256': hash, 'observedSha256': hash,
            'unchanged': false, 'originalsModified': false,
            'providerCasGuaranteed': false, 'authorityActivated': false,
            'isolatedOnly': true, 'replicaVerified': !replicaInvalidReceipt,
            'sourceKind': 'verified_snapshot', 'sourceReadbackVerified': true,
          };
        case 'reconstructExternalSnapshotCopy':
          expect(call.arguments['confirmed'], true);
          expect(call.arguments['expectedObservedSha256'], 'd' * 64);
          final selectedSource = call.arguments['sourceKind'];
          expect(selectedSource, anyOf('stable', 'replica'));
          reconstructionSaved = true;
          return {
            'protocolFormat': 'omniflow.external-snapshot-evidence.v1',
            'state': 'isolated_verified', 'kind': 'reconstructed',
            'itemId': noteId, 'expectedSha256': hash,
            'observedSha256': hash,
            'unchanged': false, 'originalsModified': false,
            'providerCasGuaranteed': false, 'authorityActivated': false,
            'isolatedOnly': true,
            'sourceKind': selectedSource, 'sourceReadbackVerified': true,
          };
        case 'composeReviewedExternalHunkMerge':
          expect(call.arguments['expectedReviewToken'], 'c' * 64);
          expect(call.arguments['choices'], ['ROOM', 'EXTERNAL']);
          final body = hunkPreviewDrift && call.arguments['confirmed'] == true
              ? 'someone edited the source' : 'HEAD\nroom-extra\nA\nMIDDLE\nTAIL';
          final digest = backupSha256(utf8.encode(body));
          return {
            ...review(),
            'mergeConfirmed': call.arguments['confirmed'] == true,
            'mergeCandidateOnly': true,
            'mergeBody': body,
            'mergeBodySha256': digest,
            'mergeIdempotencyKey':
                'external-hunk:$noteId:${digest.substring(0, 32)}',
          };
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


  testWidgets('hunk insert/delete requires each selection and saves separate draft',
      (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    hunkAvailable = true;
    await open(tester);
    await preserve(tester);
    expect(find.textContaining('增删行整段审阅'), findsOneWidget);
    final previewFinder = find.widgetWithText(
        OutlinedButton, '预览增删行合并草稿');
    expect(tester.widget<OutlinedButton>(previewFinder).onPressed, isNull);
    final room = find.text('数据库').first;
    await tester.ensureVisible(room);
    await tester.tap(room);
    await tester.pumpAndSettle();
    expect(tester.widget<OutlinedButton>(previewFinder).onPressed, isNull);
    final externalChoice = find.text('外部').last;
    await tester.ensureVisible(externalChoice);
    await tester.tap(externalChoice);
    await tester.pumpAndSettle();
    expect(tester.widget<OutlinedButton>(previewFinder).onPressed, isNotNull);
    await tap(tester, '预览增删行合并草稿');
    expect(calls.last, 'docs:composeReviewedExternalHunkMerge');
    expect(contentCreate, isNull);
    await tap(tester, '另存增删行合并草稿');
    await tap(tester, '确认');
    expect(calls.where((x) => x == 'docs:composeReviewedExternalHunkMerge').length, 2);
    expect((contentCreate!['content'] as Map)['body'],
        'HEAD\nroom-extra\nA\nMIDDLE\nTAIL');
    expect((contentCreate!['content'] as Map)['title'], '标题（合并草稿）');
    expect(contentCreate!['idempotencyKey'] as String, startsWith('external-hunk:'));
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('hunk changes after preview reject new note creation',
      (tester) async {
    state = 'both_changed';
    baseAvailable = true;
    hunkAvailable = true;
    await open(tester);
    await preserve(tester);
    var choice = find.text('数据库').first;
    await tester.ensureVisible(choice);
    await tester.tap(choice);
    await tester.pumpAndSettle();
    choice = find.text('外部').last;
    await tester.ensureVisible(choice);
    await tester.tap(choice);
    await tester.pumpAndSettle();
    await tap(tester, '预览增删行合并草稿');
    hunkPreviewDrift = true;
    await tap(tester, '另存增删行合并草稿');
    await tap(tester, '确认');
    expect(contentCreate, isNull);
    expect(find.textContaining('操作未完成'), findsOneWidget);
  });

  testWidgets('snapshot inventory is read only, verified evidence can be reviewed',
      (tester) async {
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    expect(calls, ['docs:inspectStableExportRecovery', 'docs:inspectExternalNoteSnapshots']);
    expect(find.textContaining('历史状态：snapshots_only'), findsOneWidget);
    expect(contentCreate, isNull);
    await tap(tester, '核对并审阅');
    expect(calls.last, 'docs:inspectExternalNoteImport');
    expect(find.textContaining('已从已保全的文件回读候选'), findsOneWidget);
    expect(calls, isNot(contains('docs:captureExternalNoteSnapshot')));
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('interrupted/corrupt external snapshots never auto-promote or write',
      (tester) async {
    evidencePending = true;
    evidenceCorrupted = true;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    expect(find.textContaining('存在未完成的旧快照'), findsOneWidget);
    expect(find.textContaining('文件校验状态：conflict'), findsOneWidget);
    final entry = tester.widget<TextButton>(
        find.widgetWithText(TextButton, '隔离处理'));
    expect(entry.onPressed, isNotNull); // Evidence action, not import.
    expect(contentCreate, isNull);
    expect(calls, isNot(contains('docs:openReviewedExternalNoteImport')));
  });


  testWidgets('twenty-one snapshots paginate without dropping historical rows',
      (tester) async {
    historyCount = 21;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    expect(find.textContaining('全部记录：21'), findsOneWidget);
    expect(find.textContaining('已按页核对：16'), findsOneWidget);
    expect(contentCreate, isNull);
    await tap(tester, '继续读取下一页历史（最多16份）');
    expect(calls.where((x) => x == 'docs:inspectExternalNoteSnapshots').length, 2);
    expect(find.textContaining('已按页核对：21'), findsOneWidget);
    expect(find.text('继续读取下一页历史（最多16份）'), findsNothing);
    expect(calls, isNot(contains('docs:preserveDamagedExternalSnapshot')));
  });

  testWidgets('history fingerprint change refuses appending stale page',
      (tester) async {
    historyCount = 21;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    historyDigestChanged = true;
    await tap(tester, '继续读取下一页历史（最多16份）');
    expect(find.textContaining('操作未完成'), findsOneWidget);
    expect(find.textContaining('已按页核对：16'), findsOneWidget);
    expect(contentCreate, isNull);
    await tap(tester, '检查已保全的外部快照与中断记录');
    expect(find.textContaining('已按页核对：16'), findsOneWidget);
  });

  testWidgets('damaged snapshot quarantine then isolated reconstruction are explicit',
      (tester) async {
    evidenceCorrupted = true;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    await tap(tester, '隔离处理');
    expect(find.textContaining('已保全损坏字节：否'), findsOneWidget);
    expect(contentCreate, isNull);
    await tap(tester, '1. 隔离保全损坏原字节');
    await tap(tester, '确认');
    expect(quarantineSaved, isTrue);
    expect(calls, contains('docs:preserveDamagedExternalSnapshot'));
    expect(find.textContaining('已保全损坏字节：是'), findsOneWidget);
    await tap(tester, '2. 从完整稳定文件另建隔离恢复副本');
    await tap(tester, '确认');
    expect(reconstructionSaved, isTrue);
    expect(calls, contains('docs:reconstructExternalSnapshotCopy'));
    expect(find.textContaining('隔离恢复副本：已核验'), findsOneWidget);
    expect(contentCreate, isNull);
    expect(calls, isNot(contains('content:update')));
    expect(calls, isNot(contains('docs:captureExternalNoteSnapshot')));
  });

  testWidgets('quarantine remains usable when original bytes cannot be reconstructed',
      (tester) async {
    evidenceCorrupted = true;
    currentStableReconstructible = false;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    await tap(tester, '隔离处理');
    await tap(tester, '1. 隔离保全损坏原字节');
    await tap(tester, '确认');
    expect(find.textContaining('无法从当前稳定文件证明预期完整字节'), findsOneWidget);
    final restore = tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, '2. 从完整稳定文件另建隔离恢复副本'));
    expect(restore.onPressed, isNull);
    expect(reconstructionSaved, isFalse);
    expect(contentCreate, isNull);
  });


  testWidgets('healthy snapshot replica requires explicit confirmation and never imports', (tester) async {
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    final button = find.byTooltip('保全同SHA应急副本');
    expect(button, findsOneWidget);
    await tester.ensureVisible(button);
    await tester.tap(button);
    await tester.pumpAndSettle();
    await tap(tester, '取消');
    expect(replicaSaved, isFalse);
    expect(contentCreate, isNull);
    await tester.ensureVisible(button);
    await tester.tap(button);
    await tester.pumpAndSettle();
    await tap(tester, '确认');
    expect(replicaSaved, isTrue);
    expect(calls, contains('docs:preserveVerifiedExternalSnapshotReplica'));
    expect(find.textContaining('同 SHA 原始快照的独立应急副本已核验'), findsOneWidget);
    expect(contentCreate, isNull);
  });

  testWidgets('same-SHA replica restores isolated copy after live stable changes', (tester) async {
    evidenceCorrupted = true;
    replicaSaved = true; // Saved before corruption in a prior session.
    currentStableReconstructible = false;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    await tap(tester, '隔离处理');
    await tap(tester, '1. 隔离保全损坏原字节');
    await tap(tester, '确认');
    final stable = tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, '2. 从完整稳定文件另建隔离恢复副本'));
    expect(stable.onPressed, isNull);
    final rescueFinder = find.widgetWithText(
        FilledButton, '3. 从同SHA应急副本另建隔离恢复副本');
    expect(tester.widget<FilledButton>(rescueFinder).onPressed, isNotNull);
    await tap(tester, '3. 从同SHA应急副本另建隔离恢复副本');
    await tap(tester, '确认');
    expect(reconstructionSaved, isTrue);
    expect(calls.last, 'docs:inspectExternalSnapshotRecovery');
    expect(calls, contains('docs:reconstructExternalSnapshotCopy'));
    expect(find.textContaining('已从同 SHA 应急副本生成完整隔离文件'), findsOneWidget);
    expect(contentCreate, isNull);
    expect(calls, isNot(contains('content:update')));
  });

  testWidgets('different old export baseline never enables replica reconstruction', (tester) async {
    evidenceCorrupted = true;
    baseAvailable = true; // Old export hash does not match edited snapshot.
    currentStableReconstructible = false;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    await tap(tester, '隔离处理');
    await tap(tester, '1. 隔离保全损坏原字节');
    await tap(tester, '确认');
    final rescue = tester.widget<FilledButton>(
        find.widgetWithText(FilledButton, '3. 从同SHA应急副本另建隔离恢复副本'));
    expect(rescue.onPressed, isNull);
    expect(replicaSaved, isFalse);
    expect(reconstructionSaved, isFalse);
  });

  testWidgets('unverified replica write receipt cannot be reported successful', (tester) async {
    replicaInvalidReceipt = true;
    await open(tester);
    await tap(tester, '检查已保全的外部快照与中断记录');
    final button = find.byTooltip('保全同SHA应急副本');
    await tester.ensureVisible(button);
    await tester.tap(button);
    await tester.pumpAndSettle();
    await tap(tester, '确认');
    expect(contentCreate, isNull);
    expect(find.textContaining('操作未完成'), findsOneWidget);
    expect(calls, isNot(contains('docs:reconstructExternalSnapshotCopy')));
  });

}
