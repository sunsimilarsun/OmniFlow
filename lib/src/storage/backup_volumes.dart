import 'dart:convert';
import 'dart:typed_data';

import 'backup_digest.dart';
import 'backup_manifest.dart';
import 'backup_zip_preflight.dart';

/// B1 proposal for user-selected multipart backups when one archive exceeds
/// S00 WorkspaceFileLedger.MAX_BYTES (6 MiB). Not a second SAF writer.
///
/// Each .part is independently bounded and addressed by exact SHA-256; the
/// canonical .volumes.json index must be staged LAST only after S00 independently
/// reads back every part. Neither a part nor an index is an importable ZIP.
/// B2 still needs explicit user consent and a crash-safe multi-object commit.
class BackupVolumeFormat {
  static const formatId = 'omniflow.backup-volumes';
  static const version = 1;
  static const segmentByteLimit = 4 * 1024 * 1024;
  static const singleBlobLimit = 6 * 1024 * 1024;
  static const archiveByteLimit = BackupZipPreflight.maxArchiveBytes;
  static const maxSegments = 16;
  static const indexByteLimit = 64 * 1024;
  static const partFormatVersion = 'omniflow.backup-part.v1';
  static const indexFormatVersion = 'omniflow.backup-volumes.v1';

  static String bundleIdFor(String archiveSha256) {
    _volumeHash(archiveSha256);
    return 'b' + archiveSha256;
  }

  static String partPath(String bundleId, int number) {
    if (number < 1 || number > maxSegments) {
      throw const FormatException('S03_VOLUME_ORDER');
    }
    _volumeBundleId(bundleId);
    return 'Backups/' + bundleId +
        '.v' + number.toString().padLeft(2, '0') + '.part';
  }

  static String indexPath(String bundleId) {
    _volumeBundleId(bundleId);
    return 'Backups/' + bundleId + '.volumes.json';
  }
}

String _volumeHash(Object? input) {
  if (input is! String ||
      !RegExp(r'^[0-9a-f]{64}$').hasMatch(input)) {
    throw const FormatException('S03_VOLUME_SHA256');
  }
  return input;
}

String _volumeBundleId(Object? input) {
  if (input is! String ||
      !RegExp(r'^b[0-9a-f]{64}$').hasMatch(input)) {
    throw const FormatException('S03_VOLUME_BUNDLE_ID');
  }
  return input;
}

Map<String, Object?> _volumeMap(Object? raw, Set<String> keys) {
  if (raw is! Map || raw.keys.any((v) => v is! String)) {
    throw const FormatException('S03_VOLUME_OBJECT');
  }
  final map = Map<String, Object?>.from(raw);
  if (map.keys.toSet().difference(keys).isNotEmpty ||
      keys.difference(map.keys.toSet()).isNotEmpty) {
    throw const FormatException('S03_VOLUME_FIELDS');
  }
  return map;
}

int _volumeInt(Object? raw, int min, int max) {
  if (raw is! int || raw < min || raw > max) {
    throw const FormatException('S03_VOLUME_NUMBER');
  }
  return raw;
}

class BackupVolumePart {
  const BackupVolumePart({
    required this.number,
    required this.logicalPath,
    required this.offset,
    required this.byteLength,
    required this.sha256,
  });

  final int number;
  final String logicalPath;
  final int offset;
  final int byteLength;
  final String sha256;

  factory BackupVolumePart.fromJson(Object? raw) {
    final data = _volumeMap(raw, {
      'number', 'logicalPath', 'offset', 'byteLength', 'sha256',
    });
    final path = data['logicalPath'];
    if (path is! String) {
      throw const FormatException('S03_VOLUME_PATH');
    }
    return BackupVolumePart(
      number: _volumeInt(data['number'], 1, BackupVolumeFormat.maxSegments),
      logicalPath: backupPath(path),
      offset: _volumeInt(data['offset'], 0, BackupVolumeFormat.archiveByteLimit),
      byteLength: _volumeInt(data['byteLength'],
          1, BackupVolumeFormat.segmentByteLimit),
      sha256: _volumeHash(data['sha256']),
    );
  }

  Map<String, Object?> toJson() => {
    'number': number,
    'logicalPath': logicalPath,
    'offset': offset,
    'byteLength': byteLength,
    'sha256': sha256,
  };
}

/// Untrusted metadata. It intentionally carries no user text, old approvals,
/// credentials, SAF documentId, or claim that any source is file-primary.
class BackupVolumeIndex {
  const BackupVolumeIndex({
    required this.bundleId,
    required this.archiveSha256,
    required this.archiveByteLength,
    required this.sourceSnapshotReceiptSha256,
    required this.parts,
  });

