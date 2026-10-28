import '../content/documents_workspace_client.dart';
import 'storage_manager_models.dart';
import 'storage_manager_s00_adapter.dart';

/// Exact existing S00 WorkspaceFileLedger.Target field names, not a new file
/// engine or cross-device identity. S00 validates the target again on Android.
class StorageRecoveryTarget {
  const StorageRecoveryTarget({
    required this.module,
    required this.nativeId,
    required this.logicalPath,
    required this.sourceRevision,
    required this.sourceHash,
    required this.formatVersion,
  });

  final String module;
  final String nativeId;
  final String logicalPath;
  final int sourceRevision;
  final String sourceHash;
  final String formatVersion;

  Map<String, Object?> get arguments => {
    'module': module,
    'nativeId': nativeId,
    'logicalPath': logicalPath,
    'sourceRevision': sourceRevision,
    'sourceHash': sourceHash,
    'formatVersion': formatVersion,
  };
}

String _string(Object? raw, String code, {int max = 512}) {
  if (raw is! String || raw.isEmpty || raw.length > max ||
      raw.runes.any((unit) => unit < 32 || unit == 127)) {
    throw FormatException(code);
  }
  return raw;
}

String? _optional(Object? raw, String code, {int max = 512}) =>
    raw == null ? null : _string(raw, code, max: max);

int _number(Object? raw, String code, {int min = 0, int max = 1000000000}) {
  if (raw is! int || raw < min || raw > max) throw FormatException(code);
  return raw;
}

bool _boolean(Object? raw, String code) {
  if (raw is! bool) throw FormatException(code);
  return raw;
}

bool _sha(String? digest) =>
    digest != null && RegExp(r'^[0-9a-f]{64}$').hasMatch(digest);

Map<String, Object?> _map(Object? raw, String code) {
  if (raw is! Map || raw.keys.any((key) => key is! String)) {
    throw FormatException(code);
  }
  return Map<String, Object?>.from(raw);
}

class StorageOrphanCandidate {
  const StorageOrphanCandidate({
    required this.segment, required this.filename,
    required this.expectedSha256, required this.observedSha256,
    required this.state, required this.canPreserveCopy,
  });
  final int segment;
  final String filename;
  final String? expectedSha256;
  final String? observedSha256;
  final String state;
  final bool canPreserveCopy;

  factory StorageOrphanCandidate.fromRaw(Object? raw) {
    final m = _map(raw, 'S09_INVALID_ORPHAN');
    final segment = _number(m['segment'], 'S09_INVALID_SEGMENT', min: 1, max: 64);
    final filename = _string(m['filename'], 'S09_INVALID_ORPHAN_NAME', max: 120);
    if (!RegExp(r'^[a-zA-Z0-9._-]+$').hasMatch(filename) ||
        filename.contains('..')) {
      throw const FormatException('S09_INVALID_ORPHAN_NAME');
    }
    final state = _string(m['state'], 'S09_INVALID_ORPHAN_STAGE', max: 40);
    if (!{'orphan_verified', 'unknown_stage_name',
           'corrupt_or_unreadable'}.contains(state)) {
      throw const FormatException('S09_UNKNOWN_ORPHAN_STATE');
    }
    final declared = _optional(m['declaredSha256'], 'S09_INVALID_ORPHAN_HASH', max: 64);
    final observed = _optional(m['observedSha256'], 'S09_INVALID_ORPHAN_HASH', max: 64);
    if (declared != null && !_sha(declared) ||
        observed != null && !_sha(observed)) {
      throw const FormatException('S09_INVALID_ORPHAN_HASH');
    }
    final permitted = _boolean(m['canPreserveCopy'], 'S09_INVALID_COPY_FLAG');
    if (permitted &&
        (state != 'orphan_verified' || declared == null ||
         declared != observed)) {
      throw const FormatException('S09_UNVERIFIED_ORPHAN_COPY');
    }
    return StorageOrphanCandidate(
      segment: segment, filename: filename, expectedSha256: declared,
      observedSha256: observed, state: state, canPreserveCopy: permitted,
    );
  }
}

