import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'backup_digest.dart';
import 'backup_manifest.dart';

/// Pure, read-only archive inspection. It never opens SAF, writes a business
/// record, changes authority, replays an action or executes a .user.js file.
enum BackupPreflightState { rejected, partial, notReady }

class BackupPreflightIssue {
  const BackupPreflightIssue(this.code, this.details);
  final String code;
  final String details;
}

class BackupRestoreImpact {
  const BackupRestoreImpact({
    required this.moduleId, required this.incoming,
    required this.createCandidates, required this.conflicts,
    required this.action,
  });
  final String moduleId;
  final int incoming;
  final int? createCandidates; // null until the live store is queried
  final int? conflicts;
  final String action; // "not_ready": no writer exists in B1
}

class BackupPreflightReport {
  const BackupPreflightReport({
    required this.state,
    required this.issues,
    required this.expandedBytes,
    required this.requiredFreeBytes,
    required this.impacts,
    this.manifest,
  });
  final BackupPreflightState state;
  final List<BackupPreflightIssue> issues;
  final int expandedBytes;
  final int requiredFreeBytes;
  final List<BackupRestoreImpact> impacts;
  final BackupManifest? manifest;

  /// B1 has no verified domain snapshot or S00 restore writer; always false.
  bool get canRestore => false;
}

class _ZipEntry {
  const _ZipEntry({
    required this.path, required this.flags, required this.method,
    required this.crc32, required this.compressedSize,
    required this.uncompressedSize, required this.localOffset,
  });
  final String path;
  final int flags;
  final int method;
  final int crc32;
  final int compressedSize;
  final int uncompressedSize;
  final int localOffset;
}

class _ZipContents {
  const _ZipContents(this.bytes, this.entries, this.centralStart);
  final Uint8List bytes;
  final List<_ZipEntry> entries;
  final int centralStart;
}

class BackupZipPreflight {
  static const maxArchiveBytes = 64 * 1024 * 1024;
  static const maxTotalExpandedBytes = 96 * 1024 * 1024;
  static const maxEntryExpandedBytes = 8 * 1024 * 1024;
  static const maxExpansionRatio = 100;

