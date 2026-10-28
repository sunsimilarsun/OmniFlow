import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_codec.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';

final hA = 'a'.padRight(64, 'a');
final hB = 'b'.padRight(64, 'b');

StorageStatus richStatus() => StorageStatus(
  grant: StorageGrantState.available,
  workspaceId: 'opaque:provider:工作区',
  snapshotId: 'snapshot:17',
  snapshotStale: false,
  partialReasons: const ['media 未完成迁移'],
  directory: 'Documents/OmniFlow',
  folders: const [
    WorkspaceFolderObservation(name: 'Notes', exists: true),
    WorkspaceFolderObservation(name: 'Media', exists: false),
  ],
  capabilities: const WorkspaceCapabilities(
    canRead: true, canWrite: true, canCreate: true, canRename: null,
    usedBytes: 2048, availableBytes: null,
  ),
  checkedAt: DateTime.utc(2026, 10, 28, 6, 12, 43),
  backupState: StorageBackupState.partial,
  recovery: const RecoveryPlan(
    lastRecoverableStage: StorageMigrationStage.verified,
    summary: '保留两个版本', lastErrorCode: 'ZIP_HASH_MISMATCH',
    backupState: StorageBackupState.partial,
  ),
  modules: [
    ModuleStorageStatus(
      module: 's01', label: '笔记 / Notes',
      stage: StorageMigrationStage.verified,
      legacyAuthority: StorageAuthority.legacy,
      fileAuthority: StorageAuthority.none,
      indexState: StorageIndexState.needsRebuild,
      snapshotStale: false, filesOpenable: true,
      gates: const {
        MigrationGate.g0: GateEvidence.sourceOnly,
        MigrationGate.g1: GateEvidence.notRun,
      },
      audit: MigrationAudit(
        sourceRecordCount: 1, eligibleCount: 1, stagedCount: 1,
        verifiedCount: 1, activatedCount: 0, skippedCount: 0,
        conflictedCount: 0, tombstoneCount: 0, relationCount: 1,
        sourceWatermark: 'room:transaction:43',
        stableSourceSnapshot: true, relationsClosed: true,
        legacyWriterFrozen: false, independentFileRead: true,
        indexRebuildable: true, failureReasons: const [],
      ),
      receipts: [
        MigrationReceipt(
          module: 's01', nativeId: 'uuid-from-B05-中文',
          stage: StorageMigrationStage.verified,
          sourceRevision: '17', sourceHash: hA,
          sourceOwner: 'b05',
          sourceKey: '键=original?token-is-private',
          sourceSnapshotWatermark: 'room:transaction:43',
          relatedRecords: [
            StorageRecordReference(
              module: 's02', nativeId: 'related-id-1',
              kind: 'WEB', revision: '9', contentHash: hB,
              relationType: 'excerpt_source',
            ),
          ],
          attachmentReferences: const [
            StorageRecordReference(
              module: 'media', nativeId: 'attachment-id',
              kind: 'attachment',
            ),
          ],
          relationsVerified: true, attachmentsVerified: null,
          destinationLogicalPath: 'Notes/原名.md',
          destinationHash: hA, expectedFileHash: hA,
          observedFileHash: hA, fileFormatVersion: 'note.v2',
          checkedAt: DateTime.utc(2026, 10, 28, 6, 12, 43),
          lastErrorCode: null,
          headSha256: hB, headGeneration: 2,
          headSourceRevision: '17', sourceRevisionChecked: false,
          authorityActivated: false, providerCasGuaranteed: false,
          pendingRecovery: false, stableFilePresent: true,
          stagedFileCount: 2, headMarkerCount: 2,
          observationTruncated: false, fileObservationMatchesHead: true,
        ),
      ],
      conflicts: [
        ConflictDescriptor(
          id: 'conflict-for-review', module: 's01',
          nativeId: 'uuid-from-B05-中文', reason: '外部编辑已保留',
          legacyRevision: '17', legacyHash: hA,
          fileRevision: '18', fileHash: hB,
          fileLogicalPath: 'Notes/原名.md',
        ),
      ],
      recovery: const RecoveryPlan(
        lastRecoverableStage: StorageMigrationStage.staged,
        backupState: StorageBackupState.partial,
      ),
    ),
  ],
);

Map<String, dynamic> decoded(String raw) =>
    jsonDecode(raw) as Map<String, dynamic>;