class StorageHistoryVersion {
  const StorageHistoryVersion({
    required this.generation, required this.segment,
    required this.stageName, required this.contentSha256,
    required this.commitSha256, required this.sourceRevision,
  });
  final int generation;
  final int segment;
  final String stageName;
  final String contentSha256;
  final String commitSha256;
  final int sourceRevision;

  factory StorageHistoryVersion.fromRaw(Object? raw) {
    final m = _map(raw, 'S09_INVALID_ARCHIVED_VERSION');
    final generation = _number(
        m['generation'], 'S09_INVALID_GENERATION', min: 1, max: 16384);
    final segment = _number(m['segment'], 'S09_INVALID_SEGMENT', min: 1, max: 64);
    if (segment != (generation - 1) ~/ 256 + 1) {
      throw const FormatException('S09_ARCHIVE_SEGMENT_MISMATCH');
    }
    final filename = _string(m['stageName'], 'S09_INVALID_STAGE_FILENAME', max: 120);
    final contentHash = _string(m['contentSha256'], 'S09_INVALID_HASH', max: 64);
    final commitHash = _string(m['commitSha256'], 'S09_INVALID_HASH', max: 64);
    final revision = _number(m['sourceRevision'], 'S09_INVALID_REVISION',
        min: 1, max: 9000000000000);
    if (!_sha(contentHash) || !_sha(commitHash) ||
        filename != 'data-r' + revision.toString() + '-' + contentHash + '.blob') {
      throw const FormatException('S09_HISTORY_DIGEST_MISMATCH');
    }
    return StorageHistoryVersion(
      generation: generation, segment: segment, stageName: filename,
      contentSha256: contentHash, commitSha256: commitHash,
      sourceRevision: revision,
    );
  }
}

class StorageOrphanPage {
  const StorageOrphanPage({
    required this.headSha256, required this.inventoryId,
    required this.total, required this.items, required this.nextOffset,
  });
  final String? headSha256;
  final String inventoryId;
  final int total;
  final List<StorageOrphanCandidate> items;
  final int? nextOffset;

  factory StorageOrphanPage.fromRaw(Map<String, Object?> raw) {
    if (raw['state'] != 'inventory_only' || raw['authority'] != 'none') {
      throw const FormatException('S09_UNSAFE_ORPHAN_RECEIPT');
    }
    final token = _string(raw['inventoryId'], 'S09_INVALID_INVENTORY_ID', max: 64);
    final head = _optional(raw['headSha256'], 'S09_INVALID_HEAD', max: 64);
    if (!_sha(token) || (head != null && !_sha(head))) {
      throw const FormatException('S09_INVALID_INVENTORY_HASH');
    }
    final total = _number(raw['totalOrphans'], 'S09_INVALID_TOTAL',
        max: 16384);
    final itemsRaw = raw['items'];
    if (itemsRaw is! List || itemsRaw.length > 20) {
      throw const FormatException('S09_ORPHAN_PAGE_LIMIT');
    }
    final items = List<StorageOrphanCandidate>.unmodifiable(
        itemsRaw.map(StorageOrphanCandidate.fromRaw));
    final next = raw['nextOffset'];
    final nextOffset = next == null ? null :
        _number(next, 'S09_INVALID_OFFSET', max: 16384);
    if (items.length > total || (nextOffset != null && nextOffset > total)) {
      throw const FormatException('S09_INVALID_ORPHAN_PAGINATION');
    }
    return StorageOrphanPage(
      headSha256: head, inventoryId: token, total: total,
      items: items, nextOffset: nextOffset,
    );
  }
}

class StorageHistoryPage {
  const StorageHistoryPage({
    required this.headSha256, required this.total,
    required this.items, required this.nextGeneration,
  });
  final String? headSha256;
  final int total;
  final List<StorageHistoryVersion> items;
  final int? nextGeneration;

