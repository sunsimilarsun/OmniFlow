import 'dart:convert';

import 'backup_manifest.dart';

/// S03 archive-local identity audit. This is NOT a parallel domain store:
/// payload bytes remain the exact opaque S01-S08 domain encoding. The ledger
/// binds those bytes to stable business IDs, revisions, source tuples and refs.
class BackupIdentityFormat {
  static const id = 'omniflow.backup-identity-ledger';
  static const version = 1;
  static const suffix = '/_identity-ledger.json';
  static const maxBytes = 1024 * 1024;

  static String pathFor(String moduleId) {
    if (!BackupFormat.modules.contains(moduleId)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    return 'payload/$moduleId/_identity-ledger.json';
  }
}

Map<String, Object?> _fields(Object? input, Set<String> expected) {
  if (input is! Map || input.keys.any((key) => key is! String)) {
    throw const FormatException('S03_LEDGER_OBJECT_REQUIRED');
  }
  final data = Map<String, Object?>.from(input);
  if (data.keys.toSet().difference(expected).isNotEmpty ||
      expected.difference(data.keys.toSet()).isNotEmpty) {
    throw const FormatException('S03_LEDGER_FIELDS');
  }
  return data;
}

String _text(Object? input, int maxLength) {
  if (input is! String || input.isEmpty || input.length > maxLength ||
      input.runes.any((rune) => rune < 32 || rune == 127)) {
    throw const FormatException('S03_LEDGER_STRING');
  }
  backupRequireValidUnicode(input);
  return input;
}

String? _optional(Object? input, int max) =>
    input == null ? null : _text(input, max);

String _sha(Object? input) {
  final hash = _text(input, 64);
  if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(hash)) {
    throw const FormatException('S03_LEDGER_SHA');
  }
  return hash;
}

int _number(Object? input, int max) {
  if (input is! int || input < 0 || input > max) {
    throw const FormatException('S03_LEDGER_COUNT');
  }
  return input;
}

List<T> _parseList<T>(
    Object? input, int max, T Function(Object?) parser) {
  if (input is! List || input.length > max) {
    throw const FormatException('S03_LEDGER_LIST');
  }
  return List<T>.unmodifiable(input.map(parser));
}

class BackupSourceIdentity {
  const BackupSourceIdentity({
    required this.owner,
    required this.sourceKey,
    required this.sourceRevision,
    required this.originalUrl,
    required this.capturedAt,
  });
  final String owner;
  final String sourceKey;
  final String? sourceRevision;
  final String? originalUrl;
  final String? capturedAt;

  factory BackupSourceIdentity.fromJson(Object? input) {
    final value = _fields(input, {
      'owner', 'sourceKey', 'sourceRevision', 'originalUrl', 'capturedAt',
    });
    final owner = _text(value['owner'], 32);
    if (!RegExp(r'^[a-z][a-z0-9_]{0,31}$').hasMatch(owner)) {
      throw const FormatException('S03_LEDGER_SOURCE_OWNER');
    }
    return BackupSourceIdentity(
      owner: owner,
      sourceKey: _text(value['sourceKey'], 16384),
      sourceRevision: _optional(value['sourceRevision'], 2048),
      originalUrl: _optional(value['originalUrl'], 8192),
      capturedAt: _optional(value['capturedAt'], 128),
    );
  }

  Map<String, Object?> toJson() => {
    'owner': owner, 'sourceKey': sourceKey,
    'sourceRevision': sourceRevision, 'originalUrl': originalUrl,
    'capturedAt': capturedAt,
  };
}

class BackupEntityRelation {
  const BackupEntityRelation({
    required this.type, required this.toModule, required this.toId,
  });
  final String type;
  final String toModule;
  final String toId;

  factory BackupEntityRelation.fromJson(Object? input) {
    final data = _fields(input, {'type', 'toModule', 'toId'});
    final module = _text(data['toModule'], 8);
    if (!BackupFormat.modules.contains(module)) {
      throw const FormatException('S03_UNKNOWN_RELATION_MODULE');
    }
    return BackupEntityRelation(
      type: _text(data['type'], 128),
      toModule: module,
      toId: _text(data['toId'], 16384),
    );
  }

