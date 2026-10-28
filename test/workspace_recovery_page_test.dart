import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/workspace_recovery_page.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final events = <MethodCall>[];
  final sha = List<String>.filled(64, 'a').join();

  setUp(() {
    events.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      events.add(call);
      final safe = <String, Object?>{
        'protocolVersion': 1,
        'protocolFormat': 'omniflow.workspace-port.v1',
        'authorityState': 'staged',
        'authorityActivated': false,
        'providerCasGuaranteed': false,
      };
      return switch (call.method) {
        'workspaceInspectRecovery' => {
          ...safe,
          'state': 'recovery_inspection',
          'stableFilePresent': true,
          'stableObservedSha256': sha,
          'headSha256': sha,
          'candidateCount': 0,
          'orphanPreviewCount': 0,
          'malformedPreviewCount': 0,
          'actions': ['preserve_evidence'],
          'pendingProofs': <Map<String, Object?>>[],
          'candidates': <Map<String, Object?>>[],
        },
        'workspaceListArchive' => {
          ...safe, 'state': 'archive_inventory',
          'items': <Map<String, Object?>>[], 'nextCursor': null,
        },
        'workspacePreserveEvidence' => {
          ...safe, 'state': 'evidence_preserved',
        },
        _ => throw PlatformException(code: 'INVALID_INPUT'),
      };
    });
  });

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('recovery UI does not scan SAF or mutate during first frame',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: WorkspaceRecoveryPage()));
    expect(find.text('S00 文件冲突恢复'), findsOneWidget);
    expect(events, isEmpty);
  });

  testWidgets('recovery requires original identity and fresh user confirmation',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: WorkspaceRecoveryPage()));
    final fields = find.byType(TextField);
    await tester.enterText(fields.at(0), 'b05');
    await tester.enterText(fields.at(1), '550e8400-e29b-41d4-a716-446655440000');
    await tester.enterText(fields.at(2),
        'Notes/note-550e8400-e29b-41d4-a716-446655440000.md');
    await tester.enterText(fields.at(3), '1');
    await tester.enterText(fields.at(4), sha);
    await tester.enterText(fields.at(5), 'note.v2');
    await tester.scrollUntilVisible(find.text('检查历史、孤儿、待恢复意图'),
        250, scrollable: find.byType(Scrollable).first);
    await tester.tap(find.text('检查历史、孤儿、待恢复意图'));
    await tester.pumpAndSettle();
    expect(events.map((e) => e.method),
        ['workspaceInspectRecovery', 'workspaceListArchive']);
    await tester.scrollUntilVisible(find.text('完整字节保全稳定文件'),
        250, scrollable: find.byType(Scrollable).first);
    await tester.tap(find.text('完整字节保全稳定文件'));
    await tester.pumpAndSettle();
    expect(find.text('取消'), findsOneWidget);
    expect(events.length, 2);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(events.length, 2); // No native write on cancellation.
    await tester.tap(find.text('完整字节保全稳定文件'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('确认执行'));
    await tester.pumpAndSettle();
    expect(events.map((e) => e.method), [
      'workspaceInspectRecovery', 'workspaceListArchive',
      'workspacePreserveEvidence', 'workspaceInspectRecovery',
    ]);
    final args = (events[2].arguments as Map);
    expect(args['kind'], 'stable');
    expect(args['confirmed'], true);
    expect(args['expectedObservedSha256'], sha);
    // Modifying identity/hash after a successful inspection invalidates
    // every previously offered action rather than using a stale snapshot.
    final hashField = find.byWidgetPredicate((widget) => widget is TextField &&
        widget.decoration?.labelText == '源 SHA-256，64位小写');
    await tester.scrollUntilVisible(hashField, -250,
        scrollable: find.byType(Scrollable).first);
    await tester.enterText(hashField, List<String>.filled(64, 'b').join());
    await tester.pumpAndSettle();
    expect(find.text('完整字节保全稳定文件'), findsNothing);
    await tester.scrollUntilVisible(
        find.text('已修改业务身份或来源版本，请重新核对文件。'), 250,
        scrollable: find.byType(Scrollable).first);
    expect(find.text('已修改业务身份或来源版本，请重新核对文件。'),
        findsOneWidget);
    expect(events.length, 4);
  });
}
