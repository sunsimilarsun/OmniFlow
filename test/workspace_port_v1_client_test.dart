import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/content/workspace_port_v1_client.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/documents.v1');
  const target = WorkspaceTargetV1(
    module: 'info', nativeId: 'info-config-v2',
    logicalPath: 'Config/info-sources.json', sourceRevision: 7,
    sourceHash:
        'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
    formatVersion: 'info.v1',
  );

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  test('target identity and original source digest retained', () {
    expect(target.toWire()['nativeId'], 'info-config-v2');
    expect(target.toWire()['sourceRevision'], 7);
    expect(target.toWire()['sourceHash'], 'a' * 64);
    expect(target.toWire()['contractVersion'], workspacePortV1);
  });

  test('recovery review carries version and pagination offset', () async {
    MethodCall? observed;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      observed = call;
      return <String, Object?>{
        'contractVersion': workspacePortV1,
        'authorityActivated': false,
        'providerCasGuaranteed': false,
        'state': 'needs_review',
        'entries': <Map<String, Object?>>[],
      };
    });
    final report = await const WorkspacePortClientV1()
        .inspectRecovery(target, offset: 16);
    expect(observed!.method, 'workspaceInspectRecovery');
    expect((observed!.arguments as Map)['offset'], 16);
    expect(report['state'], 'needs_review');
  });

  test('explicit orphan preservation never claims authority', () async {
    MethodCall? observed;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      observed = call;
      return <String, Object?>{
        'contractVersion': workspacePortV1,
        'authorityActivated': false,
        'providerCasGuaranteed': false,
        'state': 'preserved_copy',
        'conflictResolved': false,
      };
    });
    final result = await const WorkspacePortClientV1().preserveCopy(target,
      segment: 1, artifactName: 'data-r7-' + 'b' * 64 + '.blob',
      expectedSha256: 'b' * 64, confirmed: true);
    expect((observed!.arguments as Map)['confirmed'], isTrue);
    expect((observed!.arguments as Map)['segment'], 1);
    expect(result['conflictResolved'], isFalse);
  });

  test('archive repair and stage retry require explicit fields', () async {
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      return <String, Object?>{
        'contractVersion': workspacePortV1,
        'authorityActivated': false,
        'providerCasGuaranteed': false,
        'state': 'staged',
      };
    });
    const client = WorkspacePortClientV1();
    await client.retryOrphanStage(target,
      segment: 1, artifactName: 'data-r7-' + 'b' * 64 + '.blob',
      expectedSha256: 'b' * 64, confirmed: true);
    await client.repairArchiveAnchor(target,
      segment: 1, expectedParentSha256: 'c' * 64, confirmed: true);
    expect(calls.map((item) => item.method), [
      'workspaceRetryOrphanStage', 'workspaceRepairArchiveAnchor',
    ]);
    expect((calls.last.arguments as Map)['expectedParentSha256'], 'c' * 64);
  });

  test('invalid version or fake file-primary receipt fails closed', () async {
    for (final reply in [
      {'contractVersion': workspacePortV1, 'authorityActivated': true,
        'providerCasGuaranteed': false},
      {'contractVersion': 'wrong', 'authorityActivated': false,
        'providerCasGuaranteed': false},
    ]) {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async => reply);
      await expectLater(const WorkspacePortClientV1().grantStatus(),
          throwsFormatException);
    }
  });

  test('permission revocation passes through as PlatformException', () async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      throw PlatformException(code: 'PERMISSION_REVOKED');
    });
    await expectLater(const WorkspacePortClientV1().inspectRecovery(target),
        throwsA(isA<PlatformException>().having(
            (value) => value.code, 'code', 'PERMISSION_REVOKED')));
  });
}
