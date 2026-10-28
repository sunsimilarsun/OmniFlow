import 'dart:convert';

import 'storage_manager_models.dart';

/// B1 in-process, read-only UI projection; neither S00 API nor S03 backup.
class StorageManagerReceiptFormat {
  static const id = 'omniflow.storage-status-projection';
  static const version = 1;
  static const maxBytes = 1024 * 1024;
  static const maxModules = 16;
  static const maxReceiptsPerModule = 128;
  static const maxConflictsPerModule = 128;
  static const maxReferencesPerReceipt = 64;
  static const maxFailuresPerModule = 32;
}

Map<String, Object?> _shape(Object? raw, Set<String> fields) {
  if (raw is! Map || raw.keys.any((key) => key is! String)) {
    throw const FormatException('S09_INVALID_OBJECT');
  }
  final value = Map<String, Object?>.from(raw);
  if (value.length != fields.length || fields.any((f) => !value.containsKey(f))) {
    throw const FormatException('S09_FIELDS_CHANGED_OR_MISSING');
  }
  return value;
}

Map<String, Object?> _subset(Object? raw, Set<String> fields) {
  if (raw is! Map || raw.keys.any((key) => key is! String)) {
    throw const FormatException('S09_INVALID_OBJECT');
  }
  final value = Map<String, Object?>.from(raw);
  if (value.keys.any((f) => !fields.contains(f))) {
    throw const FormatException('S09_UNEXPECTED_FIELD');
  }
  return value;
}

String _text(Object? raw, {int max = 512}) {
  if (raw is! String || raw.isEmpty || raw.length > max ||
      raw.runes.any((unit) => unit < 32 || unit == 127)) {
    throw const FormatException('S09_INVALID_STRING');
  }
  return raw;
}

String? _maybeText(Object? raw, {int max = 512}) =>
    raw == null ? null : _text(raw, max: max);

bool? _flag(Object? raw) {
  if (raw == null || raw is bool) return raw as bool?;
  throw const FormatException('S09_INVALID_BOOLEAN');
}

int? _count(Object? raw, {int max = 1000000000}) {
  if (raw == null) return null;
  if (raw is! int || raw < 0 || raw > max) {
    throw const FormatException('S09_INVALID_COUNT');
  }
  return raw;
}

