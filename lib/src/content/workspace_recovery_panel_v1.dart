import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'workspace_port_v1_client.dart';

/// Domain-owned screens pass their verified source target. No automatic SAF
/// scan at app startup, no deletion, no primary-store activation.
class WorkspaceRecoveryPanelV1 extends StatefulWidget {
  const WorkspaceRecoveryPanelV1({
    super.key,
    required this.target,
    this.client = const WorkspacePortClientV1(),
    this.verifyCurrentSource,
    this.repairSegment,
    this.repairParentSha256,
  });

  final WorkspaceTargetV1 target;
  final WorkspacePortClientV1 client;
  final Future<bool> Function(WorkspaceTargetV1)? verifyCurrentSource;
  final int? repairSegment;
  final String? repairParentSha256;

  @override
  State<WorkspaceRecoveryPanelV1> createState() => _RecoveryPanelState();
}

class _RecoveryPanelState extends State<WorkspaceRecoveryPanelV1> {
  Map<String, Object?>? report;
  String? error;
  bool busy = false;
  int offset = 0;

  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load({int start = 0}) async {
    setState(() { busy = true; error = null; });
    try {
      final next = await widget.client.inspectRecovery(
          widget.target, offset: start);
      if (!mounted) return;
      setState(() { report = next; offset = start; });
    } on PlatformException catch (e) {
      if (mounted) setState(() => error = e.code);
    } catch (_) {
      if (mounted) setState(() => error = 'RECOVERY_UNAVAILABLE');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<bool> confirm(String title, String details) async =>
      await showDialog<bool>(
        context: context,
        builder: (dialog) => AlertDialog(
          title: Text(title),
          content: Text(details),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dialog, false),
                child: const Text('取消')),
            FilledButton(onPressed: () => Navigator.pop(dialog, true),
                child: const Text('确认')),
          ],
        ),
      ) ?? false;

  Future<void> act(Future<Map<String, Object?>> Function() work) async {
    setState(() { busy = true; error = null; });
    try {
      final result = await work();
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(
          content: Text('操作回执：' + (result['state']?.toString() ?? '未知') +
              '；原文件仍保留'),
        ));
      }
    } on PlatformException catch (e) {
      if (mounted) setState(() => error = e.code);
    } catch (_) {
      if (mounted) setState(() => error = 'RECOVERY_ACTION_FAILED');
    } finally {
      if (mounted) {
        setState(() => busy = false);
        await load(start: offset);
      }
    }
  }

  Future<void> preserve(Map entry) async {
    final name = entry['name'];
    final hash = entry['observedSha256'];
    final segment = entry['segment'];
    if (name is! String || hash is! String || segment is! int) return;
    final yes = await confirm('保全孤儿文件',
        '创建逐字节核验的新副本，不删除原件、不覆盖主文件、'
        '不宣称冲突已解决。\n文件：' + name + '\nSHA-256：' + hash);
    if (!yes || !mounted) return;
    await act(() => widget.client.preserveCopy(widget.target,
      segment: segment, artifactName: name,
      expectedSha256: hash, confirmed: true));
  }

  Future<void> retry(Map entry) async {
    final check = widget.verifyCurrentSource;
    final name = entry['name'];
    final hash = entry['expectedSha256'];
    final segment = entry['segment'];
    if (check == null || name is! String || hash is! String ||
        segment is! int) return;
    if (!await check(widget.target)) {
      if (mounted) setState(() => error = 'SOURCE_CHANGED_OR_UNVERIFIED');
      return;
    }
    if (!mounted || !await confirm('重新核验候选暂存',
        '业务来源已重新校验。仅恢复暂存候选，不提交头指针、不替换用户文件。')) {
      return;
    }
    if (!mounted) return;
    await act(() => widget.client.retryOrphanStage(widget.target,
      segment: segment, artifactName: name,
      expectedSha256: hash, confirmed: true));
  }

  Future<void> repair() async {
    final index = widget.repairSegment;
    final hash = widget.repairParentSha256;
    if (index == null || hash == null ||
        !await confirm('修复中断的归档锚点',
          '仅当上一分段完整哈希符合时创建缺失锚点；'
          '不移动或删除历史版本。')) return;
    if (!mounted) return;
    await act(() => widget.client.repairArchiveAnchor(widget.target,
      segment: index, expectedParentSha256: hash, confirmed: true));
  }

  @override
  Widget build(BuildContext context) {
    final entries = (report?['entries'] as List?) ?? const [];
    final next = report?['nextOffset'];
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Text('文件冲突与孤儿候选（非破坏性）',
          style: TextStyle(fontWeight: FontWeight.w600)),
        Text('模块：' + widget.target.module + ' · ' +
            widget.target.logicalPath),
        const Text('旧数据库与原始用户文件均保留。这里不会切换文件权威。'),
        if (error != null) Text('失败：' + error!,
          style: TextStyle(color: Theme.of(context).colorScheme.error)),
        if (busy) const LinearProgressIndicator(),
        TextButton.icon(
          onPressed: busy ? null : () => load(),
          icon: const Icon(Icons.refresh),
          label: const Text('重新核对文件'),
        ),
        for (final item in entries)
          if (item is Map)
            Card(child: ListTile(
              title: Text(item['name']?.toString() ?? '无效候选'),
              subtitle: Text('分段：' + item['segment'].toString() +
                  ' · ' + item['state'].toString() +
                  '\nSHA-256：' + (item['observedSha256']?.toString() ?? '不可读取')),
              isThreeLine: true,
              trailing: Wrap(spacing: 4, children: [
                IconButton(
                  tooltip: '保全副本',
                  icon: const Icon(Icons.file_copy_outlined),
                  onPressed: busy || item['observedSha256'] == null ||
                      (item['allowedActions'] as List?)
                          ?.contains('preserve_copy') != true
                      ? null : () => preserve(item),
                ),
                if (widget.verifyCurrentSource != null &&
                    item['observedSha256'] != null &&
                    item['nameDigestMatchesBytes'] == true &&
                    (item['allowedActions'] as List?)
                        ?.contains('review_new_stage') == true)
                  IconButton(
                    tooltip: '来源重核后重新暂存',
                    icon: const Icon(Icons.restart_alt),
                    onPressed: busy ? null : () => retry(item),
                  ),
              ]),
            )),
        if (widget.repairSegment != null &&
            widget.repairParentSha256 != null)
          OutlinedButton(
            onPressed: busy ? null : repair,
            child: const Text('验证并修复归档锚点'),
          ),
        if (next is int)
          OutlinedButton(
            onPressed: busy ? null : () => load(start: next),
            child: const Text('下一页候选'),
          ),
      ],
    );
  }
}
