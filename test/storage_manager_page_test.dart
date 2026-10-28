import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';
import 'package:omniflow/src/storage/storage_manager_page.dart';

void main() {
  testWidgets('no backend: no simulated statistics and no usable actions',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: StorageManagerPage()));
    expect(find.byKey(const Key('storage-reader-unconnected')), findsOneWidget);
    expect(find.textContaining('尚无模块状态回执'), findsOneWidget);
    expect(find.textContaining('尚未授权文件夹'), findsNothing);
    expect(find.textContaining('授权：尚未检测'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('导出 ZIP'), 180);
    final tile = find.ancestor(
      of: find.text('导出 ZIP'), matching: find.byType(ListTile),
    );
    final action = tester.widget<OutlinedButton>(
        find.descendant(of: tile, matching: find.byType(OutlinedButton)));
    expect(action.onPressed, isNull);
  });

  testWidgets('unconfigured grant is not treated as an empty migrated vault',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: StorageManagerPage(
      initialStatus: StorageStatus(grant: StorageGrantState.unconfigured),
    )));
    expect(find.textContaining('尚未授权文件夹'), findsOneWidget);
    expect(find.textContaining('尚无模块状态回执'), findsOneWidget);
    expect(find.textContaining('文件为主'), findsNothing);
  });

  testWidgets('failed refresh removes old counts instead of retaining success',
      (tester) async {
    var requests = 0;
    Future<StorageStatus> read() async {
      requests++;
      if (requests > 1) {
        throw PlatformException(code: 'PROVIDER_UNAVAILABLE');
      }
      return StorageStatus(
        grant: StorageGrantState.available,
        modules: [
          ModuleStorageStatus(
            module: 'notes', label: '笔记',
            stage: StorageMigrationStage.legacyAuthority,
            audit: MigrationAudit(sourceRecordCount: 5),
          ),
        ],
      );
    }
    await tester.pumpWidget(MaterialApp(
      home: StorageManagerPage(reader: read),
    ));
    await tester.pumpAndSettle();
    expect(find.textContaining('来源：5'), findsOneWidget);
    await tester.tap(find.byTooltip('刷新存储状态'));
    await tester.pumpAndSettle();
    expect(find.textContaining('来源：5'), findsNothing);
    expect(find.textContaining('Provider 不可用'), findsOneWidget);
  });

  testWidgets('read-only provider reports real restrictions and unknown counts',
      (tester) async {
    final snapshot = StorageStatus(
      grant: StorageGrantState.readOnly,
      directory: 'OmniFlow/Notes',
      capabilities: const WorkspaceCapabilities(canRead: true, canWrite: false),
      modules: [
        ModuleStorageStatus(
          module: 'notes', label: '笔记',
          stage: StorageMigrationStage.staged,
          legacyAuthority: StorageAuthority.legacy,
          fileAuthority: StorageAuthority.none,
        ),
      ],
    );
    await tester.pumpWidget(MaterialApp(
        home: StorageManagerPage(initialStatus: snapshot)));
    expect(find.textContaining('只读：禁止写入'), findsOneWidget);
    expect(find.textContaining('已暂存，未切换权威'), findsOneWidget);
    expect(find.textContaining('来源：尚未检测'), findsOneWidget);
    expect(find.textContaining('索引：尚未检测'), findsOneWidget);
  });

  testWidgets('partial/conflict and missing modules cannot show completion',
      (tester) async {
    final snapshot = StorageStatus(
      grant: StorageGrantState.available,
      backupState: StorageBackupState.partial,
      modules: [
        ModuleStorageStatus(
          module: 'tasks', label: '待办',
          stage: StorageMigrationStage.filePrimary,
          filesOpenable: false,
          fileAuthority: StorageAuthority.file,
          audit: MigrationAudit(sourceRecordCount: 10,
              verifiedCount: 3, conflictedCount: 2,
              failureReasons: ['2 个文件回读失败']),
          conflicts: [
            const ConflictDescriptor(
              id: 'both-1', module: 'tasks', nativeId: 'old-1',
              reason: '文件哈希变化', legacyRevision: '4', fileRevision: '5',
            ),
          ],
          indexState: StorageIndexState.needsRebuild,
        ),
      ],
    );
    await tester.pumpWidget(MaterialApp(
        home: StorageManagerPage(initialStatus: snapshot)));
    expect(find.byKey(const Key('storage-partial-warning')), findsOneWidget);
    expect(find.textContaining('存在冲突，保留双侧'), findsOneWidget);
    expect(find.textContaining('2 个文件回读失败'), findsOneWidget);
    expect(find.textContaining('索引：需要重建'), findsOneWidget);
    expect(find.textContaining('迁移已完成'), findsNothing);
  });

  testWidgets('revoked permission on live read clears optimistic old data',
      (tester) async {
    Future<StorageStatus> unavailable() async =>
        throw PlatformException(code: 'PERMISSION_REVOKED');
    await tester.pumpWidget(MaterialApp(
        home: StorageManagerPage(reader: unavailable)));
    await tester.pumpAndSettle();
    expect(find.textContaining('授权已撤销'), findsOneWidget);
    expect(find.textContaining('未确认的计数已清空'), findsOneWidget);
    expect(find.textContaining('尚无模块状态回执'), findsOneWidget);
  });

  testWidgets('damaged archive and cancelled confirmation cannot restore',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(
      home: StorageManagerPage(initialStatus: StorageStatus(
        grant: StorageGrantState.available,
        backupState: StorageBackupState.invalid,
        recovery: RecoveryPlan(
          lastRecoverableStage: StorageMigrationStage.verified,
          lastErrorCode: 'ZIP_HASH_MISMATCH',
        ),
      )),
    ));
    await tester.scrollUntilVisible(find.textContaining('损坏或预检拒绝'), 180);
    expect(find.textContaining('损坏或预检拒绝'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('恢复备份'), 220);
    final tile = find.ancestor(
        of: find.text('恢复备份'), matching: find.byType(ListTile));
    final button = tester.widget<OutlinedButton>(
      find.descendant(of: tile, matching: find.byType(OutlinedButton)),
    );
    expect(button.onPressed, isNull);
    await tester.tap(find.descendant(
        of: tile, matching: find.byType(OutlinedButton)));
    await tester.pump();
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.textContaining('恢复成功'), findsNothing);
  });

  testWidgets('late status completion after closing route is ignored',
      (tester) async {
    final pending = Completer<StorageStatus>();
    await tester.pumpWidget(MaterialApp(
      home: StorageManagerPage(reader: () => pending.future),
    ));
    await tester.pump();
    await tester.pumpWidget(const MaterialApp(home: SizedBox()));
    pending.complete(const StorageStatus(grant: StorageGrantState.available));
    await tester.pump();
    expect(tester.takeException(), isNull);
  });

  testWidgets('expired provider snapshot is marked historical, not complete',
      (tester) async {
    final snapshot = StorageStatus(
      grant: StorageGrantState.available,
      snapshotStale: true,
      partialReasons: const ['外部编辑尚待人工对账'],
      modules: [
        ModuleStorageStatus(
          module: 's01', label: '笔记',
          snapshotStale: true,
          stage: StorageMigrationStage.verified,
          audit: MigrationAudit(sourceRecordCount: 4),
        ),
      ],
    );
    await tester.pumpWidget(MaterialApp(
      home: StorageManagerPage(initialStatus: snapshot),
    ));
    expect(find.byKey(const Key('storage-snapshot-stale')), findsOneWidget);
    expect(find.textContaining('外部编辑尚待人工对账'), findsOneWidget);
    expect(find.textContaining('回执（当前不可复核）'), findsWidgets);
  });

  testWidgets('changing provider while read pending ignores old result',
      (tester) async {
    final old = Completer<StorageStatus>();
    await tester.pumpWidget(MaterialApp(
      home: StorageManagerPage(reader: () => old.future),
    ));
    await tester.pump();
    await tester.pumpWidget(MaterialApp(
      home: StorageManagerPage(reader: () async => const StorageStatus(
        grant: StorageGrantState.readOnly,
      )),
    ));
    await tester.pumpAndSettle();
    old.complete(const StorageStatus(grant: StorageGrantState.available));
    await tester.pump();
    expect(find.textContaining('只读：禁止写入'), findsOneWidget);
    expect(find.textContaining('已授权（需逐次核查权限）'), findsNothing);
  });

}
