import 'dart:convert';

import 'backup_manifest.dart';

/// S03-only input/output DTOs for a future S00 adapter. No SAF, DB, stream,
/// scheduler or shared WorkspaceFilePort implementation lives in this file.
/// B10/S00 owns the actual request routing and capability checks.
class BackupStorageContract {
  static const formatId = 'omniflow.s03-storage-receipt';
  static const version = 1;
  static const maxReceiptBytes = 16 * 1024;
  static const allowedStages = <String>{
    'legacy_authority', 'staged', 'verified', 'activation_pending',
    'file_primary', 'conflict', 'permission_lost', 'partial', 'tombstoned',
    'unsupported', 'not_ready', 'interrupted',
  };
}

String _requiredText(Object? input, int max) {
  if (input is! String || input.isEmpty || input.length > max ||
      input.runes.any((c) => c < 32 || c == 127)) {
    throw const FormatException('S03_STORAGE_FIELD_INVALID');
  }
  backupRequireValidUnicode(input);
  return input;
}

String? _maybeText(Object? input, int max) =>
    input == null ? null : _requiredText(input, max);

String? _maybeDigest(Object? input) {
  if (input == null) return null;
  final value = _requiredText(input, 64);
  if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(value)) {
    throw const FormatException('S03_STORAGE_DIGEST_INVALID');
  }
  return value;
}

bool _boolean(Object? input) {
  if (input is! bool) {
    throw const FormatException('S03_STORAGE_BOOL_REQUIRED');
  }
  return input;
}

int _nonNegative(Object? input, int max) {
  if (input is! int || input < 0 || input > max) {
    throw const FormatException('S03_STORAGE_SIZE_INVALID');
  }
  return input;
}

Map<String,Object?> _shape(Object? input, Set<String> keys) {
  if (input is! Map || input.keys.any((k) => k is! String)) {
    throw const FormatException('S03_STORAGE_OBJECT_REQUIRED');
  }
  final value = Map<String,Object?>.from(input);
  if (value.keys.toSet().difference(keys).isNotEmpty ||
      keys.difference(value.keys.toSet()).isNotEmpty) {
    throw const FormatException('S03_STORAGE_FIELDS_MISMATCH');
  }
  return value;
}

/// Fields that S03 will ask a domain owner for, after it freezes a full
/// source read transaction. This is not a method on ContentClient.list/get.
class BackupModuleSnapshotRequest {
  const BackupModuleSnapshotRequest({
    required this.operationId,
    required this.moduleId,
    required this.workspaceId,
    this.expectedSourceRevision,
    this.expectedSourceWatermark,
    this.includeTombstones = true,
  });
  final String operationId; // caller-generated stable idempotency key
  final String moduleId;
  final String workspaceId;
  final String? expectedSourceRevision;
  final String? expectedSourceWatermark;
  final bool includeTombstones;

  Map<String,Object?> toParameters() {
    if (!BackupFormat.modules.contains(moduleId)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    _requiredText(operationId, 128);
    _requiredText(workspaceId, 256);
    if (expectedSourceRevision != null) {
      _requiredText(expectedSourceRevision, 2048);
    }
    if (expectedSourceWatermark != null) {
      _requiredText(expectedSourceWatermark, 2048);
    }
    if (!includeTombstones) {
      // A domain owner must explicitly decide if a partial backup is safe.
      throw const FormatException('S03_TOMBSTONE_COVERAGE_REQUIRED');
    }
    return {
      'operationId': operationId, 'moduleId': moduleId,
      'workspaceId': workspaceId,
      'expectedSourceRevision': expectedSourceRevision,
      'expectedSourceWatermark': expectedSourceWatermark,
      'includeTombstones': includeTombstones,
    };
  }
}

/// Parameters to S00's (not yet frozen) immutable candidate writer.
/// "overwrite" is intentionally absent; the adapter must never mutate a
/// previous backup file/legacy DB or issue an activation from this request.
class BackupImmutableStageRequest {
  const BackupImmutableStageRequest({
    required this.operationId,
    required this.workspaceId,
    required this.logicalPath,
    required this.expectedSha256,
    required this.expectedByteLength,
    required this.expectedWorkspaceHeadSha256,
    required this.sourceSnapshotReceiptSha256,
  });
  final String operationId;
  final String workspaceId;
  final String logicalPath;
  final String expectedSha256;
  final int expectedByteLength;
  final String? expectedWorkspaceHeadSha256;
  final String sourceSnapshotReceiptSha256;