String? _sha(Object? raw) {
  if (raw == null) return null;
  final value = _text(raw, max: 64);
  if (!RegExp(r'^[0-9a-f]{64}
String _wire(Enum value) => value.name.replaceAllMapped(
    RegExp(r'[A-Z]'), (match) => '_' + match.group(0)!.toLowerCase());

T _enum<T extends Enum>(Object? raw, List<T> variants) {
  if (raw is! String) throw const FormatException('S09_INVALID_ENUM');
  for (final value in variants) {
    if (_wire(value) == raw) return value;
  }
  throw const FormatException('S09_UNKNOWN_ENUM');
}

String? _dateToWire(DateTime? value) => value?.toUtc().toIso8601String();

DateTime? _dateFromWire(Object? raw) {
  if (raw == null) return null;
  final text = _text(raw, max: 40);
  final value = DateTime.tryParse(text);
  if (value == null || !value.isUtc ||
      !text.endsWith('Z') || value.toUtc().toIso8601String() != text) {
    throw const FormatException('S09_INVALID_UTC_TIMESTAMP');
  }
  return value;
}

List<T> _items<T>(Object? raw, int limit, T Function(Object?) decode) {
  if (raw is! List || raw.length > limit) {
    throw const FormatException('S09_LIST_LIMIT_OR_TYPE');
  }
  return List<T>.unmodifiable(raw.map(decode));
}

void _distinct(Iterable<String> keys) {
  final values = keys.toList(growable: false);
  if (values.toSet().length != values.length) {
    throw const FormatException('S09_DUPLICATE_IDENTITY');
  }
}

const _refFields = <String>{
  'module', 'nativeId', 'kind', 'revision', 'contentHash', 'relationType',
};
Map<String, Object?> _refToWire(StorageRecordReference r) => {
  'module': r.module, 'nativeId': r.nativeId, 'kind': r.kind,
  'revision': r.revision, 'contentHash': r.contentHash,
  'relationType': r.relationType,
};
StorageRecordReference _refFromWire(Object? raw) {
  final m = _shape(raw, _refFields);
  return StorageRecordReference(
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    kind: _maybeText(m['kind'], max: 80),
    revision: _maybeText(m['revision'], max: 256),
    contentHash: _sha(m['contentHash']),
    relationType: _maybeText(m['relationType'], max: 80),
  );
}
String _refKey(StorageRecordReference r) =>
    jsonEncode([r.module, r.nativeId, r.kind, r.revision, r.relationType]);

const _receiptFields = <String>{
  'module', 'nativeId', 'stage', 'sourceRevision', 'sourceHash',
  'sourceOwner', 'sourceKey', 'sourceSnapshotWatermark',
  'relatedRecords', 'attachmentReferences',
  'relationsVerified', 'attachmentsVerified',
  'destinationLogicalPath', 'destinationHash', 'expectedFileHash',
  'observedFileHash', 'fileFormatVersion', 'checkedAt', 'lastErrorCode',
};
Map<String, Object?> _receiptToWire(MigrationReceipt r) => {
  'module': r.module, 'nativeId': r.nativeId, 'stage': _wire(r.stage),
  'sourceRevision': r.sourceRevision, 'sourceHash': r.sourceHash,
  'sourceOwner': r.sourceOwner, 'sourceKey': r.sourceKey,
  'sourceSnapshotWatermark': r.sourceSnapshotWatermark,
  'relatedRecords': r.relatedRecords.map(_refToWire).toList(),
  'attachmentReferences': r.attachmentReferences.map(_refToWire).toList(),
  'relationsVerified': r.relationsVerified,
  'attachmentsVerified': r.attachmentsVerified,
  'destinationLogicalPath': r.destinationLogicalPath,
  'destinationHash': r.destinationHash,
  'expectedFileHash': r.expectedFileHash,
  'observedFileHash': r.observedFileHash,
  'fileFormatVersion': r.fileFormatVersion,
  'checkedAt': _dateToWire(r.checkedAt), 'lastErrorCode': r.lastErrorCode,
};
MigrationReceipt _receiptFromWire(Object? raw) {
  final m = _shape(raw, _receiptFields);
  final refs = _items(m['relatedRecords'],
      StorageManagerReceiptFormat.maxReferencesPerReceipt, _refFromWire);
  final attachments = _items(m['attachmentReferences'],
      StorageManagerReceiptFormat.maxReferencesPerReceipt, _refFromWire);
  _distinct(refs.map(_refKey));
  _distinct(attachments.map(_refKey));
  final owner = _maybeText(m['sourceOwner'], max: 256);
  final key = _maybeText(m['sourceKey'], max: 2048);
  if ((owner == null) != (key == null)) {
    throw const FormatException('S09_INCOMPLETE_SOURCE_TUPLE');
  }
  return MigrationReceipt(
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    stage: _enum(m['stage'], StorageMigrationStage.values),
    sourceRevision: _maybeText(m['sourceRevision']),
    sourceHash: _sha(m['sourceHash']),
    sourceOwner: owner,
    sourceKey: key,
    sourceSnapshotWatermark:
        _maybeText(m['sourceSnapshotWatermark'], max: 512),
    relatedRecords: refs,
    attachmentReferences: attachments,
    relationsVerified: _flag(m['relationsVerified']),
    attachmentsVerified: _flag(m['attachmentsVerified']),
    destinationLogicalPath: _logicalPath(m['destinationLogicalPath']),
    destinationHash: _sha(m['destinationHash']),
    expectedFileHash: _sha(m['expectedFileHash']),
    observedFileHash: _sha(m['observedFileHash']),
    fileFormatVersion: _maybeText(m['fileFormatVersion'], max: 80),
    checkedAt: _dateFromWire(m['checkedAt']),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
  );
}

const _conflictFields = <String>{
  'id', 'module', 'nativeId', 'reason', 'legacyRevision',
  'legacyHash', 'fileRevision', 'fileHash', 'fileLogicalPath',
};
Map<String, Object?> _conflictToWire(ConflictDescriptor c) => {
  'id': c.id, 'module': c.module, 'nativeId': c.nativeId,
  'reason': c.reason, 'legacyRevision': c.legacyRevision,
  'legacyHash': c.legacyHash, 'fileRevision': c.fileRevision,
  'fileHash': c.fileHash, 'fileLogicalPath': c.fileLogicalPath,
};
ConflictDescriptor _conflictFromWire(Object? raw) {
  final m = _shape(raw, _conflictFields);
  return ConflictDescriptor(
    id: _text(m['id'], max: 120),
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    reason: _text(m['reason'], max: 1024),
    legacyRevision: _maybeText(m['legacyRevision']),
    legacyHash: _sha(m['legacyHash']),
    fileRevision: _maybeText(m['fileRevision']),
    fileHash: _sha(m['fileHash']),
    fileLogicalPath: _logicalPath(m['fileLogicalPath']),
  );
}

const _auditFields = <String>{
  'sourceRecordCount', 'eligibleCount', 'stagedCount', 'verifiedCount',
  'activatedCount', 'skippedCount', 'conflictedCount', 'tombstoneCount',
  'relationCount', 'sourceWatermark', 'stableSourceSnapshot',
  'relationsClosed', 'legacyWriterFrozen', 'independentFileRead',
  'indexRebuildable', 'failureReasons',
};
Map<String, Object?> _auditToWire(MigrationAudit a) => {
  'sourceRecordCount': a.sourceRecordCount,
  'eligibleCount': a.eligibleCount,
  'stagedCount': a.stagedCount,
  'verifiedCount': a.verifiedCount,
  'activatedCount': a.activatedCount,
  'skippedCount': a.skippedCount,
  'conflictedCount': a.conflictedCount,
  'tombstoneCount': a.tombstoneCount,
  'relationCount': a.relationCount,
  'sourceWatermark': a.sourceWatermark,
  'stableSourceSnapshot': a.stableSourceSnapshot,
  'relationsClosed': a.relationsClosed,
  'legacyWriterFrozen': a.legacyWriterFrozen,
  'independentFileRead': a.independentFileRead,
  'indexRebuildable': a.indexRebuildable,
  'failureReasons': a.failureReasons,
};
MigrationAudit _auditFromWire(Object? raw) {
  final m = _shape(raw, _auditFields);
  final reasons = _items(m['failureReasons'],
      StorageManagerReceiptFormat.maxFailuresPerModule,
      (Object? x) => _text(x, max: 1024));
  try {
    return MigrationAudit(
      sourceRecordCount: _count(m['sourceRecordCount']),
      eligibleCount: _count(m['eligibleCount']),
      stagedCount: _count(m['stagedCount']),
      verifiedCount: _count(m['verifiedCount']),
      activatedCount: _count(m['activatedCount']),
      skippedCount: _count(m['skippedCount']),
      conflictedCount: _count(m['conflictedCount']),
      tombstoneCount: _count(m['tombstoneCount']),
      relationCount: _count(m['relationCount']),
      sourceWatermark: _maybeText(m['sourceWatermark']),
      stableSourceSnapshot: _flag(m['stableSourceSnapshot']),
      relationsClosed: _flag(m['relationsClosed']),
      legacyWriterFrozen: _flag(m['legacyWriterFrozen']),
      independentFileRead: _flag(m['independentFileRead']),
      indexRebuildable: _flag(m['indexRebuildable']),
      failureReasons: reasons,
    );
  } on ArgumentError {
    throw const FormatException('S09_INCONSISTENT_COUNTS');
  }
}

const _recoveryFields = <String>{
  'lastRecoverableStage', 'summary', 'lastErrorCode', 'needsDryRun',
  'needsDiffReview', 'needsExplicitConfirmation', 'backupState',
};
Map<String, Object?> _recoveryToWire(RecoveryPlan p) => {
  'lastRecoverableStage': _wire(p.lastRecoverableStage),
  'summary': p.summary, 'lastErrorCode': p.lastErrorCode,
  'needsDryRun': p.needsDryRun, 'needsDiffReview': p.needsDiffReview,
  'needsExplicitConfirmation': p.needsExplicitConfirmation,
  'backupState': _wire(p.backupState),
};
RecoveryPlan _recoveryFromWire(Object? raw) {
  final m = _shape(raw, _recoveryFields);
  final dryRun = _flag(m['needsDryRun']);
  final diff = _flag(m['needsDiffReview']);
  final confirm = _flag(m['needsExplicitConfirmation']);
  if (dryRun == null || diff == null || confirm == null ||
      !dryRun || !diff || !confirm) {
    throw const FormatException('S09_UNSAFE_RECOVERY_PLAN');
  }
  return RecoveryPlan(
    lastRecoverableStage:
        _enum(m['lastRecoverableStage'], StorageMigrationStage.values),
    summary: _maybeText(m['summary'], max: 1024),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    needsDryRun: dryRun, needsDiffReview: diff,
    needsExplicitConfirmation: confirm,
    backupState: _enum(m['backupState'], StorageBackupState.values),
  );
}

const _moduleFields = <String>{
  'module', 'label', 'stage', 'legacyAuthority', 'fileAuthority', 'audit',
  'indexState', 'snapshotStale', 'filesOpenable', 'lastErrorCode',
  'receipts', 'conflicts', 'gates', 'recovery',
};
Map<String, Object?> _moduleToWire(ModuleStorageStatus m) => {
  'module': m.module, 'label': m.label, 'stage': _wire(m.stage),
  'legacyAuthority': _wire(m.legacyAuthority),
  'fileAuthority': _wire(m.fileAuthority),
  'audit': m.audit == null ? null : _auditToWire(m.audit!),
  'indexState': _wire(m.indexState),
  'snapshotStale': m.snapshotStale, 'filesOpenable': m.filesOpenable,
  'lastErrorCode': m.lastErrorCode,
  'receipts': m.receipts.map(_receiptToWire).toList(),
  'conflicts': m.conflicts.map(_conflictToWire).toList(),
  'gates': m.gates.map((gate, evidence) => MapEntry(
      _wire(gate), _wire(evidence))),
  'recovery': m.recovery == null ? null : _recoveryToWire(m.recovery!),
};
ModuleStorageStatus _moduleFromWire(Object? raw) {
  final m = _shape(raw, _moduleFields);
  final module = _text(m['module'], max: 40);
  final receipts = _items(m['receipts'],
      StorageManagerReceiptFormat.maxReceiptsPerModule, _receiptFromWire);
  final conflicts = _items(m['conflicts'],
      StorageManagerReceiptFormat.maxConflictsPerModule, _conflictFromWire);
  if (receipts.any((r) => r.module != module) ||
      conflicts.any((c) => c.module != module)) {
    throw const FormatException('S09_FOREIGN_MODULE_RECEIPT');
  }
  _distinct(receipts.map((r) => jsonEncode(
      [r.module, r.nativeId, r.sourceRevision])));
  _distinct(conflicts.map((c) => c.id));
  final allGates = {
    for (final gate in MigrationGate.values) _wire(gate),
  };
  final gateValues = _subset(m['gates'], allGates);
  final gates = <MigrationGate, GateEvidence>{};
  for (final entry in gateValues.entries) {
    final gate = _enum(entry.key, MigrationGate.values);
    final evidence = _enum(entry.value, GateEvidence.values);
    if (evidence == GateEvidence.passExecuted) {
      throw const FormatException('S09_EXECUTION_PROOF_NOT_BOUND');
    }
    gates[gate] = evidence;
  }
  return ModuleStorageStatus(
    module: module, label: _text(m['label'], max: 120),
    stage: _enum(m['stage'], StorageMigrationStage.values),
    legacyAuthority: _enum(m['legacyAuthority'], StorageAuthority.values),
    fileAuthority: _enum(m['fileAuthority'], StorageAuthority.values),
    audit: m['audit'] == null ? null : _auditFromWire(m['audit']),
    indexState: _enum(m['indexState'], StorageIndexState.values),
    snapshotStale: _flag(m['snapshotStale']),
    filesOpenable: _flag(m['filesOpenable']),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    receipts: receipts, conflicts: conflicts,
    gates: Map<MigrationGate, GateEvidence>.unmodifiable(gates),
    recovery: m['recovery'] == null ? null : _recoveryFromWire(m['recovery']),
  );
}

const _capFields = <String>{
  'canRead', 'canWrite', 'canCreate', 'canRename',
  'usedBytes', 'availableBytes',
};
Map<String, Object?> _capToWire(WorkspaceCapabilities c) => {
  'canRead': c.canRead, 'canWrite': c.canWrite,
  'canCreate': c.canCreate, 'canRename': c.canRename,
  'usedBytes': c.usedBytes, 'availableBytes': c.availableBytes,
};
WorkspaceCapabilities _capFromWire(Object? raw) {
  final m = _shape(raw, _capFields);
  return WorkspaceCapabilities(
    canRead: _flag(m['canRead']), canWrite: _flag(m['canWrite']),
    canCreate: _flag(m['canCreate']), canRename: _flag(m['canRename']),
    usedBytes: _count(m['usedBytes'], max: 9000000000000),
    availableBytes: _count(m['availableBytes'], max: 9000000000000),
  );
}

const _statusFields = <String>{
  'formatId', 'formatVersion', 'grant', 'workspaceId', 'snapshotId',
  'snapshotStale', 'partialReasons', 'directory', 'capabilities',
  'modules', 'backupState', 'recovery', 'checkedAt', 'lastErrorCode',
};

/// Typed v1 status roundtrip. Transient UI only: do not write to SAF or ZIP.
/// Source keys may be private and are deliberately never shown by S09.
class StorageManagerReceiptCodec {
  const StorageManagerReceiptCodec();

  String encode(StorageStatus snapshot) {
    final text = jsonEncode(_toWire(snapshot));
    decode(text); // outgoing data is not exempt from validation.
    return text;
  }

  StorageStatus decode(String json) {
    if (utf8.encode(json).length > StorageManagerReceiptFormat.maxBytes) {
      throw const FormatException('S09_STATUS_TOO_LARGE');
    }
    late final Object? parsed;
    try {
      parsed = jsonDecode(json);
    } on FormatException {
      throw const FormatException('S09_MALFORMED_JSON');
    }
    final m = _shape(parsed, _statusFields);
    if (m['formatId'] != StorageManagerReceiptFormat.id ||
        m['formatVersion'] != StorageManagerReceiptFormat.version) {
      throw const FormatException('S09_UNSUPPORTED_STATUS_VERSION');
    }
    final grant = _enum(m['grant'], StorageGrantState.values);
    if (grant == StorageGrantState.loading) {
      throw const FormatException('S09_UI_LOADING_NOT_A_RECEIPT');
    }
    final modules = _items(m['modules'],
        StorageManagerReceiptFormat.maxModules, _moduleFromWire);
    _distinct(modules.map((module) => module.module));
    final partial = _items(m['partialReasons'], 32,
        (Object? v) => _text(v, max: 1024));
    return StorageStatus(
      grant: grant,
      workspaceId: _maybeText(m['workspaceId']),
      snapshotId: _maybeText(m['snapshotId']),
      snapshotStale: _flag(m['snapshotStale']),
      partialReasons: partial,
      directory: _maybeText(m['directory'], max: 512),
      capabilities: _capFromWire(m['capabilities']),
      modules: modules,
      backupState: _enum(m['backupState'], StorageBackupState.values),
      recovery: m['recovery'] == null ? null : _recoveryFromWire(m['recovery']),
      checkedAt: _dateFromWire(m['checkedAt']),
      lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    );
  }

  Map<String, Object?> _toWire(StorageStatus s) => {
    'formatId': StorageManagerReceiptFormat.id,
    'formatVersion': StorageManagerReceiptFormat.version,
    'grant': _wire(s.grant),
    'workspaceId': s.workspaceId, 'snapshotId': s.snapshotId,
    'snapshotStale': s.snapshotStale,
    'partialReasons': s.partialReasons, 'directory': s.directory,
    'capabilities': _capToWire(s.capabilities),
    'modules': s.modules.map(_moduleToWire).toList(),
    'backupState': _wire(s.backupState),
    'recovery': s.recovery == null ? null : _recoveryToWire(s.recovery!),
    'checkedAt': _dateToWire(s.checkedAt), 'lastErrorCode': s.lastErrorCode,
  };
}
).hasMatch(value)) {
    throw const FormatException('S09_INVALID_SHA256');
  }
  return value;
}

