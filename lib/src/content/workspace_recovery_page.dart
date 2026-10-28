import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'documents_workspace_client.dart';

/// Explicit, advanced S00 repair console. Never invoked during Router/Home
/// startup. Target identities must come from the owning module's source record.
class WorkspaceRecoveryPage extends StatefulWidget {
  const WorkspaceRecoveryPage({
    super.key,
    this.documents = const DocumentsWorkspaceClient(),
  });

  final DocumentsWorkspaceClient documents;

  @override
  State<WorkspaceRecoveryPage> createState() => _WorkspaceRecoveryPageState();
}

class _WorkspaceRecoveryPageState extends State<WorkspaceRecoveryPage> {
  final _module = TextEditingController(text: 'b05');
  final _id = TextEditingController();
  final _path = TextEditingController();
  final _revision = TextEditingController(text: '1');
  final _sourceHash = TextEditingController();
  final _format = TextEditingController(text: 'note.v2');
  Map<String, Object?>? _report;
  String? _error;
  bool _busy = false;

  @override
  void dispose() {
    for (final controller in [
      _module, _id, _path, _revision, _sourceHash, _format,
    ]) {
      controller.dispose();
    }
    super.dispose();
  }

  WorkspaceFileTarget _target() {
    final revision = int.tryParse(_revision.text.trim());
    if (revision == null || revision < 1 ||
        !RegExp(r'^[0-9a-f]{64}$').hasMatch(_sourceHash.text.trim()) ||
        _module.text.isEmpty || _id.text.isEmpty ||
        _path.text.isEmpty || _format.text.isEmpty) {
      throw const FormatException('请填写真实模块身份、文件路径、修订和64位小写来源 SHA-256');
    }
    return WorkspaceFileTarget(
      module: _module.text.trim(), nativeId: _id.text,
      logicalPath: _path.text, sourceRevision: revision,
      sourceHash: _sourceHash.text.trim(),
      formatVersion: _format.text.trim(),
    );
  }