  Map<String, Object?> toJson() =>
      {'type': type, 'toModule': toModule, 'toId': toId};
}

class BackupEntityIdentity {
  const BackupEntityIdentity({
    required this.nativeId,
    required this.kind,
    required this.sourceRevision,
    required this.state,
    required this.payloadPath,
    required this.payloadSha256,
    required this.payloadByteLength,
    required this.sourceLinks,
    required this.relations,
    required this.attachmentPaths,
  });
  final String nativeId; // Do not convert to Room local_id / SAF documentId.
  final String kind;
  final String sourceRevision;
  final String state; // active / archived / tombstoned (not a replay command).
  final String payloadPath;
  final String payloadSha256;
  final int payloadByteLength;
  final List<BackupSourceIdentity> sourceLinks;
  final List<BackupEntityRelation> relations;
  final List<String> attachmentPaths;

  factory BackupEntityIdentity.fromJson(Object? input) {
    final fields = _fields(input, {
      'nativeId', 'kind', 'sourceRevision', 'state',
      'payloadPath', 'payloadSha256', 'payloadByteLength',
      'sourceLinks', 'relations', 'attachmentPaths',
    });
    final state = _text(fields['state'], 16);
    if (!{'active', 'archived', 'tombstoned'}.contains(state)) {
      throw const FormatException('S03_LEDGER_STATE');
    }
    final attachments = _parseList(fields['attachmentPaths'], 64,
        (v) => backupPath(_text(v, 240)));
    if (attachments.toSet().length != attachments.length) {
      throw const FormatException('S03_DUPLICATE_ATTACHMENT');
    }
    return BackupEntityIdentity(
      nativeId: _text(fields['nativeId'], 16384),
      kind: _text(fields['kind'], 128),
      sourceRevision: _text(fields['sourceRevision'], 2048),
      state: state,
      payloadPath: backupPath(_text(fields['payloadPath'], 240)),
      payloadSha256: _sha(fields['payloadSha256']),
      payloadByteLength: _number(fields['payloadByteLength'], 8 * 1024 * 1024),
      sourceLinks: _parseList(fields['sourceLinks'], 128,
          BackupSourceIdentity.fromJson),
      relations: _parseList(fields['relations'], 512,
          BackupEntityRelation.fromJson),
      attachmentPaths: attachments,
    );
  }

  Map<String, Object?> toJson() => {
    'nativeId': nativeId, 'kind': kind, 'sourceRevision': sourceRevision,
    'state': state, 'payloadPath': payloadPath,
    'payloadSha256': payloadSha256,
    'payloadByteLength': payloadByteLength,
    'sourceLinks': sourceLinks.map((e) => e.toJson()).toList(),
    'relations': relations.map((e) => e.toJson()).toList(),
    'attachmentPaths': attachmentPaths,
  };
}

class BackupIdentityLedger {
  const BackupIdentityLedger({
    required this.moduleId,
    required this.sourceRevision,
    required this.sourceWatermark,
    required this.entities,
  });
  final String moduleId;
  final String sourceRevision;
  final String sourceWatermark;
  final List<BackupEntityIdentity> entities;

  factory BackupIdentityLedger.fromJson(Object? input) {
    final fields = _fields(input, {
      'formatId', 'formatVersion', 'moduleId',
      'sourceRevision', 'sourceWatermark', 'entities',
    });
    if (fields['formatId'] != BackupIdentityFormat.id ||
        fields['formatVersion'] != BackupIdentityFormat.version) {
      throw const FormatException('S03_LEDGER_VERSION_UNSUPPORTED');
    }
    final module = _text(fields['moduleId'], 8);
    if (!BackupFormat.modules.contains(module)) {
      throw const FormatException('S03_UNKNOWN_MODULE');
    }
    final entities = _parseList(fields['entities'],
        BackupFormat.maxEntitiesPerModule, BackupEntityIdentity.fromJson);
    if (entities.map((e) => e.nativeId).toSet().length != entities.length) {
      throw const FormatException('S03_LEDGER_DUPLICATE_ID');
    }
    // Duplicate origin identities cannot be resolved by sorting / timestamps.
    final origins = <String>{};
    for (final entity in entities) {
      for (final source in entity.sourceLinks) {
        if (!origins.add(jsonEncode([source.owner, source.sourceKey]))) {
          throw const FormatException('S03_LEDGER_DUPLICATE_SOURCE');
        }
      }
    }
    return BackupIdentityLedger(
      moduleId: module,
      sourceRevision: _text(fields['sourceRevision'], 1024),
      sourceWatermark: _text(fields['sourceWatermark'], 1024),
      entities: entities,
    );
  }