  Map<String,Object?> toParameters() {
    _requiredText(operationId, 128);
    _requiredText(workspaceId, 256);
    final path = backupPath(logicalPath);
    if (!path.startsWith('Backups/') && !path.startsWith('Backups_')) {
      throw const FormatException('S03_STAGE_PATH_UNSUPPORTED');
    }
    if (_maybeDigest(expectedSha256) == null ||
        _maybeDigest(sourceSnapshotReceiptSha256) == null) {
      throw const FormatException('S03_STORAGE_DIGEST_INVALID');
    }
    _maybeDigest(expectedWorkspaceHeadSha256);
    _nonNegative(expectedByteLength, 64 * 1024 * 1024);
    return {
      'operationId': operationId,
      'workspaceId': workspaceId,
      'logicalPath': path,
      'expectedSha256': expectedSha256,
      'expectedByteLength': expectedByteLength,
      'expectedWorkspaceHeadSha256': expectedWorkspaceHeadSha256,
      'sourceSnapshotReceiptSha256': sourceSnapshotReceiptSha256,
      'overwriteExisting': false,
    };
  }
}

/// One portable audit receipt. It can be displayed by S09 after the actual
/// S00/domain adapter vouches for it, but is not by itself an authority head.
class BackupMigrationReceipt {
  const BackupMigrationReceipt({
    required this.operationId,
    required this.workspaceId,
    required this.moduleId,
    required this.stage,
    required this.sourceRevision,
    required this.sourceWatermark,
    required this.sourceSnapshotHash,
    required this.archiveHash,
    required this.destinationLogicalPath,
    required this.verifiedBytes,
    required this.verifiedContentHash,
    required this.sourceWritersFrozen,
    required this.readbackVerified,
    required this.actionsSuppressed,
    required this.lastErrorCode,
  });
  final String operationId;
  final String workspaceId;
  final String moduleId;
  final String stage;
  final String? sourceRevision;
  final String? sourceWatermark;
  final String? sourceSnapshotHash;
  final String? archiveHash;
  final String? destinationLogicalPath;
  final int verifiedBytes;
  final String? verifiedContentHash;
  final bool sourceWritersFrozen;
  final bool readbackVerified;
  final bool actionsSuppressed;
  final String? lastErrorCode;

  Map<String,Object?> toJson() => {
    'formatId':BackupStorageContract.formatId,
    'formatVersion':BackupStorageContract.version,
    'operationId':operationId,'workspaceId':workspaceId,
    'moduleId':moduleId,'stage':stage,
    'sourceRevision':sourceRevision,'sourceWatermark':sourceWatermark,
    'sourceSnapshotHash':sourceSnapshotHash,'archiveHash':archiveHash,
    'destinationLogicalPath':destinationLogicalPath,
    'verifiedBytes':verifiedBytes,'verifiedContentHash':verifiedContentHash,
    'sourceWritersFrozen':sourceWritersFrozen,
    'readbackVerified':readbackVerified,
    'actionsSuppressed':actionsSuppressed,'lastErrorCode':lastErrorCode,
  };

