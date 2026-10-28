import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_digest.dart';
import 'package:omniflow/src/storage/backup_export_policy.dart';
import 'package:omniflow/src/storage/backup_identity_ledger.dart';
import 'package:omniflow/src/storage/backup_manifest.dart';
import 'package:omniflow/src/storage/backup_zip_preflight.dart';

class _File {
  const _File(this.name, this.content,
      {this.deflated = false, this.reportedSize, this.rawName});
  final String name;
  final List<int> content;
  final bool deflated;
  final int? reportedSize;
  final List<int>? rawName;
}

/// ZIP fixture writer, independent of the production ZIP parser.
Uint8List _zip(List<_File> entries) {
  final local = BytesBuilder();
  final central = BytesBuilder();
  void u16(BytesBuilder b, int n) =>
      b.add([n & 255, (n >>> 8) & 255]);
  void u32(BytesBuilder b, int n) =>
      b.add([n & 255, (n >>> 8) & 255,
        (n >>> 16) & 255, (n >>> 24) & 255]);
  int crc32(List<int> bytes) {
    var crc = 0xffffffff;
    for (final byte in bytes) {
      crc ^= byte;
      for (var i = 0; i < 8; i++) {
        crc = (crc & 1) == 0
            ? crc >>> 1 : (crc >>> 1) ^ 0xedb88320;
      }
    }
    return (crc ^ 0xffffffff) & 0xffffffff;
  }

  for (final entry in entries) {
    final name = entry.rawName ?? utf8.encode(entry.name);
    final data = entry.deflated
        ? ZLibEncoder(raw: true).convert(entry.content)
        : entry.content;
    final offset = local.length;
    final method = entry.deflated ? 8 : 0;
    final size = entry.reportedSize ?? entry.content.length;
    final crc = crc32(entry.content);

    u32(local, 0x04034b50);
    u16(local, 20); u16(local, 0x800); u16(local, method);
    u16(local, 0); u16(local, 0);
    u32(local, crc); u32(local, data.length); u32(local, size);
    u16(local, name.length); u16(local, 0);
    local.add(name); local.add(data);

    u32(central, 0x02014b50);
    u16(central, 20); u16(central, 20);
    u16(central, 0x800); u16(central, method);
    u16(central, 0); u16(central, 0);
    u32(central, crc); u32(central, data.length); u32(central, size);
    u16(central, name.length); u16(central, 0);
    u16(central, 0); u16(central, 0); u16(central, 0);
    u32(central, 0); u32(central, offset);
    central.add(name);
  }
  final result = BytesBuilder();
  result.add(local.takeBytes());
  final start = result.length;
  final dir = central.takeBytes();
  result.add(dir);
  u32(result, 0x06054b50);
  u16(result, 0); u16(result, 0);
  u16(result, entries.length); u16(result, entries.length);
  u32(result, dir.length); u32(result, start);
  u16(result, 0);
  return result.takeBytes();
}

const _digest = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';

Map<String, Object?> _module(
    String moduleId, {
    String coverage = 'complete',
    String authority = 'legacy_authority',
    List<String> entityIds = const [],
    List<Map<String, Object?>> relations = const [],
    List<Map<String, Object?>> files = const [],
    List<String> requires = const ['s00'],
    List<String> privacyFlags = const [],
    int? sourceCount,
    int? omittedCount,
  }) => {
    'moduleId': moduleId,
    'schemaVersion': 1,
    'sourceRevision': 'revision:42',
    'sourceWatermark': 'watermark:42',
    'snapshotReceiptSha256': _digest,
    'authorityState': authority,
    'coverage': coverage,
    'sourceCount': sourceCount ?? entityIds.length,
    'includedCount': entityIds.length,
    'omittedCount': omittedCount ?? 0,
    'relationCount': relations.length,
    'entityIds': entityIds,
    'relations': relations,
    'requires': requires,
    'privacyFlags': privacyFlags,
    'files': files,
  };

BackupManifest _manifest(
  List<Map<String, Object?>> modules, {
  List<String>? reasons,
}) => BackupManifest.fromJson({
  'formatId': BackupFormat.id,
  'formatVersion': 1,
  'workspaceId': 'workspace-test',
  'createdAt': '2026-10-27T15:00:00Z',
  'modules': modules,
  'partialReasons': reasons ??
      (modules.length == BackupFormat.modules.length ? <String>[] : ['not_all_modules']),
});

