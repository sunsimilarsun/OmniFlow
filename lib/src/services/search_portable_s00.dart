import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter/services.dart';

import 'search_portable_capture.dart';
import 'search_portable_config.dart';

/// S00 WorkspaceStorageContractV1 adapter for a single explicit Router export.
/// This file NEVER registers a startup hook, changes legacy settings, commits a
/// stable head, or activates file-primary authority.
enum RouterS00Error {
  confirmationRequired,
  unauditedRevision,
  invalidSourceRevision,
  invalidSourceDigest,
  invalidCandidate,
  sourceDigestMismatch,
  oversizedCandidate,
  sourceChanged,
  sourceReadFailed,
  malformedReceipt,
  receiptTargetMismatch,
  receiptDigestMismatch,
  receiptNotStaged,
  unsafeAuthorityClaim,
  providerFailure,
}

class RouterS00Failure implements Exception {
  const RouterS00Failure(this.code, {this.providerCode});
  final RouterS00Error code;
  final String? providerCode;

  // No URL, legacy rule name or credential-bearing message is ever included.
  @override
  String toString() => 'RouterS00Failure(' + code.name + ')';
}

/// Only the B10/native integration may issue a durable source revision. S05R
/// has NO cross-store transactional clock for RuleRepository + OmniUiPreferences.
class RouterStageSource {
  const RouterStageSource({
    required this.revision,
    required this.sha256,
    required this.durableRevisionAudited,
  });

  final int revision;
  final String sha256;
  final bool durableRevisionAudited;
}

typedef RouterSha256 = String Function(Uint8List bytes);

/// A strictly candidate-only, immutable stage plan.
/// sourceHash hashes the exact portable payload; that fingerprint is NOT a
/// cross-store transaction proof. The trusted digest service must implement
/// full SHA-256, e.g. S00's existing native ContentContract.sha256.
class RouterStagePlan {
  RouterStagePlan._(this.source, Uint8List content)
      : _content = Uint8List.fromList(content);

  static const module = 'router';
  static const nativeId = 'search-rules';
  static const logicalPath = 'Config/search-rules.json';
  static const formatVersion = 'router.search-rules.v1';
  static const maxPortableBytes = SearchPortableConfigCodec.maxBytes;
  static const maxS00Bytes = 6 * 1024 * 1024;
  static final _shaPattern = RegExp(r'^[0-9a-f]{64}$');
  static const _maxSignedInt64 = 9223372036854775807;

  final RouterStageSource source;
  final Uint8List _content;

  Uint8List get content => Uint8List.fromList(_content);

  Map<String, Object?> get target => {
        'module': module,
        'nativeId': nativeId,
        'logicalPath': logicalPath,
        'sourceRevision': source.revision,
        'sourceHash': source.sha256,
        'formatVersion': formatVersion,
      };

  /// Matches the native S00 DocumentsWorkspaceBridge arguments exactly.
  Map<String, Object?> get stageArguments => {
        ...target,
        'content': content,
      };