/// Display-only logical paths must still be relative and traversal-free.
/// Final SAF physical paths are validated only by the S00-owned file port.
String? _logicalPath(Object? raw) {
  final value = _maybeText(raw, max: 512);
  if (value == null) return null;
  final parts = value.split('/');
  if (value.startsWith('/') || value.contains('\\') ||
      value.contains('//') || value.contains(':') ||
      parts.any((part) => part.isEmpty || part == '.' || part == '..')) {
    throw const FormatException('S09_INVALID_LOGICAL_PATH');
  }
  return value;
}

String _wire(Enum value) => value.name.replaceAllMapped(
    RegExp(r'[A-Z]'), (match) => '_' + match.group(0)!.toLowerCase());

T _enum<T extends Enum>(Object? raw, List<T> variants) {
  if (raw is! String) throw const FormatException('S09_INVALID_ENUM');
  for (final value in variants) {
    if (_wire(value) == raw) return value;
  }
  throw const FormatException('S09_UNKNOWN_ENUM');
}

String? _dateToWire(DateTime? value) => value?.toUtc().toIso8601String();

DateTime? _dateFromWire(Object? raw) {
  if (raw == null) return null;
  final text = _text(raw, max: 40);
  final value = DateTime.tryParse(text);
  if (value == null || !value.isUtc ||
      !text.endsWith('Z') || value.toUtc().toIso8601String() != text) {
    throw const FormatException('S09_INVALID_UTC_TIMESTAMP');
  }
  return value;
}