  static Future<BackupPreflightReport> inspectBytes(
    List<int> zip, {
    Map<String, Set<String>>? existingEntityIds,
    int? availableFreeBytes,
  }) async {
    var expanded = 0;
    var requiredFree = 0;
    BackupManifest? manifest;
    try {
      if (zip.length > maxArchiveBytes) {
        throw const FormatException('S03_ARCHIVE_TOO_LARGE');
      }
      final archive = _parseCentralDirectory(Uint8List.fromList(zip));
      if (archive.entries.fold<int>(0,
          (sum, e) => sum + e.uncompressedSize) > maxTotalExpandedBytes) {
        throw const FormatException('S03_EXPANDED_ARCHIVE_TOO_LARGE');
      }
      final byPath = {for (final e in archive.entries) e.path: e};
      final root = byPath[BackupFormat.manifestPath];
      if (root == null) {
        throw const FormatException('S03_MISSING_MANIFEST');
      }
      if (root.uncompressedSize > BackupFormat.maxManifestBytes) {
        throw const FormatException('S03_MANIFEST_SIZE');
      }
      final rawManifest = await _inflateEntry(archive, root);
      manifest = BackupManifest.fromCanonicalUtf8(rawManifest);
      expanded += rawManifest.length;

      final declared = <String, BackupFileManifest>{
        for (final m in manifest.modules)
          for (final file in m.files) file.path: file,
      };
      if (byPath.length != declared.length + 1 ||
          declared.keys.any((p) => !byPath.containsKey(p))) {
        throw const FormatException('S03_PAYLOAD_MANIFEST_MISMATCH');
      }
      for (final file in declared.values) {
        final entry = byPath[file.path]!;
        if (entry.uncompressedSize != file.byteLength) {
          throw const FormatException('S03_DECLARED_LENGTH_MISMATCH');
        }
        if (_forbiddenPath(file.path)) {
          throw const FormatException('S03_PRIVATE_PATH');
        }
        if (!_portableExtension(file.path)) {
          throw const FormatException('S03_UNSUPPORTED_PAYLOAD');
        }
        final bytes = await _inflateEntry(archive, entry);
        expanded += bytes.length;
        if (expanded > maxTotalExpandedBytes) {
          throw const FormatException('S03_EXPANDED_ARCHIVE_TOO_LARGE');
        }
        if (backupSha256(bytes) != file.sha256) {
          throw const FormatException('S03_SHA256_MISMATCH');
        }
        _inspectPrivacy(bytes);
      }
      // Never equate the source's self-reported "complete" with trusted
      // provenance; closure is checked, but only a future domain receipt
      // comparison can establish actual source completeness.
      final ids = <String, Set<String>>{
        for (final m in manifest.modules) m.moduleId: m.entityIds.toSet(),
      };
      for (final module in manifest.modules) {
        for (final relation in module.relations) {
          if (!(ids[relation.toModule]?.contains(relation.toId) ?? false)) {
            throw const FormatException('S03_RELATION_NOT_CLOSED');
          }
        }
        for (final dependency in module.requires) {
          if (dependency != 's00' && !ids.containsKey(dependency)) {
            throw const FormatException('S03_DEPENDENCY_MISSING');
          }
        }
      }
      requiredFree = expanded * 2 + 4 * 1024 * 1024;
      if (availableFreeBytes != null &&
          (availableFreeBytes < 0 || availableFreeBytes < requiredFree)) {
        throw const FormatException('S03_INSUFFICIENT_SPACE');
      }

      final impacts = <BackupRestoreImpact>[];
      for (final module in manifest.modules) {
        final known = existingEntityIds?[module.moduleId];
        final collisionCount = known == null
            ? null
            : module.entityIds.where(known.contains).length;
        impacts.add(BackupRestoreImpact(
          moduleId: module.moduleId,
          incoming: module.includedCount,
          createCandidates: collisionCount == null
              ? null : module.includedCount - collisionCount,
          conflicts: collisionCount,
          action: 'not_ready',
        ));
      }
      final isPartial = manifest.isPartial;
      return BackupPreflightReport(
        state: isPartial
            ? BackupPreflightState.partial
            : BackupPreflightState.notReady,
        issues: [
          if (isPartial)
            const BackupPreflightIssue('S03_PARTIAL_ARCHIVE',
                'Some modules or verified source records are missing.'),
          const BackupPreflightIssue('S03_WRITER_NOT_READY',
              'S00 writer and domain snapshot trust are not connected.'),
        ],
        expandedBytes: expanded, requiredFreeBytes: requiredFree,
        impacts: List.unmodifiable(impacts), manifest: manifest,
      );
    } on FormatException catch (e) {
      return BackupPreflightReport(
        state: BackupPreflightState.rejected,
        issues: [BackupPreflightIssue(
          e.message, e.source?.toString() ?? 'Archive rejected without writes.',
        )],
        expandedBytes: expanded, requiredFreeBytes: requiredFree,
        impacts: const [], manifest: manifest,
      );
    } catch (_) {
      // Never expose raw byte contents, credentials, paths or exception dumps.
      return BackupPreflightReport(
        state: BackupPreflightState.rejected,
        issues: const [BackupPreflightIssue('S03_ZIP_DECODE_FAILED',
            'Archive could not be validated without writes.')],
        expandedBytes: expanded, requiredFreeBytes: requiredFree,
        impacts: const [], manifest: manifest,
      );
    }
  }

