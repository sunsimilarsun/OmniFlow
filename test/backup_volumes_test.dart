import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_digest.dart';
import 'package:omniflow/src/storage/backup_manifest.dart';
import 'package:omniflow/src/storage/backup_volumes.dart';
import 'package:omniflow/src/storage/backup_zip_preflight.dart';

const sourceReceiptHash =
    'cccccccccccccccccccccccccccccccc'
    'cccccccccccccccccccccccccccccccc';

/// Independent STORE-only ZIP fixture. No production parser or writer reuse.
Uint8List _storedZip(Map<String, List<int>> files) {
  final local = BytesBuilder(copy: false);
  final central = BytesBuilder(copy: false);
  void word(BytesBuilder b, int n) =>
      b.add([n & 255, (n >>> 8) & 255]);
  void dword(BytesBuilder b, int n) =>
      b.add([n & 255, (n >>> 8) & 255,
        (n >>> 16) & 255, (n >>> 24) & 255]);
  int crc32(List<int> bytes) {
    var crc = 0xffffffff;
    for (final b in bytes) {
      crc ^= b;
      for (var n = 0; n < 8; n++) {
        crc = (crc & 1) == 0
            ? crc >>> 1 : (crc >>> 1) ^ 0xedb88320;
      }
    }
    return (crc ^ 0xffffffff) & 0xffffffff;
  }

  for (final pair in files.entries) {
    final filename = utf8.encode(pair.key);
    final data = pair.value;
    final crc = crc32(data);
    final start = local.length;
    dword(local, 0x04034b50);
    word(local, 20); word(local, 0x800); word(local, 0);
    word(local, 0); word(local, 0);
    dword(local, crc);
    dword(local, data.length); dword(local, data.length);
    word(local, filename.length); word(local, 0);
    local.add(filename); local.add(data);

    dword(central, 0x02014b50);
    word(central, 20); word(central, 20);
    word(central, 0x800); word(central, 0);
    word(central, 0); word(central, 0);
    dword(central, crc);
    dword(central, data.length); dword(central, data.length);
    word(central, filename.length); word(central, 0);
    word(central, 0); word(central, 0); word(central, 0);
    dword(central, 0); dword(central, start);
    central.add(filename);
  }
  final output = BytesBuilder(copy: false);
  output.add(local.takeBytes());
  final dirStart = output.length;
  final directory = central.takeBytes();
  output.add(directory);
  dword(output, 0x06054b50);
  word(output, 0); word(output, 0);
  word(output, files.length); word(output, files.length);
  dword(output, directory.length); dword(output, dirStart);
  word(output, 0);
  return output.takeBytes();
}

Uint8List _largeValidZip() {
  final payload = Uint8List(
      BackupVolumeFormat.singleBlobLimit + 1024);
  payload.fillRange(0, payload.length, 65);
  final manifest = BackupManifest.fromJson({
    'formatId': BackupFormat.id,
    'formatVersion': BackupFormat.version,
    'workspaceId': 'source-workspace',
    'createdAt': '2026-10-28T00:00:00Z',
    'modules': [{
      'moduleId': 's01',
      'schemaVersion': 1,
      'sourceRevision': 'revision:2',
      'sourceWatermark': 'watermark:2',
      'snapshotReceiptSha256': sourceReceiptHash,
      'authorityState': 'legacy_authority',
      'coverage': 'partial',
      'sourceCount': 0,
      'includedCount': 0,
      'omittedCount': 0,
      'relationCount': 0,
      'entityIds': <String>[],
      'relations': <Object>[],
      'requires': <String>['s00'],
      'privacyFlags': <String>['personal_content'],
      'files': [{
        'path': 'payload/s01/large.md',
        'byteLength': payload.length,
        'sha256': backupSha256(payload),
      }],
    }],
    'partialReasons': <String>['selected_subset'],
  });
  return _storedZip({
    BackupFormat.manifestPath: manifest.toCanonicalUtf8(),
    'payload/s01/large.md': payload,
  });
}

Map<String, List<int>> _volumeData(
    BackupVolumeIndex index, List<int> originalZip) => {
  for (final part in index.parts)
    part.logicalPath: originalZip.sublist(
        part.offset, part.offset + part.byteLength),
};

