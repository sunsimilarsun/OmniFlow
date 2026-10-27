import 'dart:convert';

import 'operation_checkpoint.dart';

/// Reference-only, per-operation JSON document proposal:
/// AI/workflows/<operationId>.json. This reuses B11's single checkpoint
/// identity/stage, rather than introducing a second runner or approval store.
class PortableWorkflowCodec {
  const PortableWorkflowCodec._();

  static const format = 'omniflow.ai.workflow-checkpoint.v1';
  static const _allowedRoot = {
    'format', 'schemaVersion', 'checkpoint', 'exportKind',
  };
  static const _allowedCheckpoint = {
    'schemaVersion', 'operationId', 'sourceItemId', 'sourceRevision',
    'sourceFingerprint', 'traceRunId', 'stage', 'updatedAt',
    'artifactRefs', 'failureCode', 'resumePolicy',
  };

  static String encode(OperationCheckpoint checkpoint) {
    _checkPortable(checkpoint);
    // Never publish a "running" checkpoint in an offline portable file.
    final recovered = OperationCheckpoint.fromJson(checkpoint.toJson());
    final wire = jsonEncode({
      'format': format,
      'schemaVersion': 1,
      'exportKind': 'reference_only',
      'checkpoint': recovered.toJson(),
    });
    // Include the same structural gate for new and imported records.
    decode(wire, revokedSourceIds: const {});
    return wire;
  }

  /// A caller MUST pass the current durable source-deletion/tombstone set;
  /// an old backup does not override current privacy decisions.
  ///
  /// Approval tokens/plan signatures/old network dispatches are unsupported.
  /// The result is display/review metadata only, never executable authority.
  static OperationCheckpoint decode(
    String input, {
    required Set<String> revokedSourceIds,
  }) {
    if (utf8.encode(input).length > 16 * 1024) {
      throw const FormatException('Workflow checkpoint too large');
    }
    final raw = jsonDecode(input);
    if (raw is! Map || !_keysAllowed(raw, _allowedRoot) ||
        raw['format'] != format || raw['schemaVersion'] != 1 ||
        raw['exportKind'] != 'reference_only') {
      throw const FormatException('Unsupported workflow snapshot');
    }
    final rawCheckpoint = raw['checkpoint'];
    if (rawCheckpoint is! Map ||
        !_keysAllowed(rawCheckpoint, _allowedCheckpoint)) {
      throw const FormatException('Unsafe workflow checkpoint properties');
    }
    final checkpoint = OperationCheckpoint.fromJson(rawCheckpoint);
    _checkPortable(checkpoint);
    if (revokedSourceIds.contains(checkpoint.sourceItemId)) {
      throw const PortableWorkflowSourceRevoked();
    }
    return checkpoint;
  }

  static void _checkPortable(OperationCheckpoint checkpoint) {
    final id = RegExp(r'^[A-Za-z0-9._:-]+$');
    if (!id.hasMatch(checkpoint.operationId) ||
        !id.hasMatch(checkpoint.sourceItemId) ||
        !id.hasMatch(checkpoint.traceRunId) ||
        !id.hasMatch(checkpoint.sourceFingerprint) ||
        checkpoint.artifactRefs.any((ref) =>
          !(ref.startsWith('b07-run:') || ref.startsWith('b05-item:')) ||
          !id.hasMatch(ref))) {
      throw const FormatException('Unsafe workflow source reference');
    }
    // The underlying B11 OperationCheckpoint applies its own size, version,
    // stage, and explicit-user-confirmation policy validation.
    OperationCheckpoint.fromJson(checkpoint.toJson());
  }

  static bool _keysAllowed(Map input, Set<String> allowed) =>
      input.keys.every((key) => key is String && allowed.contains(key));
}

class PortableWorkflowSourceRevoked implements Exception {
  const PortableWorkflowSourceRevoked();

  @override
  String toString() => 'Workflow source is revoked; do not restore pointer';
}