  final String bundleId;
  final String archiveSha256;
  final int archiveByteLength;
  final String sourceSnapshotReceiptSha256;
  final List<BackupVolumePart> parts;

  String get logicalPath => BackupVolumeFormat.indexPath(bundleId);

  Map<String, Object?> toJson() => {
    'formatId': BackupVolumeFormat.formatId,
    'formatVersion': BackupVolumeFormat.version,
    'bundleId': bundleId,
    'archiveSha256': archiveSha256,
    'archiveByteLength': archiveByteLength,
    'sourceSnapshotReceiptSha256': sourceSnapshotReceiptSha256,
    'parts': parts.map((part) => part.toJson()).toList(),
  };

  String toCanonicalJson() {
    BackupVolumeIndex.fromJson(toJson());
    return jsonEncode(toJson());
  }

  List<int> toCanonicalUtf8() => utf8.encode(toCanonicalJson());

  factory BackupVolumeIndex.fromJson(Object? raw) {
    final map = _volumeMap(raw, {
      'formatId', 'formatVersion', 'bundleId', 'archiveSha256',
      'archiveByteLength', 'sourceSnapshotReceiptSha256', 'parts',
    });
    if (map['formatId'] != BackupVolumeFormat.formatId ||
        map['formatVersion'] != BackupVolumeFormat.version) {
      throw const FormatException('S03_VOLUME_FORMAT_UNSUPPORTED');
    }
    final archiveSha = _volumeHash(map['archiveSha256']);
    final bundle = _volumeBundleId(map['bundleId']);
    if (bundle != BackupVolumeFormat.bundleIdFor(archiveSha)) {
      throw const FormatException('S03_VOLUME_BUNDLE_ID');
    }
    final byteLength = _volumeInt(map['archiveByteLength'],
        1, BackupVolumeFormat.archiveByteLimit);
    final sourceReceipt = _volumeHash(map['sourceSnapshotReceiptSha256']);
    final rawParts = map['parts'];
    if (rawParts is! List || rawParts.isEmpty ||
        rawParts.length > BackupVolumeFormat.maxSegments) {
      throw const FormatException('S03_VOLUME_PART_COUNT');
    }
    final parts = List<BackupVolumePart>.unmodifiable(
        rawParts.map(BackupVolumePart.fromJson));
    final expectedCount =
        (byteLength + BackupVolumeFormat.segmentByteLimit - 1) ~/
            BackupVolumeFormat.segmentByteLimit;
    if (expectedCount != parts.length) {
      throw const FormatException('S03_VOLUME_PART_COUNT');
    }
    var position = 0;
    for (var i = 0; i < parts.length; i++) {
      final part = parts[i];
      final expectedBytes = byteLength - position <
              BackupVolumeFormat.segmentByteLimit
          ? byteLength - position
          : BackupVolumeFormat.segmentByteLimit;
      if (part.number != i + 1 ||
          part.logicalPath != BackupVolumeFormat.partPath(bundle, i + 1) ||
          part.offset != position ||
          part.byteLength != expectedBytes) {
        throw const FormatException('S03_VOLUME_GAP_OR_REORDER');
      }
      position += part.byteLength;
    }
    if (position != byteLength) {
      throw const FormatException('S03_VOLUME_LENGTH_MISMATCH');
    }
    return BackupVolumeIndex(
      bundleId: bundle, archiveSha256: archiveSha,
      archiveByteLength: byteLength,
      sourceSnapshotReceiptSha256: sourceReceipt,
      parts: parts,
    );
  }

  factory BackupVolumeIndex.fromCanonicalUtf8(List<int> raw) {
    if (raw.isEmpty || raw.length > BackupVolumeFormat.indexByteLimit) {
      throw const FormatException('S03_VOLUME_INDEX_SIZE');
    }
    final text = utf8.decode(raw, allowMalformed: false);
    final data = jsonDecode(text);
    // No reordered, duplicated or unknown metadata fields/JSON keys.
    if (jsonEncode(data) != text) {
      throw const FormatException('S03_VOLUME_NONCANONICAL_INDEX');
    }
    final parsed = BackupVolumeIndex.fromJson(data);
    if (parsed.toCanonicalJson() != text) {
      throw const FormatException('S03_VOLUME_NONCANONICAL_INDEX');
    }
    return parsed;
  }
}

class BackupVolumePlan {
  const BackupVolumePlan(this.index);
  final BackupVolumeIndex index;