void main() {
  late Uint8List validZip;
  late BackupVolumePlan plan;

  setUpAll(() {
    validZip = _largeValidZip();
    plan = BackupVolumePlanner.plan(validZip,
        sourceSnapshotReceiptSha256: sourceReceiptHash,
        allowMultipartCandidate: true);
  });

  test('multipart format never selected silently without opt-in', () {
    expect(() => BackupVolumePlanner.plan(validZip,
        sourceSnapshotReceiptSha256: sourceReceiptHash),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_MULTIPART_OPT_IN_REQUIRED')));
  });

  test('single ZIP path remains preferred under real 6 MiB limit', () {
    expect(() => BackupVolumePlanner.plan(
        Uint8List(BackupVolumeFormat.singleBlobLimit),
        sourceSnapshotReceiptSha256: sourceReceiptHash,
        allowMultipartCandidate: true),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_SINGLE_ARCHIVE_PREFERRED')));
  });

  test('reject unsupported archive budget without allocating that archive', () {
    final wire = Map<String, dynamic>.from(
        jsonDecode(plan.index.toCanonicalJson()) as Map);
    wire['archiveByteLength'] = BackupVolumeFormat.archiveByteLimit + 1;
    expect(() => BackupVolumeIndex.fromJson(wire),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_VOLUME_NUMBER')));
  });

  test('B2 candidate plan requires the full ZIP to pass read-only preflight',
      () async {
    final checked = await BackupVolumePlanner.preflightAndPlan(validZip,
      sourceSnapshotReceiptSha256: sourceReceiptHash,
      allowMultipartCandidate: true);
    expect(checked.index.archiveSha256, backupSha256(validZip));
    expect(checked.canWrite, false);
    expect(checked.canRestore, false);
  });

  test('multipart staging budget includes both S00 stage and stable copies',
      () async {
    await expectLater(
      BackupVolumePlanner.preflightAndPlan(validZip,
          sourceSnapshotReceiptSha256: sourceReceiptHash,
          allowMultipartCandidate: true,
          availableFreeBytes: 1),
      throwsA(isA<FormatException>().having(
          (e) => e.message, 'code', 'S03_VOLUME_INSUFFICIENT_SPACE')));
  });

  test('invalid large byte buffer cannot bypass ZIP preflight before staging',
      () async {
    final invalid = Uint8List(
        BackupVolumeFormat.singleBlobLimit + 1);
    await expectLater(
      BackupVolumePlanner.preflightAndPlan(invalid,
        sourceSnapshotReceiptSha256: sourceReceiptHash,
        allowMultipartCandidate: true),
      throwsA(isA<FormatException>().having(
          (e) => e.message, 'code', 'S03_VOLUME_INVALID_ZIP')));
  });

  test('deterministic 4 MiB volume ranges have no gaps or overlapping bytes', () {
    final index = plan.index;
    expect(index.archiveByteLength, validZip.length);
    expect(index.archiveSha256, backupSha256(validZip));
    expect(index.bundleId, 'b' + backupSha256(validZip));
    expect(index.parts.length, 2);
    expect(index.parts[0].offset, 0);
    expect(index.parts[0].byteLength,
        BackupVolumeFormat.segmentByteLimit);
    expect(index.parts[1].offset,
        BackupVolumeFormat.segmentByteLimit);
    expect(index.parts[1].byteLength,
        validZip.length - BackupVolumeFormat.segmentByteLimit);
    expect(index.parts[0].logicalPath,
        BackupVolumeFormat.partPath(index.bundleId, 1));
    expect(index.parts[1].logicalPath,
        BackupVolumeFormat.partPath(index.bundleId, 2));
    expect(index.logicalPath,
        BackupVolumeFormat.indexPath(index.bundleId));
    expect(index.parts[0].byteLength,
        lessThan(BackupVolumeFormat.singleBlobLimit));
    expect(plan.canWrite, false);
    expect(plan.canRestore, false);
  });

  test('volume index strict canonical roundtrip preserves every SHA and size', () {
    final bytes = plan.index.toCanonicalUtf8();
    final decoded = BackupVolumeIndex.fromCanonicalUtf8(bytes);
    expect(decoded.toCanonicalUtf8(), bytes);
    expect(decoded.archiveSha256, plan.index.archiveSha256);
    expect(decoded.sourceSnapshotReceiptSha256, sourceReceiptHash);
    expect(decoded.parts.map((p) => p.sha256),
        plan.index.parts.map((p) => p.sha256));
    expect(decoded.logicalPath, plan.index.logicalPath);
  });

  test('all volumes verified, reconstructed ZIP still cannot restore', () async {
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: _volumeData(plan.index, validZip),
      trustedSourceSnapshotReceiptSha256: sourceReceiptHash,
    );
    expect(result.state, BackupVolumeInspectionState.notReady);
    expect(result.code, 'S03_ARCHIVE_PARTIAL');
    expect(result.verifiedPartCount, plan.index.parts.length);
    expect(result.archivePreflight!.state, BackupPreflightState.partial);
    expect(result.archivePreflight!.canRestore, false);
    expect(result.canRestore, false);
  });

  test('missing last volume is an incomplete bundle, never a truncated ZIP',
      () async {
    final data = _volumeData(plan.index, validZip);
    data.remove(plan.index.parts.last.logicalPath);
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: data,
    );
    expect(result.state, BackupVolumeInspectionState.incomplete);
    expect(result.code, 'S03_VOLUME_MISSING');
    expect(result.verifiedPartCount, 1);
    expect(result.archivePreflight, isNull);
  });

  test('order of map values does not decide archive byte order', () async {
    final source = _volumeData(plan.index, validZip);
    final reversed = <String, List<int>>{
      for (final key in source.keys.toList().reversed) key: source[key]!,
    };
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: reversed,
    );
    expect(result.state, BackupVolumeInspectionState.notReady);
    expect(result.verifiedPartCount, 2);
  });

  test('swapped volume contents cannot be accepted under correct filenames',
      () async {
    final source = _volumeData(plan.index, validZip);
    final a = plan.index.parts.first.logicalPath;
    final b = plan.index.parts.last.logicalPath;
    final swap = <String, List<int>>{a: source[b]!, b: source[a]!};
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: swap,
    );
    expect(result.state, BackupVolumeInspectionState.rejected);
    expect(result.code, 'S03_VOLUME_LENGTH_MISMATCH');
  });

  test('corrupted and truncated individual volume rejected', () async {
    final source = _volumeData(plan.index, validZip);
    final first = plan.index.parts.first.logicalPath;
    final changed = Uint8List.fromList(source[first]!);
    changed[0] ^= 1;
    source[first] = changed;
    final corrupted = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: source,
    );
    expect(corrupted.state, BackupVolumeInspectionState.rejected);
    expect(corrupted.code, 'S03_VOLUME_SHA256_MISMATCH');

    final missingBytes = _volumeData(plan.index, validZip);
    missingBytes[first] = missingBytes[first]!.sublist(0, 100);
    final short = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: missingBytes,
    );
    expect(short.state, BackupVolumeInspectionState.rejected);
    expect(short.code, 'S03_VOLUME_LENGTH_MISMATCH');
  });

  test('unlisted extra files are not guessed to be part of backup', () async {
    final extra = _volumeData(plan.index, validZip);
    extra['Backups/unknown.part'] = [1, 2, 3];
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: extra,
    );
    expect(result.state, BackupVolumeInspectionState.rejected);
    expect(result.code, 'S03_VOLUME_UNEXPECTED_FILE');
  });

  test('source receipt mismatch refuses even intact volumes', () async {
    final result = await BackupVolumeInspector.inspect(
      indexBytes: plan.index.toCanonicalUtf8(),
      volumeBytesByLogicalPath: _volumeData(plan.index, validZip),
      trustedSourceSnapshotReceiptSha256: List.filled(64, 'b').join(),
    );
    expect(result.state, BackupVolumeInspectionState.rejected);
    expect(result.code, 'S03_SNAPSHOT_RECEIPT_MISMATCH');
  });

  test('changed or reordered index part offset fails without any SAF writes',
      () {
    final wire = Map<String, dynamic>.from(
        jsonDecode(plan.index.toCanonicalJson()) as Map);
    final parts = (wire['parts'] as List).map(
        (p) => Map<String, dynamic>.from(p as Map)).toList();
    parts.last['offset'] = 0;
    wire['parts'] = parts;
    expect(() => BackupVolumeIndex.fromJson(wire),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_VOLUME_GAP_OR_REORDER')));

    final swapped = Map<String, dynamic>.from(
        jsonDecode(plan.index.toCanonicalJson()) as Map);
    swapped['parts'] = parts.reversed.toList();
    expect(() => BackupVolumeIndex.fromJson(swapped), throwsFormatException);
  });

  test('unknown schema, duplicate canonical fields and extra paths fail closed',
      () {
    final index = plan.index.toCanonicalJson();
    final changedVersion = Map<String, dynamic>.from(jsonDecode(index) as Map);
    changedVersion['formatVersion'] = 2;
    expect(() => BackupVolumeIndex.fromJson(changedVersion),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_VOLUME_FORMAT_UNSUPPORTED')));
    final unknown = Map<String, dynamic>.from(jsonDecode(index) as Map);
    unknown['approvalToken'] = 'should-not-appear';
    expect(() => BackupVolumeIndex.fromJson(unknown), throwsFormatException);
    final duplicate = index.replaceFirst(
        '"formatVersion":1', '"formatVersion":1,"formatVersion":1');
    expect(() => BackupVolumeIndex.fromCanonicalUtf8(utf8.encode(duplicate)),
        throwsFormatException);
    expect(() => BackupVolumeIndex.fromCanonicalUtf8(
        utf8.encode(' $index')), throwsFormatException);
  });

  test('falsified canonical bundle ID is rejected even when shape looks valid',
      () {
    final fake = Map<String, dynamic>.from(
        jsonDecode(plan.index.toCanonicalJson()) as Map);
    fake['bundleId'] = 'b' + sourceReceiptHash;
    expect(() => BackupVolumeIndex.fromJson(fake),
        throwsA(isA<FormatException>().having(
            (e) => e.message, 'code', 'S03_VOLUME_BUNDLE_ID')));
  });

  test('a malformed index cannot expose ZIP contents in errors', () async {
    final result = await BackupVolumeInspector.inspect(
      indexBytes: utf8.encode('private ZIP bytes: SECRET'),
      volumeBytesByLogicalPath: const {},
    );
    expect(result.state, BackupVolumeInspectionState.rejected);
    expect(result.archivePreflight, isNull);
    expect(result.code, isNot(contains('SECRET')));
    expect(result.canRestore, false);
  });
}
