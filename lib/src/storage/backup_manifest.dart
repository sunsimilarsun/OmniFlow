import 'dart:convert';

/// S03 B1 wire format. A manifest is a *claim*, never proof of an authoritative
/// snapshot. Only domain-owned, verified snapshot receipts can prove completeness.
class BackupFormat {
  static const id = 'omniflow.backup';
  static const version = 1;
  static const manifestPath = 'manifest.json';
  static const maxManifestBytes = 1024 * 1024;
  static const maxEntries = 1024;
  static const maxEntitiesPerModule = 10000;
  static const modules = <String>{
    's01', 's02', 's04', 's05r', 's05i', 's06', 's07', 's08h', 's08m',
  };
  static const dependencyIds = <String>{'s00', ...modules};
  static const privacyFlags = <String>{
    'personal_content', 'user_selected_media', 'scripts_disabled_on_restore',
  };
  static const authorities = <String>{
    'legacy_authority', 'staged', 'verified', 'activation_pending',
    'file_primary', 'conflict', 'permission_lost', 'partial', 'tombstoned',
  };
}

/// Canonical ASCII ZIP paths only. User text inside entries remains UTF-8.
/// Restricting metadata paths avoids Unicode normalization and CP437 aliases.
String backupPath(String path) {
  if (path.isEmpty || path.length > 240 ||
      !RegExp(r'^[A-Za-z0-9_./-]+$').hasMatch(path) ||
      path.startsWith('/') || path.endsWith('/') ||
      path.contains('//') || path.contains(':')) {
    throw const FormatException('S03_INVALID_PATH');
  }
  for (final part in path.split('/')) {
    if (part == '.' || part == '..' || part.isEmpty ||
        part.endsWith('.') || part.startsWith('-')) {
      throw const FormatException('S03_INVALID_PATH');
    }
  }
  return path;
}

/// Refuse unpaired UTF-16 surrogate code units before UTF-8 encoding:
/// replacing damaged characters would violate byte-for-byte round-trip.
void backupRequireValidUnicode(String value) {
  for (var i = 0; i < value.length; i++) {
    final unit = value.codeUnitAt(i);
    if (unit >= 0xd800 && unit <= 0xdbff) {
      if (++i >= value.length) {
        throw const FormatException('S03_INVALID_UNICODE');
      }
      final low = value.codeUnitAt(i);
      if (low < 0xdc00 || low > 0xdfff) {
        throw const FormatException('S03_INVALID_UNICODE');
      }
    } else if (unit >= 0xdc00 && unit <= 0xdfff) {
      throw const FormatException('S03_INVALID_UNICODE');
    }
  }
}

Map<String, Object?> _object(Object? raw, Set<String> fields) {
  if (raw is! Map || raw.keys.any((k) => k is! String)) {
    throw const FormatException('S03_INVALID_OBJECT');
  }
  final map = Map<String, Object?>.from(raw);
  if (map.keys.any((k) => !fields.contains(k)) ||
      fields.any((k) => !map.containsKey(k))) {
    throw const FormatException('S03_MANIFEST_FIELDS');
  }
  return map;
}

String _string(Object? raw, {int max = 1024, bool empty = false}) {
  if (raw is! String || raw.length > max || (!empty && raw.isEmpty) ||
      raw.runes.any((c) => c < 32 || c == 127)) {
    throw const FormatException('S03_INVALID_STRING');
  }
  backupRequireValidUnicode(raw);
  return raw;
}

int _count(Object? value, {int max = 100000}) {
  if (value is! int || value < 0 || value > max) {
    throw const FormatException('S03_INVALID_COUNT');
  }
  return value;
}

List<T> _list<T>(Object? value, T Function(Object?) parse, int max) {
  if (value is! List || value.length > max) {
    throw const FormatException('S03_INVALID_LIST');
  }
  return List<T>.unmodifiable(value.map(parse));
}

String? _optionalString(Object? value, {int max = 1024}) =>
    value == null ? null : _string(value, max: max);

String _hash(Object? raw) {
  final digest = _string(raw, max: 64);
  if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(digest)) {
    throw const FormatException('S03_INVALID_SHA256');
  }
  return digest;
}