  /// Requires an explicit user action and a durable, audited source sequence.
  /// A bool flag supplied here is NOT proof: B10 must implement and test the
  /// durable revision authority before enabling the real UI operation.
  static RouterStagePlan prepare({
    required RouterCaptureCandidate candidate,
    required RouterStageSource source,
    required bool userConfirmed,
    required RouterSha256 sha256,
  }) {
    if (!userConfirmed) {
      throw const RouterS00Failure(RouterS00Error.confirmationRequired);
    }
    if (!source.durableRevisionAudited) {
      throw const RouterS00Failure(RouterS00Error.unauditedRevision);
    }
    if (source.revision <= 0 || source.revision > _maxSignedInt64) {
      throw const RouterS00Failure(RouterS00Error.invalidSourceRevision);
    }
    if (!_shaPattern.hasMatch(source.sha256)) {
      throw const RouterS00Failure(RouterS00Error.invalidSourceDigest);
    }
    final bytes = Uint8List.fromList(utf8.encode(candidate.json));
    if (bytes.isEmpty ||
        bytes.length > maxPortableBytes ||
        bytes.length > maxS00Bytes) {
      throw const RouterS00Failure(RouterS00Error.oversizedCandidate);
    }
    try {
      // Reject a modified, noncanonical or nonportable old candidate.
      final parsed = SearchPortableConfigCodec.decode(candidate.json);
      if (SearchPortableConfigCodec.encode(parsed) != candidate.json ||
          parsed.rules.length != candidate.ruleCount ||
          parsed.rules.where((rule) => !rule.enabled).length !=
              candidate.disabledCount) {
        throw const RouterS00Failure(RouterS00Error.invalidCandidate);
      }
    } on RouterPortableException {
      throw const RouterS00Failure(RouterS00Error.invalidCandidate);
    }
    String observedHash;
    try {
      observedHash = sha256(bytes);
    } catch (_) {
      throw const RouterS00Failure(RouterS00Error.invalidSourceDigest);
    }
    if (!_shaPattern.hasMatch(observedHash)) {
      throw const RouterS00Failure(RouterS00Error.invalidSourceDigest);
    }
    if (observedHash != source.sha256) {
      throw const RouterS00Failure(RouterS00Error.sourceDigestMismatch);
    }
    return RouterStagePlan._(source, bytes);
  }
}

/// Consumer-side interpretation; stages and readbacks never grant G3.
enum RouterS00Observation {
  stagedPendingRecovery,
  alreadyObserved,
  observedBytes,
  sourceChangedAfterStage,
  sourceReadFailedAfterStage,
}

class RouterS00Receipt {
  const RouterS00Receipt._(
    this.observation, this.sourceRevision,
    this.destinationHash, this.headSha256, this.generation,
  );

  final RouterS00Observation observation;
  final int sourceRevision;
  final String destinationHash;
  final String? headSha256;
  final int? generation;

  bool get authorityActivated => false;
  bool get requiresManualReview => true;

  static RouterS00Receipt _review(Map<dynamic, dynamic> raw,
      RouterStagePlan plan, {required bool verifiedRead}) {
    const format = 'omniflow.workspace-port.v1';
    final target = plan.target;
    if (raw['protocolFormat'] != format ||
        raw['protocolVersion'] != 1 ||
        raw['checkedAt'] is! int ||
        (raw['checkedAt'] as int) <= 0) {
      throw const RouterS00Failure(RouterS00Error.malformedReceipt);
    }
    for (final name in const [
      'module', 'nativeId', 'sourceRevision',
      'sourceHash', 'destinationLogicalPath', 'fileFormatVersion',
    ]) {
      final expected = switch (name) {
        'destinationLogicalPath' => target['logicalPath'],
        'fileFormatVersion' => target['formatVersion'],
        _ => target[name],
      };
      if (raw[name] != expected) {
        throw const RouterS00Failure(RouterS00Error.receiptTargetMismatch);
      }
    }
    // Any "verified", "file_primary" or claimed CAS guarantee from this
    // generic observed-head port is UNSAFE regardless of content equality.
    if (raw['authorityState'] != 'staged' ||
        raw['authorityActivated'] != false ||
        raw['providerCasGuaranteed'] != false ||
        raw['sourceRevisionChecked'] != false) {
      throw const RouterS00Failure(RouterS00Error.unsafeAuthorityClaim);
    }
    if (raw['lastErrorCode'] != null) {
      throw const RouterS00Failure(RouterS00Error.providerFailure);
    }
    if (raw['destinationHash'] != plan.source.sha256) {
      throw const RouterS00Failure(RouterS00Error.receiptDigestMismatch);
    }
    final head = raw['headSha256'];
    final generation = raw['generation'];
    if ((head != null &&
            (head is! String ||
                !RouterStagePlan._shaPattern.hasMatch(head))) ||
        (generation != null &&
            (generation is! int || generation < 1 || generation > 256)) ||
        (head == null) != (generation == null)) {
      throw const RouterS00Failure(RouterS00Error.malformedReceipt);
    }

    if (verifiedRead) {
      final bytes = raw['content'];
      if (raw['state'] != 'observed_bytes' ||
          raw['pendingRecovery'] != false ||
          head == null ||
          generation == null ||
          bytes is! Uint8List ||
          !const ListEqualityBytes().equal(bytes, plan._content)) {
        throw const RouterS00Failure(RouterS00Error.receiptNotStaged);
      }
      return RouterS00Receipt._(RouterS00Observation.observedBytes,
          plan.source.revision, plan.source.sha256, head, generation);
    }
    final state = raw['state'];
    final bool pending;
    final RouterS00Observation status;
    if (state == 'staged') {
      status = RouterS00Observation.stagedPendingRecovery;
      pending = true;
    } else if (state == 'already_committed') {
      status = RouterS00Observation.alreadyObserved;
      pending = false;
    } else {
      throw const RouterS00Failure(RouterS00Error.receiptNotStaged);
    }
    final epoch = raw['epoch'];
    if (epoch is! int || epoch < 1 ||
        (state == 'staged' &&
            raw['stageName'] !=
                'data-r' + plan.source.revision.toString() + '-' +
                    plan.source.sha256 + '.blob') ||
        raw['pendingRecovery'] != pending ||
        (state == 'already_committed' &&
            (head == null || generation == null))) {
      throw const RouterS00Failure(RouterS00Error.receiptNotStaged);
    }
    return RouterS00Receipt._(status, plan.source.revision,
        plan.source.sha256, head as String?, generation as int?);
  }

