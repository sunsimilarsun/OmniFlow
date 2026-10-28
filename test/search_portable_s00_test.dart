import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/services/route_repository.dart';
import 'package:omniflow/src/services/search_portable_capture.dart';
import 'package:omniflow/src/services/search_portable_s00.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

final _digest = List.filled(64, 'a').join();
final _headHash = List.filled(64, 'b').join();

class _Rules implements RuleStore {
  List<RouteRule> current = [
    defaultRules[0],
    defaultRules[1].copyWith(enabled: false),
  ];
  @override Future<List<RouteRule>> load() async => List.of(current);
  @override Future<void> save(List<RouteRule> value) async {
    throw StateError('staging must not write old rule store');
  }
}

class _Appearance implements SearchUiTransport {
  SearchUiPreferences current =
      const SearchUiPreferences(showSourceLabels: false);
  @override Future<SearchUiPreferences> read() async => current;
  @override Future<SearchUiPreferences> write(SearchUiPreferences value) async {
    throw StateError('staging must not write native search preferences');
  }
}

class _Port implements RouterS00StagePort {
  _Port(this.plan);
  RouterStagePlan plan;
  int stageCalls = 0;
  int readCalls = 0;
  Map<String, Object?>? lastStageArguments;
  void Function()? afterStage;
  Object? Function()? stageOverride;
  Object? Function()? readOverride;
  PlatformException? stageError;
  PlatformException? readError;

  @override Future<Object?> stageImmutable(Map<String, Object?> args) async {
    stageCalls++;
    lastStageArguments = args;
    if (stageError != null) throw stageError!;
    afterStage?.call();
    return stageOverride?.call() ?? _stageReceipt(plan);
  }

  @override Future<Object?> readVerified(Map<String, Object?> target) async {
    readCalls++;
    if (readError != null) throw readError!;
    return readOverride?.call() ?? _readReceipt(plan);
  }
}

Map<String, Object?> _receipt(RouterStagePlan plan) => {
  'protocolVersion': 1,
  'protocolFormat': 'omniflow.workspace-port.v1',
  'module': RouterStagePlan.module,
  'nativeId': RouterStagePlan.nativeId,
  'sourceRevision': plan.source.revision,
  'sourceHash': plan.source.sha256,
  'destinationLogicalPath': RouterStagePlan.logicalPath,
  'destinationHash': plan.source.sha256,
  'fileFormatVersion': RouterStagePlan.formatVersion,
  'authorityState': 'staged',
  'checkedAt': 1793176500000,
  'lastErrorCode': null,
  'headSha256': null,
  'generation': null,
  'sourceRevisionChecked': false,
  'authorityActivated': false,
  'providerCasGuaranteed': false,
};

Map<String, Object?> _stageReceipt(RouterStagePlan plan) => {
  ..._receipt(plan),
  'state': 'staged',
  'stageName': 'data-r' + plan.source.revision.toString() + '-' +
      plan.source.sha256 + '.blob',
  'epoch': 1,
  'pendingRecovery': true,
};

Map<String, Object?> _readReceipt(RouterStagePlan plan) => {
  ..._receipt(plan),
  'state': 'observed_bytes',
  'headSha256': _headHash,
  'generation': 1,
  'pendingRecovery': false,
  'content': plan.content,
};

class _Case {
  _Case(this.rules, this.appearance, this.capture, this.candidate, this.plan);
  final _Rules rules;
  final _Appearance appearance;
  final RouterLegacyCapture capture;
  final RouterCaptureCandidate candidate;
  final RouterStagePlan plan;
  late final _Port port = _Port(plan);
  late final RouterS00StageAdapter adapter =
      RouterS00StageAdapter(capture: capture, port: port);
}