List<T> _items<T>(Object? raw, int limit, T Function(Object?) decode) {
  if (raw is! List || raw.length > limit) {
    throw const FormatException('S09_LIST_LIMIT_OR_TYPE');
  }
  return List<T>.unmodifiable(raw.map(decode));
}

void _distinct(Iterable<String> keys) {
  final values = keys.toList(growable: false);
  if (values.toSet().length != values.length) {
    throw const FormatException('S09_DUPLICATE_IDENTITY');
  }
}

const _refFields = <String>{
  'module', 'nativeId', 'kind', 'revision', 'contentHash', 'relationType',
};
Map<String, Object?> _refToWire(StorageRecordReference r) => {
  'module': r.module, 'nativeId': r.nativeId, 'kind': r.kind,
  'revision': r.revision, 'contentHash': r.contentHash,
  'relationType': r.relationType,
};
StorageRecordReference _refFromWire(Object? raw) {
  final m = _shape(raw, _refFields);
  return StorageRecordReference(
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    kind: _maybeText(m['kind'], max: 80),
    revision: _maybeText(m['revision'], max: 256),
    contentHash: _sha(m['contentHash']),
    relationType: _maybeText(m['relationType'], max: 80),
  );
}
String _refKey(StorageRecordReference r) =>
    jsonEncode([r.module, r.nativeId, r.kind, r.revision, r.relationType]);

