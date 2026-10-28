import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'storage_manager_recovery_port.dart';

/// Explicit second-level user navigation only, using S00 v1. No first-frame
/// SAF scan and no independent storage engine. All mutations need confirmation.
class StorageManagerRecoveryPage extends StatefulWidget {
  const StorageManagerRecoveryPage({
    super.key, required this.target, required this.port,
  });
  final StorageRecoveryTarget target;
  final StorageManagerRecoveryPort port;

  @override
  State<StorageManagerRecoveryPage> createState() =>
      _StorageManagerRecoveryPageState();
}

class _StorageManagerRecoveryPageState
    extends State<StorageManagerRecoveryPage> {
  StorageRecoveryOverview? _overview;
  List<StorageArchiveEpoch> _epochs = const [];
  String? _nextCursor, _error, _lastEffect;
  bool _busy = false;
  int _sequence = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _refresh();
    });
  }

  @override
  void didUpdateWidget(covariant StorageManagerRecoveryPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.target != oldWidget.target || widget.port != oldWidget.port) {
      ++_sequence;
      _busy = false;
      _overview = null;
      _epochs = const [];
      _nextCursor = null;
      _error = null;
      _lastEffect = null;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refresh();
      });
    }
  }

  @override
  void dispose() {
    ++_sequence;
    super.dispose();
  }

  String _failure(Object e) =>
      e is PlatformException ? e.code :
      e is FormatException ? e.message : 'S09_STATUS_UNAVAILABLE';

  void _discardOldState() {
    _overview = null;
    _epochs = const [];
    _nextCursor = null;
  }

  Future<void> _refresh() async {
    if (_busy) return;
    final request = ++_sequence;
    setState(() {
      _busy = true;
      _error = null;
      _discardOldState();
    });
    try {
      final value = await widget.port.inspect(widget.target);
      if (!mounted || request != _sequence) return;
      setState(() {
        _overview = value;
        _epochs = value.archive.items;
        _nextCursor = value.archive.nextCursor;
        _busy = false;
      });
    } catch (error) {
      if (!mounted || request != _sequence) return;
      setState(() {
        _error = _failure(error);
        _busy = false;
      });
    }
  }

  Future<void> _moreArchive() async {
    final overview = _overview;
    final next = _nextCursor;
    if (_busy || overview == null || next == null) return;
    final request = ++_sequence;
    setState(() => _busy = true);
    try {
      final more = await widget.port.inspectArchive(widget.target,
          cursor: next);
      if (!mounted || request != _sequence) return;
      if (more.snapshotDigest != overview.archive.snapshotDigest ||
          more.totalCommittedVersions !=
              overview.archive.totalCommittedVersions ||
          (more.items.isNotEmpty &&
              _epochs.isNotEmpty &&
              more.items.first.epoch <= _epochs.last.epoch)) {
        throw const FormatException('S09_ARCHIVE_PAGINATION_CHANGED');
      }
      setState(() {
        _epochs = List<StorageArchiveEpoch>.unmodifiable(
            [..._epochs, ...more.items]);
        _nextCursor = more.nextCursor;
        _busy = false;
      });
    } catch (error) {
      if (!mounted || request != _sequence) return;
      setState(() {
        _discardOldState(); // old candidates are no longer actionable
        _error = _failure(error);
        _busy = false;
      });
    }
  }

  Future<void> _confirmAndExecute({
    required String title,
    required String details,
    required Future<StorageRecoveryEffect> Function(
        StorageRecoveryOverview observed) execute,
  }) async {
    final observed = _overview;
    if (_busy || observed == null) return;
    final approved = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text(title),
        content: SingleChildScrollView(
          child: Text(details +
            '\n\n本次操作不会清除旧数据库、原始文件、版本历史或用户草稿。'
            '需要 S00 重新核对来源哈希和历史后才能执行；'
            '操作后仍不会启用文件主存储。'),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('确认执行')),
        ],
      ),
    );
    if (approved != true || !mounted ||
        _overview != observed || _busy) return;
    final request = ++_sequence;
    setState(() {
      _busy = true;
      _error = null;
      _lastEffect = null;
      _discardOldState(); // never reuse stale candidate after action
    });
    try {
      final effect = await execute(observed);
      if (!mounted || request != _sequence) return;
      setState(() {
        _lastEffect = effect.description;
        _busy = false;
      });
      await _refresh();
    } catch (error) {
      if (!mounted || request != _sequence) return;
      setState(() {
        _error = _failure(error);
        _busy = false;
      });
    }
  }

  Widget _section(String title) => Padding(
    padding: const EdgeInsets.fromLTRB(4, 14, 4, 7),
    child: Text(title, style: Theme.of(context).textTheme.titleMedium),
  );

  @override
  Widget build(BuildContext context) {
    final overview = _overview;
    return Scaffold(
      appBar: AppBar(
        title: const Text('冲突恢复与历史归档'),
        actions: [
          IconButton(
            tooltip: '重新核对存储',
            onPressed: _busy ? null : _refresh,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(12, 8, 12, 32),
        children: [
          const Text('S00 v1 · 仅提供不可变历史、孤儿证据保全、'
              '缺失文件新建与私有待处理提示清理。'
              '不会自动选定冲突版本、覆盖已有文件或激活文件权威。'),
          if (_busy) const LinearProgressIndicator(),
          if (_error != null)
            Text('读取或恢复未完成：' + _error!,
              key: const Key('recovery-error'),
              style: TextStyle(color: Theme.of(context).colorScheme.error)),
          if (_lastEffect != null)
            Text(_lastEffect!, key: const Key('recovery-effect')),
          if (overview == null) const ListTile(
            title: Text('无可验证的当前恢复清单'),
            subtitle: Text('权限失效、协议不兼容或数据损坏时禁止操作；旧数据仍保留。'),
          ),
          if (overview != null) ...[
            _section('当前来源与双侧状态'),
            ListTile(
              title: Text(widget.target.module + ' / ' +
                  widget.target.nativeId),
              subtitle: Text(
                '授权：' + overview.workspace.grant.name +
                ' · 阶段：' + overview.inspection.receipt.stage.name +
                '\n原来源修订：' +
                    (overview.inspection.receipt.sourceRevision ?? '未知') +
                '\n目标：' + widget.target.logicalPath +
                '\n文件 SHA：' +
                    (overview.inspection.stableObservedSha256 ?? '未读取') +
                '\nHead SHA：' +
                    (overview.inspection.receipt.headSha256 ?? '无') +
                '\n错误：' +
                    (overview.inspection.receipt.lastErrorCode ?? '无')),
            ),
            if (overview.inspection.canPreserveStable)
              OutlinedButton.icon(
                key: const Key('preserve-stable-conflict'),
                icon: const Icon(Icons.copy_outlined),
                label: const Text('保全外部修改版本'),
                onPressed: _busy ? null : () => _confirmAndExecute(
                  title: '保全外部编辑',
                  details: '来源：' + widget.target.logicalPath +
                      '\n实际 SHA-256：' +
                      overview.inspection.stableObservedSha256!,
                  execute: (observed) => widget.port.preserve(
                    widget.target, observed.inspection,
                    kind: 'stable',
                    expectedObservedSha256:
                        observed.inspection.stableObservedSha256,
                    userConfirmed: true,
                  ),
                ),
              ),
            _section('冲突和孤儿证据'),
            Text('异常候选共 ' +
                overview.inspection.candidateCount.toString() +
                ' 条；显示最多 32 条，未发现不能当作不存在。'),
            for (final candidate in overview.inspection.candidates)
              ListTile(
                key: ValueKey('candidate-' +
                    candidate.epoch.toString() + '-' + candidate.name),
                title: Text(candidate.name),
                subtitle: Text(
                  'epoch ' + candidate.epoch.toString() +
                  ' · ' + candidate.state +
                  '\n实际 SHA：' +
                      (candidate.observedSha256 ?? '不可验证') +
                  (candidate.errorCode == null ? '' :
                   '\n错误：' + candidate.errorCode!)),
                trailing: OutlinedButton(
                  onPressed: _busy || !candidate.canPreserve ? null :
                      () => _confirmAndExecute(
                    title: '保全孤儿或异常文件',
                    details: '文件：' + candidate.name +
                        '\nepoch：' + candidate.epoch.toString() +
                        '\n完整 SHA：' + candidate.observedSha256!,
                    execute: (observed) => widget.port.preserve(
                      widget.target, observed.inspection,
                      kind: 'entity_artifact', epoch: candidate.epoch,
                      sourceName: candidate.name,
                      expectedObservedSha256: candidate.observedSha256,
                      userConfirmed: true,
                    ),
                  ),
                  child: const Text('另存副本'),
                ),
              ),
            if (overview.inspection.truncated)
              const Text('预览已达到 32 条上限；其余异常需进一步人工排查，'
                  '不能自动忽略或清理。',
                  key: Key('recovery-preview-truncated')),
            _section('原位非破坏性历史归档'),
            Text('共 ' +
                overview.archive.totalCommittedVersions.toString() +
                ' 代，' + overview.archive.totalSegments.toString() +
                ' 个 epoch（每个最多 256 代；上限 512 个 epoch）。'),
            for (final item in _epochs)
              ListTile(
                key: ValueKey('epoch-' + item.epoch.toString()),
                title: Text('Epoch ' + item.epoch.toString() +
                    ' · ' + item.committedVersions.toString() + ' 代'),
                subtitle: Text(
                  (item.archived ? '原位封存，未删除' : '当前或待继续写入') +
                  '\nhead SHA：' + (item.headSha256 ?? '无') +
                  ' · 孤儿 ' + item.orphanFiles.toString() + ' 项'),
              ),
            if (_nextCursor != null)
              TextButton(
                onPressed: _busy ? null : _moreArchive,
                child: const Text('查看后续归档 Epoch'),
              ),
            if (overview.inspection.actions.contains('prepare_next_epoch') ||
                overview.inspection.archiveResumeHeadSha256 != null)
              OutlinedButton(
                key: const Key('prepare-next-epoch'),
                onPressed: _busy ? null : () => _confirmAndExecute(
                  title: '确认新建历史归档锚点',
                  details: '只追加下一个 epoch 锚点，原来的 256 代标记'
                      '与字节全部原位保留。',
                  execute: (observed) => widget.port.prepareNextEpoch(
                    widget.target, observed.inspection,
                    userConfirmed: true,
                  ),
                ),
                child: const Text('准备下一归档 Epoch'),
              ),
            if (overview.inspection.actions.contains('restore_missing_stable'))
              OutlinedButton(
                key: const Key('restore-missing-stable'),
                onPressed: _busy ? null : () => _confirmAndExecute(
                  title: '新建缺失的稳定文件',
                  details: '仅在确实不存在同名目标、历史 head 和 stage '
                      '完全核验后新建；已存在或部分创建的文件必须拒绝覆盖。',
                  execute: (observed) => widget.port.restoreMissingStable(
                    widget.target, observed.inspection,
                    userConfirmed: true,
                  ),
                ),
                child: const Text('恢复缺失文件（不覆盖）'),
              ),
            _section('待处理恢复提示'),
            for (final pending in overview.inspection.pendingProofs)
              ListTile(
                key: ValueKey('pending-' + pending.kind),
                title: Text(pending.kind),
                subtitle: Text('校验 SHA：' +
                    (pending.pendingSha256 ?? '不可验证') +
                    '。清除提示不代表孤儿文件已删除或冲突已解决。'),
                trailing: OutlinedButton(
                  onPressed: _busy || !pending.canDismiss ? null :
                      () => _confirmAndExecute(
                    title: '只清除旧私有待处理提示',
                    details: '提示：' + pending.kind +
                        '\n精确校验：' + pending.pendingSha256! +
                        '\n不会删除任何用户文件。',
                    execute: (observed) => widget.port.dismissPending(
                      widget.target, observed.inspection, pending,
                      userConfirmed: true,
                    ),
                  ),
                  child: const Text('清除提示'),
                ),
              ),
          ],
        ],
      ),
    );
  }
}
