import 'backup_manifest.dart';
import 'backup_storage_contract.dart';

/// Source-checked against S00 WorkspaceFileLedger / WorkspaceFilePort in
/// Draft PR #92 on 2026-10-28. This is an adapter PLAN, not an Android bridge.
/// S00 remains the sole grant holder, SAF writer, and observed-head owner.
class BackupS00PortShape {
  static const module = 'backup';
  static const formatVersion = 'omniflow.backup.v1';
  static const maxStageBytes = 6 * 1024 * 1024;
  static const maxNativeIdCharacters = 160;
  static const maxPathParts = 4;
  static const maxFilenameCharacters = 100;
  static const maxRevision = 9223372036854775807;

  static const statusMethod = 'workspaceGrantStatus';
  static const stageMethod = 'workspaceStageImmutable';
  static const readMethod = 'workspaceReadVerified';
  static const inventoryMethod = 'workspaceListSnapshot';
  static const commitMethod = 'workspaceCommitObservedHead';
  static const reconcileMethod = 'workspaceReconcile';
}

enum BackupS00StageState { candidate, blocked, unsupported }

class BackupS00StageProposal {
  const BackupS00StageProposal({
    required this.state,
    required this.reason,
    required this.target,
    required this.operationId,
    required this.expectedPayloadSha256,
    required this.expectedByteLength,
    required this.expectedParentHeadSha256,
  });

  final BackupS00StageState state;
  final String reason;
  final Map<String, Object?>? target;
  final String operationId;
  final String expectedPayloadSha256;
  final int expectedByteLength;
  final String? expectedParentHeadSha256;

  /// None of the B1 DTOs has an implementation of the native S00 port.
  bool get canWrite => false;
  bool get canActivateAuthority => false;
}

