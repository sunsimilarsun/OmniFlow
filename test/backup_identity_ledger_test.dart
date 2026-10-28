import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_digest.dart';
import 'package:omniflow/src/storage/backup_identity_ledger.dart';
import 'package:omniflow/src/storage/backup_manifest.dart';

const digest = 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
const note = '标题：数学复习\n\n# 正文\n\n一些中文和 😀。';
final noteBytes = utf8.encode(note);
final noteHash = backupSha256(noteBytes);

Map<String, Object?> item({
  String id = 'original-uuid',
  String sourceKey = 'rss:v1:original',
  String path = 'payload/s01/note.md',
  String? sourceRevision,
  String state = 'archived',
  List<Object?>? sourceLinks,
  List<Object?>? relations,
  List<Object?>? attachments,
}) => {
  'nativeId': id,
  'kind': 'NOTE',
  'sourceRevision': sourceRevision ?? 'revision:42',
  'state': state,
  'payloadPath': path,
  'payloadSha256': noteHash,
  'payloadByteLength': noteBytes.length,
  'sourceLinks': sourceLinks ?? [{
    'owner': 'rss', 'sourceKey': sourceKey,
    'sourceRevision': 'feed-rev/1',
    'originalUrl': 'https://example.org/article?p=1',
    'capturedAt': '2026-10-27T00:00:00Z',
  }],
  'relations': relations ?? [{
    'type': 'cites', 'toModule': 's02', 'toId': 'source-article',
  }],
  'attachmentPaths': attachments ?? <Object?>[],
};

Map<String, Object?> ledgerWire(List<Object?> entries) => {
  'formatId': BackupIdentityFormat.id,
  'formatVersion': 1,
  'moduleId': 's01',
  'sourceRevision': 'snapshot:rev42',
  'sourceWatermark': 'source-watermark-42',
  'entities': entries,
};

Map<String, Object?> moduleWire({
  List<String> ids = const ['original-uuid'],
  List<Object?>? files,
  List<Object?>? relations,
}) => {
  'moduleId': 's01', 'schemaVersion': 1,
  'sourceRevision': 'snapshot:rev42',
  'sourceWatermark': 'source-watermark-42',
  'snapshotReceiptSha256': digest,
  'authorityState': 'legacy_authority',
  'coverage': 'partial',
  'sourceCount': ids.length,
  'includedCount': ids.length,
  'omittedCount': 0,
  'relationCount': (relations ?? [
    {'fromId':'original-uuid','toModule':'s02','toId':'source-article'},
  ]).length,
  'entityIds': ids,
  'relations': relations ?? [
    {'fromId':'original-uuid','toModule':'s02','toId':'source-article'},
  ],
  'requires': <String>['s00','s02'],
  'privacyFlags': <String>['personal_content'],
  'files': files ?? [
    {'path': 'payload/s01/note.md', 'byteLength': noteBytes.length,
      'sha256': noteHash},
    {'path': BackupIdentityFormat.pathFor('s01'), 'byteLength': 0,
      'sha256': digest},
  ],
};