class BackupFileManifest {
  const BackupFileManifest(this.path, this.byteLength, this.sha256);
  final String path;
  final int byteLength;
  final String sha256;

  factory BackupFileManifest.fromJson(Object? value) {
    final v = _object(value, {'path', 'byteLength', 'sha256'});
    final path = backupPath(_string(v['path'], max: 240));
    if (!path.startsWith('payload/')) {
      throw const FormatException('S03_INVALID_PAYLOAD_PATH');
    }
    return BackupFileManifest(
      path, _count(v['byteLength'], max: 8 * 1024 * 1024),
      _hash(v['sha256']),
    );
  }

  Map<String, Object?> toJson() => {
    'path': path, 'byteLength': byteLength, 'sha256': sha256,
  };
}

class BackupRelation {
  const BackupRelation(this.fromId, this.toModule, this.toId);
  final String fromId;
  final String toModule;
  final String toId;

  factory BackupRelation.fromJson(Object? value) {
    final v = _object(value, {'fromId', 'toModule', 'toId'});
    final module = _string(v['toModule'], max: 8);
    if (!BackupFormat.modules.contains(module)) {
      throw const FormatException('S03_UNKNOWN_RELATION_MODULE');
    }
    return BackupRelation(
      _string(v['fromId'], max: 16384),
      module,
      _string(v['toId'], max: 16384),
    );
  }

  Map<String, Object?> toJson() => {
    'fromId': fromId, 'toModule': toModule, 'toId': toId,
  };
}

class ModuleBackupManifest {
  const ModuleBackupManifest({
    required this.moduleId,
    required this.schemaVersion,
    required this.sourceRevision,
    required this.sourceWatermark,
    required this.snapshotReceiptSha256,
    required this.authorityState,
    required this.coverage,
    required this.sourceCount,
    required this.includedCount,
    required this.omittedCount,
    required this.relationCount,
    required this.entityIds,
    required this.relations,
    required this.requires,
    required this.privacyFlags,
    required this.files,
  });

  final String moduleId;
  final int schemaVersion;
  final String? sourceRevision;
  final String? sourceWatermark;
  final String? snapshotReceiptSha256;
  final String authorityState;
  final String coverage; // complete / partial / omitted (untrusted declaration)
  final int sourceCount;
  final int includedCount;
  final int omittedCount;
  final int relationCount;
  final List<String> entityIds;
  final List<BackupRelation> relations;
  final List<String> requires;
  final List<String> privacyFlags;
  final List<BackupFileManifest> files;

