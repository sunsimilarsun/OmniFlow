import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'workspace_recovery_client.dart';

/// Advanced S00 maintenance UI, reached only via explicit user navigation.
class WorkspaceRecoveryPage extends StatefulWidget {
  const WorkspaceRecoveryPage({
    super.key, this.recovery = const WorkspaceRecoveryClient(),
  });

  final WorkspaceRecoveryClient recovery;
  @override
  State<WorkspaceRecoveryPage> createState() => _WorkspaceRecoveryPageState();
}

class _WorkspaceRecoveryPageState extends State<WorkspaceRecoveryPage> {
  final _module = TextEditingController(text: 'b05');
  final _id = TextEditingController();
  final _path = TextEditingController();
  final _revision = TextEditingController();
  final _hash = TextEditingController();
  final _format = TextEditingController(text: 'note.v2');
  Map<String, Object?>? _report;
  WorkspaceRecoveryTarget? _target;
  List<Map<String, Object?>> _epochs = [];
  String? _cursor;
  String? _error;
  String? _archiveError;
  bool _busy = false;

  @override
  void dispose() {
    for (final f in [_module, _id, _path, _revision, _hash, _format]) {
      f.dispose();
    }
    super.dispose();
  }

  static List<Map<String, Object?>> _rows(Object? value) {
    if (value is! List) return const [];
    return value.whereType<Map>().map((e) =>
        Map<String, Object?>.from(e)).toList(growable: false);
  }

  WorkspaceRecoveryTarget _readTarget() {
    final number = int.tryParse(_revision.text.trim());
    if (number == null) throw const FormatException('请输入真实来源修订号');
    final target = WorkspaceRecoveryTarget(
      module: _module.text.trim(), nativeId: _id.text,
      logicalPath: _path.text, sourceRevision: number,
      sourceHash: _hash.text.trim(), formatVersion: _format.text.trim(),
    );
    target.arguments;
    return target;
  }

  String _describe(Object e) {
    if (e is FormatException) return e.message;
    if (e is PlatformException) {
      return switch (e.code) {
        'PERMISSION_REVOKED' => '用户目录授权失效；原件未删除。',
        'READ_ONLY' => '文件提供器是只读的。',
        'STABLE_EXISTS_NO_OVERWRITE' => '目标文件存在，拒绝覆盖原件。',
        'ARCHIVE_REQUIRED' => '已达本段256代，需显式创建下一历史段。',
        'ARCHIVE_GAP_OR_FORK' || 'HEAD_CHAIN_CONFLICT' ||
        'ARCHIVE_ANCHOR_CONFLICT' => '历史链分叉或损坏，不能自动选择版本。',
        'EVIDENCE_CHANGED' => '候选字节已变化，必须重新观察完整哈希。',
        'PENDING_CHANGED' => '待恢复意图内容已变化，未作清理。',
        _ => '操作未完成（' + e.code + '），未改变旧业务权威。',
      };
    }
    return '恢复操作失败，原始文件保留：' + e.toString();
  }

