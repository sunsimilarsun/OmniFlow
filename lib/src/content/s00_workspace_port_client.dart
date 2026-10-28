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

  Map<String, Object?> toWire() {
    if (module.isEmpty ||
        nativeId.isEmpty ||
        logicalPath.isEmpty ||
        formatVersion.isEmpty ||
        sourceRevision <= 0 ||
        !RegExp(r'^[0-9a-f]{64}$').hasMatch(sourceHash)) {
      throw const FormatException('INVALID_TARGET');
    }
    return {
      'module': module,
      'nativeId': nativeId,
      'logicalPath': logicalPath,
      'sourceRevision': sourceRevision,
      'sourceHash': sourceHash,
      'formatVersion': formatVersion,
    };
  }
}

/// Native S00 owns all SAF IO. This thin consumer cannot declare file_primary.
class S00WorkspacePortClient {
  const S00WorkspacePortClient({MethodChannel? channel})
    : _channel = channel ?? const MethodChannel('dev.omniflow/documents.v1');
  final MethodChannel _channel;

  Future<Map<String, Object?>> _call(
    String method,
    Map<String, Object?> args,
  ) async {
    final raw = await _channel.invokeMethod<Object?>(method, args);
    if (raw is! Map || raw.keys.any((key) => key is! String)) {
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
    S00WorkspaceTarget target, {
    String? cursor,
    int limit = 10,
  }) {
    if (limit < 1 || limit > 20) {
      throw const FormatException('INVALID_ARCHIVE_PAGE_LIMIT');
    }
    return _call('workspaceListArchive', {
      ...target.toWire(),
      'cursor': cursor,
      'limit': limit,
    });
  }

  Future<Map<String, Object?>> readHistoricalVersion(
    S00WorkspaceTarget target, {
    required int epoch,
    required int localGeneration,
  }) {
    _epoch(epoch);
    if (localGeneration < 1 || localGeneration > 256) {
      throw const FormatException('INVALID_HISTORY_POSITION');
    }
    return _call('workspaceReadHistoricalVersion', {
      ...target.toWire(),
      'epoch': epoch,
      'localGeneration': localGeneration,
    });
  }

  Future<Map<String, Object?>> stage(
    S00WorkspaceTarget target,
    Uint8List content,
  ) => _call('workspaceStageImmutable', {
    ...target.toWire(),
    'content': content,
  });

  Future<Map<String, Object?>> commitObservedHead(
    S00WorkspaceTarget target, {
    required String contentSha256,
    String? expectedParentSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _digest(contentSha256);
    if (expectedParentSha256 != null) _digest(expectedParentSha256);
    return _call('workspaceCommitObservedHead', {
      ...target.toWire(),
      'contentSha256': contentSha256,
      'expectedParentSha256': expectedParentSha256,
      'confirmed': true,
    });
  }

  Future<Map<String, Object?>> readVerified(S00WorkspaceTarget target) =>
      _call('workspaceReadVerified', target.toWire());

  Future<Map<String, Object?>> prepareNextEpoch(
    S00WorkspaceTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _digest(expectedHeadSha256);
    return _call('workspacePrepareNextEpoch', {
      ...target.toWire(),
      'expectedHeadSha256': expectedHeadSha256,
      'confirmed': true,
    });
  }

  Future<Map<String, Object?>> preserveEvidence(
    S00WorkspaceTarget target, {
    required String kind,
    int? epoch,
    String? sourceName,
    required String expectedObservedSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _digest(expectedObservedSha256);
    if (kind == 'stable') {
      if (epoch != null || sourceName != null) {
        throw const FormatException('INVALID_EVIDENCE_SOURCE');
      }
    } else if (kind == 'entity_artifact') {
      if (epoch == null ||
          sourceName == null ||
          !RegExp(
            r'^(data|head|anchor)-[A-Za-z0-9._-]+$',
          ).hasMatch(sourceName) ||
          sourceName.length > 120 ||
          sourceName.contains('..')) {
        throw const FormatException('INVALID_EVIDENCE_SOURCE');
      }
      _epoch(epoch);
    } else {
      throw const FormatException('INVALID_EVIDENCE_KIND');
    }
    return _call('workspacePreserveEvidence', {
      ...target.toWire(),
      'kind': kind,
      if (epoch != null) 'epoch': epoch,
      if (sourceName != null) 'sourceName': sourceName,
      'expectedObservedSha256': expectedObservedSha256,
      'confirmed': true,
    });
  }

  Future<Map<String, Object?>> restoreStable(
    S00WorkspaceTarget target, {
    required String expectedHeadSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _digest(expectedHeadSha256);
    return _call('workspaceRestoreStable', {
      ...target.toWire(),
      'expectedHeadSha256': expectedHeadSha256,
      'confirmed': true,
    });
  }

  Future<Map<String, Object?>> dismissPending(
    S00WorkspaceTarget target, {
    required String kind,
    required String expectedPendingSha256,
    required bool confirmed,
  }) {
    _confirm(confirmed);
    _digest(expectedPendingSha256);
    if (kind != 'stage' && kind != 'evidence') {
      throw const FormatException('PENDING_KIND_BLOCKED');
    }
    return _call('workspaceDismissPending', {
      ...target.toWire(),
      'kind': kind,
      'expectedPendingSha256': expectedPendingSha256,
      'confirmed': true,
    });
  }

  static void _confirm(bool confirmed) {
    if (!confirmed) throw StateError('CONFIRMATION_REQUIRED');
  }

  static void _digest(String value) {
    if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(value)) {
      throw const FormatException('INVALID_HASH');
    }
  }

  static void _epoch(int value) {
    if (value < 1 || value > 512) {
      throw const FormatException('INVALID_HISTORY_POSITION');
    }
  }
}
