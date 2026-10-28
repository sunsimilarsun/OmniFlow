import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/backup_s00_adapter.dart';
import 'package:omniflow/src/storage/backup_volume_staging.dart';
import 'package:omniflow/src/storage/backup_volumes.dart';

const archiveSha =
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa'
    'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
const sourceSha =
    'cccccccccccccccccccccccccccccccc'
    'cccccccccccccccccccccccccccccccc';
const partSha =
    'dddddddddddddddddddddddddddddddd'
    'dddddddddddddddddddddddddddddddd';

BackupVolumeIndex index() {
  final id = BackupVolumeFormat.bundleIdFor(archiveSha);
  return BackupVolumeIndex.fromJson({
    'formatId': BackupVolumeFormat.formatId,
    'formatVersion': BackupVolumeFormat.version,
    'bundleId': id,
    'archiveSha256': archiveSha,
    'archiveByteLength': BackupVolumeFormat.segmentByteLimit + 24,
    'sourceSnapshotReceiptSha256': sourceSha,
    'parts': [{
      'number': 1,
      'logicalPath': BackupVolumeFormat.partPath(id, 1),
      'offset': 0,
      'byteLength': BackupVolumeFormat.segmentByteLimit,
      'sha256': partSha,
    }, {
      'number': 2,
      'logicalPath': BackupVolumeFormat.partPath(id, 2),
      'offset': BackupVolumeFormat.segmentByteLimit,
      'byteLength': 24,
      'sha256': archiveSha,
    }],
  });
}

BackupVolumePartObservation observed(
  BackupVolumeIndex i,
  BackupVolumePart p, {
  String? hash,
  String? path,
  String? nativeId,
  String workspaceId = 'workspace-user-selected',
  String state = 'observed_bytes',
  String authority = 'staged',
  String? error,
  int sourceRevision = 11,
  String sourceHash = sourceSha,
  String fileFormatVersion = BackupVolumeFormat.partFormatVersion,
  int? size,
  String? headHash = archiveSha,
}) => BackupVolumePartObservation(
  logicalPath: path ?? p.logicalPath,
  nativeId: nativeId ??
      BackupVolumeS00Sequence.partNativeId(i, p.number),
  workspaceId: workspaceId,
  sourceRevision: sourceRevision,
  sourceHash: sourceHash,
  fileFormatVersion: fileFormatVersion,
  byteLength: size ?? p.byteLength,
  destinationSha256: hash ?? p.sha256,
  headSha256: headHash,
  readbackState: state,
  authorityState: authority,
  lastErrorCode: error,
);

Map<String, BackupVolumePartObservation> observations(
    BackupVolumeIndex i) => {
  for (final p in i.parts) p.logicalPath: observed(i, p),
};

BackupS00StageProposal proposeIndex(
  BackupVolumeIndex i, {
  Map<String, BackupVolumePartObservation>? observedParts,
  bool trusted = true,
  List<int>? indexBytes,
}) => BackupVolumeS00Sequence.proposeIndex(
  index: i,
  canonicalIndexBytes: indexBytes ?? i.toCanonicalUtf8(),
  observedParts: observedParts ?? observations(i),
  operationId: 'same-retry-id',
  workspaceId: 'workspace-user-selected',
  sourceRevision: 11,
  sourceHash: sourceSha,
  trustedSourceReceipt: trusted,
);

