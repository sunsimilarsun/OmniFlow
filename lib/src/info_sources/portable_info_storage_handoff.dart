import 'dart:convert';

import 'portable_info_preflight.dart';

/// Domain-side B2 handoff contract proposal, NOT an S00 implementation.
/// S00 #92 owns the eventual actual method names and atomic SAF semantics.
const s05iStorageContractVersion = 'omniflow.s05i-s00-handoff.v1';

enum S05iStageFailureCode {
  permissionLost,
  snapshotChanged,
  sourceHashMismatch,
  destinationOccupied,
  externalEditConflict,
  providerUnsupported,
  partialWrite,
  readbackMismatch,
  invalidFormat,
  credentialRebindRequired,
}

enum S05iStageResultKind {
  staged,
  verified,
  conflict,
  permissionLost,
  partial,
}

/// Only this immutable message may cross from S05I into an S00 writer.
/// The payload is private business content; never send it to Home, logcat,
/// metrics, cloud diagnostics, or any HTTP endpoint.
class S05iStageIntent {
  const S05iStageIntent({
    required this.logicalPath,
    required this.format,
    required this.payload,
    required this.expectedSourceRevision,
    required this.expectedSourceSha256,
  });

  final String logicalPath;
  final String format;
  final String payload;
  final String expectedSourceRevision;
  final String expectedSourceSha256;

  int get byteLength => utf8.encode(payload).length;

  /// A B1 proposal only; S00 must recompute SHA-256 on source and destination,
  /// enforce SAF persisted grant and create-only (never replace) semantics.
  Map<String, Object?> toS00Request() => {
        'contractVersion': s05iStorageContractVersion,
        'module': 'info_rss',
        'operation': 'stage_create_only',
        'logicalPath': logicalPath,
        'format': format,
        'payloadUtf8': utf8.encode(payload),
        'byteLength': byteLength,
        'expectedSourceRevision': expectedSourceRevision,
        'expectedSourceSha256': expectedSourceSha256,
        'expectedDestinationSha256': null,
        'allowReplace': false,
      };

  /// Safe to display/share with B10 / S09 / S03; contains no raw card data.
  Map<String, Object?> toSummary() => {
        'contractVersion': s05iStorageContractVersion,
        'module': 'info_rss',
        'logicalPath': logicalPath,
        'format': format,
        'byteLength': byteLength,
        'mode': 'stage_create_only',
      };
}

/// Only produce stage candidates after the domain's raw-source/identity
/// preflight. Calling this method never stages, verifies or activates a file.
List<S05iStageIntent> makeS05iStageIntents(S05iPreflightResult plan) {
  if (!plan.candidateEligible ||
      plan.sourceWatermark == null || plan.sourceSha256 == null) {
    throw const FormatException('S05I 预检未通过，禁止建立存储写入请求');
  }
  return List.unmodifiable([
    for (final file in plan.files)
      S05iStageIntent(
        logicalPath: file.logicalPath,
        format: file.format,
        payload: file.content,
        expectedSourceRevision: plan.sourceWatermark!,
        expectedSourceSha256: plan.sourceSha256!,
      ),
  ]);
}

/// Proposed S00-to-S05I receipt fields. This parser checks shape only;
/// an authenticated provider call, byte-for-byte readback, source recheck,
/// and head publication are separate mandatory G2/G3 evidence.
class S05iStageReceipt {
  const S05iStageReceipt({
    required this.logicalPath,
    required this.kind,
    required this.sourceRevision,
    required this.sourceSha256,
    required this.destinationSha256,
    this.errorCode,
  });

  final String logicalPath;
  final S05iStageResultKind kind;
  final String sourceRevision;
  final String sourceSha256;
  final String? destinationSha256;
  final S05iStageFailureCode? errorCode;

  static S05iStageReceipt parse(Map<String, dynamic> reply) {
    const keys = {
      'contractVersion', 'module', 'logicalPath', 'state',
      'sourceRevision', 'sourceSha256', 'destinationSha256', 'errorCode',
    };
    if (reply.length != keys.length ||
        reply.keys.any((key) => !keys.contains(key)) ||
        reply['contractVersion'] != s05iStorageContractVersion ||
        reply['module'] != 'info_rss' ||
        reply['logicalPath'] is! String ||
        reply['sourceRevision'] is! String ||
        reply['sourceSha256'] is! String ||
        !RegExp(r'^[0-9a-f]{64}$').hasMatch(
            reply['sourceSha256'] as String)) {
      throw const FormatException('S00 回执元数据无效');
    }
    final kind = S05iStageResultKind.values.where(
        (value) => value.name == reply['state']).toList();
    final error = reply['errorCode'] == null
        ? <S05iStageFailureCode>[]
        : S05iStageFailureCode.values.where(
            (value) => value.name == reply['errorCode']).toList();
    final target = reply['destinationSha256'];
    if (kind.length != 1 || error.length > 1 ||
        (reply['errorCode'] != null && error.isEmpty) ||
        (target != null &&
            (target is! String ||
             !RegExp(r'^[0-9a-f]{64}$').hasMatch(target))) ||
        (kind.single == S05iStageResultKind.verified && target == null) ||
        (kind.single == S05iStageResultKind.verified &&
            reply['errorCode'] != null) ||
        (kind.single != S05iStageResultKind.verified &&
            kind.single != S05iStageResultKind.staged &&
            reply['errorCode'] == null)) {
      throw const FormatException('S00 回执状态、Hash 或错误码不一致');
    }
    return S05iStageReceipt(
      logicalPath: reply['logicalPath'] as String,
      kind: kind.single,
      sourceRevision: reply['sourceRevision'] as String,
      sourceSha256: reply['sourceSha256'] as String,
      destinationSha256: target as String?,
      errorCode: error.isEmpty ? null : error.single,
    );
  }

  /// The receipt alone NEVER establishes file_primary authority. Even a
  /// verified candidate needs restart-independent reopen and old writer
  /// freeze / no-conflict cross-module reconciliation.
  Map<String, Object?> toAuditSummary() => {
        'module': 'info_rss',
        'logicalPath': logicalPath,
        'stagingState': kind.name,
        'sourceRevision': sourceRevision,
        'sourceSha256': sourceSha256,
        'destinationSha256': destinationSha256,
        'errorCode': errorCode?.name,
        'authorityState': 'legacy_authority',
        'cutoverVerified': false,
      };
}