const _receiptFields = <String>{
  'module', 'nativeId', 'stage', 'sourceRevision', 'sourceHash',
  'sourceOwner', 'sourceKey', 'sourceSnapshotWatermark',
  'relatedRecords', 'attachmentReferences',
  'relationsVerified', 'attachmentsVerified',
  'destinationLogicalPath', 'destinationHash', 'expectedFileHash',
  'observedFileHash', 'fileFormatVersion', 'checkedAt', 'lastErrorCode',
};
Map<String, Object?> _receiptToWire(MigrationReceipt r) => {
  'module': r.module, 'nativeId': r.nativeId, 'stage': _wire(r.stage),
  'sourceRevision': r.sourceRevision, 'sourceHash': r.sourceHash,
  'sourceOwner': r.sourceOwner, 'sourceKey': r.sourceKey,
  'sourceSnapshotWatermark': r.sourceSnapshotWatermark,
  'relatedRecords': r.relatedRecords.map(_refToWire).toList(),
  'attachmentReferences': r.attachmentReferences.map(_refToWire).toList(),
  'relationsVerified': r.relationsVerified,
  'attachmentsVerified': r.attachmentsVerified,
  'destinationLogicalPath': r.destinationLogicalPath,
  'destinationHash': r.destinationHash,
  'expectedFileHash': r.expectedFileHash,
  'observedFileHash': r.observedFileHash,
  'fileFormatVersion': r.fileFormatVersion,
  'checkedAt': _dateToWire(r.checkedAt), 'lastErrorCode': r.lastErrorCode,
};
MigrationReceipt _receiptFromWire(Object? raw) {
  final m = _shape(raw, _receiptFields);
  final refs = _items(m['relatedRecords'],
      StorageManagerReceiptFormat.maxReferencesPerReceipt, _refFromWire);
  final attachments = _items(m['attachmentReferences'],
      StorageManagerReceiptFormat.maxReferencesPerReceipt, _refFromWire);
  _distinct(refs.map(_refKey));
  _distinct(attachments.map(_refKey));
  final owner = _maybeText(m['sourceOwner'], max: 256);
  final key = _maybeText(m['sourceKey'], max: 2048);
  if ((owner == null) != (key == null)) {
    throw const FormatException('S09_INCOMPLETE_SOURCE_TUPLE');
  }
  return MigrationReceipt(
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    stage: _enum(m['stage'], StorageMigrationStage.values),
    sourceRevision: _maybeText(m['sourceRevision']),
    sourceHash: _sha(m['sourceHash']),
    sourceOwner: owner,
    sourceKey: key,
    sourceSnapshotWatermark:
        _maybeText(m['sourceSnapshotWatermark'], max: 512),
    relatedRecords: refs,
    attachmentReferences: attachments,
    relationsVerified: _flag(m['relationsVerified']),
    attachmentsVerified: _flag(m['attachmentsVerified']),
    destinationLogicalPath: _logicalPath(m['destinationLogicalPath']),
    destinationHash: _sha(m['destinationHash']),
    expectedFileHash: _sha(m['expectedFileHash']),
    observedFileHash: _sha(m['observedFileHash']),
    fileFormatVersion: _maybeText(m['fileFormatVersion'], max: 80),
    checkedAt: _dateFromWire(m['checkedAt']),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
  );
}

