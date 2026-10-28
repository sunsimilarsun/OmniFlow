import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'storage_manager_models.dart';
import 'storage_manager_recovery_port.dart';

/// Explicit, bounded secondary route. Never initialized on Router/Home first
/// frame. All filesystem actions still flow through S00's existing SAF port.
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

class _StorageManagerRecoveryPageState extends State<StorageManagerRecoveryPage> {
  StorageRecoveryOverview? _overview;
  List<StorageOrphanCandidate> _orphans = const [];
  List<StorageHistoryVersion> _history = const [];
  int? _nextOrphans, _nextHistory;
  int _generation = 0;
  bool _busy = false;
  String? _error, _preserved;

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
      ++_generation;
      _busy = false;
      _error = null;
      _preserved = null;
      _overview = null;
      _orphans = const [];
      _history = const [];
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refresh();
      });
    }
  }

  @override
  void dispose() {
    ++_generation;
    super.dispose();
  }

  String _errorCode(Object exception) {
    if (exception is PlatformException) return exception.code;
    if (exception is FormatException) {
      return exception.message;
    }
    return 'RECOVERY_STATUS_UNAVAILABLE';
  }

  Future<void> _refresh() async {
    if (_busy) return;
    final request = ++_generation;
    setState(() {
      _busy = true;
      _error = null;
      // Old values are not silently kept as current while the grant is read.
      _overview = null;
      _orphans = const [];
      _history = const [];
      _nextOrphans = null;
      _nextHistory = null;
    });
    try {
      final value = await widget.port.inspect(widget.target);
      if (!mounted || request != _generation) return;
      setState(() {
        _overview = value;
        _orphans = value.orphans.items;
        _history = value.history.items;
        _nextOrphans = value.orphans.nextOffset;
        _nextHistory = value.history.nextGeneration;
        _busy = false;
      });
    } catch (error) {
      if (!mounted || request != _generation) return;
      setState(() {
        _error = _errorCode(error);
        _busy = false;
      });
    }
  }

  Future<void> _moreOrphans() async {
    final old = _overview;
    final offset = _nextOrphans;
    if (_busy || old == null || offset == null) return;
    final request = ++_generation;
    setState(() => _busy = true);
    try {
      final page = await widget.port.inspectOrphans(widget.target,
        offset: offset, expectedInventoryId: old.orphans.inventoryId);
      if (!mounted || request != _generation) return;
      if (page.inventoryId != old.orphans.inventoryId ||
          page.headSha256 != old.orphans.headSha256) {
        throw const FormatException('S09_RECOVERY_INVENTORY_CHANGED');
      }
      setState(() {
        _orphans = List.unmodifiable([..._orphans, ...page.items]);
        _nextOrphans = page.nextOffset;
        _busy = false;
      });
    } catch (error) {
      if (!mounted || request != _generation) return;
      setState(() {
        _error = _errorCode(error);
        _overview = null; // Prevent action on stale inventory.
        _busy = false;
      });
    }
  }

  Future<void> _moreHistory() async {
    final old = _overview;
    final next = _nextHistory;
    if (_busy || old == null || next == null) return;
    final request = ++_generation;
    setState(() => _busy = true);
    try {
      final page = await widget.port.inspectHistory(widget.target,
        afterGeneration: next,
        expectedHeadSha256: old.history.headSha256);
      if (!mounted || request != _generation) return;
      if (page.headSha256 != old.history.headSha256) {
        throw const FormatException('S09_ARCHIVE_CHANGED');
      }
      setState(() {
        _history = List.unmodifiable([..._history, ...page.items]);
        _nextHistory = page.nextGeneration;
        _busy = false;
      });
    } catch (error) {
      if (!mounted || request != _generation) return;
      setState(() {
        _error = _errorCode(error);
        _overview = null;
        _busy = false;
      });
    }
  }

  Future<void> _preserve(String kind, String expectedSha256, {
    int? segment, String? filename, String? inventoryId,
  }) async {
    final snapshot = _overview;
    if (_busy || snapshot == null) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('确认保全独立副本'),
        content: SingleChildScrollView(child: Text(
          '记录：' + widget.target.module + ' / ' + widget.target.nativeId +
          '\n来源：' + kind +
          '\n文件：' + (filename ?? widget.target.logicalPath) +
          '\n观察 SHA-256：' + expectedSha256 +
          '\n操作仅新建可核验副本，保留原文件、冲突双方、旧数据库和全部历史。'
          '不会完成业务恢复，也不会启用文件权威。',
        )),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(context).pop(false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(context).pop(true),
            child: const Text('确认另存副本'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted || _overview != snapshot) return;
    final request = ++_generation;
    setState(() {
      _busy = true;
      _error = null;
      _overview = null; // Stale candidates are no longer actionable.
      _orphans = const [];
      _history = const [];
      _nextOrphans = null;
      _nextHistory = null;
    });
    try {
      final result = await widget.port.preserve(widget.target,
        kind: kind, expectedSha256: expectedSha256,
        expectedHeadSha256: snapshot.orphans.headSha256,
        expectedInventoryId: inventoryId,
        userConfirmed: true, segment: segment, filename: filename);
      if (!mounted || request != _generation) return;
      setState(() {
        _preserved = result.path;
        _busy = false;
      });
      await _refresh();
    } catch (error) {
      if (!mounted || request != _generation) return;
      setState(() {
        _error = _errorCode(error);
        _busy = false;
      });
    }
  }

  bool get _canPreserveStable {
    final r = _overview?.receipt;
    return r?.stage == StorageMigrationStage.conflict &&
        r?.observedFileHash != null &&
        const {
          'STABLE_CHANGED_CONFLICT', 'UNTRACKED_STABLE_FILE',
          'STABLE_CHANGED_DURING_READ', 'STABLE_CHANGED_DURING_COMMIT'
        }.contains(r?.lastErrorCode);
  }

  Widget _section(String label) => Padding(
    padding: const EdgeInsets.fromLTRB(4, 16, 4, 8),
    child: Text(label, style: Theme.of(context).textTheme.titleMedium),
  );

  @override
  Widget build(BuildContext context) {
    final current = _overview;
    return Scaffold(
      appBar: AppBar(
        title: const Text('冲突恢复与历史保全'),
        actions: [
          IconButton(
            tooltip: '重新核对存储',
            onPressed: _busy ? null : _refresh,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(12),
        children: [
          const Text('只允许确认后另存独立副本。旧库、原文件、历史提交及外部编辑不会被删除或覆盖；'
              '保全副本不是迁移完成或文件权威切换。'),
          if (_busy) const LinearProgressIndicator(),
          if (_error != null)
            Text('读取或保全失败：' + _error!,
                key: const Key('recovery-error'),
                style: TextStyle(color: Theme.of(context).colorScheme.error)),
          if (_preserved != null)
            Text('已核验保全副本：' + _preserved! +
                '。仍需由业务模块人工选择导入，未切换权威。',
                key: const Key('recovery-copy-confirmed')),
          if (current == null)
            const ListTile(
              title: Text('无可用的实时恢复清单'),
              subtitle: Text('未连接、权限失效或协议不兼容时禁止恢复操作。'),
            ),
          if (current != null) ...[
            _section('工作区与冲突'),
            ListTile(
              title: Text(widget.target.module + ' / ' +
                  widget.target.nativeId),
              subtitle: Text(
                '授权：' + current.workspace.grant.name +
                ' · 观测阶段：' + current.receipt.stage.name +
                '\n旧来源版本：' + (current.receipt.sourceRevision ?? '未知') +
                '\n目标文件：' + widget.target.logicalPath +
                '\n当前观测 SHA：' +
                    (current.receipt.observedFileHash ?? '尚未检测') +
                '\nHead SHA：' +
                    (current.receipt.headSha256 ?? '尚未建立') +
                '\n错误：' + (current.receipt.lastErrorCode ?? '无')),
            ),
            if (_canPreserveStable)
              OutlinedButton.icon(
                key: const Key('preserve-stable-conflict'),
                onPressed: _busy ? null : () => _preserve(
                  'stable_conflict', current.receipt.observedFileHash!),
                icon: const Icon(Icons.copy_outlined),
                label: const Text('保全外部修改文件'),
              ),
            _section('孤儿文件'),
            Text('已清点 ' + current.orphans.total.toString() +
                ' 项；仅当候选字节哈希匹配时允许另存'),
            for (final item in _orphans)
              ListTile(
                key: ValueKey('orphan-' + item.segment.toString() + '-' +
                    item.filename),
                title: Text(item.filename),
                subtitle: Text('归档段：' + item.segment.toString() +
                    ' · ' + item.state +
                    '\n文件 SHA：' + (item.observedSha256 ?? '无法读取')),
                trailing: OutlinedButton(
                  onPressed: _busy || !item.canPreserveCopy ||
                      item.observedSha256 == null ? null : () => _preserve(
                    'orphan_stage', item.observedSha256!,
                    segment: item.segment, filename: item.filename,
                    inventoryId: current.orphans.inventoryId),
                  child: const Text('保全副本'),
                ),
              ),
            if (_nextOrphans != null)
              TextButton(
                onPressed: _busy ? null : _moreOrphans,
                child: const Text('继续清点孤儿文件'),
              ),
            _section('非破坏性历史归档'),
            Text('保留 ' + current.history.total.toString() +
                ' 代；每段最多 256 代，所有父提交哈希必须连续'),
            for (final version in _history)
              ListTile(
                key: ValueKey('history-' + version.generation.toString()),
                title: Text('版本 ' + version.generation.toString() +
                    ' · 段 ' + version.segment.toString()),
                subtitle: Text('来源修订：' + version.sourceRevision.toString() +
                    '\nSHA：' + version.contentSha256),
                trailing: OutlinedButton(
                  onPressed: _busy ? null : () => _preserve(
                    'committed_history', version.contentSha256,
                    segment: version.segment, filename: version.stageName),
                  child: const Text('保全此版本'),
                ),
              ),
            if (_nextHistory != null)
              TextButton(
                onPressed: _busy ? null : _moreHistory,
                child: const Text('加载更多历史版本'),
              ),
          ],
        ],
      ),
    );
  }
}
