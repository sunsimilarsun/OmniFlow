import 'storage_manager_models.dart';

enum StorageManagerAction {
  chooseDirectory,
  migrationPreflight,
  inspectConflicts,
  rebuildIndex,
  restoreBackup,
  exportZip,
  rollback,
}

enum StorageActionRequirement {
  realBackend,
  persistedGrant,
  readableProvider,
  writableProvider,
  migrationReceipt,
  backupPreflight,
  compareBothSides,
  explicitConfirmation,
}

/// B1 deliberately has no mutating or authorizing action implementation.
/// Requirements are declarative so B2 can gate *actual* executors safely.
class StorageActionPolicy {
  const StorageActionPolicy(this.action, this.requirements, this.explanation);

  final StorageManagerAction action;
  final Set<StorageActionRequirement> requirements;
  final String explanation;

  /// Until the S00/S03 ports and B10 routing are integrated, all are blocked.
  bool get canExecute => false;

  static StorageActionPolicy forAction(
      StorageManagerAction action, StorageStatus snapshot) {
    const backend = StorageActionRequirement.realBackend;
    const grant = StorageActionRequirement.persistedGrant;
    const readable = StorageActionRequirement.readableProvider;
    const writable = StorageActionRequirement.writableProvider;
    const receipt = StorageActionRequirement.migrationReceipt;
    const dryRun = StorageActionRequirement.backupPreflight;
    const both = StorageActionRequirement.compareBothSides;
    const confirm = StorageActionRequirement.explicitConfirmation;
    final blocked = snapshot.grant == StorageGrantState.permissionLost
        ? '目录授权已撤销；需重新授权并重新核对文件'
        : snapshot.grant == StorageGrantState.readOnly
            ? '当前目录只读；须先确认可写权限和数据差异'
            : '等待 S00/S03 真实回执与 B10 安全接线';
    return switch (action) {
      StorageManagerAction.chooseDirectory => const StorageActionPolicy(
        StorageManagerAction.chooseDirectory, {backend, confirm},
        '选择目录必须由系统 SAF 选择器处理；取消不得改变当前目录',
      ),
      StorageManagerAction.migrationPreflight => StorageActionPolicy(
        action, const {backend, grant, readable, receipt}, blocked,
      ),
      StorageManagerAction.inspectConflicts => StorageActionPolicy(
        action, const {backend, grant, readable, both}, blocked,
      ),
      StorageManagerAction.rebuildIndex => StorageActionPolicy(
        action, const {backend, grant, readable, receipt, confirm}, blocked,
      ),
      StorageManagerAction.restoreBackup => StorageActionPolicy(
        action, const {backend, grant, writable, dryRun, both, confirm},
        '必须先校验 ZIP、显示双侧差异与 partial 范围，并由用户确认',
      ),
      StorageManagerAction.exportZip => StorageActionPolicy(
        action, const {backend, grant, readable, receipt, confirm},
        '完整/部分模块覆盖和敏感字段必须先审计；不能伪报导出成功',
      ),
      StorageManagerAction.rollback => StorageActionPolicy(
        action, const {backend, grant, writable, receipt, both, confirm},
        '回退须保留旧库与外部新增编辑，不得覆盖或清理用户文件',
      ),
    };
  }
}