  factory StorageHistoryPage.fromRaw(Map<String, Object?> raw) {
    if (raw['state'] != 'history_only' || raw['authority'] != 'none') {
      throw const FormatException('S09_UNSAFE_HISTORY_RECEIPT');
    }
    final head = _optional(raw['headSha256'], 'S09_INVALID_HEAD', max: 64);
    if (head != null && !_sha(head)) {
      throw const FormatException('S09_INVALID_HEAD');
    }
    final total = _number(raw['totalGenerations'],
        'S09_INVALID_HISTORY_TOTAL', max: 16384);
    final itemsRaw = raw['items'];
    if (itemsRaw is! List || itemsRaw.length > 32) {
      throw const FormatException('S09_HISTORY_PAGE_LIMIT');
    }
    final items = List<StorageHistoryVersion>.unmodifiable(
        itemsRaw.map(StorageHistoryVersion.fromRaw));
    if (items.map((v) => v.generation).toSet().length != items.length) {
      throw const FormatException('S09_DUPLICATE_HISTORY_VERSION');
    }
    for (var i = 1; i < items.length; i++) {
      if (items[i].generation <= items[i - 1].generation) {
        throw const FormatException('S09_NONMONOTONIC_HISTORY');
      }
    }
    final next = raw['nextGeneration'];
    final nextGeneration = next == null ? null :
        _number(next, 'S09_INVALID_HISTORY_CURSOR', max: 16384);
    if (items.length > total ||
        nextGeneration != null &&
        (items.isEmpty || nextGeneration != items.last.generation)) {
      throw const FormatException('S09_INVALID_HISTORY_CURSOR');
    }
    return StorageHistoryPage(
      headSha256: head, total: total, items: items,
      nextGeneration: nextGeneration,
    );
  }
}

class StorageRecoveryOverview {
  const StorageRecoveryOverview({
    required this.workspace, required this.receipt,
    required this.orphans, required this.history,
  });

  final StorageStatus workspace;
  final MigrationReceipt receipt;
  final StorageOrphanPage orphans;
  final StorageHistoryPage history;
}

class StoragePreservedEvidence {
  const StoragePreservedEvidence({
    required this.path, required this.sha256, required this.idempotent,
  });
  final String path;
  final String sha256;
  final bool idempotent;
}

/// Uses the EXISTING DocumentsWorkspaceClient on explicit user navigation.
/// No second MethodChannel, SAF engine, cached authority or implicit scanning.
class StorageManagerRecoveryPort {
  const StorageManagerRecoveryPort({
    this.client = const DocumentsWorkspaceClient(),
    this.adapter = const StorageManagerS00ObservationAdapter(),
  });
  final DocumentsWorkspaceClient client;
  final StorageManagerS00ObservationAdapter adapter;

  Future<void> negotiate() async {
    final receipt = await client.call('workspacePortContract');
    if (receipt['contractId'] != 'omniflow.workspace-recovery-port' ||
        receipt['contractVersion'] != 1 ||
        receipt['authorityProtocol'] != 'observed_head_only' ||
        receipt['mutatingRecovery'] != 'append_verified_copy_only' ||
        receipt['legacyAuthorityPreserved'] != true ||
        receipt['requiresExplicitConfirmation'] != true ||
        receipt['providerCasGuaranteed'] != false ||
        receipt['historyWindow'] != 256 ||
        receipt['maxArchiveWindows'] != 64 ||
        receipt['orphanPageLimit'] != 20 ||
        receipt['historyPageLimit'] != 32) {
      throw const FormatException('S09_UNSUPPORTED_RECOVERY_CONTRACT');
    }
    final modes = receipt['recoveryModes'];
    if (modes is! List ||
        modes.length != 3 ||
        !modes.contains('orphan_stage') ||
        !modes.contains('stable_conflict') ||
        !modes.contains('committed_history')) {
      throw const FormatException('S09_UNSUPPORTED_RECOVERY_MODES');
    }
  }

