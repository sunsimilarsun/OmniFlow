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
  });
}
