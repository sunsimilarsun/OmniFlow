import 'dart:typed_data';

import 'package:flutter/services.dart';

/// Frozen B2-S00 stage/observe/recovery wire. This never grants file_primary.
const workspacePortV1 = 'omniflow.workspace-port.v1';

class WorkspaceTargetV1 {
  const WorkspaceTargetV1({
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
  final int sourceRevision;
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> toWire() => {
        'contractVersion': workspacePortV1,
        'module': module,
        'nativeId': nativeId,
        'logicalPath': logicalPath,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': formatVersion,
      };
}

class WorkspacePortClientV1 {
  const WorkspacePortClientV1({MethodChannel? channel})
      : _channel = channel ?? const MethodChannel('dev.omniflow/documents.v1');
  final MethodChannel _channel;

  Future<Map<String, Object?>> _invoke(
    String method, [Map<String, Object?> args = const {}],
  ) async {
    final result = await _channel.invokeMethod<Object?>(method, {
      ...args,
      'contractVersion': workspacePortV1,
    });
    if (result is! Map) {
      throw const FormatException('S00 返回的回执格式无效');
    }
    final normalized = Map<String, Object?>.from(result);
    if (normalized['contractVersion'] != workspacePortV1 ||
        normalized['authorityActivated'] != false ||
        normalized['providerCasGuaranteed'] != false) {
      throw const FormatException('S00 接口版本或权威状态不匹配');
    }
    return normalized;
  }

  Future<Map<String, Object?>> grantStatus() =>
      _invoke('workspaceGrantStatus');

  Future<Map<String, Object?>> inspect(WorkspaceTargetV1 target) =>
      _invoke('workspaceListSnapshot', target.toWire());

  Future<Map<String, Object?>> reconcile(WorkspaceTargetV1 target) =>
      _invoke('workspaceReconcile', target.toWire());

  Future<Map<String, Object?>> inspectRecovery(
    WorkspaceTargetV1 target, {int offset = 0},
  ) => _invoke('workspaceInspectRecovery', {
        ...target.toWire(),
        'offset': offset,
      });

  /// Requires caller supplied actual coherent source revision and SHA-256.
  /// S00 validates storage bytes but does not certify domain source capture.
  Future<Map<String, Object?>> stage(
    WorkspaceTargetV1 target, List<int> bytes,
  ) => _invoke('workspaceStageImmutable', {
        ...target.toWire(),
        'content': Uint8List.fromList(bytes),
      });

  Future<Map<String, Object?>> commitObserved(
    WorkspaceTargetV1 target, {
    required String contentSha256,
    required String? expectedParentSha256,
    required bool confirmed,
  }) => _invoke('workspaceCommitObservedHead', {
        ...target.toWire(),
        'contentSha256': contentSha256,
        'expectedParentSha256': expectedParentSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> readVerified(WorkspaceTargetV1 target) =>
      _invoke('workspaceReadVerified', target.toWire());

  Future<Map<String, Object?>> preserveCopy(
    WorkspaceTargetV1 target, {
    required int segment,
    required String artifactName,
    required String expectedSha256,
    required bool confirmed,
  }) => _invoke('workspacePreserveOrphan', {
        ...target.toWire(),
        'segment': segment,
        'artifactName': artifactName,
        'expectedSha256': expectedSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> retryOrphanStage(
    WorkspaceTargetV1 target, {
    required int segment,
    required String artifactName,
    required String expectedSha256,
    required bool confirmed,
  }) => _invoke('workspaceRetryOrphanStage', {
        ...target.toWire(),
        'segment': segment,
        'artifactName': artifactName,
        'expectedSha256': expectedSha256,
        'confirmed': confirmed,
      });

  Future<Map<String, Object?>> repairArchiveAnchor(
    WorkspaceTargetV1 target, {
    required int segment,
    required String expectedParentSha256,
    required bool confirmed,
  }) => _invoke('workspaceRepairArchiveAnchor', {
        ...target.toWire(),
        'segment': segment,
        'expectedParentSha256': expectedParentSha256,
        'confirmed': confirmed,
      });
}
