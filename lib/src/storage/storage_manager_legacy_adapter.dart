import 'storage_manager_models.dart';

/// Pure, read-only bridge from the EXISTING DocumentsWorkspace.status() shape.
/// Does not call SAF or add another MethodChannel. B10 alone decides whether
/// to invoke the existing DocumentsWorkspaceClient on a user-opened page.
///
/// The legacy projection counts exportedCount, pendingCount and candidate
/// commit markers, none of which prove whole-module migration completeness.
class StorageManagerLegacyStatusAdapter {
  const StorageManagerLegacyStatusAdapter();

  StorageStatus fromDocumentsStatus(Map<String, Object?> raw) {
    final value = raw['state'];
    if (value is! String) {
      throw const FormatException('S09_LEGACY_MISSING_STATE');
    }
    final state = switch (value) {
      'unconfigured' => StorageGrantState.unconfigured,
      'available' => StorageGrantState.available,
      'read_only' => StorageGrantState.readOnly,
      'permission_revoked' || 'permission_lost' =>
        StorageGrantState.permissionLost,
      'provider_unavailable' || 'workspace_missing' ||
      'tree_missing' => StorageGrantState.unsupported,
      _ => throw const FormatException('S09_LEGACY_UNKNOWN_STATE'),
    };
    final location = raw['location'];
    if (location != null &&
        (location is! String ||
         location.isEmpty || location.length > 512 ||
         location.runes.any((unit) => unit < 32 || unit == 127))) {
      throw const FormatException('S09_LEGACY_INVALID_LOCATION');
    }
    // An available projection currently confirms Notes access, NOT that
    // every module directory supports writable, atomic or rename operations.
    // No raw documentId is used as a portable workspace or business ID.
    return StorageStatus(
      grant: state,
      directory: state == StorageGrantState.available ||
              state == StorageGrantState.readOnly
          ? location as String?
          : null,
      capabilities: WorkspaceCapabilities(
        canRead: state == StorageGrantState.readOnly ? true : null,
        canWrite: state == StorageGrantState.readOnly ? false : null,
      ),
      lastErrorCode: state == StorageGrantState.permissionLost ||
              state == StorageGrantState.unsupported
          ? value.toUpperCase()
          : null,
      // Modules, source totals and migration receipts remain unknown.
    );
  }
}