  /// This plan is only a description of candidate byte ranges.
  /// A B2 coordinator must obtain each range from the original unchanged ZIP,
  /// check its hash, and call the ONE S00 writer. No activation can occur here.
  bool get canWrite => false;
  bool get canRestore => false;
}

class BackupVolumePlanner {
  /// Safer B2 entrypoint: inspect the unchanged source ZIP with the existing
  /// S03 policy BEFORE describing segment stages. A partial archive may have
  /// a recoverable multipart byte layout, but it never becomes a complete
  /// backup or an authorized restore merely because this method returns.
  static Future<BackupVolumePlan> preflightAndPlan(
    List<int> archiveBytes, {
    required String sourceSnapshotReceiptSha256,
    bool allowMultipartCandidate = false,
    int? availableFreeBytes,
  }) async {
    // Apply cheap bounds and explicit-choice guards before decompressing ZIP.
    if (!allowMultipartCandidate) {
      throw const FormatException('S03_MULTIPART_OPT_IN_REQUIRED');
    }
    if (archiveBytes.length <= BackupVolumeFormat.singleBlobLimit) {
      throw const FormatException('S03_SINGLE_ARCHIVE_PREFERRED');
    }
    if (archiveBytes.length > BackupVolumeFormat.archiveByteLimit) {
      throw const FormatException('S03_ARCHIVE_TOO_LARGE');
    }
    final inspection = await BackupZipPreflight.inspectBytes(archiveBytes);
    if (inspection.state == BackupPreflightState.rejected ||
        inspection.manifest == null) {
      throw const FormatException('S03_VOLUME_INVALID_ZIP');
    }
    // S00 currently retains independent stage AND user-visible stable files.
    // Budget both sets of segments, index/markers, and recovery headroom.
    // It is not proof that a SAF Provider reserves disk space.
    final stagingBudget = archiveBytes.length * 2 +
        BackupVolumeFormat.maxSegments * 4096 + 4 * 1024 * 1024;
    final requiredBudget =
        stagingBudget > inspection.requiredFreeBytes
            ? stagingBudget : inspection.requiredFreeBytes;
    if (availableFreeBytes != null &&
        (availableFreeBytes < 0 || availableFreeBytes < requiredBudget)) {
      throw const FormatException('S03_VOLUME_INSUFFICIENT_SPACE');
    }
    return plan(archiveBytes,
        sourceSnapshotReceiptSha256: sourceSnapshotReceiptSha256,
        allowMultipartCandidate: true);
  }

  /// Geometry-only helper; DOES NOT verify the archive ZIP or trusted source
  /// receipt. Future B2 wiring must use preflightAndPlan above, not this
  /// helper alone, before calling the actual S00 provider.
  /// A single <=6 MiB archive should instead use the existing S00 single-blob
  /// path. Multipart is explicit opt-in and never silently selected.
  static BackupVolumePlan plan(
    List<int> archiveBytes, {
    required String sourceSnapshotReceiptSha256,
    bool allowMultipartCandidate = false,
  }) {
    if (!allowMultipartCandidate) {
      throw const FormatException('S03_MULTIPART_OPT_IN_REQUIRED');
    }
    if (archiveBytes.length <= BackupVolumeFormat.singleBlobLimit) {
      throw const FormatException('S03_SINGLE_ARCHIVE_PREFERRED');
    }
    if (archiveBytes.length > BackupVolumeFormat.archiveByteLimit) {
      throw const FormatException('S03_ARCHIVE_TOO_LARGE');
    }
    final receipt = _volumeHash(sourceSnapshotReceiptSha256);
    final archiveHash = backupSha256(archiveBytes);
    final bundle = BackupVolumeFormat.bundleIdFor(archiveHash);
    final parts = <BackupVolumePart>[];
    for (var offset = 0; offset < archiveBytes.length;
        offset += BackupVolumeFormat.segmentByteLimit) {
      final number = parts.length + 1;
      final end = archiveBytes.length - offset <
              BackupVolumeFormat.segmentByteLimit
          ? archiveBytes.length
          : offset + BackupVolumeFormat.segmentByteLimit;
      parts.add(BackupVolumePart(
        number: number,
        logicalPath: BackupVolumeFormat.partPath(bundle, number),
        offset: offset,
        byteLength: end - offset,
        sha256: backupSha256(archiveBytes.sublist(offset, end)),
      ));
    }
    final index = BackupVolumeIndex.fromJson({
      'formatId': BackupVolumeFormat.formatId,
      'formatVersion': BackupVolumeFormat.version,
      'bundleId': bundle,
      'archiveSha256': archiveHash,
      'archiveByteLength': archiveBytes.length,
      'sourceSnapshotReceiptSha256': receipt,
      'parts': parts.map((part) => part.toJson()).toList(),
    });
    if (index.toCanonicalUtf8().length >
        BackupVolumeFormat.indexByteLimit) {
      throw const FormatException('S03_VOLUME_INDEX_SIZE');
    }
    return BackupVolumePlan(index);
  }
}