void main() {
  test('ledger canonical round-trip retains Unicode, stable identity, source '
      'owner/key/revision, relation type, archived state and exact payload hash', () {
    final source = BackupIdentityLedger.fromJson(ledgerWire([item()]));
    final restored = BackupIdentityLedger.fromCanonicalUtf8(source.toCanonicalUtf8());
    expect(restored.toCanonicalJson(), source.toCanonicalJson());
    expect(restored.entities.single.nativeId, 'original-uuid');
    expect(restored.entities.single.sourceRevision, 'revision:42');
    expect(restored.entities.single.state, 'archived');
    expect(restored.entities.single.payloadSha256, noteHash);
    expect(restored.entities.single.sourceLinks.single.owner, 'rss');
    expect(restored.entities.single.sourceLinks.single.sourceKey,
        'rss:v1:original');
    expect(restored.entities.single.sourceLinks.single.sourceRevision,
        'feed-rev/1');
    expect(restored.entities.single.sourceLinks.single.originalUrl,
        'https://example.org/article?p=1');
    expect(restored.entities.single.relations.single.type, 'cites');
    expect(restored.entities.single.relations.single.toModule, 's02');
  });

  test('ledger identity and every payload/relationship agree with manifest', () {
    final ledger = BackupIdentityLedger.fromJson(ledgerWire([item()]));
    final m = ModuleBackupManifest.fromJson(moduleWire());
    expect(() => ledger.verifyAgainst(m), returnsNormally);
  });

  test('mismatched revision/watermark, changed body hash and missing ID '
      'must not pass as a lossless backup', () {
    final ledger = BackupIdentityLedger.fromJson(ledgerWire([item()]));
    final revision = moduleWire()..['sourceRevision'] = 'different-revision';
    expect(() => ledger.verifyAgainst(ModuleBackupManifest.fromJson(revision)),
        throwsFormatException);
    final wrongDigest = moduleWire()
      ..['files'] = [
        {'path':'payload/s01/note.md','byteLength':noteBytes.length,
          'sha256':digest},
        {'path':BackupIdentityFormat.pathFor('s01'),
          'byteLength':0,'sha256':digest},
      ];
    expect(() => ledger.verifyAgainst(ModuleBackupManifest.fromJson(wrongDigest)),
        throwsFormatException);
    final removed = moduleWire(ids:['other-id'],relations:[]);
    expect(() => ledger.verifyAgainst(ModuleBackupManifest.fromJson(removed)),
        throwsFormatException);
  });

  test('unclaimed files and missing attachments are rejected', () {
    final ledger = BackupIdentityLedger.fromJson(ledgerWire([item()]));
    final files = List<Map<String, Object?>>.from(
        (moduleWire()['files'] as List).cast<Map<String, Object?>>());
    files.add({'path':'payload/s01/unclaimed.md',
      'byteLength':1,'sha256':digest});
    final extra = moduleWire(files:files);
    expect(() => ledger.verifyAgainst(ModuleBackupManifest.fromJson(extra)),
        throwsFormatException);
    final withMissingAsset = BackupIdentityLedger.fromJson(ledgerWire([
      item(attachments:['payload/s01/missing.md']),
    ]));
    expect(() => withMissingAsset.verifyAgainst(
        ModuleBackupManifest.fromJson(moduleWire())), throwsFormatException);
  });

  test('relation graph cannot omit or swap endpoints even with same body', () {
    final ledger = BackupIdentityLedger.fromJson(ledgerWire([item()]));
    final wrongRelation = moduleWire(relations: [
      {'fromId':'original-uuid','toModule':'s02','toId':'different'},
    ]);
    expect(() => ledger.verifyAgainst(
        ModuleBackupManifest.fromJson(wrongRelation)), throwsFormatException);
  });

  test('rejects duplicate business ID and duplicate owner+sourceKey', () {
    expect(() => BackupIdentityLedger.fromJson(
        ledgerWire([item(), item()])), throwsFormatException);
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([
      item(),
      item(id:'another',path:'payload/s01/another.md'),
    ])), throwsFormatException);
  });

  test('keeps source exact even when URI contains delimiters (no rewriting)', () {
    final ledger = BackupIdentityLedger.fromJson(ledgerWire([
      item(sourceKey:'rss:v1:20:https://feed.example?a|b&c'),
    ]));
    final out = BackupIdentityLedger.fromCanonicalUtf8(ledger.toCanonicalUtf8());
    expect(out.entities.single.sourceLinks.single.sourceKey,
        'rss:v1:20:https://feed.example?a|b&c');
  });

  test('unknown versions/fields, duplicate JSON keys and noncanonical '
      'escaping are rejected', () {
    final wire = ledgerWire([item()]);
    expect(() => BackupIdentityLedger.fromJson({
      ...wire, 'formatVersion': 2,
    }), throwsFormatException);
    expect(() => BackupIdentityLedger.fromJson({
      ...wire, 'unexpected': true,
    }), throwsFormatException);
    final text = jsonEncode(wire);
    final duplicated = text.replaceFirst(
        '"formatVersion":1', '"formatVersion":1,"formatVersion":1');
    expect(() => BackupIdentityLedger.fromCanonicalUtf8(utf8.encode(duplicated)),
        throwsFormatException);
    final escaped = text.replaceFirst('original-uuid', r'\u006friginal-uuid');
    expect(() => BackupIdentityLedger.fromCanonicalUtf8(utf8.encode(escaped)),
        throwsFormatException);
  });

  test('rejects control bytes, malformed Unicode, missing required fields '
      'and fake unknown lifecycle values', () {
    final invalid = item()..['nativeId'] = 'bad\nid';
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([invalid])),
        throwsFormatException);
    final invalidUtf8 = <int>[0xff, 0xfe];
    expect(() => BackupIdentityLedger.fromCanonicalUtf8(invalidUtf8),
        throwsFormatException);
    final missing = item()..remove('sourceLinks');
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([missing])),
        throwsFormatException);
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([
      item(state:'file_primary'),
    ])), throwsFormatException);
  });

  test('rejects forged source owner and zero-to-many duplicate attachment', () {
    final badSource = item(sourceLinks:[{
      'owner':'user:evil','sourceKey':'same',
      'sourceRevision':null,'originalUrl':null,'capturedAt':null,
    }]);
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([badSource])),
        throwsFormatException);
    expect(() => BackupIdentityLedger.fromJson(ledgerWire([
      item(attachments:['payload/s01/a.md','payload/s01/a.md']),
    ])), throwsFormatException);
  });

  test('caller-created invalid DTOs cannot bypass encoder validation', () {
    final ledger = BackupIdentityLedger(
      moduleId:'s01',sourceRevision:'snapshot:rev42',
      sourceWatermark:'source-watermark-42',entities: [
        BackupEntityIdentity(nativeId:'invalid\nid',kind:'NOTE',
          sourceRevision:'1',state:'active',
          payloadPath:'payload/s01/item.md',
          payloadSha256:digest,payloadByteLength:0,
          sourceLinks:const [],relations:const [],attachmentPaths:const []),
      ],
    );
    expect(ledger.toCanonicalJson, throwsFormatException);
  });
}