  static RouterS00Receipt inspectStage(Object? raw, RouterStagePlan plan) {
    if (raw is! Map) {
      throw const RouterS00Failure(RouterS00Error.malformedReceipt);
    }
    return _review(raw, plan, verifiedRead: false);
  }

  /// Only call after B10 has performed *manual* observed-head commit and has
  /// a real workspaceReadVerified response. Never invoke commit automatically.
  static RouterS00Receipt inspectObservedBytes(
      Object? raw, RouterStagePlan plan) {
    if (raw is! Map) {
      throw const RouterS00Failure(RouterS00Error.malformedReceipt);
    }
    return _review(raw, plan, verifiedRead: true);
  }
}

/// Bytewise comparison without importing packages or trusting a content hash
/// alone. The S00 port itself separately verifies SHA-256 on readback.
class ListEqualityBytes {
  const ListEqualityBytes();
  bool equal(Uint8List a, Uint8List b) {
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if (a[i] != b[i]) return false;
    }
    return true;
  }
}

abstract interface class RouterS00StagePort {
  Future<Object?> stageImmutable(Map<String, Object?> arguments);
  Future<Object?> readVerified(Map<String, Object?> target);
}

/// A caller-driven bridge to S00's existing Flutter MethodChannel. There are
/// NO new native handlers or startup initialization in this S05R PR.
class NativeRouterS00StagePort implements RouterS00StagePort {
  const NativeRouterS00StagePort();
  static const channel = MethodChannel('dev.omniflow/documents.v1');

  @override
  Future<Object?> stageImmutable(Map<String, Object?> arguments) =>
      channel.invokeMethod<Object?>('workspaceStageImmutable', arguments);

  @override
  Future<Object?> readVerified(Map<String, Object?> target) =>
      channel.invokeMethod<Object?>('workspaceReadVerified', target);
}

class RouterS00StageOutcome {
  const RouterS00StageOutcome._(this.observation, this.receipt);

  final RouterS00Observation observation;
  final RouterS00Receipt? receipt;
  bool get authorityActivated => false;
  bool get oldRuleStoreStillPrimary => true;
}

/// Explicit one-off adapter. Stage writes ONLY via S00, never directly to SAF
/// or to an alternate prefs store. Failed/revoked or drifted sources retain
/// all legacy rule data and any immutable S00 candidate file.
class RouterS00StageAdapter {
  const RouterS00StageAdapter({
    required RouterLegacyCapture capture,
    required RouterS00StagePort port,
  })  : _capture = capture,
        _port = port;

