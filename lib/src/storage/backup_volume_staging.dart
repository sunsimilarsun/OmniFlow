import 'backup_digest.dart';
import 'backup_s00_adapter.dart';
import 'backup_storage_contract.dart';
import 'backup_volumes.dart';

/// S03-only, non-writing proposal for S00's actual WorkspaceFilePort.
/// No second SAF, Room, streaming API or automatic authority activation.
///
/// B2 must:
/// 1. obtain a trusted domain snapshot receipt outside the ZIP/index;
/// 2. verify the raw segment bytes before every stageImmutable call;
/// 3. have S00 stage/read/observe every part and verify its own receipt;
/// 4. only then stage the canonical index last, with explicit user consent;
/// 5. recheck ALL parts and the archive ZIP before reporting even a candidate.
///
/// Multiple S00 observed heads are not an atomic transaction. An interrupted
/// multi-file backup is incomplete, not complete, and all originals are kept.
class BackupVolumeS00Sequence {
  static const partRole = 'part';
  static const indexRole = 'index';

  static String partNativeId(BackupVolumeIndex index, int number) =>
      index.bundleId + '-p' + number.toString().padLeft(2, '0');

  static String indexNativeId(BackupVolumeIndex index) =>
      index.bundleId + '-index';

  /// Candidate stages for the parts only. These do not stage any bytes.
  /// B1 always reports canWrite=false through BackupS00StageProposal.
  static List<BackupS00StageProposal> proposeParts({
    required BackupVolumeIndex index,
    required String operationId,
    required String workspaceId,
    required int sourceRevision,
    required String sourceHash,
    required bool trustedSourceReceipt,
  }) {
    final verified = BackupVolumeIndex.fromJson(index.toJson());
    return List<BackupS00StageProposal>.unmodifiable(
        verified.parts.map((part) {
      final request = BackupImmutableStageRequest(
        operationId: operationId,
        workspaceId: workspaceId,
        logicalPath: part.logicalPath,
        expectedSha256: part.sha256,
        expectedByteLength: part.byteLength,
        expectedWorkspaceHeadSha256: null,
        sourceSnapshotReceiptSha256: verified.sourceSnapshotReceiptSha256,
      );
      return BackupS00StageAdapter.inspect(
        request: request,
        nativeId: partNativeId(verified, part.number),
        sourceRevision: sourceRevision,
        sourceHash: sourceHash,
        trustedSourceReceipt: trustedSourceReceipt,
        formatVersion: BackupVolumeFormat.partFormatVersion,
      );
    }));
  }

  /// The index is a separate S00 object and cannot even be proposed until
  /// each part was read back via S00 and its observed identity/head verified.
  /// The observations are still untrusted until a future B2 adapter binds
  /// them to the real connected S00 response; B1 never writes/commits.
  static BackupS00StageProposal proposeIndex({
    required BackupVolumeIndex index,
    required List<int> canonicalIndexBytes,
    required Map<String, BackupVolumePartObservation> observedParts,
    required String operationId,
    required String workspaceId,
    required int sourceRevision,
    required String sourceHash,
    required bool trustedSourceReceipt,
  }) {
    final digest = backupSha256(canonicalIndexBytes);
    BackupS00StageProposal refuse(String reason) => BackupS00StageProposal(
      state: BackupS00StageState.blocked,
      reason: reason,
      target: null,
      operationId: operationId,
      expectedPayloadSha256: digest,
      expectedByteLength: canonicalIndexBytes.length,
      expectedParentHeadSha256: null,
    );
    late final BackupVolumeIndex authoritativeShape;
    try {
      authoritativeShape =
          BackupVolumeIndex.fromCanonicalUtf8(canonicalIndexBytes);
      if (index.toCanonicalJson() != authoritativeShape.toCanonicalJson()) {
        return refuse('S03_VOLUME_INDEX_CHANGED');
      }
    } on FormatException {
      return refuse('S03_VOLUME_INDEX_INVALID');
    }
    final expected = authoritativeShape.parts
        .map((part) => part.logicalPath).toSet();
    if (observedParts.keys.any((path) => !expected.contains(path))) {
      return refuse('S03_VOLUME_UNEXPECTED_RECEIPT');
    }
    for (final part in authoritativeShape.parts) {
      final observation = observedParts[part.logicalPath];
      if (observation == null) {
        return refuse('S03_VOLUME_RECEIPT_MISSING');
      }
      if (!observation.matches(
        part: part,
        expectedNativeId: partNativeId(authoritativeShape, part.number),
        expectedWorkspaceId: workspaceId,
        expectedSourceRevision: sourceRevision,
        expectedSourceHash: sourceHash,
      )) {
        return refuse('S03_VOLUME_READBACK_MISMATCH');
      }
    }

    final request = BackupImmutableStageRequest(
      operationId: operationId,
      workspaceId: workspaceId,
      logicalPath: authoritativeShape.logicalPath,
      expectedSha256: digest,
      expectedByteLength: canonicalIndexBytes.length,
      expectedWorkspaceHeadSha256: null,
      sourceSnapshotReceiptSha256:
          authoritativeShape.sourceSnapshotReceiptSha256,
    );
    return BackupS00StageAdapter.inspect(
      request: request,
      nativeId: indexNativeId(authoritativeShape),
      sourceRevision: sourceRevision,
      sourceHash: sourceHash,
      trustedSourceReceipt: trustedSourceReceipt,
      formatVersion: BackupVolumeFormat.indexFormatVersion,
    );
  }
}

/// Simplified independently observed S00 receipt facts, NOT user-supplied ZIP
/// metadata. The source of these facts must be a connected S00 reader in B2.
class BackupVolumePartObservation {
  const BackupVolumePartObservation({
    required this.logicalPath,
    required this.nativeId,
    required this.workspaceId,
    required this.sourceRevision,
    required this.sourceHash,
    required this.fileFormatVersion,
    required this.byteLength,
    required this.destinationSha256,
    required this.headSha256,
    required this.readbackState,
    required this.authorityState,
    required this.lastErrorCode,
  });
  final String logicalPath;
  final String nativeId;
  final String workspaceId;
  final int sourceRevision;
  final String sourceHash;
  final String fileFormatVersion;
  final int byteLength;
  final String destinationSha256;
  final String? headSha256;
  final String readbackState;
  final String authorityState;
  final String? lastErrorCode;

  bool matches({
    required BackupVolumePart part,
    required String expectedNativeId,
    required String expectedWorkspaceId,
    required int expectedSourceRevision,
    required String expectedSourceHash,
  }) {
    return logicalPath == part.logicalPath &&
        nativeId == expectedNativeId &&
        workspaceId == expectedWorkspaceId &&
        sourceRevision == expectedSourceRevision &&
        sourceHash == expectedSourceHash &&
        fileFormatVersion == BackupVolumeFormat.partFormatVersion &&
        byteLength == part.byteLength &&
        destinationSha256 == part.sha256 &&
        headSha256 != null &&
        RegExp(r'^[0-9a-f]{64}$').hasMatch(headSha256!) &&
        readbackState == 'observed_bytes' &&
        authorityState == 'staged' &&
        lastErrorCode == null;
  }
}
