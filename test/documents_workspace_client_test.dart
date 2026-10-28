import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/documents_workspace_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return switch (call.method) {
        'status' => {'state': 'available', 'exportedCount': 2, 'pendingCount': 0},
        'workspaceListSnapshot' => {'authorityState': 'staged',
          'headSha256': List<String>.filled(64, 'a').join(),
          'pendingRecovery': true},
        'workspaceInspectRecovery' => {'epoch': 1, 'totalIssues': 1,
          'inventorySha256': List<String>.filled(64, 'b').join(),
          'items': <Object?>[]},
        'workspacePreserveRecoveryEvidence' => {'state': 'evidence_preserved',
          'originalRetained': true, 'authorityActivated': false},
        'workspaceAcknowledgeResolvedPending' =>
          {'state': 'pending_acknowledged', 'authorityActivated': false},
        'workspaceArchiveHistory' =>
          {'state': 'epoch_archived', 'immutableOriginalsRetained': true,
            'authorityActivated': false},

        'chooseTree' => {'state': 'picker_opened'},
        'publishNote' => {'state': 'synced', 'name': 'note-test.md'},
        'publishCopy' => {'state': 'copied', 'name': 'note-test-copy.md'},
        'inspectNote' => {
          'name': 'note-test.md', 'text': 'external edit', 'externallyChanged': true,
        },
        'stageNoteMigration' => {
          'state': 'candidate_only', 'schema': 'note.v2',
          'name': 'note-id-migration-r4-hash.md',
        },
        'inspectNoteMigration' => {
          'state': 'pending_verified', 'sourceState': 'current',
        },
        'scanNoteMigrationCandidates' => {
          'state': 'scanned', 'untrackedCount': 1,
        },
        'recoverStagedNoteMigration' => {
          'state': 'candidate_only', 'recovered': true,
        },
        'previewPortableNote' => {
          'state': 'file_preview_unverified', 'authority': 'none',
          'title': '旧笔记', 'body': 'Markdown 内容', 'metadata': <String, Object?>{},
          'attested': false,
        },
        'attestNoteCandidate' => {
          'state': 'attested_candidate', 'authority': 'none',
          'file': 'note-id-attest-r1-abcd.json',
        },
        'commitNoteCandidate' => {
          'state': 'candidate_head_only', 'generation': 2,
          'authority': 'none', 'unchanged': false,
        },
        'inspectCandidateCommit' => {
          'state': 'candidate_head_only', 'generation': 2,
          'authority': 'none', 'revision': 5,
        },
        _ => throw PlatformException(code: 'NO_SUCH_METHOD'),
      };
    });
  });

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('status is separate from Room and does not request SAF automatically', () async {
    const client = DocumentsWorkspaceClient();
    expect((await client.status())['state'], 'available');
    expect(calls.single.method, 'status');
  });

  test('publish sends stable item identity, revision and exact Markdown bytes', () async {
    const client = DocumentsWorkspaceClient();
    final result = await client.publishNote(
      itemId: '00000000-0000-0000-0000-000000000001',
      revision: 4, format: 'markdown', body: '# 标题\n\n- 内容',
    );
    expect(result['state'], 'synced');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['revision'], 4);
    expect(args['format'], 'markdown');
    expect(args['body'], '# 标题\n\n- 内容');
  });

  test('conflict preview never writes by itself', () async {
    const client = DocumentsWorkspaceClient();
    final value = await client.inspectNote('00000000-0000-0000-0000-000000000001');
    expect(value['externallyChanged'], isTrue);
    expect(calls.map((c) => c.method), ['inspectNote']);
  });

  test('v2 candidate sends B05 metadata and body checksum without Room writes', () async {
    const client = DocumentsWorkspaceClient();
    final metadata = <String, Object?>{
      'kind': 'note', 'bodyFormat': 'markdown', 'createdAt': 1,
      'updatedAt': 2, 'favorite': false, 'inboxPending': true,
      'tags': <String>['教学'], 'sources': const [], 'relations': const [],
    };
    final result = await client.stageNoteMigration(
      itemId: '00000000-0000-0000-0000-000000000001',
      revision: 4, title: '教学计划', body: '# 内容',
      expectedBodyHash: List<String>.filled(64, 'a').join(), metadata: metadata,
    );
    expect(result['state'], 'candidate_only');
    expect(calls.map((x) => x.method), ['stageNoteMigration']);
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['revision'], 4);
    expect(args['expectedBodyHash'], List<String>.filled(64, 'a').join());
    expect((args['metadata'] as Map)['tags'], ['教学']);
  });

  test('recovery inspection is read-only and passes live source revision', () async {
    const client = DocumentsWorkspaceClient();
    final id = '00000000-0000-0000-0000-000000000001';
    final inspected = await client.inspectNoteMigration(id,
      currentRevision: 4, currentBodyHash: List<String>.filled(64, 'a').join());
    final scanned = await client.scanNoteMigrationCandidates(id);
    expect(inspected['state'], 'pending_verified');
    expect(scanned['untrackedCount'], 1);
    expect(calls.map((x) => x.method),
        ['inspectNoteMigration', 'scanNoteMigrationCandidates']);
    final args = Map<String, Object?>.from(calls.first.arguments as Map);
    expect(args['currentRevision'], 4);
    expect(args['currentBodyHash'], List<String>.filled(64, 'a').join());
  });

  test('recovery transmits both current source identity constraints', () async {
    const client = DocumentsWorkspaceClient();
    final sha = List<String>.filled(64, 'b').join();
    final result = await client.recoverStagedNoteMigration(
      '00000000-0000-0000-0000-000000000001',
      currentRevision: 7, currentBodyHash: sha,
    );
    expect(result['recovered'], isTrue);
    expect(calls.single.method, 'recoverStagedNoteMigration');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['currentRevision'], 7);
    expect(args['currentBodyHash'], sha);
  });

  test('portable reader needs no private Room arguments or auto write', () async {
    const client = DocumentsWorkspaceClient();
    final id = '00000000-0000-0000-0000-000000000001';
    final result = await client.previewPortableNote(id);
    expect(result['title'], '旧笔记');
    expect(result['authority'], 'none');
    expect(calls.map((call) => call.method), ['previewPortableNote']);
    expect((calls.single.arguments as Map)['itemId'], id);
  });

  test('attestation needs explicit current revision and body hash', () async {
    const client = DocumentsWorkspaceClient();
    final hash = List<String>.filled(64, 'b').join();
    final result = await client.attestNoteCandidate(
      '00000000-0000-0000-0000-000000000001',
      currentRevision: 8, currentBodyHash: hash);
    expect(result['state'], 'attested_candidate');
    expect(result['authority'], 'none');
    expect(calls.single.method, 'attestNoteCandidate');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['currentRevision'], 8);
    expect(args['currentBodyHash'], hash);
  });

  test('candidate commit is explicit and cannot invent Room version', () async {
    const client = DocumentsWorkspaceClient();
    final hash = List<String>.filled(64, 'c').join();
    final committed = await client.commitNoteCandidate(
      '00000000-0000-0000-0000-000000000001',
      currentRevision: 5, currentBodyHash: hash);
    expect(committed['generation'], 2);
    expect(committed['authority'], 'none');
    expect(calls.single.method, 'commitNoteCandidate');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['currentRevision'], 5);
    expect(args['currentBodyHash'], hash);
  });

  test('portable candidate history can be inspected without Room', () async {
    const client = DocumentsWorkspaceClient();
    final head = await client.inspectCandidateCommit(
      '00000000-0000-0000-0000-000000000001');
    expect(head['state'], 'candidate_head_only');
    expect(head['authority'], 'none');
    expect(calls.map((call) => call.method), ['inspectCandidateCommit']);
  });

  test('native SAF failures propagate rather than becoming success', () async {
    messenger.setMockMethodCallHandler(channel, (_) async {
      throw PlatformException(code: 'EXTERNAL_EDIT_CONFLICT');
    });
    const client = DocumentsWorkspaceClient();
    await expectLater(
      client.publishNote(itemId: '00000000-0000-0000-0000-000000000001',
          revision: 2, format: 'markdown', body: 'text'),
      throwsA(isA<PlatformException>().having((e) => e.code, 'code',
          'EXTERNAL_EDIT_CONFLICT')),
    );
  });
  test('recovery inventory only reads S00 target and bounded requested epoch', () async {
    const client = DocumentsWorkspaceClient();
    final target = <String, Object?>{
      'module': 'b05', 'nativeId': 'stable-note-id',
      'logicalPath': 'Notes/note.md', 'sourceRevision': 3,
      'sourceHash': List<String>.filled(64, 'a').join(),
      'formatVersion': 'note.v2',
    };
    await client.workspaceListSnapshot(target);
    await client.workspaceInspectRecovery(target, epoch: 2, offset: 24);
    expect(calls.map((v) => v.method),
        ['workspaceListSnapshot', 'workspaceInspectRecovery']);
    final inspected = Map<String, Object?>.from(calls.last.arguments as Map);
    expect(inspected['epoch'], 2);
    expect(inspected['offset'], 24);
    expect(inspected['nativeId'], 'stable-note-id');
    expect(inspected.containsKey('confirmed'), false);
  });

  test('evidence copy requires observed inventory and full content digest', () async {
    const client = DocumentsWorkspaceClient();
    final a = List<String>.filled(64, 'a').join();
    final b = List<String>.filled(64, 'b').join();
    final target = <String, Object?>{
      'module': 'b05', 'nativeId': 'id',
      'logicalPath': 'Notes/note.md', 'sourceRevision': 3,
      'sourceHash': a, 'formatVersion': 'note.v2',
    };
    final receipt = await client.workspacePreserveRecoveryEvidence(
      target, epoch: 2, sourceKind: 'STAGE_BLOB',
      sourceName: 'data-r3-' + a + '.blob',
      expectedInventorySha256: b, expectedSourceSha256: a,
    );
    expect(receipt['authorityActivated'], false);
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['confirmed'], true);
    expect(args['expectedInventorySha256'], b);
    expect(args['expectedSourceSha256'], a);
    expect(args['sourceKind'], 'STAGE_BLOB');
  });

  test('archive and pending ack are explicit, never file-primary', () async {
    const client = DocumentsWorkspaceClient();
    final a = List<String>.filled(64, 'a').join();
    final target = <String, Object?>{
      'module': 'b05', 'nativeId': 'id',
      'logicalPath': 'Notes/note.md', 'sourceRevision': 256,
      'sourceHash': a, 'formatVersion': 'note.v2',
    };
    final archived = await client.workspaceArchiveHistory(
        target, expectedHeadSha256: a);
    final ack = await client.workspaceAcknowledgeResolvedPending(
        target, expectedHeadSha256: a);
    expect(archived['authorityActivated'], false);
    expect(ack['authorityActivated'], false);
    expect(calls.map((v) => v.method), [
      'workspaceArchiveHistory', 'workspaceAcknowledgeResolvedPending']);
    for (final call in calls) {
      final args = Map<String, Object?>.from(call.arguments as Map);
      expect(args['expectedHeadSha256'], a);
      expect(args['confirmed'], true);
    }
  });

}
