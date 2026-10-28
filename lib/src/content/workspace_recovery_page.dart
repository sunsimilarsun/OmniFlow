import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'documents_workspace_client.dart';

/// Explicit S00 advanced panel. No scans or SAF activity during app startup.
class WorkspaceRecoveryPage extends StatefulWidget {
  const WorkspaceRecoveryPage({super.key,
    this.documents = const DocumentsWorkspaceClient()});
  final DocumentsWorkspaceClient documents;

  @override
  State<WorkspaceRecoveryPage> createState() => _WorkspaceRecoveryPageState();
}

class _WorkspaceRecoveryPageState extends State<WorkspaceRecoveryPage> {
  final Map<String, TextEditingController> fields = {
    'module': TextEditingController(text: 'b05'),
    'nativeId': TextEditingController(),
    'logicalPath': TextEditingController(text: 'Notes/'),
    'sourceRevision': TextEditingController(text: '1'),
    'sourceHash': TextEditingController(),
    'formatVersion': TextEditingController(text: 'note.v2'),
    'epoch': TextEditingController(text: '1'),
  };
  Map<String, Object?>? snapshot, inventory;
  int offset = 0;
  String? error, lastAction;
  bool busy = false;

  @override
  void dispose() {
    for (final input in fields.values) { input.dispose(); }
    super.dispose();
  }

  Map<String, Object?> target() {
    String read(String key) => fields[key]!.text.trim();
    final revision = int.tryParse(read('sourceRevision'));
    if (revision == null || revision < 1 ||
        !RegExp(r'^[0-9a-f]{64}$').hasMatch(read('sourceHash'))) {
      throw const FormatException('需要正确的源修订号与完整 64 位 SHA-256');
    }
    return {
      'module': read('module'), 'nativeId': read('nativeId'),
      'logicalPath': read('logicalPath'), 'sourceRevision': revision,
      'sourceHash': read('sourceHash'), 'formatVersion': read('formatVersion'),
    };
  }

  int get epoch {
    final number = int.tryParse(fields['epoch']!.text);
    if (number == null || number < 1 || number > 512) {
      throw const FormatException('历史段范围为 1—512');
    }
    return number;
  }