const _conflictFields = <String>{
  'id', 'module', 'nativeId', 'reason', 'legacyRevision',
  'legacyHash', 'fileRevision', 'fileHash', 'fileLogicalPath',
};
Map<String, Object?> _conflictToWire(ConflictDescriptor c) => {
  'id': c.id, 'module': c.module, 'nativeId': c.nativeId,
  'reason': c.reason, 'legacyRevision': c.legacyRevision,
  'legacyHash': c.legacyHash, 'fileRevision': c.fileRevision,
  'fileHash': c.fileHash, 'fileLogicalPath': c.fileLogicalPath,
};
ConflictDescriptor _conflictFromWire(Object? raw) {
  final m = _shape(raw, _conflictFields);
  return ConflictDescriptor(
    id: _text(m['id'], max: 120),
    module: _text(m['module'], max: 40),
    nativeId: _text(m['nativeId'], max: 512),
    reason: _text(m['reason'], max: 1024),
    legacyRevision: _maybeText(m['legacyRevision']),
    legacyHash: _sha(m['legacyHash']),
    fileRevision: _maybeText(m['fileRevision']),
    fileHash: _sha(m['fileHash']),
    fileLogicalPath: _logicalPath(m['fileLogicalPath']),
  );
}

const _auditFields = <String>{
  'sourceRecordCount', 'eligibleCount', 'stagedCount', 'verifiedCount',
  'activatedCount', 'skippedCount', 'conflictedCount', 'tombstoneCount',
  'relationCount', 'sourceWatermark', 'stableSourceSnapshot',
  'relationsClosed', 'legacyWriterFrozen', 'independentFileRead',
  'indexRebuildable', 'failureReasons',
};
Map<String, Object?> _auditToWire(MigrationAudit a) => {
  'sourceRecordCount': a.sourceRecordCount,
  'eligibleCount': a.eligibleCount,
  'stagedCount': a.stagedCount,
  'verifiedCount': a.verifiedCount,
  'activatedCount': a.activatedCount,
  'skippedCount': a.skippedCount,
  'conflictedCount': a.conflictedCount,
  'tombstoneCount': a.tombstoneCount,
  'relationCount': a.relationCount,
  'sourceWatermark': a.sourceWatermark,
  'stableSourceSnapshot': a.stableSourceSnapshot,
  'relationsClosed': a.relationsClosed,
  'legacyWriterFrozen': a.legacyWriterFrozen,
  'independentFileRead': a.independentFileRead,
  'indexRebuildable': a.indexRebuildable,
  'failureReasons': a.failureReasons,
};
MigrationAudit _auditFromWire(Object? raw) {
  final m = _shape(raw, _auditFields);
  final reasons = _items(m['failureReasons'],
      StorageManagerReceiptFormat.maxFailuresPerModule,
      (Object? x) => _text(x, max: 1024));
  try {
    return MigrationAudit(
      sourceRecordCount: _count(m['sourceRecordCount']),
      eligibleCount: _count(m['eligibleCount']),
      stagedCount: _count(m['stagedCount']),
      verifiedCount: _count(m['verifiedCount']),
      activatedCount: _count(m['activatedCount']),
      skippedCount: _count(m['skippedCount']),
      conflictedCount: _count(m['conflictedCount']),
      tombstoneCount: _count(m['tombstoneCount']),
      relationCount: _count(m['relationCount']),
      sourceWatermark: _maybeText(m['sourceWatermark']),
      stableSourceSnapshot: _flag(m['stableSourceSnapshot']),
      relationsClosed: _flag(m['relationsClosed']),
      legacyWriterFrozen: _flag(m['legacyWriterFrozen']),
      independentFileRead: _flag(m['independentFileRead']),
      indexRebuildable: _flag(m['indexRebuildable']),
      failureReasons: reasons,
    );
  } on ArgumentError {
    throw const FormatException('S09_INCONSISTENT_COUNTS');
  }
}

