import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 's00_workspace_port_client.dart';

/// Opt-in shared S00 recovery actions. S09/B10 decide where to mount it.
/// It performs no SAF scan until the user explicitly opens this widget.
class S00RecoveryActionsPanel extends StatefulWidget {
  const S00RecoveryActionsPanel({
    super.key,
    required this.target,
    this.client = const S00WorkspacePortClient(),
    this.verifyCurrentDomainSource,
  });

  final S00WorkspaceTarget target;
  final S00WorkspacePortClient client;
  /// Required before operations which may re-create a stable file or publish
  /// an archive epoch; never infer source freshness from a filename or mtime.
  final Future<bool> Function(S00WorkspaceTarget)? verifyCurrentDomainSource;

  @override
  State<S00RecoveryActionsPanel> createState() => _S00RecoveryActionsState();
}

class _S00RecoveryActionsState extends State<S00RecoveryActionsPanel> {
  Map<String, Object?>? _snapshot;
  String? _error;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    if (mounted) setState(() { _busy = true; _error = null; });
    try {
      final next = await widget.client.inspectRecovery(widget.target);
      if (!mounted) return;
      setState(() => _snapshot = next);
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = e.code);
    } catch (_) {
      if (mounted) setState(() => _error = 'RECOVERY_INSPECTION_FAILED');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<bool> _confirm(String title, String details) async =>
      await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: Text(title),
          content: Text(details),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('确认'),
            ),
          ],
        ),
      ) ?? false;

  Future<bool> _recheckSource() async {
    final check = widget.verifyCurrentDomainSource;
    if (check == null) return false;
    try { return await check(widget.target); }
    catch (_) { return false; }
  }

  Future<void> _run(Future<Map<String, Object?>> Function() action) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      final response = await action();
      if (!mounted) return;
      final state = response['state']?.toString() ?? 'unknown';
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('文件回执：' + state +
            '。旧业务数据和原始文件仍然保留。')),
      );
    } on PlatformException catch (e) {
      if (mounted) setState(() => _error = e.code);
    } catch (_) {
      if (mounted) setState(() => _error = 'RECOVERY_ACTION_FAILED');
    } finally {
      if (mounted) {
        setState(() => _busy = false);
        await _load();
      }
    }
  }

  Future<void> _preserve(Map raw) async {
    final epoch = raw['epoch'];
    final name = raw['name'];
    final hash = raw['observedSha256'];
    if (epoch is! int || name is! String || hash is! String ||
        hash.length != 64 || raw['preservationAllowed'] != true) {
      return;
    }
    if (!await _confirm('保全原始证据',
        '文件：' + name + '\n实际 SHA-256：' + hash +
        '\n创建回读核验的独立副本，不删除、覆盖、自动采用或解决冲突。')) {
      return;
    }
    if (!mounted) return;
    await _run(() => widget.client.preserveEvidence(widget.target,
      kind: 'entity_artifact', epoch: epoch,
      sourceName: name, expectedObservedSha256: hash,
      confirmed: true));
  }

  Future<void> _preserveStable() async {
    final hash = _snapshot?['stableObservedSha256'];
    if (hash is! String || hash.length != 64) return;
    if (!await _confirm('保全外部编辑的稳定文件',
        '实际 SHA-256：' + hash +
        '\n只另存当前字节，不更改原文件或任何旧数据库。')) {
      return;
    }
    if (!mounted) return;
    await _run(() => widget.client.preserveEvidence(widget.target,
      kind: 'stable', expectedObservedSha256: hash, confirmed: true));
  }

  Future<void> _restoreStable() async {
    final hash = _snapshot?['headSha256'];
    if (hash is! String || hash.length != 64 ||
        !await _recheckSource()) {
      if (mounted) setState(() => _error = 'SOURCE_NOT_VERIFIED');
      return;
    }
    if (!mounted || !await _confirm('重建缺失的稳定文件',
        '用户可能已移动或删除该文件。仅当目标名称不存在且完整'
        '提交链与来源哈希均吻合时，才创建一个新文件。'
        '\n不会覆盖任何已有文件，也不激活文件主存储。')) return;
    if (!mounted) return;
    await _run(() => widget.client.restoreStable(widget.target,
      expectedHeadSha256: hash, confirmed: true));
  }

  Future<void> _prepareEpoch() async {
    final hash = _snapshot?['archiveResumeExpectedHeadSha256'] ??
        _snapshot?['headSha256'];
    if (hash is! String || hash.length != 64 ||
        !await _recheckSource()) {
      if (mounted) setState(() => _error = 'SOURCE_NOT_VERIFIED');
      return;
    }
    if (!mounted || !await _confirm('创建下一历史版本分段',
        '上一分段及其完整提交哈希必须被核实。旧的 256 个'
        '版本仍留在原目录，不压缩、转移或删除。'
        '\n此操作也不会更换业务权威。')) return;
    if (!mounted) return;
    await _run(() => widget.client.prepareNextEpoch(widget.target,
      expectedHeadSha256: hash, confirmed: true));
  }

  Future<void> _dismissPending(Map raw) async {
    final kind = raw['kind'];
    final sha = raw['pendingSha256'];
    if (kind is! String || sha is! String || sha.length != 64 ||
        raw['canDismissWithoutFileChanges'] != true ||
        !const ['stage', 'evidence'].contains(kind)) return;
    if (!await _confirm('仅放弃失效的本机待办提示',
        '移除与 SHA-256 匹配的本机暂存/保全提示；'
        '所有 SAF 用户文件、原件及孤儿候选均保留。'
        '\n此操作不会消除文件冲突。')) return;
    if (!mounted) return;
    await _run(() => widget.client.dismissPending(widget.target,
      kind: kind, expectedPendingSha256: sha, confirmed: true));
  }

  @override
  Widget build(BuildContext context) {
    final entries = (_snapshot?['candidates'] as List?) ?? const [];
    final hints = (_snapshot?['pendingProofs'] as List?) ?? const [];
    final acts = (_snapshot?['actions'] as List?) ?? const [];
    return SingleChildScrollView(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('S00 实际文件恢复 · ' + widget.target.logicalPath,
              style: Theme.of(context).textTheme.titleMedium),
          const Text('所有动作均需人工确认。此处只管理候选与证据，'
              '不会删除旧库、自动覆盖稳定文件或切换文件权威。'),
          if (_busy) const LinearProgressIndicator(),
          if (_error != null)
            Text('操作未完成：' + _error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error)),
          TextButton.icon(
            onPressed: _busy ? null : _load,
            icon: const Icon(Icons.refresh),
            label: const Text('重新读取 SAF 状态'),
          ),
          if (_snapshot != null) Text(
            '状态：' + (_snapshot!['state']?.toString() ?? 'unknown') +
            '；待确认候选：' +
            (_snapshot!['candidateCount']?.toString() ?? '未知') +
            (_snapshot!['truncated'] == true ? '（仅显示前 32 项）' : ''),
          ),
          for (final entry in entries)
            if (entry is Map)
              Card(child: ListTile(
                title: Text(entry['name']?.toString() ?? '未知文件'),
                subtitle: Text(
                  '分段：' + (entry['epoch']?.toString() ?? '?') +
                  ' · ' + (entry['state']?.toString() ?? 'unreadable') +
                  '\n已观察 SHA-256：' +
                  (entry['observedSha256']?.toString() ?? '无法读取'),
                ),
                isThreeLine: true,
                trailing: IconButton(
                  tooltip: '创建保全证据副本',
                  icon: const Icon(Icons.file_copy_outlined),
                  onPressed: _busy || entry['preservationAllowed'] != true
                      ? null : () => _preserve(entry),
                ),
              )),
          if (acts.contains('preserve_evidence') &&
              _snapshot?['stableObservedSha256'] is String)
            OutlinedButton(
              onPressed: _busy ? null : _preserveStable,
              child: const Text('保全现有稳定文件的证据副本'),
            ),
          if (acts.contains('restore_missing_stable'))
            OutlinedButton(
              onPressed: _busy || widget.verifyCurrentDomainSource == null
                  ? null : _restoreStable,
              child: const Text('校验来源后重建缺失的稳定文件'),
            ),
          if (acts.contains('prepare_next_epoch'))
            OutlinedButton(
              onPressed: _busy || widget.verifyCurrentDomainSource == null
                  ? null : _prepareEpoch,
              child: const Text('校验来源后追加下一历史分段'),
            ),
          for (final raw in hints)
            if (raw is Map && raw['canDismissWithoutFileChanges'] == true)
              OutlinedButton(
                onPressed: _busy ? null : () => _dismissPending(raw),
                child: Text('仅清除已核对的本机提示：' +
                  (raw['kind']?.toString() ?? '未知')),
              ),
        ],
      ),
    );
  }
}