  factory BackupMigrationReceipt.fromJson(Object? input) {
    final v = _shape(input, {
      'formatId','formatVersion','operationId','workspaceId','moduleId','stage',
      'sourceRevision','sourceWatermark','sourceSnapshotHash','archiveHash',
      'destinationLogicalPath','verifiedBytes','verifiedContentHash',
      'sourceWritersFrozen','readbackVerified','actionsSuppressed','lastErrorCode',
    });
    if (v['formatId'] != BackupStorageContract.formatId ||
        v['formatVersion'] != BackupStorageContract.version) {
      throw const FormatException('S03_STORAGE_VERSION_UNSUPPORTED');
    }
    final id = _requiredText(v['moduleId'], 8);
    if (!BackupFormat.modules.contains(id)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    final stage = _requiredText(v['stage'], 32);
    if (!BackupStorageContract.allowedStages.contains(stage)) {
      throw const FormatException('S03_STORAGE_STAGE_UNSUPPORTED');
    }
    final path = _maybeText(v['destinationLogicalPath'], 240);
    if (path != null) backupPath(path);
    final error = _maybeText(v['lastErrorCode'], 128);
    if (error != null &&
        !RegExp(r'^[A-Z][A-Z0-9_]{1,127}$').hasMatch(error)) {
      throw const FormatException('S03_STORAGE_ERROR_CODE_INVALID');
    }
    final receipt = BackupMigrationReceipt(
      operationId:_requiredText(v['operationId'],128),
      workspaceId:_requiredText(v['workspaceId'],256),
      moduleId:id,stage:stage,
      sourceRevision:_maybeText(v['sourceRevision'],2048),
      sourceWatermark:_maybeText(v['sourceWatermark'],2048),
      sourceSnapshotHash:_maybeDigest(v['sourceSnapshotHash']),
      archiveHash:_maybeDigest(v['archiveHash']),
      destinationLogicalPath:path,
      verifiedBytes:_nonNegative(v['verifiedBytes'],96 * 1024 * 1024),
      verifiedContentHash:_maybeDigest(v['verifiedContentHash']),
      sourceWritersFrozen:_boolean(v['sourceWritersFrozen']),
      readbackVerified:_boolean(v['readbackVerified']),
      actionsSuppressed:_boolean(v['actionsSuppressed']),
      lastErrorCode:error,
    );
    if (receipt.stage == 'file_primary' &&
        (!receipt.sourceWritersFrozen || !receipt.readbackVerified ||
            !receipt.actionsSuppressed || receipt.archiveHash == null ||
            receipt.verifiedContentHash == null || receipt.lastErrorCode != null)) {
      throw const FormatException('S03_FALSE_AUTHORITY_CLAIM');
    }
    if (receipt.readbackVerified &&
        (receipt.verifiedContentHash == null ||
            receipt.destinationLogicalPath == null)) {
      throw const FormatException('S03_MISSING_READBACK_EVIDENCE');
    }
    return receipt;
  }

  String toCanonicalJson() {
    BackupMigrationReceipt.fromJson(toJson());
    return jsonEncode(toJson());
  }

  List<int> toCanonicalUtf8() => utf8.encode(toCanonicalJson());

  factory BackupMigrationReceipt.fromCanonicalUtf8(List<int> input) {
    if (input.isEmpty || input.length > BackupStorageContract.maxReceiptBytes) {
      throw const FormatException('S03_STORAGE_RECEIPT_TOO_LARGE');
    }
    final raw = utf8.decode(input,allowMalformed:false);
    final wire = jsonDecode(raw);
    if (jsonEncode(wire) != raw) {
      throw const FormatException('S03_STORAGE_NON_CANONICAL');
    }
    final result = BackupMigrationReceipt.fromJson(wire);
    if (result.toCanonicalJson() != raw) {
      throw const FormatException('S03_STORAGE_NON_CANONICAL');
    }
    return result;
  }

  /// Local structural consistency only, never proof of trusted S00 origin.
  bool get hasReadbackEvidence => readbackVerified &&
      verifiedContentHash != null && destinationLogicalPath != null;

  /// This is explicitly not an S00 authority accessor.
  bool get canActivateFromB1 => false;
}
