import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'documents_workspace_client.dart';

/// New file-first notes only. Legacy B05 Room records remain in the existing
/// Notes page until a separately audited migration/cutover is implemented.
class PrimaryMarkdownNotesPage extends StatefulWidget {
  const PrimaryMarkdownNotesPage({
    super.key,
    this.documents = const DocumentsWorkspaceClient(),
  });

  final DocumentsWorkspaceClient documents;

  @override
  State<PrimaryMarkdownNotesPage> createState() => _PrimaryMarkdownNotesPageState();
}

class _PrimaryMarkdownNotesPageState extends State<PrimaryMarkdownNotesPage> {
  final _rows = <Map<String, Object?>>[];
  bool _busy = false;
  bool _hasMore = true;
  String? _cursor, _error;
  int _total = 0;

  @override
  void initState() {
    super.initState();
    _load(reset: true);
  }

  static String _uuid() {
    final random = Random.secure();
    final bytes = List<int>.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    final hex = bytes.map((v) => v.toRadixString(16).padLeft(2, '0')).join();
    return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-'
        '${hex.substring(12, 16)}-${hex.substring(16, 20)}-'
        '${hex.substring(20)}';
  }

  String _errorMessage(Object error) {
    if (error is PlatformException) {
      return switch (error.code) {
        'UNCONFIGURED' => '请先授权 Documents/OmniFlow 文件夹',
        'PERMISSION_REVOKED' => '文件夹授权已失效，无法保存',
        'READ_ONLY' => '当前文件夹不支持写入',
        'PRIMARY_REVISION_CONFLICT' => '该笔记已被另一版本更新，请关闭后重新打开',
        'PRIMARY_FILE_CONFLICT' => 'Markdown 文件被外部修改，已拒绝覆盖',
        'PRIMARY_NOTE_ALREADY_EXISTS' => '笔记身份已存在，不能重复创建',
        'PRIMARY_ID_COLLISION' => '文件夹中已有同身份文件，拒绝覆盖',
        'PRIMARY_PENDING_CONFLICT' => '上次写入尚未恢复，不能覆盖不同的草稿',
        'PRIMARY_CHAIN_CONFLICT' => '版本链已损坏或出现分叉，已停止写入',
        'PRIMARY_MARKER_CONFLICT' => '版本标记被修改或不完整，请保留文件',
        'CATALOG_CHANGED' => '文件夹已变化，请重新扫描',
        'INVALID_UPDATED_TIME' => '版本时间无效，请重新打开编辑器',
        'WRITE_UNCERTAIN' => '保存结果不确定；请核对文件，不要更换身份重试',
        'CONTENT_TOO_LARGE_OR_INVALID' => '内容超过限制或包含不允许的字符',
        _ => '文件操作失败：${error.code}',
      };
    }
    return '文件操作失败：${error.runtimeType}';
  }

  Future<void> _load({bool reset = false}) async {
    if (!mounted || _busy || (!reset && !_hasMore)) return;
    setState(() {
      _busy = true;
      _error = null;
    });
    final prior = reset ? null : _cursor;
    try {
      final raw = await widget.documents.listPrimaryNotes(cursor: prior, limit: 10);
      if (!mounted) return;
      if (raw['state'] != 'file_primary_catalog' || raw['authority'] != 'file' ||
          raw['items'] is! List || raw['hasMore'] is! bool) {
        throw const FormatException('Invalid file-primary catalog response');
      }
      final rows = (raw['items'] as List)
          .map((item) => Map<String, Object?>.from(item as Map)).toList();
      final seen = reset ? <Object?>{} : _rows.map((r) => r['itemId']).toSet();
      for (final row in rows) {
        if (row['itemId'] is! String || row['title'] is! String ||
            row['revision'] is! int || row['commitSha256'] is! String ||
            row['authority'] != 'file' || !seen.add(row['itemId'])) {
          throw const FormatException('Invalid file-primary row');
        }
      }
      final hasMore = raw['hasMore'] == true;
      final next = raw['nextCursor'];
      if (hasMore && (next is! String || next.isEmpty ||
          next == prior || rows.isEmpty)) {
        throw const FormatException('Stale primary-note pagination');
      }
      setState(() {
        if (reset) _rows.clear();
        _rows.addAll(rows);
        _hasMore = hasMore;
        _cursor = hasMore ? next as String : null;
        _total = raw['total'] is int ? raw['total'] as int : _rows.length;
        _busy = false;
      });
    } catch (error) {
      if (mounted) setState(() {
        _rows.clear();
        _cursor = null;
        _total = 0;
        _hasMore = true;
        _error = _errorMessage(error);
        _busy = false;
      });
    }
  }