const _recoveryFields = <String>{
  'lastRecoverableStage', 'summary', 'lastErrorCode', 'needsDryRun',
  'needsDiffReview', 'needsExplicitConfirmation', 'backupState',
};
Map<String, Object?> _recoveryToWire(RecoveryPlan p) => {
  'lastRecoverableStage': _wire(p.lastRecoverableStage),
  'summary': p.summary, 'lastErrorCode': p.lastErrorCode,
  'needsDryRun': p.needsDryRun, 'needsDiffReview': p.needsDiffReview,
  'needsExplicitConfirmation': p.needsExplicitConfirmation,
  'backupState': _wire(p.backupState),
};
RecoveryPlan _recoveryFromWire(Object? raw) {
  final m = _shape(raw, _recoveryFields);
  final dryRun = _flag(m['needsDryRun']);
  final diff = _flag(m['needsDiffReview']);
  final confirm = _flag(m['needsExplicitConfirmation']);
  if (dryRun == null || diff == null || confirm == null ||
      !dryRun || !diff || !confirm) {
    throw const FormatException('S09_UNSAFE_RECOVERY_PLAN');
  }
  return RecoveryPlan(
    lastRecoverableStage:
        _enum(m['lastRecoverableStage'], StorageMigrationStage.values),
    summary: _maybeText(m['summary'], max: 1024),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    needsDryRun: dryRun, needsDiffReview: diff,
    needsExplicitConfirmation: confirm,
    backupState: _enum(m['backupState'], StorageBackupState.values),
  );
}

const _moduleFields = <String>{
  'module', 'label', 'stage', 'legacyAuthority', 'fileAuthority', 'audit',
  'indexState', 'snapshotStale', 'filesOpenable', 'lastErrorCode',
  'receipts', 'conflicts', 'gates', 'recovery',
};
Map<String, Object?> _moduleToWire(ModuleStorageStatus m) => {
  'module': m.module, 'label': m.label, 'stage': _wire(m.stage),
  'legacyAuthority': _wire(m.legacyAuthority),
  'fileAuthority': _wire(m.fileAuthority),
  'audit': m.audit == null ? null : _auditToWire(m.audit!),
  'indexState': _wire(m.indexState),
  'snapshotStale': m.snapshotStale, 'filesOpenable': m.filesOpenable,
  'lastErrorCode': m.lastErrorCode,
  'receipts': m.receipts.map(_receiptToWire).toList(),
  'conflicts': m.conflicts.map(_conflictToWire).toList(),
  'gates': m.gates.map((gate, evidence) => MapEntry(
      _wire(gate), _wire(evidence))),
  'recovery': m.recovery == null ? null : _recoveryToWire(m.recovery!),
};
ModuleStorageStatus _moduleFromWire(Object? raw) {
  final m = _shape(raw, _moduleFields);
  final module = _text(m['module'], max: 40);
  final receipts = _items(m['receipts'],
      StorageManagerReceiptFormat.maxReceiptsPerModule, _receiptFromWire);
  final conflicts = _items(m['conflicts'],
      StorageManagerReceiptFormat.maxConflictsPerModule, _conflictFromWire);
  if (receipts.any((r) => r.module != module) ||
      conflicts.any((c) => c.module != module)) {
    throw const FormatException('S09_FOREIGN_MODULE_RECEIPT');
  }
  _distinct(receipts.map((r) => jsonEncode(
      [r.module, r.nativeId, r.sourceRevision])));
  _distinct(conflicts.map((c) => c.id));
  final allGates = {
    for (final gate in MigrationGate.values) _wire(gate),
  };
  final gateValues = _subset(m['gates'], allGates);
  final gates = <MigrationGate, GateEvidence>{};
  for (final entry in gateValues.entries) {
    final gate = _enum(entry.key, MigrationGate.values);
    final evidence = _enum(entry.value, GateEvidence.values);
    if (evidence == GateEvidence.passExecuted) {
      throw const FormatException('S09_EXECUTION_PROOF_NOT_BOUND');
    }
    gates[gate] = evidence;
  }
  return ModuleStorageStatus(
    module: module, label: _text(m['label'], max: 120),
    stage: _enum(m['stage'], StorageMigrationStage.values),
    legacyAuthority: _enum(m['legacyAuthority'], StorageAuthority.values),
    fileAuthority: _enum(m['fileAuthority'], StorageAuthority.values),
    audit: m['audit'] == null ? null : _auditFromWire(m['audit']),
    indexState: _enum(m['indexState'], StorageIndexState.values),
    snapshotStale: _flag(m['snapshotStale']),
    filesOpenable: _flag(m['filesOpenable']),
    lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    receipts: receipts, conflicts: conflicts,
    gates: Map<MigrationGate, GateEvidence>.unmodifiable(gates),
    recovery: m['recovery'] == null ? null : _recoveryFromWire(m['recovery']),
  );
}

