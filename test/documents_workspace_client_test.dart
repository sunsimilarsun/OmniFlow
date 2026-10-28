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
        'inspectNoteOrphan' => {
          'state': 'untracked_candidate',
          'observedSha256': 'a' * 64, 'authority': 'none',
          'sourceRevisionChecked': false, 'deletionAllowed': false,
        },
        'preserveNoteOrphan' => {
          'state': 'evidence_preserved',
          'copySha256': 'a' * 64, 'originalFileRetained': true,
          'resolvedConflict': false, 'authority': 'none',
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
        'listPortableNoteCatalog' => {
          'state': 'candidate_catalog_only',
          'authority': 'none',
          'items': <Map<String, Object?>>[],
          'total': 0, 'hasMore': false, 'nextCursor': null,
          'snapshotDigest': List<String>.filled(64, 'a').join(),
        },
        'createPrimaryNote' => {
          'state': 'file_primary', 'authority': 'file',
          'itemId': '550e8400-e29b-41d4-a716-446655440000',
          'revision': 1, 'commitSha256': List<String>.filled(64, 'c').join(),
        },
        'readPrimaryNote' => {
          'state': 'file_primary', 'authority': 'file',
          'itemId': '550e8400-e29b-41d4-a716-446655440000',
          'revision': 1, 'commitSha256': List<String>.filled(64, 'c').join(),
          'title': '文件笔记', 'body': '# 文件正文',
          'metadata': {'tags': ['教程'], 'updatedAt': 1000},
        },
        'listPrimaryNotes' => {
          'state': 'file_primary_catalog', 'authority': 'file',
          'items': <Map<String, Object?>>[], 'total': 0,
          'hasMore': false, 'nextCursor': null,
        },
        'updatePrimaryNote' => {
          'state': 'file_primary', 'authority': 'file',
          'itemId': '550e8400-e29b-41d4-a716-446655440000',
          'revision': 2, 'commitSha256': List<String>.filled(64, 'd').join(),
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

  test('file-only catalog transmits page cursor without a Room query', () async {
    const client = DocumentsWorkspaceClient();
    final cursor = List<String>.filled(64, 'a').join() +
        ':550e8400-e29b-41d4-a716-446655440000';
    final page = await client.listPortableNoteCatalog(cursor: cursor, limit: 5);
    expect(page['authority'], 'none');
    expect(calls.map((call) => call.method), ['listPortableNoteCatalog']);
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['cursor'], cursor);
    expect(args['limit'], 5);
  });

  test('file-first note creation uses caller-stable UUID and timestamp', () async {
    const client = DocumentsWorkspaceClient();
    final reply = await client.createPrimaryNote(
      itemId: '550e8400-e29b-41d4-a716-446655440000',
      createdAt: 1000, title: '文件笔记', body: '# 文件正文', tags: ['教程']);
    expect(reply['authority'], 'file');
    expect(calls.single.method, 'createPrimaryNote');
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['createdAt'], 1000);
    expect(args['title'], '文件笔记');
    expect(args['tags'], ['教程']);
  });

  test('file-primary listing and reading do not call B05 Room', () async {
    const client = DocumentsWorkspaceClient();
    final listed = await client.listPrimaryNotes(limit: 10);
    final opened = await client.readPrimaryNote(
      '550e8400-e29b-41d4-a716-446655440000');
    expect(listed['authority'], 'file');
    expect(opened['body'], '# 文件正文');
    expect(calls.map((x) => x.method), ['listPrimaryNotes', 'readPrimaryNote']);
  });

  test('file-primary update carries exact expected commit hash and archive', () async {
    const client = DocumentsWorkspaceClient();
    final hash = List<String>.filled(64, 'c').join();
    final response = await client.updatePrimaryNote(
      itemId: '550e8400-e29b-41d4-a716-446655440000',
      expectedRevision: 1, expectedCommitSha256: hash,
      updatedAt: 2000, title: '更新', body: '正文', tags: ['教程'],
      archived: true);
    expect(response['revision'], 2);
    final args = Map<String, Object?>.from(calls.single.arguments as Map);
    expect(args['expectedCommitSha256'], hash);
    expect(args['expectedRevision'], 1);
    expect(args['archived'], true);
  });

  test('untracked Markdown inspection is read-only and uses stable ID', () async {
    const client = DocumentsWorkspaceClient();
    const id = '00000000-0000-0000-0000-000000000001';
    const name = 'note-00000000-0000-0000-0000-000000000001-migration-r7-aaaaaaaaaaaa.md';
    final report = await client.inspectNoteOrphan(id, name);
    expect(report['authority'], 'none');
    expect(report['deletionAllowed'], isFalse);
    expect(calls.single.method, 'inspectNoteOrphan');
    expect((calls.single.arguments as Map)['candidateName'], name);
  });

  test('orphan evidence copy requires confirmation and exact observed SHA', () async {
    const client = DocumentsWorkspaceClient();
    const id = '00000000-0000-0000-0000-000000000001';
    const name = 'note-00000000-0000-0000-0000-000000000001-migration-r7-aaaaaaaaaaaa.md';
    final report = await client.preserveNoteOrphan(
      id, name, expectedObservedSha256: 'a' * 64, confirmed: true);
    expect(report['state'], 'evidence_preserved');
    expect(report['originalFileRetained'], isTrue);
    expect(report['resolvedConflict'], isFalse);
    final args = calls.single.arguments as Map;
    expect(args['expectedObservedSha256'], 'a' * 64);
    expect(args['confirmed'], isTrue);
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
}
