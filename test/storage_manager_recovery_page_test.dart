import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';
import 'package:omniflow/src/storage/storage_manager_page.dart';
import 'package:omniflow/src/storage/storage_manager_recovery_page.dart';
import 'package:omniflow/src/storage/storage_manager_recovery_port.dart';

const target = StorageRecoveryTarget(
  module: 'notes', nativeId: 'stable-001',
  logicalPath: 'Notes/note-stable-001.md', sourceRevision: 257,
  sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
  formatVersion: 'note.v2',
);
final a = List<String>.filled(64, 'a').join();
final b = List<String>.filled(64, 'b').join();
final c = List<String>.filled(64, 'c').join();
const channel = MethodChannel('dev.omniflow/documents.v1');

Map<String, Object?> wire(Map<String, Object?> fields) => {
  'protocolVersion': 1, 'protocolFormat': 'omniflow.workspace-port.v1',
  'authorityActivated': false, 'providerCasGuaranteed': false,
  ...fields,
};

Map<String, Object?> reply(String method, {String? kind}) => switch (method) {
  'workspaceGrantStatus' => wire({
    'state': 'available', 'authority': 'none', 'workspaceId': 'root',
    'directoryCanCreate': true,
    'logicalRoots': [{'name': 'Notes', 'exists': true}],
    'lazyCreation': true,
  }),
  'workspaceInspectRecovery' => wire({
    'state': 'conflict', 'authorityState': 'conflict',
    'module': 'notes', 'nativeId': 'stable-001',
    'sourceRevision': 257, 'sourceHash': a,
    'destinationLogicalPath': 'Notes/note-stable-001.md',
    'destinationHash': a, 'fileFormatVersion': 'note.v2',
    'checkedAt': 1793120000000,
    'lastErrorCode': 'STABLE_CHANGED_CONFLICT',
    'headSha256': a, 'generation': 1,
    'headCurrentSourceRevision': 257,
    'sourceRevisionChecked': false,
    'stableObservedSha256': b, 'pendingRecovery': false,
    'stageCount': 257, 'headCount': 257, 'truncated': false,
    'fileObservationMatchesHead': false,
    'candidateCount': 1, 'orphanPreviewCount': 1,
    'malformedPreviewCount': 0,
    'candidates': [{
      'epoch': 2, 'name': 'data-r258-' + c + '.blob',
      'state': 'orphan_unlinked', 'observedSha256': c,
      'expectedSha256': c, 'preservationAllowed': true,
    }],
    'actions': ['preserve_evidence', 'manual_review'],
    'pendingKinds': <String>[],
    'pendingProofs': <Object?>[],
    'needsUserConfirmation': true, 'automaticAdoption': false,
    'deletedFileCount': 0, 'archiveResumeExpectedHeadSha256': null,
  }),
  'workspaceListArchive' => wire({
    'state': 'archive_inventory', 'authorityState': 'staged',
    'noDelete': true, 'snapshotDigest': c,
    'totalSegments': 2, 'totalCommittedVersions': 257,
    'nextCursor': null, 'items': [
      {'epoch': 1, 'committedVersions': 256, 'headSha256': b,
       'archived': true, 'stagedFiles': 256, 'orphanFiles': 0},
      {'epoch': 2, 'committedVersions': 1, 'headSha256': a,
       'archived': false, 'stagedFiles': 2, 'orphanFiles': 1},
    ],
  }),
  'workspacePreserveEvidence' => wire({
    'state': 'evidence_preserved', 'authorityState': 'staged',
    'sourceKind': kind ?? 'stable',
    'sourceName': kind == 'entity_artifact'
        ? 'data-r258-' + c + '.blob' : 'note-stable-001.md',
    'sourceEpoch': kind == 'entity_artifact' ? 2 : null,
    'sourceSha256': kind == 'entity_artifact' ? c : b,
    'copyName': 'preserved-' + (kind == 'entity_artifact' ? c : b) + '.blob',
    'copySha256': kind == 'entity_artifact' ? c : b,
    'unchanged': false, 'deletedSources': 0,
    'resolvedConflict': false,
  }),
  _ => throw PlatformException(code: 'NO_SUCH_METHOD'),
};

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];
  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return reply(call.method, kind: (call.arguments as Map?)?['kind'] as String?);
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('S00 v1 epoch 257 and orphan are visible but not auto-repaired',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.textContaining('共 257 代'), 180);
    expect(find.textContaining('共 257 代'), findsOneWidget);
    await tester.scrollUntilVisible(find.textContaining('异常候选共 1 条'), -180);
    expect(find.textContaining('异常候选共 1 条'), findsOneWidget);
    await tester.scrollUntilVisible(find.byKey(const Key('preserve-stable-conflict')), -180);
    expect(find.byKey(const Key('preserve-stable-conflict')), findsOneWidget);
    expect(calls.any((x) => x.method == 'workspacePreserveEvidence'), false);
  });

  testWidgets('cancel does not invoke any storage writer', (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('preserve-stable-conflict')));
    await tester.pumpAndSettle();
    expect(find.text('保全外部编辑'), findsOneWidget);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(calls.any((e) => e.method == 'workspacePreserveEvidence'), false);
  });

  testWidgets('confirmed stable copy retains authority and shows bounded effect',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('preserve-stable-conflict')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认执行'));
    await tester.pumpAndSettle();
    final preservation =
        calls.where((e) => e.method == 'workspacePreserveEvidence').toList();
    expect(preservation, hasLength(1));
    final args = Map<String, Object?>.from(preservation.single.arguments as Map);
    expect(args['kind'], 'stable');
    expect(args['expectedObservedSha256'], b);
    expect(args['confirmed'], true);
    expect(find.byKey(const Key('recovery-effect')), findsOneWidget);
    expect(tester.widget<Text>(find.byKey(const Key('recovery-effect'))).data,
        allOf(contains('未切换业务权威'), contains('冲突仍需人工审阅')));
    expect(find.textContaining('未切换'), findsWidgets);
  });

  testWidgets('permission revoked clears old data and disables recovery',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (_) async =>
      throw PlatformException(code: 'PERMISSION_REVOKED'));
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('recovery-error')), findsOneWidget);
    expect(find.byKey(const Key('preserve-stable-conflict')), findsNothing);
    expect(find.textContaining('无可验证的当前恢复清单'), findsOneWidget);
  });

  testWidgets('closed route ignores late async grant response', (tester) async {
    final pending = Completer<Map<String, Object?>>();
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'workspaceGrantStatus') return pending.future;
      return reply(call.method);
    });
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pump();
    await tester.pumpWidget(const MaterialApp(home: SizedBox()));
    pending.complete(reply('workspaceGrantStatus'));
    await tester.pump();
    expect(tester.takeException(), isNull);
  });

  testWidgets('main S09 entry only appears when B10 explicitly injects port',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: StorageManagerPage()));
    expect(find.byKey(const Key('open-storage-recovery')), findsNothing);
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerPage(
        initialStatus: StorageStatus(), recoveryTarget: target,
        recoveryPort: StorageManagerRecoveryPort())));
    await tester.scrollUntilVisible(
        find.byKey(const Key('open-storage-recovery')), 180);
    await tester.tap(find.byKey(const Key('open-storage-recovery')));
    await tester.pumpAndSettle();
    expect(find.text('冲突恢复与历史归档'), findsOneWidget);
  });
}