  Future<void> _inspect() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final report = await widget.documents.workspaceInspectRecovery(_target());
      if (mounted) setState(() => _report = report);
    } catch (e) {
      if (mounted) setState(() {
        _report = null;
        _error = _explain(e);
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String _explain(Object error) {
    if (error is PlatformException) {
      return switch (error.code) {
        'PERMISSION_REVOKED' => '授权被撤销；请先重新授权目录，不改动原文件。',
        'READ_ONLY' => '此文件提供器只读，无法写入恢复凭据。',
        'ARCHIVE_REQUIRED' => '已满256代，请先封存当前历史段。',
        'ARCHIVE_NOT_READY' => '当前历史段尚未提交满256代。',
        'ARCHIVE_UNSEALED_GAP' || 'ARCHIVE_CHAIN_CONFLICT' =>
          '历史分段有间隙/缺失封存，已阻止自动选择版本。',
        'ARCHIVE_SEAL_CONFLICT' => '归档封存记录冲突或损坏，请保留原件。',
        'PENDING_NOT_VERIFIED' => '待恢复版本没有通过独立文件回读，不能清理意图。',
        'STALE_HEAD' || 'STALE_OBSERVATION' =>
          '文件已经变化；请重新检查最新哈希再决定。',
        'SOURCE_CHANGED_DURING_COPY' =>
          '复制过程中源文件被修改；已保留候选证据，需重新核对。',
        'IMMUTABLE_READBACK_CONFLICT' =>
          '提供器未能保证新文件的字节内容，停止恢复。',
        _ => '文件操作未完成（' + error.code + '）。原文件未自动删除。',
      };
    }
    if (error is FormatException) return error.message;
    return '文件恢复操作失败，原文件未自动删除：' + error.toString();
  }

  Future<bool> _confirm(String title, String detail) async {
    final accepted = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: Text(title),
        content: Text(detail + '\n\n操作只追加凭据/证据副本，不删除或覆盖旧文件；'
            '不会启用 file-primary。请确认已识别正确的原始记录。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('确认操作')),
        ],
      ),
    );
    return accepted == true;
  }

  Future<void> _operate(
    String title,
    Future<Map<String, Object?>> Function(WorkspaceFileTarget) invoke,
  ) async {
    if (_busy) return;
    late final WorkspaceFileTarget target;
    try {
      target = _target();
    } catch (e) {
      setState(() => _error = _explain(e));
      return;
    }
    if (!await _confirm(title, '仅对以下目标操作：' +
        target.module + ' / ' + target.nativeId +
        '\n' + target.logicalPath)) return;
    if (!mounted) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final receipt = await invoke(target);
      if (!mounted) return;
      // Never turn a copy/observed-head receipt into file-primary success.
      final refreshed = await widget.documents.workspaceInspectRecovery(target);
      if (!mounted) return;
      setState(() => _report = {
        ...refreshed,
        'lastAction': receipt['state'],
        'lastActionReceipt': receipt,
      });
    } catch (e) {
      if (mounted) setState(() => _error = _explain(e));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  String? get _head => _report?['headSha256'] as String?;
  String? get _stableHash => _report?['stableObservedSha256'] as String?;

  @override
  Widget build(BuildContext context) {
    final orphanList = (_report?['orphanDetails'] as List?) ?? const [];
    final orphans = orphanList.whereType<Map>().toList(growable: false);
    final archiveReady = _report?['archiveRequired'] == true && _head != null;
    final pendingReady = _report?['pendingRecovery'] == true &&
        _report?['fileObservationMatchesHead'] == true && _head != null;
    final stableReady = _report?['stableFilePresent'] == true &&
        _stableHash != null;
    return Scaffold(
      appBar: AppBar(title: const Text('S00 记录恢复与历史归档')),
      body: SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text('高级维护工具：请从原业务模块的核验记录复制完整身份。'
              '普通用户不应手动猜测 ID 或来源哈希。'
              '所有结果均为候选或只读凭据，旧 Room 与外部文件保留。'),
          const SizedBox(height: 12),
          for (final entry in [
            (_module, '模块（例如 b05 / todo / ai）'),
            (_id, '业务原生 ID（不是 SAF documentId）'),
            (_path, '开放逻辑路径（例如 Notes/note-xxx.md）'),
            (_revision, '来源修订号'),
            (_sourceHash, '来源 SHA-256（完整64位小写）'),
            (_format, '文件格式版本'),
          ])
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: TextField(
                controller: entry.$1,
                enabled: !_busy,
                decoration: InputDecoration(labelText: entry.$2,
                    border: const OutlineInputBorder()),
              ),
            ),
          FilledButton.icon(
            onPressed: _busy ? null : _inspect,
            icon: const Icon(Icons.fact_check_outlined),
            label: const Text('检查历史、孤儿文件与冲突'),
          ),
          if (_busy) const Padding(
            padding: EdgeInsets.all(12),
            child: Center(child: CircularProgressIndicator()),
          ),
          if (_error != null) Padding(
            padding: const EdgeInsets.all(8),
            child: Text(_error!, style: TextStyle(
                color: Theme.of(context).colorScheme.error)),
          ),
          if (_report != null) ...[
            const Divider(height: 28),
            Text('文件状态：' + (_report!['authorityState'] ?? 'unknown').toString(),
                style: Theme.of(context).textTheme.titleMedium),
            Text('错误：' + (_report!['lastErrorCode'] ?? '无').toString()),
            Text('可读历史：' + (_report!['headCount'] ?? 0).toString() +
                ' 代，已封存：' +
                (_report!['archivedSegmentCount'] ?? 0).toString() +
                ' 段，孤儿 stage：' +
                (_report!['orphanStageCount'] ?? 0).toString()),
            Text('可核验证据：' + (_report!['verifiedEvidenceCount'] ?? 0).toString() +
                '，损坏凭据：' + (_report!['invalidEvidenceCount'] ?? 0).toString() +
                '，无配对字节副本：' +
                (_report!['unpairedEvidenceBytesCount'] ?? 0).toString()),
            if (_report!['lastAction'] != null)
              Text('最近操作：' + _report!['lastAction'].toString()),
            const SizedBox(height: 12),
            if (stableReady)
              OutlinedButton(
                onPressed: _busy ? null : () => _operate(
                  '保全用户可编辑文件',
                  (t) => widget.documents.workspacePreserveEvidence(t,
                    sourceKind: 'stable',
                    sourceName: t.logicalPath.split('/').last,
                    expectedObservedSha256: _stableHash!,
                    expectedHeadSha256: _head, confirmed: true)),
                child: const Text('按当前 SHA 保存稳定文件的证据副本'),
              ),
            if (pendingReady)
              OutlinedButton(
                onPressed: _busy ? null : () => _operate(
                  '核验并清除匹配的待恢复意图',
                  (t) => widget.documents.workspaceAcknowledgePending(t,
                    expectedHeadSha256: _head!, confirmed: true)),
                child: const Text('仅清除已核验的 pending 标记'),
              ),
            if (archiveReady)
              OutlinedButton(
                onPressed: _busy ? null : () => _operate(
                  '封存完整的256代历史',
                  (t) => widget.documents.workspaceSealHistory(t,
                    expectedHeadSha256: _head!, confirmed: true)),
                child: const Text('追加不可变历史封存（允许下一段）'),
              ),
            for (final raw in orphans)
              if (raw['readable'] == true &&
                  raw['name'] is String && raw['observedSha256'] is String)
                ListTile(
                  title: Text('未引用 stage：' + raw['name'].toString()),
                  subtitle: Text('第' + raw['segment'].toString() +
                      '段，SHA-256：' + raw['observedSha256'].toString() +
                      (raw['preserved'] == true ? '（副本校验通过）' : '（待保全）')),
                  trailing: TextButton(
                    onPressed: _busy || raw['preserved'] == true
                        ? null : () => _operate(
                      '保全孤儿 stage 的原始字节',
                      (t) => widget.documents.workspacePreserveEvidence(t,
                        sourceKind: 'orphan_stage',
                        sourceName: raw['name'] as String,
                        expectedObservedSha256:
                            raw['observedSha256'] as String,
                        expectedHeadSha256: _head,
                        confirmed: true)),
                    child: const Text('保全'),
                  ),
                ),
            if (_report!['orphanDetailsTruncated'] == true)
              const Text('孤儿条目超出单次显示上限，未隐藏原文件；需分页审查。'),
            const Text('本工具不会覆盖稳定文件、删除孤儿文件、'
                '恢复旧动作审批或切换 file-primary。'
                '证据保全后仍需人为审查冲突双方。'),
          ],
        ],
      )),
    );
  }
}
