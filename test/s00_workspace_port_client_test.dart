import 'dart:typed_data';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/s00_workspace_port_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const ch = MethodChannel('dev.omniflow/documents.v1');
  const target = S00WorkspaceTarget(
    module: 'info', nativeId: 'source-1',
    logicalPath: 'Config/info-sources.json', sourceRevision: 12,
    sourceHash: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
    formatVersion: 'info.v1',
  );
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  Map<String, Object?> receipt([String state = 'staged']) => {
    'protocolVersion': 1,
    'protocolFormat': s00WorkspaceProtocolFormat,
    'authorityActivated': false,
    'providerCasGuaranteed': false,
    'authorityState': 'staged',
    'state': state,
  };
  tearDown(() => messenger.setMockMethodCallHandler(ch, null));

  test('target preserves stable domain identity and source hash', () {
    final wire = target.toWire();
    expect(wire.keys.length, 6);
    expect(wire['nativeId'], 'source-1');
    expect(wire['sourceRevision'], 12);
    expect(wire['sourceHash'], 'a' * 64);
  });

  test('every frozen S00 v1 method has matching Dart caller', () async {
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(ch, (call) async {
      calls.add(call); return receipt();
    });
    const api = S00WorkspacePortClient();
    await api.grantStatus();
    await api.inspect(target);
    await api.stage(target, Uint8List.fromList([1, 2, 3]));
    await api.commitObservedHead(target,
      contentSha256: 'b' * 64, confirmed: true);
    await api.readVerified(target);
    await api.reconcile(target);
    await api.prepareNextEpoch(target,
      expectedHeadSha256: 'b' * 64, confirmed: true);
    await api.listArchive(target, limit: 5);
    await api.readHistoricalVersion(target, epoch: 2, localGeneration: 1);
    await api.inspectRecovery(target);
    await api.preserveEvidence(target, kind: 'stable',
      expectedObservedSha256: 'a' * 64, confirmed: true);
    await api.restoreStable(target,
      expectedHeadSha256: 'b' * 64, confirmed: true);
    await api.dismissPending(target, kind: 'evidence',
      expectedPendingSha256: 'c' * 64, confirmed: true);
    expect(calls.map((c) => c.method).toSet().length, 13);
    expect((calls[2].arguments as Map)['content'], isA<Uint8List>());
    expect((calls[8].arguments as Map)['epoch'], 2);
    expect((calls[10].arguments as Map)['confirmed'], true);
  });

  test('wrong protocol or fake file_primary receipt fails closed', () async {
    for (final bad in [
      {'protocolVersion': 2},
      {'protocolFormat': 'not-v1'},
      {'authorityActivated': true},
      {'providerCasGuaranteed': true},
      {'authorityState': 'file_primary'},
    ]) {
      messenger.setMockMethodCallHandler(ch,
          (call) async => {...receipt(), ...bad});
      await expectLater(const S00WorkspacePortClient().grantStatus(),
          throwsFormatException);
    }
  });

  test('permission error is not hidden by adapter', () async {
    messenger.setMockMethodCallHandler(ch, (call) async {
      throw PlatformException(code: 'PERMISSION_REVOKED');
    });
    await expectLater(const S00WorkspacePortClient().inspectRecovery(target),
        throwsA(isA<PlatformException>().having(
            (error) => error.code, 'code', 'PERMISSION_REVOKED')));
  });
}