  static _ZipContents _parseCentralDirectory(Uint8List data) {
    if (data.length < 22) throw const FormatException('S03_INVALID_ZIP');
    final view = ByteData.sublistView(data);
    int u16(int at) {
      if (at < 0 || at + 2 > data.length) {
        throw const FormatException('S03_TRUNCATED_ZIP');
      }
      return view.getUint16(at, Endian.little);
    }
    int u32(int at) {
      if (at < 0 || at + 4 > data.length) {
        throw const FormatException('S03_TRUNCATED_ZIP');
      }
      return view.getUint32(at, Endian.little);
    }

    // Reject trailing bytes, fake EOCD offsets and multi-disk archives.
    var end = -1;
    final min = data.length - (65535 + 22) > 0
        ? data.length - (65535 + 22) : 0;
    for (var i = data.length - 22; i >= min; i--) {
      if (u32(i) == 0x06054b50 && i + 22 + u16(i + 20) == data.length) {
        end = i;
        break;
      }
    }
    if (end < 0 || u16(end + 4) != 0 || u16(end + 6) != 0 ||
        u16(end + 8) != u16(end + 10) ||
        u16(end + 8) > BackupFormat.maxEntries) {
      throw const FormatException('S03_INVALID_ZIP_DIRECTORY');
    }
    final numEntries = u16(end + 10);
    final dirSize = u32(end + 12);
    final dirStart = u32(end + 16);
    if (dirSize == 0xffffffff || dirStart == 0xffffffff ||
        dirStart + dirSize != end) {
      throw const FormatException('S03_UNSUPPORTED_ZIP_LAYOUT');
    }
    final entries = <_ZipEntry>[];
    final seen = <String>{};
    var cursor = dirStart;
    for (var i = 0; i < numEntries; i++) {
      if (cursor + 46 > end || u32(cursor) != 0x02014b50) {
        throw const FormatException('S03_INVALID_CENTRAL_ENTRY');
      }
      final flags = u16(cursor + 8);
      final method = u16(cursor + 10);
      if (flags & ~0x808 != 0 || !{0, 8}.contains(method)) {
        throw const FormatException('S03_UNSUPPORTED_ZIP_FEATURE');
      }
      final compressed = u32(cursor + 20);
      final uncompressed = u32(cursor + 24);
      final nameLen = u16(cursor + 28);
      final extraLen = u16(cursor + 30);
      final commentLen = u16(cursor + 32);
      final localOffset = u32(cursor + 42);
      final last = cursor + 46 + nameLen + extraLen + commentLen;
      if (extraLen != 0 || commentLen != 0) {
        throw const FormatException('S03_UNSUPPORTED_ZIP_EXTRA');
      }
      if (last > end || u16(cursor + 34) != 0 ||
          compressed == 0xffffffff || uncompressed == 0xffffffff ||
          localOffset == 0xffffffff) {
        throw const FormatException('S03_UNSUPPORTED_ZIP_LAYOUT');
      }
      final fileName = data.sublist(cursor + 46, cursor + 46 + nameLen);
      if (flags & 0x800 == 0 && fileName.any((b) => b > 127)) {
        throw const FormatException('S03_AMBIGUOUS_ZIP_ENCODING');
      }
      final name = backupPath(utf8.decode(fileName, allowMalformed: false));
      if (!seen.add(name.toLowerCase())) {
        throw const FormatException('S03_DUPLICATE_ZIP_PATH');
      }
      // Symlinks and special files must not be extracted as ordinary files.
      final unixMode = (u32(cursor + 38) >>> 16) & 0xf000;
      if (unixMode == 0xa000 || unixMode == 0x4000) {
        throw const FormatException('S03_ZIP_SPECIAL_FILE');
      }
      if (compressed > maxArchiveBytes ||
          uncompressed > maxEntryExpandedBytes ||
          (uncompressed > 0 &&
              (compressed == 0 || uncompressed > compressed * maxExpansionRatio))) {
        throw const FormatException('S03_ZIP_BOMB_LIMIT');
      }
      entries.add(_ZipEntry(
        path: name, flags: flags, method: method,
        crc32: u32(cursor + 16), compressedSize: compressed,
        uncompressedSize: uncompressed, localOffset: localOffset,
      ));
      cursor = last;
    }
    if (cursor != end || entries.isEmpty) {
      throw const FormatException('S03_INVALID_ZIP_DIRECTORY');
    }

    // Verify local headers, data ranges and optional data descriptors. All
    // local records must form one contiguous prefix before the directory.
    final ordered = [...entries]..sort((a, b) =>
        a.localOffset.compareTo(b.localOffset));
    var expectedOffset = 0;
    for (var i = 0; i < ordered.length; i++) {
      final entry = ordered[i];
      final at = entry.localOffset;
      if (at != expectedOffset || at + 30 > dirStart ||
          u32(at) != 0x04034b50 ||
          u16(at + 6) != entry.flags || u16(at + 8) != entry.method) {
        throw const FormatException('S03_LOCAL_HEADER_CONFLICT');
      }
      final nameLen = u16(at + 26), extraLen = u16(at + 28);
      if (extraLen != 0) {
        throw const FormatException('S03_UNSUPPORTED_ZIP_EXTRA');
      }
      final bodyStart = at + 30 + nameLen + extraLen;
      final bodyEnd = bodyStart + entry.compressedSize;
      if (bodyEnd > dirStart ||
          utf8.decode(data.sublist(at + 30, at + 30 + nameLen),
              allowMalformed: false) != entry.path) {
        throw const FormatException('S03_LOCAL_HEADER_CONFLICT');
      }
      final descriptor = entry.flags & 8 != 0;
      if (!descriptor &&
          (u32(at + 14) != entry.crc32 ||
              u32(at + 18) != entry.compressedSize ||
              u32(at + 22) != entry.uncompressedSize)) {
        throw const FormatException('S03_LOCAL_HEADER_CONFLICT');
      }
      if (descriptor &&
          ((u32(at + 14) != 0 && u32(at + 14) != entry.crc32) ||
              (u32(at + 18) != 0 && u32(at + 18) != entry.compressedSize) ||
              (u32(at + 22) != 0 && u32(at + 22) != entry.uncompressedSize))) {
        throw const FormatException('S03_LOCAL_HEADER_CONFLICT');
      }
      final next = i + 1 == ordered.length
          ? dirStart : ordered[i + 1].localOffset;
      if (!descriptor) {
        if (bodyEnd != next) {
          throw const FormatException('S03_HIDDEN_ZIP_BYTES');
        }
      } else {
        final hasSignature = next - bodyEnd == 16 &&
            u32(bodyEnd) == 0x08074b50;
        if (!hasSignature && next - bodyEnd != 12) {
          throw const FormatException('S03_INVALID_ZIP_DESCRIPTOR');
        }
        final p = bodyEnd + (hasSignature ? 4 : 0);
        if (u32(p) != entry.crc32 ||
            u32(p + 4) != entry.compressedSize ||
            u32(p + 8) != entry.uncompressedSize) {
          throw const FormatException('S03_INVALID_ZIP_DESCRIPTOR');
        }
      }
      expectedOffset = next;
    }
    return _ZipContents(data, entries, dirStart);
  }

