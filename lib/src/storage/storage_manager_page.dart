import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'storage_manager_models.dart';
import 'storage_manager_policy.dart';
import 'storage_manager_recovery_port.dart';
import 'storage_manager_recovery_page.dart';

/// Read-only S09 B1 surface. B10 owns settings navigation; S00 and S03 own
/// their respective future readers/actions. Nothing here performs SAF I/O.
class StorageManagerPage extends StatefulWidget {
  const StorageManagerPage({
    super.key,
    this.reader,
    this.initialStatus,
    this.recoveryTarget,
    this.recoveryPort,
  }) : assert(reader == null || initialStatus == null),
       assert((recoveryTarget == null) == (recoveryPort == null));

  final StorageStatusReader? reader;
  final StorageStatus? initialStatus;
  /// B10 injects the selected existing domain identity and the S00-only port.
  /// No implicit SAF initialization on the Router/Home first frame.
  final StorageRecoveryTarget? recoveryTarget;
  final StorageManagerRecoveryPort? recoveryPort;

  @override
  State<StorageManagerPage> createState() => _StorageManagerPageState();
}

class _StorageManagerPageState extends State<StorageManagerPage> {
  late StorageStatus _status;
  bool _loading = false;
  String? _failure;
  int _requestId = 0;

  @override
  void initState() {
    super.initState();
    _status = widget.initialStatus ?? const StorageStatus();
    if (widget.reader != null) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refresh();
      });
    }
  }

  @override
  void didUpdateWidget(covariant StorageManagerPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.reader != oldWidget.reader) {
      // The old provider may be pending: invalidate its reply before refresh.
      ++_requestId;
      _loading = false;
      _failure = null;
      _status = widget.initialStatus ?? const StorageStatus();
      if (widget.reader != null) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) _refresh();
        });
      }
    } else if (widget.reader == null &&
        widget.initialStatus != oldWidget.initialStatus) {
      ++_requestId;
      _status = widget.initialStatus ?? const StorageStatus();
      _failure = null;
      _loading = false;
    }
  }

  @override
  void dispose() {
    ++_requestId; // A slow provider must not update a closed route.
    super.dispose();
  }

  Future<void> _refresh() async {
    final reader = widget.reader;
    if (reader == null || _loading) return;
    final request = ++_requestId;
    setState(() {
      _loading = true;
      _failure = null;
      // Never display previous counts as current during a new verification.
      _status = const StorageStatus(grant: StorageGrantState.loading);
    });
    try {
      final next = await reader();
      if (!mounted || request != _requestId) return;
      setState(() {
        _status = next;
        _loading = false;
      });
    } catch (error) {
      if (!mounted || request != _requestId) return;
      final code = error is PlatformException ? error.code : 'STATUS_UNAVAILABLE';
      final grant = switch (code) {
        'UNCONFIGURED' => StorageGrantState.unconfigured,
        'READ_ONLY' => StorageGrantState.readOnly,
        'PERMISSION_REVOKED' || 'PERMISSION_LOST' =>
          StorageGrantState.permissionLost,
        'PROVIDER_UNAVAILABLE' || 'UNSUPPORTED' ||
        'WORKSPACE_MISSING' => StorageGrantState.unsupported,
        _ => StorageGrantState.unchecked,
      };
      setState(() {
        _status = StorageStatus(grant: grant, lastErrorCode: code);
        _failure = '读取状态失败（' + code + '）；未确认的计数已清空';
        _loading = false;
      });
    }
  }

  String _grantLabel(StorageGrantState state) => switch (state) {
    StorageGrantState.unchecked => '尚未检测',
    StorageGrantState.loading => '正在检测',
    StorageGrantState.empty => '尚无工作区数据',
    StorageGrantState.unconfigured => '尚未授权文件夹',
    StorageGrantState.available => '已授权（需逐次核查权限）',
    StorageGrantState.readOnly => '只读：禁止写入',
    StorageGrantState.permissionLost => '授权已撤销：不可复核文件',
    StorageGrantState.unsupported => '目录或 Provider 不可用',
  };

  String _stageLabel(StorageMigrationStage stage) => switch (stage) {
    StorageMigrationStage.unchecked => '尚未检测',
    StorageMigrationStage.legacyAuthority => '旧库存储仍为权威',
    StorageMigrationStage.staged => '已暂存，未切换权威',
    StorageMigrationStage.verified => '候选文件已核验，未切换权威',
    StorageMigrationStage.activationPending => '等待权威切换',
    StorageMigrationStage.filePrimary => '文件为主（仍需 G5 验收）',
    StorageMigrationStage.conflict => '存在冲突，保留双侧',
    StorageMigrationStage.partial => '部分/未核实，不得标记完成',
    StorageMigrationStage.permissionLost => '授权失效：不可读取',
    StorageMigrationStage.missing => '文件缺失，保留旧数据',
    StorageMigrationStage.unsupported => 'Provider 不支持当前操作',
    StorageMigrationStage.unverified => '尚未完成核验',
    StorageMigrationStage.tombstoned => '删除墓碑（保留历史）',
  };

  String _authorityLabel(StorageAuthority value) => switch (value) {
    StorageAuthority.unchecked => '尚未检测',
    StorageAuthority.legacy => '旧数据源',
    StorageAuthority.file => '开放文件',
    StorageAuthority.none => '无已确认权威',
  };

  String _indexLabel(StorageIndexState value) => switch (value) {
    StorageIndexState.unchecked => '尚未检测',
    StorageIndexState.ready => '已报告可用（需随来源核对）',
    StorageIndexState.needsRebuild => '需要重建',
    StorageIndexState.rebuilding => '重建中',
    StorageIndexState.failed => '重建失败',
  };

  String _backupLabel(StorageBackupState value) => switch (value) {
    StorageBackupState.unchecked => '尚未检测',
    StorageBackupState.complete => '完整（按回执覆盖范围，仍需核验）',
    StorageBackupState.partial => '部分覆盖，不是完整备份',
    StorageBackupState.invalid => '损坏或预检拒绝，禁止恢复',
  };

  String _gateLabel(GateEvidence value) => switch (value) {
    GateEvidence.unchecked => '尚未检测',
    GateEvidence.sourceOnly => '仅源码',
    GateEvidence.blocked => '阻塞',
    GateEvidence.notRun => '未运行',
    GateEvidence.passExecuted => '有实际执行证据',
  };

  String _flag(bool? value) =>
      value == null ? '尚未检测' : value ? '是' : '否';

  String _count(int? value) => value?.toString() ?? '尚未检测';

  String _bytes(int? value) =>
      value == null ? '尚未检测' : value.toString() + ' B（Provider 报告）';

  Widget _heading(String value) => Padding(
    padding: const EdgeInsets.fromLTRB(4, 16, 4, 8),
    child: Text(value, style: Theme.of(context).textTheme.titleMedium),
  );

  Widget _detail(String text, {Key? key}) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 3),
    child: Text(text, key: key,
        style: Theme.of(context).textTheme.bodyMedium),
  );

  Widget _workspaceCard(StorageStatus data) {
    final ability = data.capabilities;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _detail('授权：' + _grantLabel(data.grant),
                key: const Key('storage-grant-status')),
            _detail('目录：' + (data.directory ?? '尚未检测')),
            _detail('可读取：' + _flag(ability.canRead) +
                ' · 可写入：' + _flag(ability.canWrite)),
            _detail('可新建：' + _flag(ability.canCreate) +
                ' · 可重命名：' + _flag(ability.canRename)),
            _detail('已用容量：' + _bytes(ability.usedBytes)),
            _detail('剩余容量：' + _bytes(ability.availableBytes)),
            _detail('业务目录：' + (data.folders.isEmpty
                ? '尚未检测'
                : data.folders.map((folder) => folder.name + ' ' +
                    (folder.exists ? '已存在' : '尚未创建')).join(' · '))),
            if (data.checkedAt == null)
              _detail('回执时间：尚未检测')
            else
              _detail('回执时间：' + data.checkedAt!.toIso8601String()),
            if (data.lastErrorCode != null)
              _detail('Provider 错误：' + data.lastErrorCode!),
          ],
        ),
      ),
    );
  }

  Widget _moduleCard(StorageStatus status, ModuleStorageStatus module) {
    final audit = module.audit;
    final staleGrant = !status.accessible;
    final stale = status.snapshotStale == true || module.snapshotStale == true;
    final stage = module.visibleStage;
    final countPrefix = staleGrant || stale ? '上次回执（当前不可复核）· ' : '';
    final phase = staleGrant && stage != StorageMigrationStage.unchecked
        ? '当前无法复核（上次回执：' + _stageLabel(stage) + '）'
        : stale && stage != StorageMigrationStage.unchecked
            ? '快照已过期（上次回执：' + _stageLabel(stage) + '）'
            : _stageLabel(stage);

    final reason = <String>[
      if (module.lastErrorCode != null) module.lastErrorCode!,
      ...?audit?.failureReasons,
    ];
    return Card(
      key: ValueKey('storage-module-' + module.module),
      margin: const EdgeInsets.only(bottom: 8),
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(module.label + ' · ' + module.module,
                style: Theme.of(context).textTheme.titleSmall),
            _detail('阶段：' + phase,
                key: Key('module-stage-' + module.module)),
            _detail('旧侧权威回执：' + _authorityLabel(module.legacyAuthority) +
                ' · 文件侧：' + _authorityLabel(module.fileAuthority)),
            _detail(countPrefix + '来源：' + _count(audit?.sourceRecordCount) +
                ' · 可迁移：' + _count(audit?.eligibleCount) +
                ' · 已暂存：' + _count(audit?.stagedCount)),
            _detail('已核验：' + _count(audit?.verifiedCount) +
                ' · 已激活：' + _count(audit?.activatedCount) +
                ' · 跳过：' + _count(audit?.skippedCount)),
            _detail('冲突数：' + _count(audit?.conflictedCount) +
                ' · 墓碑：' + _count(audit?.tombstoneCount) +
                ' · 关系：' + _count(audit?.relationCount)),
            _detail('来源快照水位：' + (audit?.sourceWatermark ?? '尚未检测')),
            _detail('文件可打开：' + _flag(module.filesOpenable) +
                ' · 索引：' + _indexLabel(module.indexState)),
            for (final receipt in module.receipts.take(2))
              if (receipt.globalGeneration != null ||
                  receipt.orphanFileCount != null)
                _detail('记录 ' + receipt.nativeId +
                    ' · 全局版本：' + _count(receipt.globalGeneration) +
                    ' · 已归档 Epoch：' +
                        _count(receipt.archivedEpochCount) +
                    ' · 孤儿文件：' + _count(receipt.orphanFileCount)),
            _detail('G0–G5：' + MigrationGate.values.map((gate) =>
                gate.name.toUpperCase() + ' ' +
                    _gateLabel(module.evidenceFor(gate))).join(' / ')),
            if (reason.isNotEmpty)
              _detail('失败原因：' + reason.join('；')),
            for (final conflict in module.conflicts.take(3))
              _detail('冲突 ' + conflict.id + '：' + conflict.reason +
                  '；旧版本 ' + (conflict.legacyRevision ?? '未知') +
                  ' / 文件版本 ' + (conflict.fileRevision ?? '未知') +
                  '（均保留）'),
            if (module.conflicts.length > 3)
              _detail('其余冲突须经真实 Provider 按页查询'),
            if (module.recovery != null)
              _detail('最近可恢复阶段：' +
                  _stageLabel(module.recovery!.lastRecoverableStage)),
          ],
        ),
      ),
    );
  }

  String _actionLabel(StorageManagerAction value) => switch (value) {
    StorageManagerAction.chooseDirectory => '选择 / 重新授权目录',
    StorageManagerAction.migrationPreflight => '迁移预检',
    StorageManagerAction.inspectConflicts => '查看双侧冲突',
    StorageManagerAction.rebuildIndex => '重新索引',
    StorageManagerAction.restoreBackup => '恢复备份',
    StorageManagerAction.exportZip => '导出 ZIP',
    StorageManagerAction.rollback => '回退迁移',
  };

  Widget _actions(StorageStatus status) => Card(
    child: Column(
      children: [
        const ListTile(
          title: Text('操作尚未接线'),
          subtitle: Text('B1 只读预览。所有操作均被禁用；不触发 SAF 选择器、导出、删除或恢复。'),
        ),
        for (final action in StorageManagerAction.values)
          Builder(builder: (context) {
            final policy = StorageActionPolicy.forAction(action, status);
            return ListTile(
              key: ValueKey('storage-action-' + action.name),
              dense: true,
              title: Text(_actionLabel(action)),
              subtitle: Text(policy.explanation),
              trailing: OutlinedButton(
                onPressed: null,
                child: const Text('未接线'),
              ),
            );
          }),
      ],
    ),
  );

  @override
  Widget build(BuildContext context) {
    final status = _status;
    return Scaffold(
      appBar: AppBar(
        title: const Text('存储与迁移状态'),
        actions: [
          IconButton(
            tooltip: '刷新存储状态',
            onPressed: widget.reader == null || _loading ? null : _refresh,
            icon: const Icon(Icons.refresh_outlined),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 32),
        children: [
          const Text('只读状态中心：统计与权威必须由实际回执提供，'
              '暂存或核验不等于完成迁移。'),
          if (widget.reader == null) const Padding(
            padding: EdgeInsets.only(top: 10),
            child: Text('尚未接入真实状态接口；不会扫描 Documents 或展示模拟计数。',
                key: Key('storage-reader-unconnected')),
          ),
          if (_loading) const LinearProgressIndicator(),
          if (_failure != null) Text(
            _failure!,
            key: const Key('storage-read-failure'),
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
          if (status.hasPartialMigration) const Padding(
            padding: EdgeInsets.only(top: 8),
            child: Text('存在部分迁移/冲突/损坏或过期回执；保留旧库和用户文件，禁止自动覆盖。',
                key: Key('storage-partial-warning')),
          ),
          if (status.snapshotStale == true)
            const Text('当前快照已过期，所有数量仅供查看历史，不作为迁移完成依据。',
                key: Key('storage-snapshot-stale')),
          for (final reason in status.partialReasons.take(3))
            Text('未完成原因：' + reason),
          if (status.partialReasons.length > 3)
            Text('另有 ' + (status.partialReasons.length - 3).toString() +
                ' 项原因未展开'),
          _heading('工作区授权与容量'),
          _workspaceCard(status),
          _heading('模块迁移回执'),
          if (status.modules.isEmpty)
            const Card(child: ListTile(
              title: Text('尚无模块状态回执'),
              subtitle: Text('空列表不等于 0 个业务记录，也不代表迁移已完成。'),
            )),
          for (final module in status.modules) _moduleCard(status, module),
          _heading('备份与恢复'),
          Card(child: Padding(
            padding: const EdgeInsets.all(14),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                _detail('S03 备份状态：' + _backupLabel(status.backupState)),
                _detail('最近可恢复阶段：' +
                    (status.recovery == null ? '尚未检测' :
                    _stageLabel(status.recovery!.lastRecoverableStage))),
                if (status.recovery?.summary != null)
                  _detail('恢复预案：' + status.recovery!.summary!),
                if (status.recovery?.lastErrorCode != null)
                  _detail('恢复阻断：' + status.recovery!.lastErrorCode!),
                const Text('恢复前必须完成 ZIP 安全预检、双侧差异审阅和用户确认。'),
              ],
            ),
          )),
          if (widget.recoveryTarget != null &&
              widget.recoveryPort != null) ...[
            _heading('冲突、孤儿与历史保全'),
            Card(child: ListTile(
              key: const Key('open-storage-recovery'),
              title: const Text('查看实时冲突与历史候选'),
              subtitle: const Text('显式进入；仅可确认后另存副本，不覆盖旧数据'),
              trailing: const Icon(Icons.chevron_right),
              onTap: () => Navigator.of(context).push(
                MaterialPageRoute<void>(builder: (_) =>
                  StorageManagerRecoveryPage(
                    target: widget.recoveryTarget!,
                    port: widget.recoveryPort!,
                  )),
              ),
            )),
          ],
          _heading('受保护操作（B2 后接线）'),
          _actions(status),
        ],
      ),
    );
  }
}