  factory ModuleBackupManifest.fromJson(Object? value) {
    final v = _object(value, {
      'moduleId', 'schemaVersion', 'sourceRevision', 'sourceWatermark',
      'snapshotReceiptSha256', 'authorityState', 'coverage',
      'sourceCount', 'includedCount', 'omittedCount', 'relationCount',
      'entityIds', 'relations', 'requires', 'privacyFlags', 'files',
    });
    final id = _string(v['moduleId'], max: 8);
    if (!BackupFormat.modules.contains(id)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    final schema = _count(v['schemaVersion'], max: 999);
    if (schema != 1) throw const FormatException('S03_UNSUPPORTED_MODULE_SCHEMA');
    final coverage = _string(v['coverage'], max: 16);
    if (!{'complete', 'partial', 'omitted'}.contains(coverage)) {
      throw const FormatException('S03_INVALID_COVERAGE');
    }
    final authority = _string(v['authorityState'], max: 32);
    if (!BackupFormat.authorities.contains(authority)) {
      throw const FormatException('S03_INVALID_AUTHORITY');
    }
    final count = _count(v['sourceCount'], max: BackupFormat.maxEntitiesPerModule);
    final included = _count(v['includedCount'], max: BackupFormat.maxEntitiesPerModule);
    final omitted = _count(v['omittedCount'], max: BackupFormat.maxEntitiesPerModule);
    final relationCount = _count(v['relationCount'], max: 20000);
    final ids = _list(v['entityIds'],
        (x) => _string(x, max: 16384), BackupFormat.maxEntitiesPerModule);
    final relations = _list(
        v['relations'], BackupRelation.fromJson, 20000);
    final requires = _list(v['requires'],
        (x) => _string(x, max: 8), 16);
    final flags = _list(v['privacyFlags'],
        (x) => _string(x, max: 40), 8);
    final files = _list(
        v['files'], BackupFileManifest.fromJson, BackupFormat.maxEntries);
    final revision = _optionalString(v['sourceRevision']);
    final watermark = _optionalString(v['sourceWatermark']);
    final receipt = v['snapshotReceiptSha256'] == null
        ? null : _hash(v['snapshotReceiptSha256']);

    if (ids.toSet().length != ids.length ||
        requires.toSet().length != requires.length ||
        flags.toSet().length != flags.length ||
        requires.any((x) => x == id || !BackupFormat.dependencyIds.contains(x)) ||
        flags.any((x) => !BackupFormat.privacyFlags.contains(x)) ||
        files.any((f) => !f.path.startsWith('payload/$id/')) ||
        files.map((f) => f.path.toLowerCase()).toSet().length != files.length ||
        included != ids.length || count != included + omitted ||
        relationCount != relations.length ||
        relations.any((r) => !ids.contains(r.fromId))) {
      throw const FormatException('S03_INCONSISTENT_MODULE');
    }
    if (coverage == 'complete' &&
        (omitted != 0 || revision == null || watermark == null ||
            receipt == null ||
            !{'legacy_authority', 'file_primary'}.contains(authority))) {
      throw const FormatException('S03_UNVERIFIED_COMPLETENESS');
    }
    if (coverage == 'omitted' &&
        (included != 0 || files.isNotEmpty || relations.isNotEmpty)) {
      throw const FormatException('S03_INCONSISTENT_OMISSION');
    }
    if (coverage == 'partial' && omitted == 0 && included == count) {
      // Incompleteness may arise from missing attachments/snapshot trust.
      // A reason must still be recorded at the archive level.
    }
    if (files.any((f) => f.path.endsWith('.user.js')) &&
        !flags.contains('scripts_disabled_on_restore')) {
      throw const FormatException('S03_SCRIPT_RESTORE_POLICY');
    }
    return ModuleBackupManifest(
      moduleId: id, schemaVersion: schema,
      sourceRevision: revision, sourceWatermark: watermark,
      snapshotReceiptSha256: receipt, authorityState: authority,
      coverage: coverage, sourceCount: count, includedCount: included,
      omittedCount: omitted, relationCount: relationCount,
      entityIds: ids, relations: relations,
      requires: requires, privacyFlags: flags, files: files,
    );
  }

  Map<String, Object?> toJson() => {
    'moduleId': moduleId, 'schemaVersion': schemaVersion,
    'sourceRevision': sourceRevision, 'sourceWatermark': sourceWatermark,
    'snapshotReceiptSha256': snapshotReceiptSha256,
    'authorityState': authorityState, 'coverage': coverage,
    'sourceCount': sourceCount, 'includedCount': includedCount,
    'omittedCount': omittedCount, 'relationCount': relationCount,
    'entityIds': entityIds, 'relations': relations.map((r) => r.toJson()).toList(),
    'requires': requires, 'privacyFlags': privacyFlags,
    'files': files.map((f) => f.toJson()).toList(),
  };
}

class BackupManifest {
  const BackupManifest({
    required this.workspaceId,
    required this.createdAt,
    required this.modules,
    required this.partialReasons,
  });
  final String workspaceId;
  final String createdAt;
  final List<ModuleBackupManifest> modules;
  final List<String> partialReasons;

  bool get isPartial => modules.length != BackupFormat.modules.length ||
      partialReasons.isNotEmpty || modules.any((m) => m.coverage != 'complete');

  Map<String, Object?> toJson() => {
    'formatId': BackupFormat.id, 'formatVersion': BackupFormat.version,
    'workspaceId': workspaceId, 'createdAt': createdAt,
    'modules': modules.map((m) => m.toJson()).toList(),
    'partialReasons': partialReasons,
  };

  String toCanonicalJson() {
    // Validate caller-created DTOs as strictly as untrusted decoded values.
    BackupManifest.fromJson(toJson());
    return jsonEncode(toJson());
  }
  List<int> toCanonicalUtf8() => utf8.encode(toCanonicalJson());