Uint8List _archive(BackupManifest manifest, List<_File> files,
    {bool compressManifest = false}) => _zip([
  _File('manifest.json', manifest.toCanonicalUtf8(),
      deflated: compressManifest),
  ...files,
]);

void main() {
  test('malformed UTF-8 ZIP names are rejected before payload access', () async {
    final archive = _archive(_manifest([]), [
      const _File('invalid.json', [], rawName: [0xff, 0xfe]),
    ]);
    final report = await BackupZipPreflight.inspectBytes(archive);
    expect(report.state, BackupPreflightState.rejected);
    expect(report.canRestore, isFalse);
  });

  test('SHA-256 known vectors verify local checksum implementation', () {
    expect(backupSha256(utf8.encode('')),
        'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855');
    expect(backupSha256(utf8.encode('abc')),
        'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  });


  test('identity ledger inside archive is canonical, hash-bound, and '
      'creates a read-only per-record source/revision audit', () async {
    final payload = utf8.encode('{"title":"中文","body":"数学笔记 😀"}');
    final ledger = BackupIdentityLedger.fromJson({
      'formatId': BackupIdentityFormat.id, 'formatVersion': 1,
      'moduleId': 's01', 'sourceRevision':'revision:42',
      'sourceWatermark':'watermark:42',
      'entities':[{
        'nativeId':'stable-note-id', 'kind':'NOTE',
        'sourceRevision':'original-revision:99', 'state':'archived',
        'payloadPath':'payload/s01/note.json',
        'payloadSha256':backupSha256(payload),
        'payloadByteLength':payload.length,
        'sourceLinks':[{
          'owner':'rss','sourceKey':'feed-identity:100',
          'sourceRevision':'feed-r1','originalUrl':'https://example.org/a',
          'capturedAt':'2026-10-28T00:00:00Z',
        }],
        'relations':[],
        'attachmentPaths':[],
      }],
    });
    final ledgerBytes = ledger.toCanonicalUtf8();
    final files = [
      {'path':'payload/s01/note.json',
        'byteLength':payload.length,'sha256':backupSha256(payload)},
      {'path':BackupIdentityFormat.pathFor('s01'),
        'byteLength':ledgerBytes.length,'sha256':backupSha256(ledgerBytes)},
    ];
    final m = _manifest([
      _module('s01',entityIds:['stable-note-id'],files:files),
    ]);
    final archive = _archive(m, [
      _File('payload/s01/note.json',payload,deflated:true),
      _File(BackupIdentityFormat.pathFor('s01'),ledgerBytes),
    ]);
    final r = await BackupZipPreflight.inspectBytes(archive);
    expect(r.state, BackupPreflightState.partial);
    expect(r.issues.map((e) => e.code),
        isNot(contains('S03_IDENTITY_LEDGER_MISSING')));
    expect(r.identityLedgers['s01']?.entities.single.nativeId,'stable-note-id');
    expect(r.identityLedgers['s01']?.entities.single.sourceLinks.single.sourceKey,
        'feed-identity:100');
    expect(r.identityLedgers['s01']?.entities.single.state,'archived');
    expect(r.canRestore, isFalse);
  });

  test('legacy archives lacking entity-to-payload map fail safe as partial',
      () async {
    final bytes=utf8.encode('{"body":"safe"}');
    final m=_manifest([_module('s01',
        entityIds:['old-note-id'],files:[{
          'path':'payload/s01/note.json','byteLength':bytes.length,
          'sha256':backupSha256(bytes),
        }])]);
    final report=await BackupZipPreflight.inspectBytes(
        _archive(m,[_File('payload/s01/note.json',bytes)]));
    expect(report.state,BackupPreflightState.partial);
    expect(report.issues.map((e)=>e.code),
        contains('S03_IDENTITY_LEDGER_MISSING'));
    expect(report.identityLedgers,isEmpty);
  });

  test('forged entity-to-payload hash cannot become a verified snapshot',
      () async {
    final payload=utf8.encode('{"safe":"value"}');
    final ledger=BackupIdentityLedger.fromJson({
      'formatId':BackupIdentityFormat.id, 'formatVersion':1,
      'moduleId':'s01','sourceRevision':'revision:42',
      'sourceWatermark':'watermark:42',
      'entities':[{
        'nativeId':'stable','kind':'NOTE','sourceRevision':'r1',
        'state':'active','payloadPath':'payload/s01/item.json',
        'payloadSha256':_digest,'payloadByteLength':payload.length,
        'sourceLinks':[],'relations':[],'attachmentPaths':[],
      }],
    });
    final ledgerBytes=ledger.toCanonicalUtf8();
    final m=_manifest([_module('s01',entityIds:['stable'],files:[
      {'path':'payload/s01/item.json','byteLength':payload.length,
        'sha256':backupSha256(payload)},
      {'path':BackupIdentityFormat.pathFor('s01'),
        'byteLength':ledgerBytes.length,'sha256':backupSha256(ledgerBytes)},
    ])]);
    final r=await BackupZipPreflight.inspectBytes(_archive(m,[
      _File('payload/s01/item.json',payload),
      _File(BackupIdentityFormat.pathFor('s01'),ledgerBytes),
    ]));
    expect(r.state,BackupPreflightState.rejected);
    expect(r.issues.first.code,'S03_LEDGER_PAYLOAD_MISMATCH');
  });

  test('empty backup is partial, never a successful restore', () async {
    final m = _manifest([]);
    final r = await BackupZipPreflight.inspectBytes(_archive(m, []));
    expect(r.state, BackupPreflightState.partial);
    expect(r.manifest?.modules, isEmpty);
    expect(r.canRestore, isFalse);
  });

  test('all declared modules still require trusted receipts and writer', () async {
    final modules = BackupFormat.modules.map(_module).toList();
    final archive = _archive(_manifest(modules), []);
    final r = await BackupZipPreflight.inspectBytes(archive);
    expect(r.state, BackupPreflightState.notReady);
    expect(r.canRestore, isFalse);
    expect(r.issues.map((e) => e.code), contains('S03_WRITER_NOT_READY'));
  });

  test('deflated manifest and payload pass CRC, length and SHA', () async {
    final payload = utf8.encode('{"body":"safe"}');
    final file = {
      'path': 'payload/s01/note.json',
      'byteLength': payload.length,
      'sha256': backupSha256(payload),
    };
    final m = _manifest([_module('s01',
        entityIds: ['original-id'], files: [file])]);
    final result = await BackupZipPreflight.inspectBytes(
        _archive(m, [_File(file['path']! as String, payload, deflated: true)],
            compressManifest: true),
        existingEntityIds: {'s01': {'original-id'}});
    expect(result.state, BackupPreflightState.partial);
    expect(result.impacts.single.incoming, 1);
    expect(result.impacts.single.conflicts, 1);
    expect(result.impacts.single.createCandidates, 0);
    expect(result.impacts.single.action, 'not_ready');
  });

  test('rejects omitted module with a hidden file', () {
    expect(() => _manifest([
      _module('s01', coverage: 'omitted', files: [
        {'path': 'payload/s01/x.json', 'byteLength': 0, 'sha256': _digest},
      ]),
    ]), throwsFormatException);
  });

  test('complete declaration cannot be staged or missing receipt', () {
    expect(() => _manifest([_module('s01', authority: 'staged')]),
        throwsFormatException);
    final bad = _module('s01')..['snapshotReceiptSha256'] = null;
    expect(() => _manifest([bad]), throwsFormatException);
  });

  test('rejects forged extra, duplicate or noncanonical manifest fields', () {
    final m = _manifest([]);
    final forged = jsonDecode(m.toCanonicalJson()) as Map<String, dynamic>;
    forged['restoreApproved'] = true;
    expect(() => BackupManifest.fromCanonicalUtf8(utf8.encode(jsonEncode(forged))),
        throwsFormatException);
    final duplicate = m.toCanonicalJson().replaceFirst(
        '"formatVersion":1', '"formatVersion":1,"formatVersion":1');
    expect(() => BackupManifest.fromCanonicalUtf8(utf8.encode(duplicate)),
        throwsFormatException);
    expect(() => BackupManifest.fromCanonicalUtf8(
        utf8.encode('  ' + m.toCanonicalJson())), throwsFormatException);
  });

  test('backup manifest encode/decode retains watermark, counts, IDs and '
      'file SHA with canonical UTF-8', () {
    final initial = _manifest([
      _module('s01',entityIds:['永久-id'],coverage:'partial',
        sourceCount:2,omittedCount:1),
    ], reasons:['explicit_subset']);
    final wire = initial.toCanonicalUtf8();
    final decoded = BackupManifest.fromCanonicalUtf8(wire);
    expect(decoded.toCanonicalUtf8(),wire);
    expect(decoded.modules.single.moduleId,'s01');
    expect(decoded.modules.single.entityIds.single,'永久-id');
    expect(decoded.modules.single.sourceWatermark,'watermark:42');
    expect(decoded.modules.single.sourceCount,2);
    expect(decoded.modules.single.omittedCount,1);
    expect(decoded.partialReasons,['explicit_subset']);
  });

  test('manifest rejects impossible date, malformed surrogate, unknown '
      'dependency and duplicated module identities', () {
    final badDate=jsonDecode(_manifest([]).toCanonicalJson())
        as Map<String,dynamic>;
    badDate['createdAt']='2026-02-31T00:00:00Z';
    expect(() => BackupManifest.fromJson(badDate),throwsFormatException);
    final brokenId=jsonDecode(_manifest([]).toCanonicalJson())
        as Map<String,dynamic>;
    brokenId['workspaceId']='broken' + String.fromCharCodes([0xd800]);
    expect(() => BackupManifest.fromJson(brokenId),throwsFormatException);
    final wrongDependency=_module('s01',requires:['s999']);
    expect(() => _manifest([wrongDependency]),throwsFormatException);
    final duplicate = _module('s01',entityIds:['id','id']);
    expect(() => _manifest([duplicate]),throwsFormatException);
  });

  test('duplicate JSON keys, including Unicode-alias keys, fail closed',
      () async {
    for (final text in [
      '{"body":"first","body":"second"}',
      r'{"\u0062ody":"first","body":"second"}',
      '{"list":[{"id":1,"id":2}]}',
    ]) {
      final bytes = utf8.encode(text);
      final file = {'path':'payload/s01/entry.json',
        'byteLength': bytes.length, 'sha256':backupSha256(bytes)};
      final m = _manifest([_module('s01',files:[file])]);
      final report = await BackupZipPreflight.inspectBytes(
          _archive(m,[_File('payload/s01/entry.json',bytes)]));
      expect(report.state,BackupPreflightState.rejected, reason:text);
      expect(report.issues.first.code,'S03_DUPLICATE_JSON_KEY');
    }
  });

  test('domain JSON preserves whitespace, key ordering and escapes without '
      'discarding original payload bytes', () async {
    for (final text in [
      '{ "body" : "value" }',
      '{\n  "z": 2,\n  "a": "甲😀"\n}',
      r'{"body":"\u4e2d\u6587"}',
    ]) {
      final bytes=utf8.encode(text);
      final file={'path':'payload/s01/entry.json',
        'byteLength':bytes.length,'sha256':backupSha256(bytes)};
      final manifest=_manifest([_module('s01',files:[file])]);
      final report=await BackupZipPreflight.inspectBytes(
          _archive(manifest,[_File('payload/s01/entry.json',bytes)]));
      expect(report.state,BackupPreflightState.partial, reason:text);
      expect(report.issues.map((e) => e.code),
          contains('S03_IDENTITY_LEDGER_MISSING'));
      expect(report.manifest!.modules.single.files.single.byteLength,bytes.length);
      expect(report.manifest!.modules.single.files.single.sha256,
          backupSha256(bytes));
      expect(report.canRestore,isFalse);
    }
  });

  test('whitespace-obfuscated sensitive JSON field names are detected', () async {
    final bytes=utf8.encode('{"api key":"forbidden"}');
    final file={'path':'payload/s01/entry.json',
      'byteLength':bytes.length,'sha256':backupSha256(bytes)};
    final m=_manifest([_module('s01',files:[file])]);
    final report=await BackupZipPreflight.inspectBytes(
        _archive(m,[_File('payload/s01/entry.json',bytes)]));
    expect(report.state,BackupPreflightState.rejected);
    expect(report.issues.first.code,'S03_SENSITIVE_PAYLOAD');
  });

  test('unknown format version and schema are refused', () {
    final input = jsonDecode(_manifest([]).toCanonicalJson()) as Map<String, dynamic>;
    input['formatVersion'] = 2;
    expect(() => BackupManifest.fromCanonicalUtf8(utf8.encode(jsonEncode(input))),
        throwsFormatException);
    final module = _module('s01')..['schemaVersion'] = 0;
    expect(() => _manifest([module]), throwsFormatException);
  });

  test('no manifest, extra file and missing payload are rejected', () async {
    final missing = await BackupZipPreflight.inspectBytes(
        _zip([_File('payload/s01/note.json', utf8.encode('safe'))]));
    expect(missing.issues.first.code, 'S03_MISSING_MANIFEST');

    final m = _manifest([]);
    final extra = await BackupZipPreflight.inspectBytes(_archive(
        m, [_File('payload/s01/note.json', utf8.encode('safe'))]));
    expect(extra.issues.first.code, 'S03_PAYLOAD_MANIFEST_MISMATCH');

    final payload = utf8.encode('safe');
    final file = {
      'path': 'payload/s01/note.json',
      'byteLength': payload.length,
      'sha256': backupSha256(payload),
    };
    final missingPayload = await BackupZipPreflight.inspectBytes(
        _archive(_manifest([_module('s01', files: [file])]), []));
    expect(missingPayload.issues.first.code, 'S03_PAYLOAD_MANIFEST_MISMATCH');
  });

  test('rejects duplicate paths and case-folding aliases', () async {
    final m = _manifest([]);
    final r = await BackupZipPreflight.inspectBytes(_zip([
      _File('manifest.json', m.toCanonicalUtf8()),
      _File('MANIFEST.JSON', m.toCanonicalUtf8()),
    ]));
    expect(r.issues.first.code, 'S03_DUPLICATE_ZIP_PATH');
  });

  test('ZIP slip, Windows traversal and Unicode metadata are refused', () async {
    for (final name in [
      '../evil.json', r'payload\s01\x.json',
      'payload/s01/../x.json', '/payload/x.json',
      'payload/s01/笔记.json',
      'payload/s01/' + List.filled(241, 'a').join() + '.json',
    ]) {
      final r = await BackupZipPreflight.inspectBytes(
          _zip([_File(name, utf8.encode('safe'))]));
      expect(r.state, BackupPreflightState.rejected, reason: name);
    }
  });

  test('encrypted ZIP entries and symlink masquerading as payload are '
      'rejected before content decoding', () async {
    final archive=_archive(_manifest([]),[]);
    final base=Uint8List.fromList(archive);
    final end=base.length-22;
    final central=ByteData.sublistView(base).getUint32(end+16,Endian.little);
    final encrypted=Uint8List.fromList(base);
    encrypted[central+8] |= 0x01;
    final e=await BackupZipPreflight.inspectBytes(encrypted);
    expect(e.issues.first.code,'S03_UNSUPPORTED_ZIP_FEATURE');

    final symlink=Uint8List.fromList(base);
    // Central header external POSIX file mode sits in the upper 16 bits.
    ByteData.sublistView(symlink).setUint32(
        central+38,0xa0000000,Endian.little);
    final s=await BackupZipPreflight.inspectBytes(symlink);
    expect(s.issues.first.code,'S03_ZIP_SPECIAL_FILE');

    final device=Uint8List.fromList(base);
    ByteData.sublistView(device).setUint32(
        central+38,0x20000000,Endian.little);
    final d=await BackupZipPreflight.inspectBytes(device);
    expect(d.issues.first.code,'S03_ZIP_SPECIAL_FILE');
  });

  test('mismatched central/local ZIP headers are rejected', () async {
    final archive=Uint8List.fromList(_archive(_manifest([]),[]));
    // First local file name begins after the 30-byte local header.
    archive[30] ^= 0x01;
    final r=await BackupZipPreflight.inspectBytes(archive);
    expect(r.issues.first.code,'S03_LOCAL_HEADER_CONFLICT');
  });

  test('huge claimed size and implausible expansion ratio rejected', () async {
    final r = await BackupZipPreflight.inspectBytes(
        _zip([_File('manifest.json', [1, 2, 3],
            reportedSize: BackupZipPreflight.maxEntryExpandedBytes + 1)]));
    expect(r.issues.first.code, 'S03_ZIP_BOMB_LIMIT');
    final small = await BackupZipPreflight.inspectBytes(
        _zip([_File('manifest.json', [1], reportedSize: 1000)]));
    expect(small.issues.first.code, 'S03_ZIP_BOMB_LIMIT');
  });

  test('payload SHA mismatch, CRC corruption and truncated ZIP fail closed', () async {
    final data = utf8.encode('safe');
    final file = {'path': 'payload/s01/data.json',
      'byteLength': data.length, 'sha256': _digest};
    final m = _manifest([_module('s01', files: [file])]);
    final wrongHash = await BackupZipPreflight.inspectBytes(
        _archive(m, [_File('payload/s01/data.json', data)]));
    expect(wrongHash.issues.first.code, 'S03_SHA256_MISMATCH');

    final good = _archive(_manifest([]), []);
    final corrupt = Uint8List.fromList(good);
    final at = corrupt.indexOf(0x7b);
    corrupt[at] ^= 1; // corrupt manifest body without updating CRC
    final crc = await BackupZipPreflight.inspectBytes(corrupt);
    expect(crc.issues.first.code, 'S03_CRC32_MISMATCH');

    final truncated = await BackupZipPreflight.inspectBytes(
        good.sublist(0, good.length - 3));
    expect(truncated.state, BackupPreflightState.rejected);
  });

  test('relationship endpoint not in selected archive is blocked', () async {
    final m = _manifest([_module('s01', entityIds: ['a'],
      relations: [{'fromId': 'a', 'toModule': 's04', 'toId': 'missing'}])]);
    final r = await BackupZipPreflight.inspectBytes(_archive(m, []));
    expect(r.issues.first.code, 'S03_RELATION_NOT_CLOSED');
  });

  test('privacy blacklist blocks secrets, signed URLs and private paths',
      () async {
    for (final content in [
      '{"apiKey":"sk-abc"}',
      '{"uri":"https://cdn.example/f?X-Amz-Signature=123"}',
      '{"header":"Bearer verylongsecret"}',
      '{"credentialRef":"secretAlias"}',
    ]) {
      final data = utf8.encode(content);
      final file = {'path': 'payload/s01/data.json',
        'byteLength': data.length, 'sha256': backupSha256(data)};
      final m = _manifest([_module('s01', files: [file])]);
      final r = await BackupZipPreflight.inspectBytes(
          _archive(m, [_File('payload/s01/data.json', data)]));
      expect(r.issues.first.code, 'S03_SENSITIVE_PAYLOAD', reason: content);
    }
    final privateData = utf8.encode('{}');
    final file = {'path': 'payload/s01/credential.json',
      'byteLength': privateData.length, 'sha256': backupSha256(privateData)};
    final m = _manifest([_module('s01', files: [file])]);
    final r = await BackupZipPreflight.inspectBytes(
        _archive(m, [_File('payload/s01/credential.json', privateData)]));
    expect(r.issues.first.code, 'S03_PRIVATE_PATH');
  });

  test('script entries require disabled-on-restore policy', () {
    const file = {'path': 'payload/s06/custom.user.js',
      'byteLength': 0, 'sha256': _digest};
    expect(() => _manifest([_module('s06', files: [file])]),
        throwsFormatException);
    expect(_manifest([_module('s06', files: [file],
        privacyFlags: ['scripts_disabled_on_restore'])]).modules.length, 1);

    const uppercase = {
      'path':'payload/s06/custom.USER.JS',
      'byteLength':0, 'sha256':_digest,
    };
    expect(() => _manifest([_module('s06',files:[uppercase])]),
        throwsFormatException);
    expect(_manifest([_module('s06',files:[uppercase],
      privacyFlags:['scripts_disabled_on_restore'])]).modules.length,1);
  });

  test('low disk capacity blocks dry-run without touching existing IDs', () async {
    final r = await BackupZipPreflight.inspectBytes(
        _archive(_manifest([]), []), availableFreeBytes: 1);
    expect(r.issues.first.code, 'S03_INSUFFICIENT_SPACE');
    expect(r.canRestore, isFalse);
  });
  test('export policy requires selected module, consent and verified snapshot', () {
    final bytes = utf8.encode('{"body":"hello"}');
    const selected = BackupExportSelection(
        moduleIds: {'s01'}, userApprovedPlaintext: true);
    const withoutConsent = BackupExportSelection(
        moduleIds: {'s01'}, userApprovedPlaintext: false);
    final unverified = selected.inspect(
      moduleId: 's01', path: 'payload/s01/item.json',
      bytes: bytes, verifiedSourceSnapshot: false,
    );
    expect(unverified.action, BackupCandidateAction.notReady);
    expect(unverified.mayPackage, isFalse);
    expect(selected.inspect(
      moduleId: 's01', path: 'payload/s01/item.json',
      bytes: bytes, verifiedSourceSnapshot: true,
    ).action, BackupCandidateAction.eligible);
    expect(withoutConsent.inspect(
      moduleId: 's01', path: 'payload/s01/item.json',
      bytes: bytes, verifiedSourceSnapshot: true,
    ).reason, 'S03_EXPLICIT_CONSENT_REQUIRED');
    expect(selected.inspect(
      moduleId: 's02', path: 'payload/s02/item.json',
      bytes: bytes, verifiedSourceSnapshot: true,
    ).action, BackupCandidateAction.omitted);
  });

  test('escaped JSON secrets cannot evade field-name denylist', () async {
    final bytes = utf8.encode(r'{"\u0061piKey":"hidden"}');
    final file = {'path': 'payload/s01/item.json',
      'byteLength': bytes.length, 'sha256': backupSha256(bytes)};
    final m = _manifest([_module('s01', files: [file])]);
    final r = await BackupZipPreflight.inspectBytes(
        _archive(m, [_File('payload/s01/item.json', bytes)]));
    expect(r.issues.first.code, 'S03_SENSITIVE_PAYLOAD');
  });

  test('JSON-unescaped signed URLs are refused', () async {
    final bytes = utf8.encode(r'{"url":"https://example.org/file?\u0074oken=hidden"}');
    final file = {'path': 'payload/s01/item.json',
      'byteLength': bytes.length, 'sha256': backupSha256(bytes)};
    final m = _manifest([_module('s01', files: [file])]);
    final r = await BackupZipPreflight.inspectBytes(
        _archive(m, [_File('payload/s01/item.json', bytes)]));
    expect(r.issues.first.code, 'S03_SENSITIVE_PAYLOAD');
  });

  test('rejected malicious JSON never includes secrets or untrusted manifest '
      'in status output', () async {
    const privateText='SECRET-PASSWORD-DO-NOT-DISPLAY';
    final payload=utf8.encode('{"body":"$privateText",');
    final file={'path':'payload/s01/item.json',
      'byteLength':payload.length,'sha256':backupSha256(payload)};
    final manifest=_manifest([_module('s01',files:[file])]);
    final report=await BackupZipPreflight.inspectBytes(
        _archive(manifest,[_File('payload/s01/item.json',payload)]));
    expect(report.state,BackupPreflightState.rejected);
    expect(report.manifest,isNull);
    expect(report.issues.first.details, isNot(contains(privateText)));
    expect(report.canRestore,isFalse);
  });

  test('binary or invalid JSON payloads are refused rather than included',
      () async {
    for (final bytes in [
      [0xff, 0x00, 0x01], utf8.encode('{"broken":'),
    ]) {
      final file = {'path': 'payload/s01/item.json',
        'byteLength': bytes.length, 'sha256': backupSha256(bytes)};
      final m = _manifest([_module('s01', files: [file])]);
      final r = await BackupZipPreflight.inspectBytes(
          _archive(m, [_File('payload/s01/item.json', bytes)]));
      expect(r.state, BackupPreflightState.rejected);
    }
  });

  test('repeated dry-run is deterministic and cannot mutate business IDs',
      () async {
    final payload = utf8.encode('{"title":"note"}');
    final file = {'path': 'payload/s01/item.json',
      'byteLength': payload.length, 'sha256': backupSha256(payload)};
    final archive = _archive(_manifest([
      _module('s01', entityIds: ['stable-identity'], files: [file]),
    ]), [_File('payload/s01/item.json', payload)]);
    final ids = <String, Set<String>>{'s01': {'stable-identity'}};
    final before = ids['s01']!.toSet();
    final first = await BackupZipPreflight.inspectBytes(
        archive, existingEntityIds: ids);
    final second = await BackupZipPreflight.inspectBytes(
        archive, existingEntityIds: ids);
    expect(first.state, second.state);
    expect(first.impacts.single.conflicts, second.impacts.single.conflicts);
    expect(ids['s01'], before);
    expect(first.canRestore, isFalse);
    expect(second.canRestore, isFalse);
  });

}