  static Future<Uint8List> _inflateEntry(
      _ZipContents archive, _ZipEntry entry) async {
    final data = archive.bytes;
    final view = ByteData.sublistView(data);
    final name = view.getUint16(entry.localOffset + 26, Endian.little);
    final extra = view.getUint16(entry.localOffset + 28, Endian.little);
    final from = entry.localOffset + 30 + name + extra;
    final compressed = data.sublist(from, from + entry.compressedSize);
    final builder = BytesBuilder(copy: false);
    var length = 0;
    final stream = entry.method == 0
        ? Stream<List<int>>.value(compressed)
        : Stream<List<int>>.value(compressed)
            .transform(ZLibDecoder(raw: true));
    await for (final chunk in stream) {
      length += chunk.length;
      if (length > entry.uncompressedSize ||
          length > maxEntryExpandedBytes) {
        throw const FormatException('S03_ZIP_BOMB_LIMIT');
      }
      builder.add(chunk);
    }
    if (length != entry.uncompressedSize) {
      throw const FormatException('S03_DECOMPRESSED_LENGTH_MISMATCH');
    }
    final bytes = builder.takeBytes();
    if (_crc32(bytes) != entry.crc32) {
      throw const FormatException('S03_CRC32_MISMATCH');
    }
    return bytes;
  }

