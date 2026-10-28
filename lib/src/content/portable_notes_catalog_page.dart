import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'documents_workspace_client.dart';

/// Lists only verified portable Markdown *candidates*. It never opens Room,
/// modifies SAF bytes, or activates the file-authoritative Notes writer.
class PortableNotesCatalogPage extends StatefulWidget {
  const PortableNotesCatalogPage({
    super.key,
    this.documents = const DocumentsWorkspaceClient(),
  });

  final DocumentsWorkspaceClient documents;

  @override
  State<PortableNotesCatalogPage> createState() =>
      _PortableNotesCatalogPageState();
}

class _PortableNotesCatalogPageState extends State<PortableNotesCatalogPage> {
  final List<Map<String, Object?>> _items = [];
  String? _nextCursor;
  bool _busy = false;
  bool _more = true;
  int _total = 0;
  String? _error;
  bool _disposed = false;

  @override
  void initState() {
    super.initState();
    _load(reset: true);
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }

  String _safeMessage(Object error) {
    if (error is PlatformException) {
      return switch (error.code) {
        'UNCONFIGURED' => '请先在用户文件页面授权 Documents 文件夹',
        'PERMISSION_REVOKED' => '文件夹授权已失效，请重新授权',
        'CATALOG_CHANGED' => '文件夹在翻页期间发生变化，请重新扫描',
        'CATALOG_INVALID' => '目录存在异常版本文件或分页参数，请保留原文件并检查',
        'COMMIT_CHAIN_CONFLICT' => '存在断裂、重复或分叉的版本链，已停止展示',
        'COMMIT_CANDIDATE_MISSING' => '已登记版本的 Markdown 文件丢失',
        'COMMIT_CANDIDATE_CHANGED' => 'Markdown 文件与登记的 SHA-256 不一致',
        'ATTESTATION_REQUIRED' => '版本缺少独立校验凭据，已停止展示',
        'ATTESTATION_CONFLICT' => '版本校验凭据损坏或被修改',
        'DIRECTORY_TOO_LARGE' => '文件夹超过当前安全扫描上限，请先分批整理文件',
        _ => '读取失败：${error.code}',
      };
    }
    return '读取失败：${error.runtimeType}';
  }

  Future<void> _load({bool reset = false}) async {
    if (_busy || _disposed || !reset && !_more) return;
    setState(() { _busy = true; _error = null; });
    final requestedCursor = reset ? null : _nextCursor;
    try {
      final raw = await widget.documents.listPortableNoteCatalog(
        cursor: requestedCursor, limit: 10);
      if (!mounted || _disposed) return;
      if (raw['state'] != 'candidate_catalog_only' ||
          raw['authority'] != 'none' ||
          raw['items'] is! List || raw['hasMore'] is! bool) {
        throw const FormatException('Invalid portable catalog response');
      }
      final rows = (raw['items'] as List)
          .map((row) => Map<String, Object?>.from(row as Map)).toList();
      final seen = reset ? <Object?>{} : _items.map((row) => row['itemId']).toSet();
      for (final row in rows) {
        final id = row['itemId'];
        if (id is! String || row['title'] is! String ||
            row['revision'] is! int || row['generation'] is! int ||
            row['authority'] != 'none' || !seen.add(id)) {
          throw const FormatException('Invalid or duplicate candidate row');
        }
      }
      final next = raw['nextCursor'];
      final hasMore = raw['hasMore'] == true;
      if (hasMore && (next is! String ||
          next.isEmpty || next == requestedCursor || rows.isEmpty)) {
        throw const FormatException('Stalled portable catalog cursor');
      }
      setState(() {
        if (reset) _items.clear();
        _items.addAll(rows);
        _more = hasMore;
        _nextCursor = hasMore ? next as String : null;
        _total = raw['total'] is int ? raw['total'] as int : _items.length;
        _busy = false;
      });
    } catch (error) {
      if (mounted && !_disposed) setState(() {
        // A changed directory or corrupt chain invalidates previously shown
        // rows. Never keep presenting a partial stale catalog as complete.
        _items.clear();
        _nextCursor = null;
        _more = true;
        _total = 0;
        _error = _safeMessage(error);
        _busy = false;
      });
    }
  }

  Future<void> _open(String itemId, int expectedRevision) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      final item = await widget.documents.previewPortableNote(itemId);
      if (!mounted || _disposed) return;
      if (item['state'] != 'file_preview_unverified' ||
          item['candidateHead'] != true || item['attested'] != true ||
          item['revision'] != expectedRevision ||
          item['authority'] != 'none') {
        throw const FormatException('Uncommitted portable file');
      }
      final metadata = Map<String, Object?>.from(item['metadata'] as Map);
      final tags = (metadata['tags'] as List?)?.join('、') ?? '';
      final title = item['title'] as String? ?? '未命名';
      final body = item['body'] as String? ?? '';
      // The read is complete. Do not leave an indeterminate progress animation
      // running behind a preview which remains open until the user closes it.
      setState(() => _busy = false);
      await showDialog<void>(
        context: context,
        builder: (dialog) => AlertDialog(
          title: Text(title),
          content: SizedBox(
            width: 520, height: 420,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('直接从已授权 Markdown 读取。当前仅为迁移候选，不会修改原文或执行引用动作。'),
                const SizedBox(height: 8),
                Text('版本 ${item['revision']} · 标签：$tags'),
                const Divider(),
                Expanded(child: SingleChildScrollView(
                  child: SelectableText(body),
                )),
              ],
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dialog),
                child: const Text('关闭')),
          ],
        ),
      );
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_safeMessage(error))));
    } finally {
      if (mounted && !_disposed) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('开放文件笔记 · 只读'),
      actions: [
        IconButton(
          tooltip: '重新扫描',
          icon: const Icon(Icons.refresh),
          onPressed: _busy ? null : () => _load(reset: true),
        ),
      ],
    ),
    body: SafeArea(child: ListView(
      padding: const EdgeInsets.all(16),
      children: [
        const Text('仅列出校验完整、有候选版本提交链的 Markdown。'
            '全部数据直接从授权文件夹读取，不依赖 Room。'
            '此页面尚非正式备忘录列表，不能编辑或将候选视为完整备份。'),
        const SizedBox(height: 10),
        Text('已读取 ${_items.length} / $_total 条候选笔记'),
        if (_error != null) Padding(
          padding: const EdgeInsets.symmetric(vertical: 12),
          child: Text(_error!, style: TextStyle(
              color: Theme.of(context).colorScheme.error)),
        ),
        if (_busy) const LinearProgressIndicator(),
        if (_items.isEmpty && !_busy && _error == null)
          const ListTile(title: Text('没有已登记的 Markdown 候选')),
        for (final item in _items)
          ListTile(
            key: ValueKey(item['itemId']),
            leading: const Icon(Icons.description_outlined),
            title: Text(item['title'] as String? ?? '未命名'),
            subtitle: Text(
              '候选第 ${item['generation']} 代 · '
              '版本 ${item['revision']} · '
              '${item['archived'] == true ? '已归档' : '未归档'}'),
            onTap: _busy ? null : () {
              final id = item['itemId'];
              final version = item['revision'];
              if (id is String && version is int) _open(id, version);
            },
          ),
        if (_more) TextButton(
          onPressed: _busy ? null : () => _load(),
          child: const Text('继续读取下一批（最多 10 条）'),
        ),
      ],
    )),
  );
}