Map<String, dynamic> moduleData(Map<String, dynamic> doc) =>
    (doc['modules'] as List<dynamic>)[0] as Map<String, dynamic>;

Map<String, dynamic> receiptData(Map<String, dynamic> doc) =>
    (moduleData(doc)['receipts'] as List<dynamic>)[0] as Map<String, dynamic>;

void main() {
  const codec = StorageManagerReceiptCodec();

  test('full source identity / sourceKey / relation / attachment / UTC roundtrip',
      () {
    final raw = codec.encode(richStatus());
    final recovered = codec.decode(raw);
    expect(codec.encode(recovered), raw);
    expect(recovered.workspaceId, 'opaque:provider:工作区');
    expect(recovered.snapshotId, 'snapshot:17');
    expect(recovered.capabilities.canRename, isNull);
    expect(recovered.partialReasons.single, 'media 未完成迁移');
    expect(recovered.folders.first.name, 'Notes');
    expect(recovered.folders.last.exists, false);
    final module = recovered.modules.single;
    expect(module.audit!.sourceWatermark, 'room:transaction:43');
    expect(module.audit!.relationCount, 1);
    expect(module.gates[MigrationGate.g1], GateEvidence.notRun);
    expect(module.indexState, StorageIndexState.needsRebuild);
    expect(module.visibleStage, StorageMigrationStage.conflict);
    final receipt = module.receipts.single;
    expect(receipt.nativeId, 'uuid-from-B05-中文');
    expect(receipt.sourceOwner, 'b05');
    expect(receipt.sourceKey, '键=original?token-is-private');
    expect(receipt.sourceRevision, '17');
    expect(receipt.sourceHash, hA);
    expect(receipt.relatedRecords.single.relationType, 'excerpt_source');
    expect(receipt.relatedRecords.single.contentHash, hB);
    expect(receipt.attachmentReferences.single.nativeId, 'attachment-id');
    expect(receipt.attachmentsVerified, isNull);
    expect(receipt.headSha256, hB);
    expect(receipt.headGeneration, 2);
    expect(receipt.headSourceRevision, '17');
    expect(receipt.stagedFileCount, 2);
    expect(receipt.providerCasGuaranteed, false);
    expect(receipt.checkedAt, DateTime.utc(2026, 10, 28, 6, 12, 43));
    expect(module.conflicts.single.fileHash, hB);
  });

  test('all unknown values survive exactly without turning into zero/success',
      () {
    const source = StorageStatus();
    final wire = codec.encode(source);
    final restored = codec.decode(wire);
    expect(codec.encode(restored), wire);
    expect(restored.grant, StorageGrantState.unchecked);
    expect(restored.modules, isEmpty);
    expect(restored.snapshotStale, isNull);
    expect(restored.capabilities.availableBytes, isNull);
    expect(restored.checkedAt, isNull);
  });

  test('all published migration stages and S03 coverage states roundtrip',
      () {
    for (final stage in StorageMigrationStage.values) {
      for (final backup in StorageBackupState.values) {
        final status = StorageStatus(
          grant: StorageGrantState.unconfigured, backupState: backup,
          modules: [ModuleStorageStatus(
            module: 's04', label: '待办', stage: stage,
          )],
        );
        final roundtrip = codec.decode(codec.encode(status));
        expect(roundtrip.modules.single.stage, stage);
        expect(roundtrip.backupState, backup);
      }
    }
  });

  test('reject unsupported or missing schema and unknown fields', () {
    final one = decoded(codec.encode(const StorageStatus()));
    one['formatVersion'] = 2;
    expect(() => codec.decode(jsonEncode(one)), throwsFormatException);
    one['formatVersion'] = 1;
    one['formatId'] = 'unknown.codec';
    expect(() => codec.decode(jsonEncode(one)), throwsFormatException);
    one['formatId'] = StorageManagerReceiptFormat.id;
    one['apiKey'] = 'must be rejected';
    expect(() => codec.decode(jsonEncode(one)), throwsFormatException);
    one.remove('apiKey');
    one.remove('capabilities');
    expect(() => codec.decode(jsonEncode(one)), throwsFormatException);
  });

  test('malformed and oversized JSON fail without partial recovery', () {
    expect(() => codec.decode('{bad'), throwsFormatException);
    expect(() => codec.decode('[]'), throwsFormatException);
    final huge = '{"untrusted":"' + ''.padRight(
      StorageManagerReceiptFormat.maxBytes + 1, 'x') + '"}';
    expect(() => codec.decode(huge),
        throwsA(isA<FormatException>().having(
          (e) => e.message, 'message', 'S09_STATUS_TOO_LARGE')));
  });

  test('unknown stage and loading-only UI state do not become backend receipts',
      () {
    final doc = decoded(codec.encode(richStatus()));
    moduleData(doc)['stage'] = 'complete';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    moduleData(doc)['stage'] = 'verified';
    doc['grant'] = 'loading';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('duplicate modules, receipts, conflicts and relation endpoints refused',
      () {
    final base = decoded(codec.encode(richStatus()));
    final modules = base['modules'] as List<dynamic>;
    modules.add(modules.first);
    expect(() => codec.decode(jsonEncode(base)), throwsFormatException);

    final receiptDup = decoded(codec.encode(richStatus()));
    final receipts = moduleData(receiptDup)['receipts'] as List<dynamic>;
    receipts.add(receipts.first);
    expect(() => codec.decode(jsonEncode(receiptDup)), throwsFormatException);

    final conflictDup = decoded(codec.encode(richStatus()));
    final conflicts = moduleData(conflictDup)['conflicts'] as List<dynamic>;
    conflicts.add(conflicts.first);
    expect(() => codec.decode(jsonEncode(conflictDup)), throwsFormatException);

    final refDup = decoded(codec.encode(richStatus()));
    final refs = receiptData(refDup)['relatedRecords'] as List<dynamic>;
    refs.add(refs.first);
    expect(() => codec.decode(jsonEncode(refDup)), throwsFormatException);
  });

  test('module mismatch in receipt or conflict fails closed', () {
    final doc = decoded(codec.encode(richStatus()));
    receiptData(doc)['module'] = 's04';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    receiptData(doc)['module'] = 's01';
    (moduleData(doc)['conflicts'] as List<dynamic>).first['module'] = 's07';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('source owner/key must appear together or both be absent', () {
    final doc = decoded(codec.encode(richStatus()));
    receiptData(doc)['sourceKey'] = null;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('negative, fractional, overflowing and inconsistent counts refused',
      () {
    final doc = decoded(codec.encode(richStatus()));
    final audit = moduleData(doc)['audit'] as Map<String, dynamic>;
    audit['sourceRecordCount'] = -1;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    audit['sourceRecordCount'] = 1.5;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    audit['sourceRecordCount'] = 1000000001;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    audit['sourceRecordCount'] = 1;
    audit['activatedCount'] = 2;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('invalid hashes, timestamp format and malformed bool rejected', () {
    final doc = decoded(codec.encode(richStatus()));
    receiptData(doc)['sourceHash'] = 'abcd';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    receiptData(doc)['sourceHash'] = hA.toUpperCase();
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    receiptData(doc)['sourceHash'] = hA;
    receiptData(doc)['checkedAt'] = '2026-10-28 06:12:43';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    receiptData(doc)['checkedAt'] = '2026-10-28T06:12:43.000Z';
    doc['snapshotStale'] = 'false';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('oversized modules/receipts/references and non-JSON strings rejected',
      () {
    final status = codec.encode(richStatus());
    final moduleLimit = decoded(status);
    final modules = moduleLimit['modules'] as List<dynamic>;
    for (var i = 0; i < StorageManagerReceiptFormat.maxModules; i++) {
      final cloned = Map<String, dynamic>.from(modules.first as Map);
      cloned['module'] = 'extra-' + i.toString();
      cloned['receipts'] = <Object?>[];
      cloned['conflicts'] = <Object?>[];
      modules.add(cloned);
    }
    expect(() => codec.decode(jsonEncode(moduleLimit)), throwsFormatException);

    final receiptLimit = decoded(status);
    final receipts = moduleData(receiptLimit)['receipts'] as List<dynamic>;
    for (var i = 0; i < StorageManagerReceiptFormat.maxReceiptsPerModule; i++) {
      final cloned = Map<String, dynamic>.from(receipts.first as Map);
      cloned['nativeId'] = 'item-' + i.toString();
      receipts.add(cloned);
    }
    expect(() => codec.decode(jsonEncode(receiptLimit)), throwsFormatException);

    final referenceLimit = decoded(status);
    final refs = receiptData(referenceLimit)['relatedRecords'] as List<dynamic>;
    for (var i = 0; i < StorageManagerReceiptFormat.maxReferencesPerReceipt; i++) {
      final cloned = Map<String, dynamic>.from(refs.first as Map);
      cloned['nativeId'] = 'ref-' + i.toString();
      refs.add(cloned);
    }
    expect(() => codec.decode(jsonEncode(referenceLimit)), throwsFormatException);

    final invalidText = decoded(status);
    moduleData(invalidText)['label'] = 'title' + String.fromCharCode(0);
    expect(() => codec.decode(jsonEncode(invalidText)), throwsFormatException);
  });

  test('unsafe restore gates cannot be disabled by an untrusted receipt', () {
    final doc = decoded(codec.encode(richStatus()));
    final plan = doc['recovery'] as Map<String, dynamic>;
    plan['needsDiffReview'] = false;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
    plan['needsDiffReview'] = true;
    plan['needsExplicitConfirmation'] = null;
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('fake runtime PASS unsupported until bound to actual G5 logs', () {
    final doc = decoded(codec.encode(richStatus()));
    final gates = moduleData(doc)['gates'] as Map<String, dynamic>;
    gates['g5'] = 'pass_executed';
    expect(() => codec.decode(jsonEncode(doc)), throwsFormatException);
  });

  test('external file edit conflicts override optimistic primary stage', () {
    final doc = decoded(codec.encode(richStatus()));
    moduleData(doc)['stage'] = 'file_primary';
    receiptData(doc)['expectedFileHash'] = hA;
    receiptData(doc)['observedFileHash'] = hB;
    final module = codec.decode(jsonEncode(doc)).modules.single;
    expect(module.visibleStage, StorageMigrationStage.conflict);
  });

  test('outbound invalid source tuples and duplicate business IDs fail too',
      () {
    final invalid = StorageStatus(modules: [
      ModuleStorageStatus(module: 's01', label: '笔记', receipts: const [
        MigrationReceipt(
          module: 's01', nativeId: 'same-id',
          stage: StorageMigrationStage.staged, sourceOwner: 'x',
        ),
      ]),
    ]);
    expect(() => codec.encode(invalid), throwsFormatException);
  });

  test('duplicate/unknown folder names and invalid existence fail closed',
      () {
    const v1 = StorageManagerReceiptCodec();
    for (final mutation in [0, 1, 2]) {
      final doc = decoded(v1.encode(richStatus()));
      final folders = doc['folders'] as List<dynamic>;
      if (mutation == 0) {
        folders.add(folders.first);
      } else if (mutation == 1) {
        (folders.first as Map<String, dynamic>)['exists'] = 'true';
      } else {
        (folders.first as Map<String, dynamic>)['newField'] = 'bad';
      }
      expect(() => v1.decode(jsonEncode(doc)), throwsFormatException);
    }
  });

  test('duplicate JSON object keys and noncanonical v1 bytes rejected',
      () {
    const codec = StorageManagerReceiptCodec();
    final raw = codec.encode(const StorageStatus());
    final repeated = raw.replaceFirst('"grant":"unchecked"',
        '"grant":"available","grant":"unchecked"');
    expect(repeated, isNot(raw));
    expect(() => codec.decode(repeated), throwsFormatException);
    expect(() => codec.decode(' ' + raw), throwsFormatException);
  });

  test('path traversal and cross-provider path tricks fail closed', () {
    for (final path in [
      '../private/secret', '/absolute/notes.md', 'Notes//name.md',
      'Notes/./name.md', r'Notes\..\other.md', 'C:/Windows',
    ]) {
      final doc = decoded(const StorageManagerReceiptCodec()
          .encode(richStatus()));
      receiptData(doc)['destinationLogicalPath'] = path;
      expect(() => const StorageManagerReceiptCodec()
          .decode(jsonEncode(doc)), throwsFormatException);
    }
  });

  test('distinct revisions of an old identity are not conflated', () {
    final doc = decoded(const StorageManagerReceiptCodec()
        .encode(richStatus()));
    final receipts = moduleData(doc)['receipts'] as List<dynamic>;
    final next = Map<String, dynamic>.from(receipts.first as Map);
    next['sourceRevision'] = '18';
    receipts.add(next);
    final restored = const StorageManagerReceiptCodec()
        .decode(jsonEncode(doc));
    expect(restored.modules.single.receipts.map((r) => r.sourceRevision),
        containsAll(['17', '18']));
  });

}