  Future<void> _inspect() async {
    if (_busy) return;
    setState(() {
      _busy = true; _error = null; _archiveError = null; _target = null;
      _report = null; _epochs = []; _cursor = null;
    });
    try {
      final t = _readTarget();
      final info = await widget.recovery.inspect(t);
      Map<String, Object?>? page;
      String? archiveFailure;
      try {
        page = await widget.recovery.archive(t);
      } catch (e) {
        // A damaged archive must never hide a valid raw-byte recovery
        // inspection. Show the archive error independently.
        archiveFailure = _describe(e);
      }
      if (!mounted) return;
      setState(() {
        _target = t; _report = info;
        _epochs = _rows(page?['items']);
        _cursor = page?['nextCursor'] as String?;
        _archiveError = archiveFailure;
      });
    } catch (e) {
      if (mounted) setState(() => _error = _describe(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _nextPage() async {
    final t = _target, cursor = _cursor;
    if (_busy || t == null || cursor == null) return;
    setState(() => _busy = true);
    try {
      final page = await widget.recovery.archive(t, cursor: cursor);
      if (!mounted) return;
      setState(() {
        _epochs.addAll(_rows(page['items']));
        _cursor = page['nextCursor'] as String?;
      });
    } catch (e) {
      if (mounted) setState(() => _error = _describe(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _run(
    String title, String description,
    Future<Map<String, Object?>> Function(WorkspaceRecoveryTarget) task,
  ) async {
    final t = _target;
    if (_busy || t == null) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text(title),
        content: Text(description +
            '\n\n确认后仅追加/核验文件或撤回本地提示。'
            '不覆盖原件、不自动采用冲突版本、不切换文件权威。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('确认执行')),
        ],
      ),
    ) == true;
    if (!ok || !mounted) return;
    setState(() { _busy = true; _error = null; });
    try {
      final receipt = await task(t);
      final fresh = await widget.recovery.inspect(t);
      if (!mounted) return;
      setState(() => _report = {
        ...fresh, 'lastOperation': receipt['state'],
      });
    } catch (e) {
      if (mounted) setState(() => _error = _describe(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final report = _report;
    final actions = (report?['actions'] as List?)
        ?.whereType<String>().toSet() ?? const <String>{};
    final head = report?['headSha256'] as String?;
    final resumeHead = report?['archiveResumeExpectedHeadSha256'] as String?;
    final candidates = _rows(report?['candidates']);
    final pending = _rows(report?['pendingProofs']);
    return Scaffold(
      appBar: AppBar(title: const Text('S00 文件冲突恢复')),
      body: SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text('高级维护：输入须来自业务模块的真实身份/版本/哈希。'
              '原 Room、用户稳定文件及孤儿文件均不自动清理。'),
          Column(
            children: [
              for (final pair in <(TextEditingController, String)>[
                (_module, '模块 ID'),
                (_id, '原业务稳定 ID'),
                (_path, '开放文件相对路径'),
                (_revision, '来源版本'),
                (_hash, '源 SHA-256，64位小写'),
                (_format, '格式版本'),
              ]) Padding(
                padding: const EdgeInsets.only(top: 8),
                child: TextField(
                  controller: pair.$1, enabled: !_busy,
                  onChanged: (_) {
                    if (_target != null || _report != null) {
                      setState(() {
                        _target = null;
                        _report = null;
                        _epochs = [];
                        _cursor = null;
                        _archiveError = null;
                        _error = '已修改业务身份或来源版本，请重新核对文件。';
                      });
                    }
                  },
                  decoration: InputDecoration(labelText: pair.$2,
                      border: const OutlineInputBorder()),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          FilledButton.icon(
            onPressed: _busy ? null : _inspect,
            icon: const Icon(Icons.fact_check_outlined),
            label: const Text('检查历史、孤儿、待恢复意图'),
          ),
          if (_busy) const Center(child: CircularProgressIndicator()),
          if (_error != null) Text(_error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error)),
          if (report != null) ...[
            const Divider(height: 24),
            Text('业务权威：' + (report['authorityState'] ?? 'unknown').toString()),
            Text('异常：' + (report['lastErrorCode'] ?? '无').toString()),
            Text('候选/孤儿/损坏：' +
                (report['candidateCount'] ?? 0).toString() + ' / ' +
                (report['orphanPreviewCount'] ?? 0).toString() + ' / ' +
                (report['malformedPreviewCount'] ?? 0).toString()),
            if (report['truncated'] == true)
              const Text('异常候选超过32项，此处为限量预览。'),
            if (report['lastOperation'] != null)
              Text('操作收据：' + report['lastOperation'].toString()),
            if (actions.contains('preserve_evidence') &&
                report['stableObservedSha256'] is String &&
                report['stableFilePresent'] == true)
              OutlinedButton(
                onPressed: _busy ? null : () {
                  final digest = report['stableObservedSha256'] as String;
                  _run('保全稳定文件', '完整SHA：' + digest,
                      (t) => widget.recovery.preserveEvidence(t,
                          kind: 'stable',
                          expectedObservedSha256: digest, confirmed: true));
                },
                child: const Text('完整字节保全稳定文件'),
              ),
            if (actions.contains('restore_missing_stable') && head != null)
              OutlinedButton(
                onPressed: _busy ? null : () => _run(
                  '恢复真正缺失的稳定文件', '历史 head SHA：' + head,
                  (t) => widget.recovery.restoreStable(t,
                      expectedHeadSha256: head, confirmed: true)),
                child: const Text('仅缺失时重建文件（不覆盖）'),
              ),
            if ((actions.contains('prepare_next_epoch') || resumeHead != null) &&
                (resumeHead ?? head) != null)
              OutlinedButton(
                onPressed: _busy ? null : () {
                  final expected = resumeHead ?? head!;
                  _run('准备第257代及后续历史', '上一段 head：' + expected,
                      (t) => widget.recovery.prepareNextEpoch(t,
                          expectedHeadSha256: expected, confirmed: true));
                },
                child: const Text('保留前256代并创建下一历史段'),
              ),
            for (final item in candidates)
              if (item['preservationAllowed'] == true &&
                  item['epoch'] is num && item['name'] is String &&
                  item['observedSha256'] is String)
                ListTile(
                  title: Text(item['name'] as String,
                      maxLines: 2, overflow: TextOverflow.ellipsis),
                  subtitle: Text('Epoch ' + item['epoch'].toString() +
                      ' · ' + (item['state'] ?? '').toString()),
                  trailing: TextButton(
                    onPressed: _busy ? null : () {
                      final digest = item['observedSha256'] as String;
                      final name = item['name'] as String;
                      final epoch = (item['epoch'] as num).toInt();
                      _run('保全孤儿/损坏文件',
                        '文件：' + name + '\n完整SHA：' + digest,
                        (t) => widget.recovery.preserveEvidence(t,
                          kind: 'entity_artifact', epoch: epoch,
                          sourceName: name,
                          expectedObservedSha256: digest, confirmed: true));
                    },
                    child: const Text('保全'),
                  ),
                ),
            for (final hint in pending)
              if (hint['canDismissWithoutFileChanges'] == true &&
                  hint['pendingSha256'] is String && hint['kind'] is String)
                ListTile(
                  title: Text('未完成提示：' + (hint['kind'] as String)),
                  subtitle: const Text('仅清理本地提示，不删除任何原始文件'),
                  trailing: TextButton(
                    onPressed: _busy ? null : () {
                      final digest = hint['pendingSha256'] as String;
                      final kind = hint['kind'] as String;
                      _run('撤回精确匹配的旧提示', '提示 SHA：' + digest,
                        (t) => widget.recovery.dismissPending(t,
                          kind: kind, expectedPendingSha256: digest,
                          confirmed: true));
                    },
                    child: const Text('撤回提示'),
                  ),
                ),
            const Divider(height: 24),
            const Text('历史归档段（每页10项）'),
            if (_archiveError != null)
              Text('归档枚举失败，但原始冲突候选仍可保全：' + _archiveError!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error)),
            for (final item in _epochs)
              ListTile(
                title: Text('Epoch ' + (item['epoch'] ?? '?').toString()),
                subtitle: Text('版本：' +
                    (item['committedVersions'] ?? 0).toString() +
                    '，孤儿：' + (item['orphanFiles'] ?? 0).toString() +
                    '，封存：' + (item['archived'] == true ? '是' : '否')),
              ),
            if (_cursor != null)
              TextButton(onPressed: _busy ? null : _nextPage,
                  child: const Text('加载下一页')),
            const Text('本工具仅证明文件观察结果；G3 文件主存储切换、'
                '跨进程 CAS 和真实 SAF 提供器验收仍未通过。'),
          ],
        ],
      )),
    );
  }
}
