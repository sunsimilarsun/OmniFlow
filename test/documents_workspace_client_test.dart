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