class BackupS00StageAdapter {
  /// Validate an immutable S03 archive candidate against *actual* S00 target
  /// invariants. The caller must obtain a monotonically increasing positive
  /// Long sourceRevision and the 64-char aggregate sourceHash from its domain
  /// owner; never cast an arbitrary source watermark or epoch to a revision.
  ///
  /// The output target is the exact WorkspaceFileLedger.Target field set.
  /// Stage content is passed separately to S00's ByteArray argument in B2.
  static BackupS00StageProposal inspect({
    required BackupImmutableStageRequest request,
    required String nativeId,
    required int sourceRevision,
    required String sourceHash,
    required bool trustedSourceReceipt,
  }) {
    BackupS00StageProposal blocked(String code,
        [BackupS00StageState state = BackupS00StageState.blocked]) {
      return BackupS00StageProposal(
        state: state, reason: code, target: null,
        operationId: request.operationId,
        expectedPayloadSha256: request.expectedSha256,
        expectedByteLength: request.expectedByteLength,
        expectedParentHeadSha256: request.expectedWorkspaceHeadSha256,
      );
    }

    try {
      request.toParameters();
    } on FormatException {
      return blocked('S03_STAGE_REQUEST_INVALID');
    }

    if (request.expectedByteLength > BackupS00PortShape.maxStageBytes) {
      // S03 ZIP preflight permits 64 MiB, but S00 *per immutable blob* does
      // not. No truncating and no unaudited multipart ZIP split.
      return blocked('S03_S00_BLOB_TOO_LARGE', BackupS00StageState.unsupported);
    }
    if (sourceRevision < 1 ||
        sourceRevision > BackupS00PortShape.maxRevision) {
      return blocked('S03_S00_REVISION_REQUIRED');
    }
    if (!RegExp(r'^[0-9a-f]{64}
    if (nativeId.isEmpty ||
        nativeId.length > BackupS00PortShape.maxNativeIdCharacters ||
        nativeId.runes.any((v) => v < 32 || (v >= 127 && v <= 159))) {
      return blocked('S03_S00_ID_INVALID');
    }
    try {
      backupRequireValidUnicode(nativeId);
    } on FormatException {
      return blocked('S03_S00_ID_INVALID');
    }
    final path = request.logicalPath;
    final parts = path.split('/');
    final validPart = RegExp(r'^[A-Za-z0-9._-]{1,100}$');
    if (parts.length < 2 ||
        parts.length > BackupS00PortShape.maxPathParts ||
        parts.first != 'Backups' ||
        !parts.last.toLowerCase().endsWith('.zip') ||
        parts.skip(1).any((v) =>
            !validPart.hasMatch(v) ||
            v.startsWith('.') || v.contains('..') || v.endsWith('.'))) {
      return blocked('S03_S00_LOGICAL_PATH_UNSUPPORTED',
          BackupS00StageState.unsupported);
    }
    if (!trustedSourceReceipt) {
      return blocked('S03_SOURCE_SNAPSHOT_UNVERIFIED');
    }
    return BackupS00StageProposal(
      state: BackupS00StageState.candidate,
      reason: 'S03_S00_STAGE_SHAPE_COMPATIBLE',
      target: Map<String, Object?>.unmodifiable({
        'module': BackupS00PortShape.module,
        'nativeId': nativeId,
        'logicalPath': path,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': BackupS00PortShape.formatVersion,
      }),
      operationId: request.operationId,
      expectedPayloadSha256: request.expectedSha256,
      expectedByteLength: request.expectedByteLength,
      expectedParentHeadSha256: request.expectedWorkspaceHeadSha256,
    );
  }

  /// Conservative mapping for failures returned by the S00 native layer.
  /// No raw exception text, candidate bytes or user-supplied filename leaks.
  static String normalizeErrorCode(String nativeCode) {
    switch (nativeCode) {
      case 'PERMISSION_REVOKED':
        return 'S03_PERMISSION_REVOKED';
      case 'READ_ONLY':
        return 'S03_PERMISSION_READ_ONLY';
      case 'UNCONFIGURED':
      case 'WORKSPACE_MISSING':
      case 'WORKSPACE_REPLACED':
      case 'WORKSPACE_RENAMED':
        return 'S03_WORKSPACE_UNAVAILABLE';
      case 'PROVIDER_UNAVAILABLE':
      case 'UNSAFE_CREATE_COLLISION':
      case 'LEDGER_UNAVAILABLE':
        return 'S03_PROVIDER_UNSUPPORTED';
      case 'STAGE_MISSING':
      case 'STAGE_CHANGED':
      case 'STAGE_REVISION_CONFLICT':
      case 'SOURCE_IDENTITY_CONFLICT':
        return 'S03_SOURCE_CHANGED';
      case 'HEAD_CHAIN_CONFLICT':
      case 'STALE_HEAD':
      case 'STABLE_CHANGED_CONFLICT':
      case 'STABLE_CHANGED_DURING_COMMIT':
        return 'S03_RECORD_CONFLICT';
      case 'WRITE_UNCERTAIN':
      case 'HEAD_PENDING_CONFLICT':
      case 'PENDING_RECOVERY':
        return 'S03_RESTORE_INTERRUPTED';
      case 'CONTENT_TOO_LARGE_OR_INVALID':
        return 'S03_S00_BLOB_TOO_LARGE';
      default:
        return 'S03_S00_UNMAPPED_ERROR';
    }
  }
}
).hasMatch(sourceHash)) {
      return blocked('S03_S00_SOURCE_HASH_INVALID');
    }
    if (sourceHash != request.sourceSnapshotReceiptSha256) {
      return blocked('S03_SNAPSHOT_RECEIPT_MISMATCH');
    }
    if (nativeId.isEmpty ||
        nativeId.length > BackupS00PortShape.maxNativeIdCharacters ||
        nativeId.runes.any((v) => v < 32 || v == 127)) {
      return blocked('S03_S00_ID_INVALID');
    }
    try {
      backupRequireValidUnicode(nativeId);
    } on FormatException {
      return blocked('S03_S00_ID_INVALID');
    }
    final path = request.logicalPath;
    final parts = path.split('/');
    final validPart = RegExp(r'^[A-Za-z0-9._-]{1,100}$');
    if (parts.length < 2 ||
        parts.length > BackupS00PortShape.maxPathParts ||
        parts.first != 'Backups' ||
        !parts.last.toLowerCase().endsWith('.zip') ||
        parts.skip(1).any((v) =>
            !validPart.hasMatch(v) ||
            v.startsWith('.') || v.contains('..') || v.endsWith('.'))) {
      return blocked('S03_S00_LOGICAL_PATH_UNSUPPORTED',
          BackupS00StageState.unsupported);
    }
    if (!trustedSourceReceipt) {
      return blocked('S03_SOURCE_SNAPSHOT_UNVERIFIED');
    }
    return BackupS00StageProposal(
      state: BackupS00StageState.candidate,
      reason: 'S03_S00_STAGE_SHAPE_COMPATIBLE',
      target: Map<String, Object?>.unmodifiable({
        'module': BackupS00PortShape.module,
        'nativeId': nativeId,
        'logicalPath': path,
        'sourceRevision': sourceRevision,
        'sourceHash': sourceHash,
        'formatVersion': BackupS00PortShape.formatVersion,
      }),
      operationId: request.operationId,
      expectedPayloadSha256: request.expectedSha256,
      expectedByteLength: request.expectedByteLength,
      expectedParentHeadSha256: request.expectedWorkspaceHeadSha256,
    );
  }

  /// Conservative mapping for failures returned by the S00 native layer.
  /// No raw exception text, candidate bytes or user-supplied filename leaks.
  static String normalizeErrorCode(String nativeCode) {
    switch (nativeCode) {
      case 'PERMISSION_REVOKED':
        return 'S03_PERMISSION_REVOKED';
      case 'READ_ONLY':
        return 'S03_PERMISSION_READ_ONLY';
      case 'UNCONFIGURED':
      case 'WORKSPACE_MISSING':
      case 'WORKSPACE_REPLACED':
      case 'WORKSPACE_RENAMED':
        return 'S03_WORKSPACE_UNAVAILABLE';
      case 'PROVIDER_UNAVAILABLE':
      case 'UNSAFE_CREATE_COLLISION':
      case 'LEDGER_UNAVAILABLE':
        return 'S03_PROVIDER_UNSUPPORTED';
      case 'STAGE_MISSING':
      case 'STAGE_CHANGED':
      case 'STAGE_REVISION_CONFLICT':
      case 'SOURCE_IDENTITY_CONFLICT':
        return 'S03_SOURCE_CHANGED';
      case 'HEAD_CHAIN_CONFLICT':
      case 'STALE_HEAD':
      case 'STABLE_CHANGED_CONFLICT':
      case 'STABLE_CHANGED_DURING_COMMIT':
        return 'S03_RECORD_CONFLICT';
      case 'WRITE_UNCERTAIN':
      case 'HEAD_PENDING_CONFLICT':
      case 'PENDING_RECOVERY':
        return 'S03_RESTORE_INTERRUPTED';
      case 'CONTENT_TOO_LARGE_OR_INVALID':
        return 'S03_S00_BLOB_TOO_LARGE';
      default:
        return 'S03_S00_UNMAPPED_ERROR';
    }
  }
}
