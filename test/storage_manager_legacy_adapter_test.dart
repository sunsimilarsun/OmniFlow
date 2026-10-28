import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/storage/storage_manager_legacy_adapter.dart';
import 'package:omniflow/src/storage/storage_manager_models.dart';

void main() {
  const adapter = StorageManagerLegacyStatusAdapter();

  test('legacy Documents available status is only grant context, not audit', () {
    final status = adapter.fromDocumentsStatus({
      'state': 'available', 'location': 'OmniFlow/Notes',
      'exportedCount': 999, 'pendingCount': 0,
      'migrationCandidates': 999, 'migrationPending': 0,
      'candidateCommitPending': 0,
    });
    expect(status.grant, StorageGrantState.available);
    expect(status.directory, 'OmniFlow/Notes');
    expect(status.modules, isEmpty);
    expect(status.capabilities.canWrite, isNull);
    expect(status.capabilities.canRename, isNull);
    expect(status.workspaceId, isNull);
    expect(status.backupState, StorageBackupState.unchecked);
  });

  test('read-only provider is not silently treated as writable', () {
    final status = adapter.fromDocumentsStatus({
      'state': 'read_only', 'location': 'OmniFlow/Notes',
    });
    expect(status.grant, StorageGrantState.readOnly);
    expect(status.capabilities.canRead, isTrue);
    expect(status.capabilities.canWrite, isFalse);
    expect(status.modules, isEmpty);
  });

  test('revoked/missing providers hide stale location and unknown totals', () {
    for (final input in [
      'permission_revoked', 'permission_lost', 'workspace_missing',
      'provider_unavailable', 'tree_missing',
    ]) {
      final snapshot = adapter.fromDocumentsStatus({
        'state': input, 'location': 'Old/OmniFlow/Notes',
        'exportedCount': 30,
      });
      expect(snapshot.directory, isNull);
      expect(snapshot.modules, isEmpty);
      expect(snapshot.lastErrorCode, isNotNull);
      expect(snapshot.grant == StorageGrantState.permissionLost ||
          snapshot.grant == StorageGrantState.unsupported, isTrue);
    }
  });

  test('unconfigured and unknown state differ; never invent a fallback', () {
    expect(adapter.fromDocumentsStatus({'state': 'unconfigured'}).grant,
        StorageGrantState.unconfigured);
    for (final bad in [
      <String, Object?>{},
      {'state': 'synced'}, {'state': true},
      {'state': null}, {'state': ''},
    ]) {
      expect(() => adapter.fromDocumentsStatus(bad), throwsFormatException);
    }
  });

  test('malformed or control-character SAF directory names are rejected', () {
    expect(() => adapter.fromDocumentsStatus({
      'state': 'available', 'location': 42,
    }), throwsFormatException);
    expect(() => adapter.fromDocumentsStatus({
      'state': 'available', 'location': 'OmniFlow\nNotes',
    }), throwsFormatException);
  });

  test('adapter has no authority migration, restoration or action surface', () {
    final status = adapter.fromDocumentsStatus({
      'state': 'available', 'exportedCount': 1,
    });
    expect(status.modules, isEmpty);
    expect(status.checkedAt, isNull);
    expect(status.recovery, isNull);
    expect(status.hasPartialMigration, isFalse);
  });
}