enum BackupVolumeInspectionState { rejected, incomplete, notReady }

class BackupVolumeInspection {
  const BackupVolumeInspection({
    required this.state,
    required this.code,
    required this.verifiedPartCount,
    required this.expectedPartCount,
    this.archivePreflight,
  });

  final BackupVolumeInspectionState state;
  final String code;
  final int verifiedPartCount;
  final int expectedPartCount;
  final BackupPreflightReport? archivePreflight;

  /// B1 cannot trust the volume index, verify S00 receipts, or import data.
  bool get canRestore => false;
}

/// Inspect an explicitly supplied set of bytes (not S00/SAF access). Map key
/// order is irrelevant, but every exact path/offset/length/hash is mandatory.
/// A missing part remains INCOMPLETE, never silently a shortened ZIP.
/// The archive is checked again with the existing S03 ZIP preflight.
class BackupVolumeInspector {
  static Future<BackupVolumeInspection> inspect({
    required List<int> indexBytes,
    required Map<String, List<int>> volumeBytesByLogicalPath,
    String? trustedSourceSnapshotReceiptSha256,
  }) async {
    BackupVolumeInspection reject(String code, int verified, int expected) =>
        BackupVolumeInspection(
          state: BackupVolumeInspectionState.rejected,
          code: code, verifiedPartCount: verified,
          expectedPartCount: expected,
        );
    late final BackupVolumeIndex index;
    try {
      index = BackupVolumeIndex.fromCanonicalUtf8(indexBytes);
    } on FormatException catch (error) {
      return reject(error.message, 0, 0);
    } catch (_) {
      return reject('S03_VOLUME_INDEX_INVALID', 0, 0);
    }
    final count = index.parts.length;
    if (trustedSourceSnapshotReceiptSha256 != null &&
        trustedSourceSnapshotReceiptSha256 !=
            index.sourceSnapshotReceiptSha256) {
      return reject('S03_SNAPSHOT_RECEIPT_MISMATCH', 0, count);
    }
    final expectedPaths = index.parts
        .map((part) => part.logicalPath).toSet();
    if (volumeBytesByLogicalPath.keys
        .any((path) => !expectedPaths.contains(path))) {
      return reject('S03_VOLUME_UNEXPECTED_FILE', 0, count);
    }
    final bytes = BytesBuilder(copy: false);
    var verified = 0, missing = 0;
    for (final part in index.parts) {
      final data = volumeBytesByLogicalPath[part.logicalPath];
      if (data == null) {
        missing++;
        continue;
      }
      if (data.length != part.byteLength) {
        return reject('S03_VOLUME_LENGTH_MISMATCH', verified, count);
      }
      if (backupSha256(data) != part.sha256) {
        return reject('S03_VOLUME_SHA256_MISMATCH', verified, count);
      }
      // Bounded by 64 MiB total; B2 needs a stream-based path before enabling
      // real large-backup restore to avoid memory pressure on Android.
      bytes.add(Uint8List.fromList(data));
      verified++;
    }
    if (missing > 0) {
      return BackupVolumeInspection(
        state: BackupVolumeInspectionState.incomplete,
        code: 'S03_VOLUME_MISSING', verifiedPartCount: verified,
        expectedPartCount: count,
      );
    }
    final assembled = bytes.takeBytes();
    if (assembled.length != index.archiveByteLength) {
      return reject('S03_VOLUME_LENGTH_MISMATCH', verified, count);
    }
    if (backupSha256(assembled) != index.archiveSha256) {
      return reject('S03_ARCHIVE_SHA256_MISMATCH', verified, count);
    }
    final inspection = await BackupZipPreflight.inspectBytes(assembled);
    if (inspection.state == BackupPreflightState.rejected) {
      return reject(inspection.issues.first.code, verified, count);
    }
    return BackupVolumeInspection(
      state: BackupVolumeInspectionState.notReady,
      code: inspection.state == BackupPreflightState.partial
          ? 'S03_ARCHIVE_PARTIAL' : 'S03_WRITER_NOT_READY',
      verifiedPartCount: verified, expectedPartCount: count,
      archivePreflight: inspection,
    );
  }
}