  final RouterLegacyCapture _capture;
  final RouterS00StagePort _port;

  static final _safeErrorCode = RegExp(r'^[A-Z][A-Z0-9_]{2,63}
    required RouterCaptureCandidate candidate,
    required RouterStagePlan plan,
  }) async {
    if (candidate.json != utf8.decode(plan._content)) {
      throw const RouterS00Failure(RouterS00Error.invalidCandidate);
    }
    try {
      await _capture.recheckBeforeStage(candidate);
    } on RouterCaptureException {
      throw const RouterS00Failure(RouterS00Error.sourceChanged);
    } catch (_) {
      throw const RouterS00Failure(RouterS00Error.sourceReadFailed);
    }
    Object? raw;
    try {
      raw = await _port.stageImmutable(plan.stageArguments);
    } on PlatformException catch (error) {
      throw _providerError(error);
    } on RouterS00Failure {
      rethrow;
    } catch (_) {
      throw const RouterS00Failure(RouterS00Error.providerFailure);
    }
    final stage = RouterS00Receipt.inspectStage(raw, plan);
    try {
      await _capture.recheckBeforeStage(candidate);
      return RouterS00StageOutcome._(stage.observation, stage);
    } on RouterCaptureException {
      // Stage may exist. Never discard it or claim the source stayed current.
      return RouterS00StageOutcome._(
          RouterS00Observation.sourceChangedAfterStage, stage);
    } catch (_) {
      return RouterS00StageOutcome._(
          RouterS00Observation.sourceReadFailedAfterStage, stage);
    }
  }

  /// Read-only review, not a promotion to file authority.
  Future<RouterS00Receipt> reviewObserved(RouterStagePlan plan) async {
    Object? raw;
    try {
      raw = await _port.readVerified(plan.target);
    } on PlatformException catch (error) {
      throw _providerError(error);
    } on RouterS00Failure {
      rethrow;
    } catch (_) {
      throw const RouterS00Failure(RouterS00Error.providerFailure);
    }
    return RouterS00Receipt.inspectObservedBytes(raw, plan);
  }
}
);
  static RouterS00Failure _providerError(PlatformException error) =>
      RouterS00Failure(RouterS00Error.providerFailure,
        providerCode: _safeErrorCode.hasMatch(error.code) ? error.code : null);

  Future<RouterS00StageOutcome> stageExplicit({
    required RouterCaptureCandidate candidate,
    required RouterStagePlan plan,
  }) async {
    if (candidate.json != utf8.decode(plan._content)) {
      throw const RouterS00Failure(RouterS00Error.invalidCandidate);
    }
    try {
      await _capture.recheckBeforeStage(candidate);
    } on RouterCaptureException {
      throw const RouterS00Failure(RouterS00Error.sourceChanged);
    } catch (_) {
      throw const RouterS00Failure(RouterS00Error.sourceReadFailed);
    }
    final raw = await _port.stageImmutable(plan.stageArguments);
    final stage = RouterS00Receipt.inspectStage(raw, plan);
    try {
      await _capture.recheckBeforeStage(candidate);
      return RouterS00StageOutcome._(stage.observation, stage);
    } on RouterCaptureException {
      // Stage may exist. Never discard it or claim the source stayed current.
      return RouterS00StageOutcome._(
          RouterS00Observation.sourceChangedAfterStage, stage);
    } catch (_) {
      return RouterS00StageOutcome._(
          RouterS00Observation.sourceReadFailedAfterStage, stage);
    }
  }

  /// Read-only review, not a promotion to file authority.
  Future<RouterS00Receipt> reviewObserved(RouterStagePlan plan) async {
    final raw = await _port.readVerified(plan.target);
    return RouterS00Receipt.inspectObservedBytes(raw, plan);
  }
}