  Future<StorageRecoveryOverview> inspect(StorageRecoveryTarget target) async {
    await negotiate();
    final grant = adapter.fromWorkspaceGrant(
        await client.call('workspaceGrantStatus'));
    final receipt = adapter.fromWorkspaceObservation(
        await client.call('workspaceReconcile', target.arguments));
    final orphans = await inspectOrphans(target);
    final history = await inspectHistory(target);
    if (orphans.headSha256 != history.headSha256 ||
        orphans.headSha256 != receipt.headSha256) {
      throw const FormatException('S09_RECOVERY_SNAPSHOT_CHANGED');
    }
    return StorageRecoveryOverview(
      workspace: grant, receipt: receipt,
      orphans: orphans, history: history,
    );
  }

  Future<StorageOrphanPage> inspectOrphans(
    StorageRecoveryTarget target, {int offset = 0,
    String? expectedInventoryId}) async {
    final result = await client.call('workspaceInspectOrphans', {
      ...target.arguments,
      'offset': offset, 'limit': 20,
      if (expectedInventoryId != null)
        'expectedInventoryId': expectedInventoryId,
    });
    return StorageOrphanPage.fromRaw(result);
  }

  Future<StorageHistoryPage> inspectHistory(
    StorageRecoveryTarget target, {int afterGeneration = 0,
    String? expectedHeadSha256}) async {
    final result = await client.call('workspaceHistoryPage', {
      ...target.arguments,
      'afterGeneration': afterGeneration, 'limit': 32,
      if (expectedHeadSha256 != null)
        'expectedHeadSha256': expectedHeadSha256,
    });
    return StorageHistoryPage.fromRaw(result);
  }

  Future<StoragePreservedEvidence> preserve(
    StorageRecoveryTarget target, {
    required String kind, required String expectedSha256,
    required String? expectedHeadSha256,
    required bool userConfirmed,
    int? segment, String? filename, String? expectedInventoryId,
  }) async {
    if (!userConfirmed) throw const FormatException('S09_CONFIRMATION_REQUIRED');
    await negotiate();
    if (!{'stable_conflict', 'orphan_stage', 'committed_history'}.contains(kind) ||
        !_sha(expectedSha256)) {
      throw const FormatException('S09_INVALID_RECOVERY_SELECTION');
    }
    final response = await client.call('workspacePreserveEvidence', {
      ...target.arguments,
      'kind': kind,
      'expectedSha256': expectedSha256,
      if (expectedHeadSha256 != null)
        'expectedHeadSha256': expectedHeadSha256,
      if (segment != null) 'segment': segment,
      if (filename != null) 'filename': filename,
      if (expectedInventoryId != null)
        'expectedInventoryId': expectedInventoryId,
      'confirmed': true,
    });
    if (response['state'] != 'preserved_copy' ||
        response['authority'] != 'none' ||
        response['authorityActivated'] != false ||
        response['requiresManualReview'] != true ||
        response['module'] != target.module ||
        response['nativeId'] != target.nativeId ||
        response['sourceSha256'] != expectedSha256 ||
        response['copySha256'] != expectedSha256) {
      throw const FormatException('S09_RECOVERY_COPY_NOT_VERIFIED');
    }
    final path = _string(response['preservedRelativePath'],
        'S09_INVALID_PRESERVED_PATH', max: 140);
    if (!RegExp(r'^Preserved/preserved-[0-9a-f]{64}\.blob$').hasMatch(path)) {
      throw const FormatException('S09_INVALID_PRESERVED_PATH');
    }
    return StoragePreservedEvidence(
      path: path, sha256: expectedSha256,
      idempotent: _boolean(
          response['idempotent'], 'S09_INVALID_IDEMPOTENCE'),
    );
  }
}