void main() {
  test('part staging proposals use actual S00 module/path/format and source',
      () {
    final i = index();
    final items = BackupVolumeS00Sequence.proposeParts(
      index: i,
      operationId: 'same-retry-id',
      workspaceId: 'workspace-user-selected',
      sourceRevision: 11,
      sourceHash: sourceSha,
      trustedSourceReceipt: true,
    );
    expect(items.length, 2);
    expect(items.every((p) => p.state == BackupS00StageState.candidate), true);
    expect(items[0].target!['module'], 'backup');
    expect(items[0].target!['nativeId'],
        BackupVolumeS00Sequence.partNativeId(i, 1));
    expect(items[0].target!['logicalPath'], i.parts[0].logicalPath);
    expect(items[0].target!['sourceRevision'], 11);
    expect(items[0].target!['sourceHash'], sourceSha);
    expect(items[0].target!['formatVersion'],
        BackupVolumeFormat.partFormatVersion);
    expect(items[0].expectedByteLength,
        BackupVolumeFormat.segmentByteLimit);
    expect(items.every((p) => !p.canWrite && !p.canActivateAuthority), true);
  });

  test('stage proposals without independent source receipt are blocked', () {
    final i = index();
    final parts = BackupVolumeS00Sequence.proposeParts(
      index: i,
      operationId: 'retry-id', workspaceId: 'workspace',
      sourceRevision: 11, sourceHash: sourceSha,
      trustedSourceReceipt: false,
    );
    expect(parts.every((p) =>
        p.reason == 'S03_SOURCE_SNAPSHOT_UNVERIFIED'), true);
    expect(proposeIndex(i, trusted: false).state,
        BackupS00StageState.blocked);
  });

  test('index stage proposal only follows matching readback for every part', () {
    final i = index();
    final answer = proposeIndex(i);
    expect(answer.state, BackupS00StageState.candidate);
    expect(answer.target!['logicalPath'], i.logicalPath);
    expect(answer.target!['nativeId'],
        BackupVolumeS00Sequence.indexNativeId(i));
    expect(answer.target!['formatVersion'],
        BackupVolumeFormat.indexFormatVersion);
    expect(answer.expectedByteLength, i.toCanonicalUtf8().length);
    expect(answer.canWrite, false);
    expect(answer.canActivateAuthority, false);
  });

  test('missing second readback blocks index instead of marking backup complete',
      () {
    final i = index(), partial = observations(i);
    partial.remove(i.parts[1].logicalPath);
    final plan = proposeIndex(i, observedParts: partial);
    expect(plan.state, BackupS00StageState.blocked);
    expect(plan.reason, 'S03_VOLUME_RECEIPT_MISSING');
    expect(plan.canWrite, false);
  });

  test('wrong SHA, byte count, source version, head or authority fail closed',
      () {
    final i = index(), first = i.parts.first;
    final bad = <BackupVolumePartObservation>[
      observed(i, first, hash: sourceSha),
      observed(i, first, size: 14),
      observed(i, first, sourceRevision: 12),
      observed(i, first, sourceHash: archiveSha),
      observed(i, first, fileFormatVersion: 'unrelated.format'),
      observed(i, first, state: 'staged'),
      observed(i, first, authority: 'file_primary'),
      observed(i, first, headHash: null),
      observed(i, first, error: 'PERMISSION_REVOKED'),
      observed(i, first, nativeId: 'new-identity'),
      observed(i, first, workspaceId: 'unrelated-workspace'),
    ];
    for (final wrong in bad) {
      final current = observations(i);
      current[first.logicalPath] = wrong;
      final result = proposeIndex(i, observedParts: current);
      expect(result.state, BackupS00StageState.blocked);
      expect(result.reason, 'S03_VOLUME_READBACK_MISMATCH');
    }
  });

  test('extra provider volume receipt is rejected even if all expected pass',
      () {
    final i = index(), data = observations(i);
    data['Backups/unknown-part'] = observed(i, i.parts.first);
    final proposal = proposeIndex(i, observedParts: data);
    expect(proposal.state, BackupS00StageState.blocked);
    expect(proposal.reason, 'S03_VOLUME_UNEXPECTED_RECEIPT');
  });

  test('mutated index bytes cannot be substituted after S00 part readback',
      () {
    final i = index();
    final raw = jsonDecode(i.toCanonicalJson()) as Map<String, dynamic>;
    raw['sourceSnapshotReceiptSha256'] = archiveSha;
    final tampered = utf8.encode(jsonEncode(raw));
    final proposal = proposeIndex(i, indexBytes: tampered);
    expect(proposal.state, BackupS00StageState.blocked);
    expect(proposal.reason, 'S03_VOLUME_INDEX_CHANGED');
  });

  test('canonical index is never executable merely from forged receipts', () {
    final i = index();
    final forged = observations(i);
    // B1 accepts this DTO as a candidate SHAPE only; real S00 must vouch for
    // the observations and physically verify bytes before B2 can act.
    final p = proposeIndex(i, observedParts: forged);
    expect(p.state, BackupS00StageState.candidate);
    expect(p.canWrite, false);
    expect(p.canActivateAuthority, false);
  });

  test('index parent hash and backup entity identity are not guessed', () {
    final i = index();
    final answer = proposeIndex(i);
    expect(answer.expectedParentHeadSha256, isNull);
    expect(answer.target!['module'], 'backup');
    expect(answer.target!['sourceHash'], sourceSha);
    expect(answer.target!['formatVersion'],
        'omniflow.backup-volumes.v1');
    expect(answer.target!['nativeId'],
        isNot(BackupVolumeS00Sequence.partNativeId(i, 1)));
  });
}
