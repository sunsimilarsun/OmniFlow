import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/s00_recovery_actions_panel.dart';
import 'package:omniflow/src/content/s00_workspace_port_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  testWidgets('storage recovery panel starts read-only', (tester) async {
    final called = <String>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      called.add(call.method);
      return {'protocolVersion': 1, 'protocolFormat': s00WorkspaceProtocolFormat,
        'authorityActivated': false, 'providerCasGuaranteed': false,
        'state': 'recovery_inspection', 'candidates': [],
        'pendingProofs': [], 'actions': []};
    });
    await tester.pumpWidget(const MaterialApp(home: Scaffold(
      body: S00RecoveryActionsPanel(target: S00WorkspaceTarget(
        module: 'info', nativeId: 'source-a',
        logicalPath: 'Config/info-sources.json',
        sourceRevision: 1, sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        formatVersion: 'info.v1',
      )),
    )));
    await tester.pumpAndSettle();
    expect(called, ['workspaceInspectRecovery']);
    expect(find.textContaining('不会删除'), findsOneWidget);
  });  testWidgets('orphan evidence requires a separate user confirmation',
      (tester) async {
    final actions = <MethodCall>[];
    messenger.setMockMethodCallHandler(channel, (call) async {
      actions.add(call);
      return {
        'protocolVersion': 1,
        'protocolFormat': s00WorkspaceProtocolFormat,
        'authorityActivated': false, 'providerCasGuaranteed': false,
        'state': call.method == 'workspacePreserveEvidence'
            ? 'evidence_preserved' : 'recovery_inspection',
        'candidateCount': 1,
        'candidates': [
          {'epoch': 1, 'name': 'data-r1-' + 'a' * 64 + '.blob',
           'observedSha256': 'a' * 64, 'state': 'orphan_unlinked',
           'preservationAllowed': true},
        ],
        'pendingProofs': [], 'actions': ['preserve_evidence'],
      };
    });
    await tester.pumpWidget(const MaterialApp(home: Scaffold(
      body: S00RecoveryActionsPanel(target: S00WorkspaceTarget(
        module: 'info', nativeId: 'source-a',
        logicalPath: 'Config/info-sources.json',
        sourceRevision: 1,
        sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        formatVersion: 'info.v1',
      )),
    )));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byTooltip('创建保全证据副本'));
    await tester.tap(find.byTooltip('创建保全证据副本'));
    await tester.pumpAndSettle();
    expect(actions.length, 1);
    expect(find.text('保全原始证据'), findsOneWidget);
    await tester.tap(find.text('确认'));
    await tester.pumpAndSettle();
    final copied = actions.where(
        (call) => call.method == 'workspacePreserveEvidence').toList();
    expect(copied.length, 1);
    expect((copied.single.arguments as Map)['confirmed'], isTrue);
    expect((copied.single.arguments as Map)['expectedObservedSha256'],
        'a' * 64);
  });


}
