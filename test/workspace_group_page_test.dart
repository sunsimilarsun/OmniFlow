import 'dart:convert';
import 'package:omniflow/src/storage/backup_digest.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:omniflow/src/content/workspace_group_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('test/group-io');
  const id = '123e4567-e89b-12d3-a456-426614174000';
  final commit = 'a' * 64;
  final updatedCommit = 'b' * 64;
  var updateActive = false;
  final archive = Uint8List.fromList([1, 2, 3]);
  final hash = backupSha256(archive);
  final calls = <String>[];
  var badBackup = false;
  var activated = false;
  var failNextUpdateWrite = false;
  var failNextInitialWrite = false;
  var missingUpdatedCandidate = false;
  var missingInitialCandidate = false;
  String? alternatePreparedCommit;
  Map<String, Object?> receipt({bool versionTwo = false}) => {
    'protocolFormat': 'omniflow.workspace-group-executor.v1',
    'scope': versionTwo
        ? 'single-note-versioned-update-candidate'
        : 'single-note-gen1-candidate-copy',
    'generation': versionTwo ? 2 : 1,
    'nativeId': id,
    'candidateCommitSha256': versionTwo ? updatedCommit : commit,
    'parentCommitSha256': versionTwo ? commit : null,
    'memberCount': 2,
    'domainPairDecoded': true,
    'authorityActivated': activated,
    'sourceFreshnessChecked': false,
    'oldWriterFrozen': false,
    'providerCasGuaranteed': false,
    'wholeWorkspaceRestored': false,
    'd2RestoreProof': false,
    'attachmentBytesIncluded': false,
    'manifestJson': '{}',
    'markdown': Uint8List.fromList([10]),
    'legacyMetadata': Uint8List.fromList([20]),
    'preparedFrom': 'room_transaction_snapshot',
    'archive': archive,
    'archiveByteLength': archive.length,
    'archiveSha256': badBackup ? 'b' * 64 : hash,
    'backupName': 'group-$hash.zip',
    'restoreSessionId': 'r-$hash',
    'isolated_empty_restore_scope': true,
  };
  setUp(() {
    calls.clear();
    badBackup = false;
    activated = false;
    updateActive = false;
    failNextUpdateWrite = false;
    failNextInitialWrite = false;
    missingUpdatedCandidate = false;
    missingInitialCandidate = false;
    alternatePreparedCommit = null;
    SharedPreferences.setMockInitialValues({});
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call.method);
          if (call.method == 'groupPrepareNoteUpdateFromNote') updateActive = true;
          final args = call.arguments is Map ? call.arguments as Map : {};
          final versionTwo = call.method == 'groupPrepareNoteUpdateFromNote' ||
              (call.method == 'groupWriteNoteCandidate' && updateActive) ||
              (call.method == 'groupReadNoteCandidate' &&
                  args['commitSha256'] == updatedCommit);
          if (call.method == 'groupWriteNoteCandidate' &&
              !updateActive && failNextInitialWrite) {
            failNextInitialWrite = false;
            throw PlatformException(code: 'GROUP_WRITE_UNCERTAIN');
          }
          if (call.method == 'groupWriteNoteCandidate' &&
              updateActive && failNextUpdateWrite) {
            failNextUpdateWrite = false;
            throw PlatformException(code: 'GROUP_WRITE_UNCERTAIN');
          }
          if (call.method == 'groupReadNoteCandidate' &&
              args['commitSha256'] == commit && missingInitialCandidate) {
            throw PlatformException(code: 'GROUP_CANDIDATE_MISSING');
          }
          if (call.method == 'groupReadNoteCandidate' &&
              args['commitSha256'] == updatedCommit && missingUpdatedCandidate) {
            throw PlatformException(code: 'GROUP_CANDIDATE_MISSING');
          }
          final output = receipt(versionTwo: versionTwo);
          if (call.method == 'groupPrepareNoteUpdateFromNote' &&
              alternatePreparedCommit != null) {
            output['candidateCommitSha256'] = alternatePreparedCommit;
          }
          return output;
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null),
  );
  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(
      const MaterialApp(
        home: WorkspaceGroupPage(
          nativeId: id,
          title: '真实笔记',
          client: WorkspaceGroupClient(channel: channel),
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  Future<void> tap(WidgetTester tester, String text) async {
    await tester.ensureVisible(find.text(text));
    await tester.tap(find.text(text));
    await tester.pumpAndSettle();
  }

  Future<void> publish(WidgetTester tester) async {
    await tap(tester, '1. 读取当前笔记');
    await tap(tester, '2. 创建候选副本');
    await tap(tester, '确认');
  }

  testWidgets(
    'opening is read only and cancelling confirmation does not write',
    (tester) async {
      await open(tester);
      expect(calls, isEmpty);
      await tap(tester, '1. 读取当前笔记');
      await tap(tester, '2. 创建候选副本');
      await tap(tester, '返回');
      expect(calls, ['groupPrepareFromNote']);
    },
  );
  testWidgets('each write is confirmed and recovery reopens actual directory', (
    tester,
  ) async {
    await open(tester);
    await publish(tester);
    await tap(tester, '3. 保存 ZIP 备份');
    await tap(tester, '确认');
    await tap(tester, '4. 恢复到独立目录');
    await tap(tester, '确认');
    expect(calls, [
      'groupPrepareFromNote',
      'groupWriteNoteCandidate',
      'groupReadNoteCandidate',
      'groupExportNoteBackup',
      'groupRestoreNoteBackup',
      'groupReadRestoredNoteCandidate',
    ]);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate', 'groupReadRestoredNoteCandidate']);
    expect(find.textContaining('ZIP 哈希一致'), findsOneWidget);
  });
  testWidgets('wrong backup bytes never enable restore', (tester) async {
    await open(tester);
    await publish(tester);
    badBackup = true;
    await tap(tester, '3. 保存 ZIP 备份');
    await tap(tester, '确认');
    final button = tester.widget<OutlinedButton>(
      find.widgetWithText(OutlinedButton, '4. 恢复到独立目录'),
    );
    expect(button.onPressed, isNull);
    expect(calls, isNot(contains('groupRestoreNoteBackup')));
  });
  test('receipt cannot claim business authority', () async {
    activated = true;
    expect(
      const WorkspaceGroupClient(
        channel: channel,
      ).call('groupReadNoteCandidate', {}, id),
      throwsFormatException,
    );
  });
  testWidgets('committed gen1 copy can produce and reopen generation 2', (tester) async {
    await open(tester);
    await publish(tester);
    await tap(tester, '1. 读取当前笔记');
    expect(calls.last, 'groupPrepareNoteUpdateFromNote');
    await tap(tester, '2. 发布更新候选');
    await tap(tester, '确认');
    expect(calls.sublist(calls.length - 2),
        ['groupWriteNoteCandidate', 'groupReadNoteCandidate']);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate']);
  });
  test('generation 2 receipt must have a matching scope and generation', () async {
    updateActive = true;
    final result = await const WorkspaceGroupClient(channel: channel)
        .call('groupReadNoteCandidate', {'commitSha256': updatedCommit}, id, commit: updatedCommit);
    expect(result['generation'], 2);
  });


  testWidgets('unknown write keeps parent locator and pending hash; restart checks completed file', (tester) async {
    await open(tester);
    await publish(tester);
    await tap(tester, '1. 读取当前笔记');
    failNextUpdateWrite = true; // Provider might have published before losing its ACK.
    await tap(tester, '2. 发布更新候选');
    await tap(tester, '确认');
    final prefs = await SharedPreferences.getInstance();
    const indexKey = 'omniflow_group_copy_locators_v1';
    var index = jsonDecode(prefs.getString(indexKey)!) as Map;
    expect((index[id] as Map)['commit'], commit);
    expect((index[id] as Map)['pendingCommit'], updatedCommit);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate', 'groupReadNoteCandidate']);
    index = jsonDecode((await SharedPreferences.getInstance()).getString(indexKey)!) as Map;
    expect((index[id] as Map)['commit'], updatedCommit);
    expect((index[id] as Map).containsKey('pendingCommit'), isFalse);
    expect(find.textContaining('已重新核验上次中断'), findsOneWidget);
  });

  testWidgets('incomplete candidate is never promoted or automatically rewritten on restart', (tester) async {
    await open(tester);
    await publish(tester);
    await tap(tester, '1. 读取当前笔记');
    failNextUpdateWrite = true;
    await tap(tester, '2. 发布更新候选');
    await tap(tester, '确认');
    missingUpdatedCandidate = true;
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate', 'groupReadNoteCandidate']);
    expect(calls, isNot(contains('groupWriteNoteCandidate')));
    final prefs = await SharedPreferences.getInstance();
    final index = jsonDecode(prefs.getString('omniflow_group_copy_locators_v1')!) as Map;
    expect((index[id] as Map)['commit'], commit);
    expect((index[id] as Map)['pendingCommit'], updatedCommit);
    expect(find.textContaining('存在待恢复的候选副本'), findsOneWidget);
  });

  testWidgets('malformed pending locator cannot issue any SAF read or write', (tester) async {
    SharedPreferences.setMockInitialValues({
      'omniflow_group_copy_locators_v1': jsonEncode({
        id: {'commit': commit, 'pendingCommit': 'not-a-sha'},
      }),
    });
    await open(tester);
    expect(calls, isEmpty);
    expect(find.textContaining('Invalid candidate locator'), findsNothing);
    expect(find.textContaining('本步骤未确认完成'), findsOneWidget);
  });

  testWidgets('first generation unknown receipt is verified without a parent on restart', (tester) async {
    await open(tester);
    await tap(tester, '1. 读取当前笔记');
    failNextInitialWrite = true;
    await tap(tester, '2. 创建候选副本');
    await tap(tester, '确认');
    final prefs = await SharedPreferences.getInstance();
    const indexKey = 'omniflow_group_copy_locators_v1';
    var index = jsonDecode(prefs.getString(indexKey)!) as Map;
    expect((index[id] as Map)['commit'], isNull);
    expect((index[id] as Map)['pendingCommit'], commit);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate']);
    index = jsonDecode((await SharedPreferences.getInstance()).getString(indexKey)!) as Map;
    expect((index[id] as Map)['commit'], commit);
    expect((index[id] as Map).containsKey('pendingCommit'), isFalse);
    expect(find.textContaining('已重新核验上次中断'), findsOneWidget);
  });

  testWidgets('incomplete first generation remains pending without a false parent', (tester) async {
    await open(tester);
    await tap(tester, '1. 读取当前笔记');
    failNextInitialWrite = true;
    await tap(tester, '2. 创建候选副本');
    await tap(tester, '确认');
    missingInitialCandidate = true;
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    calls.clear();
    await open(tester);
    expect(calls, ['groupReadNoteCandidate']);
    expect(calls, isNot(contains('groupWriteNoteCandidate')));
    final prefs = await SharedPreferences.getInstance();
    final index = jsonDecode(prefs.getString('omniflow_group_copy_locators_v1')!) as Map;
    expect((index[id] as Map)['commit'], isNull);
    expect((index[id] as Map)['pendingCommit'], commit);
    expect(find.textContaining('存在待恢复的候选副本'), findsOneWidget);
  });


  testWidgets('a different candidate cannot erase unresolved pending recovery evidence', (tester) async {
    await open(tester);
    await publish(tester);
    await tap(tester, '1. 读取当前笔记');
    failNextUpdateWrite = true;
    await tap(tester, '2. 发布更新候选');
    await tap(tester, '确认');
    alternatePreparedCommit = 'c' * 64;
    await tap(tester, '1. 读取当前笔记');
    final writesBefore = calls.where((x) => x == 'groupWriteNoteCandidate').length;
    await tap(tester, '2. 发布更新候选');
    await tap(tester, '确认');
    expect(calls.where((x) => x == 'groupWriteNoteCandidate').length, writesBefore);
    final prefs = await SharedPreferences.getInstance();
    final index = jsonDecode(prefs.getString('omniflow_group_copy_locators_v1')!) as Map;
    expect((index[id] as Map)['commit'], commit);
    expect((index[id] as Map)['pendingCommit'], updatedCommit);
  });

}