const _capFields = <String>{
  'canRead', 'canWrite', 'canCreate', 'canRename',
  'usedBytes', 'availableBytes',
};
Map<String, Object?> _capToWire(WorkspaceCapabilities c) => {
  'canRead': c.canRead, 'canWrite': c.canWrite,
  'canCreate': c.canCreate, 'canRename': c.canRename,
  'usedBytes': c.usedBytes, 'availableBytes': c.availableBytes,
};
WorkspaceCapabilities _capFromWire(Object? raw) {
  final m = _shape(raw, _capFields);
  return WorkspaceCapabilities(
    canRead: _flag(m['canRead']), canWrite: _flag(m['canWrite']),
    canCreate: _flag(m['canCreate']), canRename: _flag(m['canRename']),
    usedBytes: _count(m['usedBytes'], max: 9000000000000),
    availableBytes: _count(m['availableBytes'], max: 9000000000000),
  );
}

const _statusFields = <String>{
  'formatId', 'formatVersion', 'grant', 'workspaceId', 'snapshotId',
  'snapshotStale', 'partialReasons', 'directory', 'capabilities',
  'modules', 'backupState', 'recovery', 'checkedAt', 'lastErrorCode',
};

/// Typed v1 status roundtrip. Transient UI only: do not write to SAF or ZIP.
/// Source keys may be private and are deliberately never shown by S09.
class StorageManagerReceiptCodec {
  const StorageManagerReceiptCodec();

  String encode(StorageStatus snapshot) {
    final text = jsonEncode(_toWire(snapshot));
    decode(text); // outgoing data is not exempt from validation.
    return text;
  }

  StorageStatus decode(String json) {
    if (utf8.encode(json).length > StorageManagerReceiptFormat.maxBytes) {
      throw const FormatException('S09_STATUS_TOO_LARGE');
    }
    late final Object? parsed;
    try {
      parsed = jsonDecode(json);
    } on FormatException {
      throw const FormatException('S09_MALFORMED_JSON');
    }
    final m = _shape(parsed, _statusFields);
    if (m['formatId'] != StorageManagerReceiptFormat.id ||
        m['formatVersion'] != StorageManagerReceiptFormat.version) {
      throw const FormatException('S09_UNSUPPORTED_STATUS_VERSION');
    }
    final grant = _enum(m['grant'], StorageGrantState.values);
    if (grant == StorageGrantState.loading) {
      throw const FormatException('S09_UI_LOADING_NOT_A_RECEIPT');
    }
    final modules = _items(m['modules'],
        StorageManagerReceiptFormat.maxModules, _moduleFromWire);
    _distinct(modules.map((module) => module.module));
    final partial = _items(m['partialReasons'], 32,
        (Object? v) => _text(v, max: 1024));
    return StorageStatus(
      grant: grant,
      workspaceId: _maybeText(m['workspaceId']),
      snapshotId: _maybeText(m['snapshotId']),
      snapshotStale: _flag(m['snapshotStale']),
      partialReasons: partial,
      directory: _maybeText(m['directory'], max: 512),
      capabilities: _capFromWire(m['capabilities']),
      modules: modules,
      backupState: _enum(m['backupState'], StorageBackupState.values),
      recovery: m['recovery'] == null ? null : _recoveryFromWire(m['recovery']),
      checkedAt: _dateFromWire(m['checkedAt']),
      lastErrorCode: _maybeText(m['lastErrorCode'], max: 120),
    );
  }

  Map<String, Object?> _toWire(StorageStatus s) => {
    'formatId': StorageManagerReceiptFormat.id,
    'formatVersion': StorageManagerReceiptFormat.version,
    'grant': _wire(s.grant),
    'workspaceId': s.workspaceId, 'snapshotId': s.snapshotId,
    'snapshotStale': s.snapshotStale,
    'partialReasons': s.partialReasons, 'directory': s.directory,
    'capabilities': _capToWire(s.capabilities),
    'modules': s.modules.map(_moduleToWire).toList(),
    'backupState': _wire(s.backupState),
    'recovery': s.recovery == null ? null : _recoveryToWire(s.recovery!),
    'checkedAt': _dateToWire(s.checkedAt), 'lastErrorCode': s.lastErrorCode,
  };
}
