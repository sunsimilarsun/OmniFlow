import 'dart:typed_data';

import 'package:flutter/services.dart';

/// The EXISTING S00 observed-head v1 protocol, not a second writer.
const s00WorkspaceProtocolFormat = 'omniflow.workspace-port.v1';

class S00WorkspaceTarget {
  const S00WorkspaceTarget({
    required this.module,
    required this.nativeId,
    required this.logicalPath,
    required this.sourceRevision,
    required this.sourceHash,
    required this.formatVersion,
  });
  final String module;
  final String nativeId;
  final String logicalPath;
  /// MUST be provided from an independently verified consistent domain source.
  final int sourceRevision;
  /// Full SHA-256 of that source (not the legacy FNV or SAF document ID).
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> toWire() => {
        'module': module,
        'nativeId': nativeId,
        'logicalPath': logicalPath,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': formatVersion,
      };
}

/// Native S00 owns all SAF IO. This thin consumer cannot declare file_primary.
class S00WorkspacePortClient {
  const S00WorkspacePortClient({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel('dev.omniflow/documents.v1');
  final MethodChannel _channel;

  Future<Map<String, Object?>> _call(
      String method, Map<String, Object?> args) async {
    final raw = await _channel.invokeMethod<Object?>(method, args);
    if (raw is! Map) {
      throw const FormatException('S00 工作区回执不是对象');
    }
    final receipt = Map<String, Object?>.from(raw);
    if (receipt['protocolVersion'] != 1 ||
        receipt['protocolFormat'] != s00WorkspaceProtocolFormat ||
        receipt['authorityActivated'] != false ||
        receipt['providerCasGuaranteed'] != false ||
        receipt['authorityState'] == 'file_primary') {
      throw const FormatException('S00 接口版本或存储权威信息不一致');
    }
    return receipt;
  }

  Future<Map<String, Object?>> grantStatus() =>
      _call('workspaceGrantStatus', const {});

  Future<Map<String, Object?>> inspect(S00WorkspaceTarget target) =>
      _call('workspaceListSnapshot', target.toWire());

  Future<Map<String, Object?>> reconcile(S00WorkspaceTarget target) =>
      _call('workspaceReconcile', target.toWire());

  Future<Map<String, Object?>> inspectRecovery(S00WorkspaceTarget target) =>
      _call('workspaceInspectRecovery', target.toWire());

  Future<Map<String, Object?>> listArchive(
    S00WorkspaceTarget target, {String? cursor, int limit = 10},
  ) => _call('workspaceListArchive', {
        ...target.toWire(),
        'cursor': cursor,
        'limit': limit,
      });

  Future<Map<String, Object?>> readHistoricalVersion(
    S00WorkspaceTarget target, {required int epoch, required int localGeneration},
  ) => _call('workspaceReadHistoricalVersion', {
        ...target.toWire(),
        'epoch': epoch,
        'localGeneration': localGeneration,
      });

  Future<Map<String, Object?>> stage(
    S00WorkspaceTarget target, Uint8List content,
  ) => _call('workspaceStageImmutable', {
        ...target.toWire(),
        'content': content,
      });

  Future<Map<String, Object?>> commitObservedHead(
    S00WorkspaceTarget target, {
    required String contentSha256,
    String? expectedParentSha256,
    required bool confirmed,
  }) => _call('workspaceCommitObservedHead', {
        ...target.toWire(),
        'contentSha256': contentSha256,
        'expectedParentSha256': expectedParentSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> readVerified(
    S00WorkspaceTarget target,
  ) => _call('workspaceReadVerified', target.toWire());

  Future<Map<String, Object?>> prepareNextEpoch(
    S00WorkspaceTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) => _call('workspacePrepareNextEpoch', {
        ...target.toWire(),
        'expectedHeadSha256': expectedHeadSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> preserveEvidence(
    S00WorkspaceTarget target, {
    required String kind,
    int? epoch,
    String? sourceName,
    required String expectedObservedSha256,
    required bool confirmed,
  }) => _call('workspacePreserveEvidence', {
        ...target.toWire(),
        'kind': kind,
        if (epoch != null) 'epoch': epoch,
        if (sourceName != null) 'sourceName': sourceName,
        'expectedObservedSha256': expectedObservedSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> restoreStable(
    S00WorkspaceTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) => _call('workspaceRestoreStable', {
        ...target.toWire(),
        'expectedHeadSha256': expectedHeadSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> dismissPending(
    S00WorkspaceTarget target, {
    required String kind,
    required String expectedPendingSha256,
    required bool confirmed,
  }) => _call('workspaceDismissPending', {
        ...target.toWire(),
        'kind': kind,
        'expectedPendingSha256': expectedPendingSha256,
        'confirmed': confirmed,
      });
}