  Map<String, Object?> toJson() => {
    'formatId': BackupIdentityFormat.id,
    'formatVersion': BackupIdentityFormat.version,
    'moduleId': moduleId, 'sourceRevision': sourceRevision,
    'sourceWatermark': sourceWatermark,
    'entities': entities.map((e) => e.toJson()).toList(),
  };

  String toCanonicalJson() {
    // A public constructor must not bypass the same validation as a reader.
    BackupIdentityLedger.fromJson(toJson());
    return jsonEncode(toJson());
  }
  List<int> toCanonicalUtf8() => utf8.encode(toCanonicalJson());

  factory BackupIdentityLedger.fromCanonicalUtf8(List<int> bytes) {
    if (bytes.isEmpty || bytes.length > BackupIdentityFormat.maxBytes) {
      throw const FormatException('S03_LEDGER_SIZE');
    }
    final source = utf8.decode(bytes, allowMalformed: false);
    final value = jsonDecode(source);
    if (jsonEncode(value) != source) {
      throw const FormatException('S03_LEDGER_NON_CANONICAL');
    }
    final result = BackupIdentityLedger.fromJson(value);
    if (result.toCanonicalJson() != source) {
      throw const FormatException('S03_LEDGER_NON_CANONICAL');
    }
    return result;
  }

  /// Verify a *self-consistent archive*, not the truth of its source data.
  /// Every included business identity must bind to one immutable payload.
  void verifyAgainst(ModuleBackupManifest module) {
    if (module.moduleId != moduleId ||
        module.sourceRevision != sourceRevision ||
        module.sourceWatermark != sourceWatermark ||
        entities.length != module.includedCount ||
        entities.map((e) => e.nativeId).toSet()
            .difference(module.entityIds.toSet()).isNotEmpty) {
      throw const FormatException('S03_LEDGER_MANIFEST_MISMATCH');
    }
    final files = {for (final f in module.files) f.path: f};
    final referenced = <String>{BackupIdentityFormat.pathFor(moduleId)};
    final bodyOwners = <String>{};
    final endpoints = <String>[];
    for (final entity in entities) {
      final file = files[entity.payloadPath];
      if (file == null ||
          !entity.payloadPath.startsWith('payload/$moduleId/') ||
          !bodyOwners.add(entity.payloadPath) ||
          file.sha256 != entity.payloadSha256 ||
          file.byteLength != entity.payloadByteLength) {
        throw const FormatException('S03_LEDGER_PAYLOAD_MISMATCH');
      }
      referenced.add(entity.payloadPath);
      for (final attachment in entity.attachmentPaths) {
        if (!attachment.startsWith('payload/$moduleId/') ||
            !files.containsKey(attachment) ||
            attachment == entity.payloadPath ||
            attachment.endsWith(BackupIdentityFormat.suffix)) {
          throw const FormatException('S03_LEDGER_ATTACHMENT_MISSING');
        }
        referenced.add(attachment);
      }
      for (final relation in entity.relations) {
        endpoints.add(jsonEncode(
            [entity.nativeId, relation.toModule, relation.toId]));
      }
    }
    if (referenced.length != files.length ||
        files.keys.toSet().difference(referenced).isNotEmpty) {
      throw const FormatException('S03_LEDGER_UNCLAIMED_PAYLOAD');
    }
    final declared = module.relations.map((r) =>
        jsonEncode([r.fromId, r.toModule, r.toId])).toList();
    endpoints.sort();
    declared.sort();
    if (jsonEncode(endpoints) != jsonEncode(declared)) {
      throw const FormatException('S03_LEDGER_RELATION_MISMATCH');
    }
  }
}