  factory BackupManifest.fromCanonicalUtf8(List<int> bytes) {
    if (bytes.isEmpty || bytes.length > BackupFormat.maxManifestBytes) {
      throw const FormatException('S03_MANIFEST_SIZE');
    }
    final text = utf8.decode(bytes, allowMalformed: false);
    final decoded = jsonDecode(text);
    // Exact writer canonicalization rules out duplicate JSON keys, aliases,
    // alternate escaping, leading/trailing bytes and ambiguous field ordering.
    if (jsonEncode(decoded) != text) {
      throw const FormatException('S03_NON_CANONICAL_JSON');
    }
    final manifest = BackupManifest.fromJson(decoded);
    if (manifest.toCanonicalJson() != text) {
      throw const FormatException('S03_NON_CANONICAL_MANIFEST');
    }
    return manifest;
  }

  factory BackupManifest.fromJson(Object? value) {
    final v = _object(value, {
      'formatId', 'formatVersion', 'workspaceId',
      'createdAt', 'modules', 'partialReasons',
    });
    if (v['formatId'] != BackupFormat.id ||
        v['formatVersion'] != BackupFormat.version) {
      throw const FormatException('S03_UNSUPPORTED_FORMAT');
    }
    final created = _string(v['createdAt'], max: 48);
    final timestamp = DateTime.tryParse(created);
    if (timestamp == null || !RegExp(
      r'^\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])T'
      r'(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,6})?Z
    final modules = _list(
        v['modules'], ModuleBackupManifest.fromJson, BackupFormat.modules.length);
    final reasons = _list(v['partialReasons'],
        (x) => _string(x, max: 240), 32);
    if (modules.map((m) => m.moduleId).toSet().length != modules.length ||
        reasons.toSet().length != reasons.length) {
      throw const FormatException('S03_DUPLICATE_MANIFEST_ITEM');
    }
    final expected = <String>{BackupFormat.manifestPath};
    for (final module in modules) {
      for (final file in module.files) {
        if (!expected.add(file.path.toLowerCase())) {
          throw const FormatException('S03_DUPLICATE_PAYLOAD');
        }
      }
    }
    final partial = modules.length != BackupFormat.modules.length ||
        modules.any((m) => m.coverage != 'complete');
    if (partial && reasons.isEmpty) {
      throw const FormatException('S03_MISSING_PARTIAL_REASON');
    }
    if (!partial && reasons.isNotEmpty) {
      throw const FormatException('S03_UNJUSTIFIED_PARTIAL_REASON');
    }
    return BackupManifest(
      workspaceId: _string(v['workspaceId'], max: 256),
      createdAt: created, modules: modules, partialReasons: reasons,
    );
  }
}
,
    ).hasMatch(created) ||
        timestamp.year.toString().padLeft(4, '0') != created.substring(0, 4) ||
        timestamp.month.toString().padLeft(2, '0') != created.substring(5, 7) ||
        timestamp.day.toString().padLeft(2, '0') != created.substring(8, 10)) {
      throw const FormatException('S03_INVALID_TIMESTAMP');
    }
    final modules = _list(
        v['modules'], ModuleBackupManifest.fromJson, BackupFormat.modules.length);
    final reasons = _list(v['partialReasons'],
        (x) => _string(x, max: 240), 32);
    if (modules.map((m) => m.moduleId).toSet().length != modules.length ||
        reasons.toSet().length != reasons.length) {
      throw const FormatException('S03_DUPLICATE_MANIFEST_ITEM');
    }
    final expected = <String>{BackupFormat.manifestPath};
    for (final module in modules) {
      for (final file in module.files) {
        if (!expected.add(file.path.toLowerCase())) {
          throw const FormatException('S03_DUPLICATE_PAYLOAD');
        }
      }
    }
    final partial = modules.length != BackupFormat.modules.length ||
        modules.any((m) => m.coverage != 'complete');
    if (partial && reasons.isEmpty) {
      throw const FormatException('S03_MISSING_PARTIAL_REASON');
    }
    if (!partial && reasons.isNotEmpty) {
      throw const FormatException('S03_UNJUSTIFIED_PARTIAL_REASON');
    }
    return BackupManifest(
      workspaceId: _string(v['workspaceId'], max: 256),
      createdAt: created, modules: modules, partialReasons: reasons,
    );
  }
}
