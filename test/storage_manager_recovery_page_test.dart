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

Map<String, Object?> reply(String method) => switch (method) {
  'workspacePortContract' => {
    'contractId':'omniflow.workspace-recovery-port','contractVersion':1,
    'authorityProtocol':'observed_head_only','providerCasGuaranteed':false,
    'historyWindow':256,'maxArchiveWindows':64,'orphanPageLimit':20,
    'historyPageLimit':32,
    'recoveryModes':['orphan_stage','stable_conflict','committed_history'],
    'mutatingRecovery':'append_verified_copy_only',
    'statusCompleteness':'single_record_observation',
    'requiresExplicitConfirmation':true,'legacyAuthorityPreserved':true,
  },
  'workspaceGrantStatus' => {
    'state':'available','authority':'none','workspaceId':'root',
    'directoryCanCreate':true,
    'logicalRoots':[{'name':'Notes','exists':true}],
    'lazyCreation':true,'providerCasGuaranteed':false,
  },
  'workspaceReconcile' => {
    'module':'notes','nativeId':'stable-001',
    'sourceRevision':257,'sourceHash':a,
    'destinationLogicalPath':'Notes/note-stable-001.md',
    'destinationHash':a,'fileFormatVersion':'note.v2',
    'authorityState':'conflict','checkedAt':1793120000000,
    'lastErrorCode':'STABLE_CHANGED_CONFLICT',
    'headSha256':a,'generation':257,'headCurrentSourceRevision':257,
    'sourceRevisionChecked':false,'authorityActivated':false,
    'providerCasGuaranteed':false,'stableObservedSha256':b,
    'pendingRecovery':false,'stageCount':1,'headCount':1,
    'truncated':false,'fileObservationMatchesHead':false,
  },
  'workspaceInspectOrphans' => {
    'state':'inventory_only','authority':'none','headSha256':a,
    'inventoryId':c,'totalOrphans':1,'offset':0,'hasMore':false,
    'nextOffset':null,'items':[{
      'segment':2,'filename':'data-r258-' + b + '.blob',
      'declaredSha256':b,'observedSha256':b,'state':'orphan_verified',
      'canPreserveCopy':true,
    }],
  },
  'workspaceHistoryPage' => {
    'state':'history_only','authority':'none','headSha256':a,
    'totalGenerations':257,'hasMore':false,'nextGeneration':null,
    'items':[{
      'generation':257,'segment':2,'sourceRevision':257,
      'stageName':'data-r257-' + a + '.blob',
      'contentSha256':a,'commitSha256':a,
    }],
  },
  'workspacePreserveEvidence' => {
    'state':'preserved_copy','authority':'none',
    'module':'notes','nativeId':'stable-001',
    'sourceSha256':b,'copySha256':b,
    'preservedRelativePath':'Preserved/preserved-' + b + '.blob',
    'idempotent':false,'requiresManualReview':true,
    'authorityActivated':false,
  },
  _ => throw PlatformException(code:'NO_SUCH_METHOD'),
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
      return reply(call.method);
    });
  });
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('review screen shows 257th version and disabled implicit repairs',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    expect(find.textContaining('仅新建'), findsNothing); // Only after confirmation.
    expect(find.textContaining('保留 257 代'), findsOneWidget);
    expect(find.textContaining('已清点 1 项'), findsOneWidget);
    expect(find.byKey(const Key('preserve-stable-conflict')), findsOneWidget);
    expect(calls.map((c) => c.method),
      containsAll(['workspaceInspectOrphans', 'workspaceHistoryPage']));
    expect(calls.any((c) => c.method == 'workspacePreserveEvidence'), isFalse);
  });

  testWidgets('cancel confirmation creates no preserved copy', (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('preserve-stable-conflict')));
    await tester.pumpAndSettle();
    expect(find.text('确认保全独立副本'), findsOneWidget);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'workspacePreserveEvidence'), isFalse);
    expect(find.byKey(const Key('recovery-copy-confirmed')), findsNothing);
  });

  testWidgets('confirmed conflict copy retains file authority=none',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('preserve-stable-conflict')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认另存副本'));
    await tester.pumpAndSettle();
    final preservation = calls.where(
        (c) => c.method == 'workspacePreserveEvidence').toList();
    expect(preservation.length, 1);
    final args = Map<String, Object?>.from(preservation.single.arguments as Map);
    expect(args['kind'], 'stable_conflict');
    expect(args['confirmed'], true);
    expect(args['expectedSha256'], b);
    expect(find.byKey(const Key('recovery-copy-confirmed')), findsOneWidget);
    expect(find.textContaining('未切换权威'), findsWidgets);
  });

  testWidgets('revoked permission prevents showing outdated recovery actions',
      (tester) async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'workspacePortContract') {
        return reply(call.method);
      }
      throw PlatformException(code:'PERMISSION_REVOKED');
    });
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerRecoveryPage(
        target: target, port: StorageManagerRecoveryPort())));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('recovery-error')), findsOneWidget);
    expect(find.byKey(const Key('preserve-stable-conflict')), findsNothing);
    expect(find.textContaining('无可用的实时恢复清单'), findsOneWidget);
  });

  testWidgets('late status response cannot update disposed recovery route',
      (tester) async {
    final pending = Completer<Map<String, Object?>>();
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'workspacePortContract') return reply(call.method);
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

  testWidgets('main S09 screen exposes recovery only when injected by B10',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(
        home: StorageManagerPage()));
    expect(find.byKey(const Key('open-storage-recovery')), findsNothing);
    await tester.pumpWidget(const MaterialApp(home:
      StorageManagerPage(
        initialStatus: StorageStatus(),
        recoveryTarget: target,
        recoveryPort: StorageManagerRecoveryPort())));
    await tester.scrollUntilVisible(
        find.byKey(const Key('open-storage-recovery')), 200);
    await tester.tap(find.byKey(const Key('open-storage-recovery')));
    await tester.pumpAndSettle();
    expect(find.text('冲突恢复与历史保全'), findsOneWidget);
  });
}