Future<_Case> _setup() async {
  final rules = _Rules(), appearance = _Appearance();
  final capture = RouterLegacyCapture(rules: rules, appearance: appearance);
  final candidate = await capture.captureCandidate();
  final plan = RouterStagePlan.prepare(
    candidate: candidate,
    source: RouterStageSource(
      revision: 1, sha256: _digest, durableRevisionAudited: true),
    userConfirmed: true,
    sha256: (bytes) {
      expect(utf8.decode(bytes), candidate.json);
      return _digest; // Stubbed trusted S00 SHA service; no cryptographic test.
    },
  );
  return _Case(rules, appearance, capture, candidate, plan);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('S00 target is exact; never include user credentials or fallback', () async {
    final c = await _setup();
    expect(c.plan.target, {
      'module': 'router',
      'nativeId': 'search-rules',
      'logicalPath': 'Config/search-rules.json',
      'sourceRevision': 1,
      'sourceHash': _digest,
      'formatVersion': 'router.search-rules.v1',
    });
    final args = c.plan.stageArguments;
    expect(args.keys.toSet(), {...c.plan.target.keys, 'content'});
    expect(utf8.decode(args['content'] as Uint8List), c.candidate.json);
    expect(args.containsKey('confirmed'), isFalse);
    expect(args.containsKey('approval'), isFalse);
    expect(args.containsKey('fallbackPackage'), isFalse);
    expect(RouterStagePlan.maxPortableBytes, lessThan(RouterStagePlan.maxS00Bytes));
  });

  test('no user confirmation or durable revision means NO staging', () async {
    final c = await _setup();
    void rejected({
      required bool confirmed, required int revision, required String hash,
      required bool audited, required RouterS00Error code,
    }) {
      expect(() => RouterStagePlan.prepare(
        candidate: c.candidate,
        source: RouterStageSource(revision: revision,
          sha256: hash, durableRevisionAudited: audited),
        userConfirmed: confirmed, sha256: (_) => _digest,
      ), throwsA(isA<RouterS00Failure>().having((e) => e.code, 'code', code)));
    }
    rejected(confirmed: false, revision: 1, hash: _digest,
      audited: true, code: RouterS00Error.confirmationRequired);
    rejected(confirmed: true, revision: 1, hash: _digest,
      audited: false, code: RouterS00Error.unauditedRevision);
    rejected(confirmed: true, revision: 0, hash: _digest,
      audited: true, code: RouterS00Error.invalidSourceRevision);
    rejected(confirmed: true, revision: 1, hash: List.filled(64, 'A').join(),
      audited: true, code: RouterS00Error.invalidSourceDigest);
    rejected(confirmed: true, revision: 1, hash: _headHash,
      audited: true, code: RouterS00Error.sourceDigestMismatch);
    expect(c.port.stageCalls, 0);
  });

  test('explicit stage calls only S00 port; remains legacy authority', () async {
    final c = await _setup();
    final outcome = await c.adapter.stageExplicit(
      candidate: c.candidate, plan: c.plan);
    expect(c.port.stageCalls, 1);
    expect(outcome.observation, RouterS00Observation.stagedPendingRecovery);
    expect(outcome.authorityActivated, isFalse);
    expect(outcome.oldRuleStoreStillPrimary, isTrue);
    expect(outcome.receipt!.authorityActivated, isFalse);
    expect(outcome.receipt!.requiresManualReview, isTrue);
    expect(outcome.receipt!.headSha256, isNull);
    expect(c.port.lastStageArguments!['content'], isA<Uint8List>());
  });

  test('legacy edit before stage blocks all S00 writes', () async {
    final c = await _setup();
    c.rules.current = [defaultRules[2]];
    await expectLater(c.adapter.stageExplicit(
      candidate: c.candidate, plan: c.plan),
      throwsA(isA<RouterS00Failure>().having(
        (e) => e.code, 'code', RouterS00Error.sourceChanged)));
    expect(c.port.stageCalls, 0);
  });

  test('native preference change before stage blocks all S00 writes', () async {
    final c = await _setup();
    c.appearance.current = c.appearance.current.copyWith(
      showSourceLabels: true);
    await expectLater(c.adapter.stageExplicit(
      candidate: c.candidate, plan: c.plan),
      throwsA(isA<RouterS00Failure>().having(
        (e) => e.code, 'code', RouterS00Error.sourceChanged)));
    expect(c.port.stageCalls, 0);
  });

  test('post-stage source edit keeps immutable candidate, returns partial', () async {
    final c = await _setup();
    c.port.afterStage = () => c.rules.current = [defaultRules[2]];
    final result = await c.adapter.stageExplicit(
      candidate: c.candidate, plan: c.plan);
    expect(c.port.stageCalls, 1);
    expect(result.observation, RouterS00Observation.sourceChangedAfterStage);
    expect(result.receipt, isNotNull);
    expect(result.oldRuleStoreStillPrimary, isTrue);
  });

  test('S00 stage receipt wrong identity, hash and protocol fail closed', () async {
    final c = await _setup();
    void rejects(Map<String, Object?> raw, RouterS00Error code) {
      expect(() => RouterS00Receipt.inspectStage(raw, c.plan),
        throwsA(isA<RouterS00Failure>().having((e) => e.code, 'code', code)));
    }
    rejects({..._stageReceipt(c.plan), 'module': 'browser'},
      RouterS00Error.receiptTargetMismatch);
    rejects({..._stageReceipt(c.plan), 'destinationHash': _headHash},
      RouterS00Error.receiptDigestMismatch);
    rejects({..._stageReceipt(c.plan), 'protocolVersion': 2},
      RouterS00Error.malformedReceipt);
    rejects({..._stageReceipt(c.plan), 'state': 'ok'},
      RouterS00Error.receiptNotStaged);
    rejects({..._stageReceipt(c.plan), 'stageName': 'unexpected.blob'},
      RouterS00Error.receiptNotStaged);
    rejects({..._stageReceipt(c.plan), 'epoch': 0},
      RouterS00Error.receiptNotStaged);
  });

  test('S00 cannot claim file_primary, source verification or guaranteed CAS', () async {
    final c = await _setup();
    for (final tamper in [
      <String, Object?>{'authorityState': 'file_primary'},
      <String, Object?>{'authorityActivated': true},
      <String, Object?>{'providerCasGuaranteed': true},
      <String, Object?>{'sourceRevisionChecked': true},
    ]) {
      expect(() => RouterS00Receipt.inspectStage({
        ..._stageReceipt(c.plan), ...tamper,
      }, c.plan),
        throwsA(isA<RouterS00Failure>().having(
          (e) => e.code, 'code', RouterS00Error.unsafeAuthorityClaim)));
    }
  });

  test('S00 conflict and permission states cannot produce a success receipt', () async {
    final c = await _setup();
    for (final state in ['partial', 'conflict', 'permission_lost']) {
      expect(() => RouterS00Receipt.inspectStage({
        ..._stageReceipt(c.plan), 'authorityState': state,
      }, c.plan), throwsA(isA<RouterS00Failure>()));
    }
    expect(() => RouterS00Receipt.inspectStage({
      ..._stageReceipt(c.plan), 'lastErrorCode': 'PERMISSION_REVOKED',
    }, c.plan), throwsA(isA<RouterS00Failure>()));
  });

  test('already_committed is not a G3 success', () async {
    final c = await _setup();
    final r = RouterS00Receipt.inspectStage({
      ..._stageReceipt(c.plan),
      'state': 'already_committed',
      'stageName': null,
      'pendingRecovery': false,
      'headSha256': _headHash,
      'generation': 1,
    }, c.plan);
    expect(r.observation, RouterS00Observation.alreadyObserved);
    expect(r.authorityActivated, isFalse);
  });

  test('S00 readVerified requires bytewise equality and manual head evidence', () async {
    final c = await _setup();
    final read = await c.adapter.reviewObserved(c.plan);
    expect(c.port.readCalls, 1);
    expect(read.observation, RouterS00Observation.observedBytes);
    expect(read.authorityActivated, isFalse);
    expect(read.requiresManualReview, isTrue);
    expect(read.headSha256, _headHash);
    expect(read.destinationHash, _digest);
    expect(read.headSha256, isNot(read.destinationHash));
    c.port.readOverride = () => {
      ..._readReceipt(c.plan),
      'content': Uint8List.fromList([...c.plan.content, 42]),
    };
    await expectLater(c.adapter.reviewObserved(c.plan),
      throwsA(isA<RouterS00Failure>().having(
        (e) => e.code, 'code', RouterS00Error.receiptNotStaged)));
  });

  test('stage/read failures preserve platform error code but never raw message',
      () async {
    final c = await _setup();
    c.port.stageError = PlatformException(
      code: 'PERMISSION_REVOKED', message: 'secret=abcdef');
    await expectLater(c.adapter.stageExplicit(
      candidate: c.candidate, plan: c.plan),
      throwsA(isA<RouterS00Failure>()
        .having((e) => e.code, 'code', RouterS00Error.providerFailure)
        .having((e) => e.providerCode, 'providerCode', 'PERMISSION_REVOKED')
        .having((e) => e.toString().contains('secret'), 'redacted', isFalse)));
    c.port.readError = PlatformException(code: 'UNVERIFIED_OR_CONFLICTED');
    await expectLater(c.adapter.reviewObserved(c.plan),
      throwsA(isA<RouterS00Failure>().having(
        (e) => e.providerCode, 'providerCode', 'UNVERIFIED_OR_CONFLICTED')));
  });

  test('native port only calls frozen S00 channel methods when requested',
      () async {
    const channel = NativeRouterS00StagePort.channel;
    final calls = <MethodCall>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'workspaceStageImmutable') return <String, Object?>{
        'marker': 'fake_return_not_a_valid_receipt',
      };
      if (call.method == 'workspaceReadVerified') return <String, Object?>{
        'marker': 'fake_read_not_a_valid_receipt',
      };
      throw PlatformException(code: 'NOT_SUPPORTED');
    });
    addTearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
    });
    const port = NativeRouterS00StagePort();
    expect(calls, isEmpty); // Constructing the port has no Router startup IO.
    final c = await _setup();
    await port.stageImmutable(c.plan.stageArguments);
    await port.readVerified(c.plan.target);
    expect(calls.map((m) => m.method),
      ['workspaceStageImmutable', 'workspaceReadVerified']);
    expect(calls[0].arguments, containsPair('module', 'router'));
    expect(calls[1].arguments, containsPair('nativeId', 'search-rules'));
    expect(calls[0].arguments, containsPair('content', isA<Uint8List>()));
  });
}