  static int _crc32(Uint8List bytes) {
    var crc = 0xffffffff;
    for (final b in bytes) {
      crc ^= b;
      for (var i = 0; i < 8; i++) {
        crc = (crc & 1) == 0
            ? (crc >>> 1) : ((crc >>> 1) ^ 0xedb88320);
      }
    }
    return (crc ^ 0xffffffff) & 0xffffffff;
  }

  static bool _forbiddenPath(String path) {
    return RegExp(
      r'(?:^|[/_.-])(?:secret|credential|cookie|keystore|'
      r'sharedpreferences|downloadindex|cache|appwidget|'
      r'media3|token|private|approval|authorization)(?:[/_.-]|$)',
      caseSensitive: false,
    ).hasMatch(path);
  }

  static bool _portableExtension(String path) {
    return RegExp(
      r'\.(json|md|markdown|txt|opml|html|ics|xml|m3u|user\.js),
    ).hasMatch(path);
  }

  static void _inspectPrivacy(Uint8List bytes) {
    String value;
    try {
      value = utf8.decode(bytes, allowMalformed: false);
    } on FormatException {
      throw const FormatException('S03_NON_TEXT_PAYLOAD_UNSUPPORTED');
    }
    // Deliberately fail closed for suspected tokens even in freeform text.
    // An owner's domain-level privacy audit is still required in B2.
    if (RegExp(
      r'(?:api[_-]?key|access[_-]?token|refresh[_-]?token|'
      r'client[_-]?secret|credential[_-]?(?:ref|id)?|'
      r'authorization|cookie|password|appwidget[_-]?id|'
      r'downloadindex)\s*["' + "'" + r'=:]',
      caseSensitive: false,
    ).hasMatch(value) ||
        RegExp(
          r'(?:x-amz-signature|x-amz-credential|x-amz-security-token|'
          r'x-goog-signature|[?&](?:token|sig|signature|expires|auth|key)=|'
          r'\bbearer\s+[A-Za-z0-9._~+/=-]{8,})',
          caseSensitive: false,
        ).hasMatch(value)) {
      throw const FormatException('S03_SENSITIVE_PAYLOAD');
    }
  }
}
,
    ).hasMatch(path);
  }

  static void _inspectPrivacy(Uint8List bytes) {
    String value;
    try {
      value = utf8.decode(bytes, allowMalformed: false);
    } on FormatException {
      throw const FormatException('S03_NON_TEXT_PAYLOAD_UNSUPPORTED');
    }
    // Deliberately fail closed for suspected tokens even in freeform text.
    // An owner's domain-level privacy audit is still required in B2.
    if (RegExp(
      r'(?:api[_-]?key|access[_-]?token|refresh[_-]?token|'
      r'client[_-]?secret|credential[_-]?(?:ref|id)?|'
      r'authorization|cookie|password|appwidget[_-]?id|'
      r'downloadindex)\s*["' + "'" + r'=:]',
      caseSensitive: false,
    ).hasMatch(value) ||
        RegExp(
          r'(?:x-amz-signature|x-amz-credential|x-amz-security-token|'
          r'x-goog-signature|[?&](?:token|sig|signature|expires|auth|key)=|'
          r'\bbearer\s+[A-Za-z0-9._~+/=-]{8,})',
          caseSensitive: false,
        ).hasMatch(value)) {
      throw const FormatException('S03_SENSITIVE_PAYLOAD');
    }
  }
}
