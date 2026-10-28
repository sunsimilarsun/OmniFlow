import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/documents_workspace_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('fresh file-primary Notes preserve exact channel parameters', () async {
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return <String, Object?>{'state': 'file_primary', 'authority': 'file'};
    });
    const client = DocumentsWorkspaceClient(channel: channel);
    await client.status();
    await client.chooseTree();
    await client.createPrimaryNote(itemId: 'a-id',
      createdAt: 123, title: '标题', body: '正文', tags: const ['数学']);
    await client.readPrimaryNote('a-id');
    await client.listPrimaryNotes(cursor: 'cursor-a', limit: 5);
    await client.searchPrimaryNotes(
        query: '二次函数', cursor: 'cursor-b', limit: 4);
    await client.updatePrimaryNote(
      itemId: 'a-id', expectedRevision: 2, expectedCommitSha256: 'head',
      updatedAt: 124, title: '新标题', body: '新正文',
      tags: const ['代数'], archived: true);
    expect(calls.map((c) => c.method), [
      'status', 'chooseTree', 'createPrimaryNote', 'readPrimaryNote',
      'listPrimaryNotes', 'searchPrimaryNotes', 'updatePrimaryNote',
    ]);
    expect((calls[2].arguments as Map)['tags'], ['数学']);
    expect((calls[3].arguments as Map)['itemId'], 'a-id');
    expect((calls[4].arguments as Map)['cursor'], 'cursor-a');
    expect((calls[5].arguments as Map)['query'], '二次函数');
    expect((calls[6].arguments as Map)['expectedCommitSha256'], 'head');
    expect((calls[6].arguments as Map)['archived'], isTrue);
  });

  test('malformed native response fails closed', () async {
    messenger.setMockMethodCallHandler(channel, (call) async => null);
    await expectLater(const DocumentsWorkspaceClient(channel: channel).status(),
        throwsA(isA<FormatException>()));
  });

  test('retired migration command is not emulated by Dart', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'stageNoteMigration') {
        throw PlatformException(code: 'FEATURE_REMOVED');
      }
      return const {'state': 'file_primary'};
    });
    await expectLater(
      const DocumentsWorkspaceClient(channel: channel).call('stageNoteMigration'),
      throwsA(isA<PlatformException>().having(
        (error) => error.code, 'code', 'FEATURE_REMOVED')),
    );
  });
}