  Future<void> perform(Future<Map<String, Object?>> Function() action,
      {String? state}) async {
    if (busy) return;
    setState(() { busy = true; error = null; });
    try {
      final result = await action();
      if (!mounted) return;
      setState(() {
        lastAction = state ?? (result['state'] ?? '已完成只读核对').toString();
        if (state != null) { snapshot = null; inventory = null; offset = 0; }
      });
    } on PlatformException catch (e) {
      if (mounted) setState(() => error =
          '拒绝操作：' + e.code + '。保留原文件并重新核对。');
    } on FormatException catch (e) {
      if (mounted) setState(() => error = e.message);
    } catch (_) {
      if (mounted) setState(() => error =
          '操作结果无法确认，保留双方；请检查工作区与迁移记录。');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> readHead() async {
    await perform(() async {
      final result = await widget.documents.workspaceListSnapshot(target());
      if (mounted) setState(() => snapshot = result);
      return result;
    });
  }

  Future<void> readIssues({int from = 0}) async {
    await perform(() async {
      final result = await widget.documents.workspaceInspectRecovery(
          target(), epoch: epoch, offset: from);
      if (mounted) setState(() { inventory = result; offset = from; });
      return result;
    });
  }

  Future<bool> confirm(String title, String body) async {
    return await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(title), content: SingleChildScrollView(child: Text(body)),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
              child: const Text('明确确认')),
        ],
      ),
    ) == true;
  }

  Future<void> preserve(Map<String, Object?> item) async {
    final digest = item['observedSha256'] as String?;
    final inventoryDigest = inventory?['inventorySha256'] as String?;
    final kind = item['kind'] as String?;
    if (digest == null || inventoryDigest == null || kind == null) return;
    if (!await confirm('保存独立证据副本',
        '保留：' + (item['name'] ?? '').toString() +
        '\nSHA-256：' + digest +
        '\n原文件、数据库和历史均不删除或覆盖。副本可能包含敏感数据。'
        '\n复制失败时须重新检查；此操作不进行自动合并。')) return;
    await perform(() => widget.documents.workspacePreserveRecoveryEvidence(
      target(), epoch: epoch, sourceKind: kind,
      sourceName: kind == 'STABLE_FILE' ? null : item['name'] as String?,
      expectedInventorySha256: inventoryDigest,
      expectedSourceSha256: digest,
    ), state: '已尝试保存证据，请重新核对文件');
  }

  Future<void> auditEpoch() async {
    await perform(() => widget.documents.workspaceAuditSealedEpoch(
        target(), epoch: epoch));
  }

  Future<void> sealEpoch() async {
    final hash = snapshot?['headSha256'] as String?;
    if (hash == null) return;
    if (!await confirm('封存满 256 代历史',
        '只添加不可变 Seal 和下一段 Anchor；原历史全部留存。'
        '\n当前 HEAD：' + hash +
        '\n任何分叉、孤儿或外部编辑均将拒绝封存。'
        '\n这不是文件主存储权威切换。')) return;
    await perform(() => widget.documents.workspaceArchiveHistory(target(),
        expectedHeadSha256: hash), state: '封存请求已返回，请重新核对');
  }

  Future<void> acknowledge() async {
    final hash = snapshot?['headSha256'] as String?;
    if (hash == null) return;
    if (!await confirm('核对并清理中断意图',
        '仅当源修订、稳定文件、Stage 和 Head 全部吻合时，'
        '删除已经恢复的私有 pending 标记。不会删除任何用户文件。')) return;
    await perform(() => widget.documents.workspaceAcknowledgeResolvedPending(
        target(), expectedHeadSha256: hash),
        state: '登记核查已返回，请重新核对');
  }

  @override
  Widget build(BuildContext context) {
    final issues = (inventory?['items'] as List?)?.whereType<Map>().map(
        (item) => Map<String, Object?>.from(item)).toList() ?? [];
    final next = inventory?['nextOffset'];
    return Scaffold(
      appBar: AppBar(title: const Text('S00 冲突恢复与历史归档')),
      body: SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text('高级操作：需要准确的模块/业务 ID、逻辑路径、'
              '源修订及哈希。只使用显式授权的 OmniFlow 目录。'
              '读取、保留副本和封存均不会自动采纳、删除或切换权威。'),
          for (final item in fields.entries)
            TextField(
              controller: item.value, enabled: !busy,
              decoration: InputDecoration(labelText: item.key),
              keyboardType: item.key == 'epoch' ||
                  item.key == 'sourceRevision' ? TextInputType.number : null,
            ),
          const SizedBox(height: 12),
          Wrap(spacing: 8, runSpacing: 8, children: [
            OutlinedButton(onPressed: busy ? null : readHead,
                child: const Text('核对当前 Head')),
            OutlinedButton(onPressed: busy ? null : () => readIssues(),
                child: const Text('检查孤儿/冲突')),
            OutlinedButton(onPressed: busy ? null : auditEpoch,
                child: const Text('逐文件复核已封存历史段')),
            OutlinedButton(onPressed: busy || snapshot == null ? null : sealEpoch,
                child: const Text('封存满 256 代历史')),
            OutlinedButton(
                onPressed: busy || snapshot?['pendingRecovery'] != true
                    ? null : acknowledge,
                child: const Text('确认已恢复的中断登记')),
          ]),
          if (busy) const LinearProgressIndicator(),
          if (error != null) Text(error!,
              style: TextStyle(color: Theme.of(context).colorScheme.error)),
          if (lastAction != null) Text(lastAction!),
          if (snapshot != null) Card(child: Padding(
            padding: const EdgeInsets.all(12),
            child: SelectableText(
              'Authority: ' + (snapshot!['authorityState'] ?? '').toString() +
              '\nError: ' + (snapshot!['lastErrorCode'] ?? '无').toString() +
              '\nHEAD: ' + (snapshot!['headSha256'] ?? '无').toString() +
              '\n当前段：' + (snapshot!['activeEpoch'] ?? 1).toString() +
              '\n历史段：' + (snapshot!['sealedEpochs'] ?? 0).toString() +
              '\n孤儿：' + (snapshot!['orphanStageCount'] ?? 0).toString() +
              '\n待恢复：' + (snapshot!['pendingRecovery'] ?? false).toString() +
              '\n旧文件保留：是；已切换主存储：否',
            ),
          )),
          if (inventory != null) ...[
            Text('问题清单：' + (inventory!['totalIssues'] ?? 0).toString() +
                ' 项，偏移 ' + offset.toString()),
            for (final issue in issues)
              Card(child: ListTile(
                title: Text((issue['kind'] ?? '').toString() +
                    ' · ' + (issue['name'] ?? '').toString()),
                subtitle: Text((issue['reason'] ?? '').toString() +
                    '\nSHA-256：' +
                    (issue['observedSha256'] ?? '不可读取').toString()),
                isThreeLine: true,
                trailing: TextButton(
                  onPressed: busy || issue['canPreserve'] != true
                      ? null : () => preserve(issue),
                  child: const Text('保留副本')),
              )),
            if (next is int) TextButton(
                onPressed: busy ? null : () => readIssues(from: next),
                child: const Text('下一页')),
          ],
        ],
      )),
    );
  }
}