  /// Same UUID/timestamps survive a retry while this editor remains open.
  Future<void> _edit({String? itemId}) async {
    if (_busy) return;
    Map<String, Object?>? existing;
    if (itemId != null) {
      setState(() => _busy = true);
      try {
        existing = await widget.documents.readPrimaryNote(itemId);
        if (!mounted) return;
        if (existing['state'] != 'file_primary' ||
            existing['authority'] != 'file') {
          throw const FormatException('Not an active file-primary note');
        }
      } catch (error) {
        if (mounted) ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text(_errorMessage(error))));
        return;
      } finally {
        if (mounted) setState(() => _busy = false);
      }
    }
    if (!mounted) return;
    final metadata = existing == null
        ? <String, Object?>{}
        : Map<String, Object?>.from(existing['metadata'] as Map);
    final id = itemId ?? _uuid();
    final now = DateTime.now().toUtc().millisecondsSinceEpoch;
    final createdAt = existing == null ? now : null;
    final updatedAt = existing == null
        ? null : (now > (metadata['updatedAt'] as int? ?? 0)
            ? now : (metadata['updatedAt'] as int? ?? 0) + 1);
    final title = TextEditingController(text: existing?['title'] as String? ?? '');
    final body = TextEditingController(text: existing?['body'] as String? ?? '');
    final tags = TextEditingController(
      text: (metadata['tags'] as List?)?.join(', ') ?? '');
    bool archived = metadata['archivedAt'] != null;
    bool saving = false;
    String? errorMessage;
    final editorRoute = DialogRoute<bool>(
      context: context,
      barrierDismissible: false,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, updateDialog) => AlertDialog(
          title: Text(existing == null ? '新建 Markdown 文件笔记' : '编辑文件笔记'),
          content: SizedBox(
            width: 530,
            child: SingleChildScrollView(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                TextField(controller: title, enabled: !saving,
                  decoration: const InputDecoration(labelText: '标题')),
                const SizedBox(height: 8),
                TextField(controller: body, enabled: !saving,
                  minLines: 6, maxLines: 12,
                  decoration: const InputDecoration(
                    labelText: 'Markdown 正文',
                    alignLabelWithHint: true,
                  )),
                const SizedBox(height: 8),
                TextField(controller: tags, enabled: !saving,
                  decoration: const InputDecoration(
                    labelText: '标签（逗号分隔）')),
                if (existing != null)
                  SwitchListTile(
                    title: const Text('归档'),
                    value: archived,
                    onChanged: saving ? null : (value) =>
                        updateDialog(() => archived = value),
                  ),
                if (errorMessage != null)
                  Padding(padding: const EdgeInsets.only(top: 12),
                    child: Text(errorMessage!,
                      style: TextStyle(color: Theme.of(context).colorScheme.error))),
                const SizedBox(height: 8),
                const Text('正文和版本记录直接写入授权目录；旧 Room 笔记不变。'
                    '离开前请确认保存结果。'),
              ]),
            ),
          ),
          actions: [
            TextButton(
              onPressed: saving ? null : () => Navigator.pop(dialogContext, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: saving ? null : () async {
                updateDialog(() { saving = true; errorMessage = null; });
                final tagList = tags.text.split(RegExp(r'[,，]'))
                    .map((t) => t.trim()).where((t) => t.isNotEmpty).toList();
                try {
                  final response = existing == null
                    ? await widget.documents.createPrimaryNote(
                        itemId: id, createdAt: createdAt!,
                        title: title.text, body: body.text, tags: tagList)
                    : await widget.documents.updatePrimaryNote(
                        itemId: id, expectedRevision: existing['revision'] as int,
                        expectedCommitSha256: existing['commitSha256'] as String,
                        updatedAt: updatedAt!, title: title.text,
                        body: body.text, tags: tagList, archived: archived);
                  if (response['state'] != 'file_primary' ||
                      response['authority'] != 'file') {
                    throw const FormatException('File commit not confirmed');
                  }
                  if (dialogContext.mounted) Navigator.pop(dialogContext, true);
                } catch (error) {
                  if (dialogContext.mounted) {
                    updateDialog(() {
                      errorMessage = _errorMessage(error);
                      saving = false;
                    });
                  }
                }
              },
              child: Text(saving ? '保存中…' : '保存到 Markdown'),
            ),
          ],
        ),
      ),
    );
    final accepted = await Navigator.of(context, rootNavigator: true).push(editorRoute);
    // The pop result arrives before the reverse transition removes the dialog.
    // Its TextFields must keep their controllers until the route is disposed.
    await editorRoute.completed;
    title.dispose();
    body.dispose();
    tags.dispose();
    if (accepted == true && mounted) await _load(reset: true);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('Markdown 文件笔记'),
      actions: [
        IconButton(
          tooltip: '重新扫描文件',
          icon: const Icon(Icons.refresh),
          onPressed: _busy ? null : () => _load(reset: true),
        ),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _busy ? null : () => _edit(),
      icon: const Icon(Icons.add),
      label: const Text('新建文件笔记'),
    ),
    body: SafeArea(child: ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 80),
      children: [
        const Text('这是独立的文件优先笔记区。新建、编辑、归档直接写入 '
            'Documents/OmniFlow/Notes 中的 Markdown 和版本 JSON。'
            '旧 B05 笔记仍在 Room，尚未接入统一搜索与迁移切换。'),
        const SizedBox(height: 12),
        Text('文件笔记：已读取 ${_rows.length} / $_total'),
        if (_busy) const LinearProgressIndicator(),
        if (_error != null)
          Padding(padding: const EdgeInsets.symmetric(vertical: 12),
            child: Text(_error!, style: TextStyle(
              color: Theme.of(context).colorScheme.error))),
        if (_rows.isEmpty && !_busy && _error == null)
          const ListTile(title: Text('尚无文件优先笔记')),
        for (final row in _rows)
          ListTile(
            key: ValueKey(row['itemId']),
            leading: const Icon(Icons.description_outlined),
            title: Text(row['title'] as String),
            subtitle: Text('版本 ${row['revision']} · '
              '${row['archived'] == true ? '已归档' : '未归档'}'),
            trailing: const Icon(Icons.edit_outlined),
            onTap: _busy ? null : () => _edit(itemId: row['itemId'] as String),
          ),
        if (_hasMore)
          TextButton(
            onPressed: _busy ? null : () => _load(),
            child: const Text('加载更多文件笔记'),
          ),
      ],
    )),
  );
}
