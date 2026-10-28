import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'documents_workspace_client.dart';

/// Fresh-created, file-authoritative Markdown notes only. The old B05 Room
/// NOTE catalog is intentionally never queried, mixed or migrated here.
class PrimaryMarkdownNotesPage extends StatefulWidget {
  const PrimaryMarkdownNotesPage({
    super.key,
    this.documents = const DocumentsWorkspaceClient(),
    this.draftTitle,
    this.draftBody,
  });

  final DocumentsWorkspaceClient documents;
  /// Optional user-reviewed capture seed. The user still opens the editor and
  /// confirms saving; no background write occurs on navigation.
  final String? draftTitle, draftBody;

  @override
  State<PrimaryMarkdownNotesPage> createState() => _PrimaryMarkdownNotesPageState();
}

class _PrimaryMarkdownNotesPageState extends State<PrimaryMarkdownNotesPage>
    with WidgetsBindingObserver {
  final _rows = <Map<String, Object?>>[];
  final _search = TextEditingController();
  String _query = '';
  int _scanned = 0;
  bool _needsGrant = false;
  bool _awaitingPicker = false;
  bool _busy = false;
  bool _hasMore = true;
  String? _cursor, _error;
  int _total = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _load(reset: true);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // The system file picker can revoke/regrant a tree asynchronously.
    // Only refresh on explicit workspace entry/resume, not Router startup.
    if (state == AppLifecycleState.resumed &&
        (_needsGrant || _awaitingPicker) && !_busy) {
      _awaitingPicker = false;
      _load(reset: true);
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _search.dispose();
    super.dispose();
  }

  void _searchNow() {
    if (_busy) return;
    _query = _search.text.trim();
    _load(reset: true);
  }

  Future<void> _chooseFolder({bool freshSwitch = false}) async {
    if (_busy) return;
    try {
      _awaitingPicker = true;
      await widget.documents.chooseTree(freshSwitch: freshSwitch);
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('请选择用户工作区；返回后会重新读取文件笔记。')));
    } catch (error) {
      _awaitingPicker = false;
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
    }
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
        'WORKSPACE_MISSING' => '文件工作区已移动或无法读取，请检查原授权目录',
        'FRESH_NOTES_FOLDER_CONFLICT' => '新笔记目录被其他文件占用，请检查 Notes/Fresh',
        'PRIMARY_REVISION_CONFLICT' => '该笔记已被另一版本更新，请关闭后重新打开',
        'PRIMARY_FILE_CONFLICT' => 'Markdown 文件被外部修改，已拒绝覆盖',
        'PRIMARY_NOTE_ALREADY_EXISTS' => '笔记身份已存在，不能重复创建',
        'PRIMARY_ID_COLLISION' => '文件夹中已有同身份文件，拒绝覆盖',
        'PRIMARY_PENDING_CONFLICT' => '上次写入尚未恢复，不能覆盖不同的草稿',
        'PRIMARY_CHAIN_CONFLICT' => '版本链已损坏或出现分叉，已停止写入',
        'PRIMARY_MARKER_CONFLICT' => '版本标记被修改或不完整，请保留文件',
        'CATALOG_CHANGED' => '文件夹已变化，请重新扫描',
        'CATALOG_INVALID' => '文件清单异常，请检查目录并重新扫描',
        'PRIMARY_SEARCH_QUERY_INVALID' => '搜索词不能为空、过长或包含控制字符',
        'INVALID_UPDATED_TIME' => '版本时间无效，请重新打开编辑器',
        'WRITE_UNCERTAIN' => '保存结果不确定；请核对文件，不要更换身份重试',
        'FRESH_BACKUP_POSSIBLE_CREDENTIAL' => '笔记包含疑似凭据字段，禁止打包到普通备份',
        'FRESH_BACKUP_ORPHAN_FILE' => '存在未纳入有效版本链的文件，已停止完整备份',
        'FRESH_BACKUP_MARKDOWN_CHANGED' => '发现外部修改的 Markdown，备份已停止，请保留双方版本',
        'FRESH_BACKUP_CHAIN_CONFLICT' => '笔记历史版本链异常，备份或恢复已停止',
        'FRESH_BACKUP_REFERENCES_UNSUPPORTED' => '存在尚不能完整打包的引用，已拒绝不完整备份',
        'FRESH_BACKUP_TARGET_NOT_EMPTY' => '目标 Notes/Fresh 不为空或恢复文件不同；原文件未被覆盖',
        'FRESH_BACKUP_HASH_MISMATCH' => '备份 SHA-256 与文件不一致，不能恢复',
        'FRESH_BACKUP_PENDING_CONFLICT' => '存在不同的未完成恢复，不能覆盖',
        'FRESH_BACKUP_ARCHIVE_TOO_LARGE' => '备份文件超过本模块大小上限',
        'FRESH_BACKUP_EXTERNAL_PENDING' => '存在尚未合入的外部编辑，请先检查工作副本',
        'PRIMARY_EXTERNAL_MISSING' => '尚无外部编辑工作副本，请先选择外部编辑器',
        'PRIMARY_EXTERNAL_METADATA_CONFLICT' => '外部文件头信息有变动，仅支持正文改动；保留双方内容',
        'PRIMARY_EXTERNAL_CHANGED' => '外部编辑在确认后又发生变化，请重新检查',
        'PRIMARY_EXTERNAL_EDITOR_UNAVAILABLE' => '找不到可用的外部编辑器；工作副本已保留',
        'PRIMARY_EXTERNAL_CHANGED_DURING_IMPORT' => '导入期间外部文件再次变化，请重新检查',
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
      final searching = _query.isNotEmpty;
      final raw = searching
          ? await widget.documents.searchPrimaryNotes(
              query: _query, cursor: prior, limit: 10)
          : await widget.documents.listPrimaryNotes(cursor: prior, limit: 10);
      if (!mounted) return;
      if (raw['state'] != (searching
              ? 'file_primary_search_page' : 'file_primary_catalog') ||
          raw['authority'] != 'file' ||
          raw['items'] is! List || raw['hasMore'] is! bool ||
          (searching && (raw['matchMode'] != 'literal_unicode' ||
              raw['scannedThisPage'] is! int ||
              raw['totalCandidates'] is! int ||
              raw['complete'] != !(raw['hasMore'] as bool)))) {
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
          next == prior || (!searching && rows.isEmpty) ||
          (searching && (raw['scannedThisPage'] as int) <= 0))) {
        throw const FormatException('Stale primary-note pagination');
      }
      setState(() {
        if (reset) { _rows.clear(); _scanned = 0; }
        _rows.addAll(rows);
        _hasMore = hasMore;
        _cursor = hasMore ? next as String : null;
        if (searching) _scanned += raw['scannedThisPage'] as int;
        _total = searching ? raw['totalCandidates'] as int
            : raw['total'] is int ? raw['total'] as int : _rows.length;
        _needsGrant = false;
        _busy = false;
      });
    } catch (error) {
      if (mounted) setState(() {
        _rows.clear();
        _cursor = null;
        _total = 0;
        _scanned = 0;
        _hasMore = true;
        _needsGrant = error is PlatformException &&
            const {'UNCONFIGURED', 'PERMISSION_REVOKED', 'READ_ONLY',
              'WORKSPACE_MISSING'}
                .contains(error.code);
        _error = _errorMessage(error);
        _busy = false;
      });
    }
  }

  /// Same UUID/timestamps survive a retry while this editor remains open.
  Future<void> _edit({String? itemId, String? initialTitle, String? initialBody}) async {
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
    final title = TextEditingController(
        text: existing?['title'] as String? ?? initialTitle ?? '');
    final body = TextEditingController(
        text: existing?['body'] as String? ?? initialBody ?? '');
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
                const Text('新笔记正文和版本直接保存到您授权的文件目录，'
                    '不会导入旧版笔记。保存结果不确定时请原样重试，避免重复建立身份。'),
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



  Future<void> _openExternalNote(String itemId) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      final response = await widget.documents.openExternalPrimaryNote(itemId);
      if (response['state'] != 'external_editor_opened') {
        throw const FormatException('External editor was not opened');
      }
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(
        content: Text('已打开外部编辑器选择窗口。编辑完成后返回并检查外部修改；不会自动覆盖笔记。')));
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _inspectExternalNote(String itemId) async {
    if (_busy) return;
    setState(() => _busy = true);
    Map<String, Object?>? observed;
    Map<String, Object?>? current;
    try {
      observed = await widget.documents.inspectExternalPrimaryNote(itemId);
      current = await widget.documents.readPrimaryNote(itemId);
      if (current['state'] != 'file_primary' || current['authority'] != 'file' ||
          observed['itemId'] != itemId || current['itemId'] != itemId ||
          observed['revision'] != current['revision'] ||
          observed['commitSha256'] != current['commitSha256'] ||
          observed['externalSha256'] is! String ||
          observed['externalBody'] is! String ||
          current['body'] is! String ||
          observed['currentBody'] != current['body']) {
        throw const FormatException('Stale external note comparison');
      }
      if (observed['state'] == 'external_in_sync') {
        if (mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(
          content: Text('外部工作副本与当前笔记正文一致，没有需要合入的修改。')));
        return;
      }
      if (observed['state'] != 'external_body_changed') {
        throw const FormatException('Unknown external edit state');
      }
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
      return;
    } finally {
      if (mounted) setState(() => _busy = false);
    }
    if (!mounted) return;
    final comparison = observed!;
    final note = current!;
    final externalText = comparison['externalBody'] as String;
    final internalText = note['body'] as String;
    String preview(String content) =>
        content.length <= 1300 ? content :
            content.substring(0, 1300) + '…（预览截断，原文件未修改）';
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('发现外部 Markdown 正文修改'),
        content: SizedBox(width: 550, child: SingleChildScrollView(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            const Text('以下是正文预览。确认后会追加新的不可变 Markdown 版本，'
                '原笔记和外部工作副本均保留；若版本或文件已变化，拒绝导入。'),
            const SizedBox(height: 12),
            const Text('当前应用正文', style: TextStyle(fontWeight: FontWeight.bold)),
            SelectableText(preview(internalText)),
            const SizedBox(height: 12),
            const Text('外部编辑正文', style: TextStyle(fontWeight: FontWeight.bold)),
            SelectableText(preview(externalText)),
          ]),
        )),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('保留双方，暂不导入')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('将外部正文追加为新版本')),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _busy = true);
    try {
      final metadata = Map<String, Object?>.from(note['metadata'] as Map);
      final priorTime = (metadata['updatedAt'] as int?) ?? 0;
      final now = DateTime.now().toUtc().millisecondsSinceEpoch;
      final written = await widget.documents.importExternalPrimaryNote(
        itemId: itemId,
        expectedRevision: comparison['revision'] as int,
        expectedCommitSha256: comparison['commitSha256'] as String,
        expectedExternalSha256: comparison['externalSha256'] as String,
        updatedAt: now > priorTime ? now : priorTime + 1,
      );
      if (written['state'] != 'file_primary' || written['authority'] != 'file' ||
          written['externalImported'] != true) {
        throw const FormatException('External edit was not committed');
      }
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(const SnackBar(
        content: Text('外部正文已追加为新版本；外部工作副本仍保留。')));
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
    if (mounted) await _load(reset: true);
  }

  Future<void> _exportBackup() async {
    if (_busy) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('导出新版 Markdown 笔记'),
        content: const Text('只备份 Notes/Fresh 中完整校验的笔记与版本文件。'
            'ZIP 将保存到当前工作区 Backups 目录；疑似凭据或不完整数据会阻止导出。'
            '当前不支持附件打包。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('确认导出')),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _busy = true);
    try {
      final result = await widget.documents.exportFreshNotesBackup();
      if (result['state'] != 'fresh_backup_exported' ||
          result['readBackVerified'] != true ||
          result['backupName'] is! String) {
        throw const FormatException('Backup readback was not verified');
      }
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(SnackBar(
        content: Text('已回读验证：' + (result['backupName'] as String) +
          '。请保留 ZIP；恢复到新工作区前，需复制到新工作区 Backups 文件夹。'),
        duration: const Duration(seconds: 8),
      ));
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _switchWorkspace() async {
    if (_busy) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('切换文件工作区'),
        content: const Text('旧工作区中的笔记不会被删除。请先导出并复制 ZIP 备份。'
            '存在其他模块数据或任何未完成写入时将拒绝切换。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('选择新工作区')),
        ],
      ),
    );
    if (confirmed == true && mounted) await _chooseFolder(freshSwitch: true);
  }

  Future<void> _restoreBackup() async {
    if (_busy) return;
    setState(() => _busy = true);
    List<Map<String, Object?>> rows;
    try {
      final response = await widget.documents.listFreshNotesBackups();
      if (response['state'] != 'fresh_backup_catalog' || response['items'] is! List) {
        throw const FormatException('Invalid backup inventory');
      }
      rows = (response['items'] as List)
          .map((e) => Map<String, Object?>.from(e as Map)).toList();
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
      if (mounted) setState(() => _busy = false);
      return;
    }
    if (mounted) setState(() => _busy = false);
    if (!mounted) return;
    final selected = await showDialog<Map<String, Object?>>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('选择当前工作区备份'),
        content: SizedBox(width: 550, child: ListView(
          shrinkWrap: true,
          children: [
            const Text('恢复仅允许写入空的 Notes/Fresh。请将旧工作区导出的 ZIP '
                '复制到新工作区的 Backups 文件夹后在此选择。'),
            if (rows.isEmpty) const Text('Backups 中尚无新版笔记备份。'),
            for (final row in rows)
              ListTile(
                title: Text((row['backupName'] as String?) ?? '未知备份'),
                subtitle: Text(row['state'] == 'verified'
                    ? '已验证 · ' + (row['noteCount']?.toString() ?? '0') + ' 条笔记'
                    : '无效：' + (row['errorCode']?.toString() ?? 'unknown')),
                enabled: row['state'] == 'verified',
                onTap: row['state'] == 'verified'
                    ? () => Navigator.pop(dialogContext, row) : null,
              ),
          ],
        )),
        actions: [TextButton(
          onPressed: () => Navigator.pop(dialogContext),
          child: const Text('取消'),
        )],
      ),
    );
    if (selected == null || !mounted) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('确认恢复到空工作区'),
        content: const Text('执行前会验证 ZIP 内容、完整版本链和 SHA-256。'
            '目标非空、权限撤销或已有冲突文件时不会覆盖。'
            '中断后请使用相同 ZIP 原样重试。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
              child: const Text('确认恢复')),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _busy = true);
    try {
      final result = await widget.documents.restoreFreshNotesBackup(
        backupName: selected['backupName'] as String,
        archiveSha256: selected['archiveSha256'] as String);
      if (result['state'] != 'fresh_backup_restored_verified' ||
          result['authority'] != 'file' || result['readBackVerified'] != true) {
        throw const FormatException('Notes restore was not verified');
      }
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('恢复校验完成：' +
            (result['noteCount']?.toString() ?? '0') + ' 条新版 Markdown 笔记。')));
      // Refresh only after the pending state has been cleared.
    } catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(_errorMessage(error))));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
    if (mounted) await _load(reset: true);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('备忘录 · Markdown'),
      actions: [
        PopupMenuButton<String>(
          tooltip: '笔记备份与工作区',
          onSelected: (value) {
            if (value == 'export') _exportBackup();
            if (value == 'restore') _restoreBackup();
            if (value == 'switch') _switchWorkspace();
          },
          enabled: !_busy,
          itemBuilder: (_) => const [
            PopupMenuItem(value: 'export', child: Text('导出并验证 ZIP 备份')),
            PopupMenuItem(value: 'restore', child: Text('从 ZIP 恢复到空工作区')),
            PopupMenuItem(value: 'switch', child: Text('切换文件工作区')),
          ],
        ),
        IconButton(
          tooltip: '重新扫描文件',
          icon: const Icon(Icons.refresh),
          onPressed: _busy ? null : () => _load(reset: true),
        ),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _busy || _needsGrant ? null : () => _edit(),
      icon: const Icon(Icons.add),
      label: const Text('新建文件笔记'),
    ),
    body: SafeArea(child: ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 90),
      children: [
        const Text('备忘录从全新文件创建；旧 Room 笔记不会在这里显示。'
            '文件、版本和标签保存在您授权的 OmniFlow 工作区。'),
        const SizedBox(height: 12),
        if (widget.draftTitle != null && widget.draftBody != null)
          Card(child: ListTile(
            leading: const Icon(Icons.rss_feed_outlined),
            title: const Text('待保存的外部链接 / 摘录'),
            subtitle: const Text('点击打开文件笔记编辑器确认；未保存前不写入任何数据库或文件。'),
            trailing: const Icon(Icons.chevron_right),
            onTap: _busy || _needsGrant ? null : () => _edit(
              initialTitle: widget.draftTitle,
              initialBody: widget.draftBody,
            ),
          )),
        if (_needsGrant)
          Card(child: Padding(
            padding: const EdgeInsets.all(12),
            child: Column(crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('需要文件工作区授权'),
                const SizedBox(height: 6),
                const Text('请选择 Documents 中的 OmniFlow 文件夹，'
                    '或其他您信任的可写文件夹。选择器返回后可重新扫描。'),
                const SizedBox(height: 10),
                FilledButton.icon(
                  onPressed: _busy ? null : _chooseFolder,
                  icon: const Icon(Icons.folder_open_outlined),
                  label: const Text('选择文件夹'),
                ),
              ],
            ),
          )),
        const SizedBox(height: 12),
        TextField(
          controller: _search,
          enabled: !_busy && !_needsGrant,
          maxLength: 128,
          onSubmitted: (_) => _searchNow(),
          textInputAction: TextInputAction.search,
          decoration: InputDecoration(
            labelText: '在新文件笔记中搜索标题、正文和标签',
            border: const OutlineInputBorder(),
            prefixIcon: const Icon(Icons.search),
            suffixIcon: IconButton(
              tooltip: '搜索新文件笔记',
              onPressed: _busy || _needsGrant ? null : _searchNow,
              icon: const Icon(Icons.arrow_forward),
            ),
          ),
        ),
        if (_query.isNotEmpty) ...[
          Text('正在按原文字词查找“$_query”'
              '（不包含旧 Room；拼音检索尚未接入）。'),
          const SizedBox(height: 4),
          Text('已检查 $_scanned / $_total 条新文件笔记，'
              '找到 ${_rows.length} 条。'
              '${_hasMore ? '结果尚未完整。' : '本次文件查询已完成。'}'),
        ] else
          Text('文件笔记：已读取 ${_rows.length} / $_total'),
        if (_busy) const LinearProgressIndicator(),
        if (_error != null)
          Padding(padding: const EdgeInsets.symmetric(vertical: 12),
            child: Text(_error!, style: TextStyle(
              color: Theme.of(context).colorScheme.error))),
        if (_rows.isEmpty && !_busy && _error == null && !_needsGrant)
          ListTile(title: Text(
              _query.isEmpty ? '尚无文件优先笔记'
                  : _hasMore ? '当前批次没有匹配项，可以继续查找'
                  : '未找到匹配的新文件笔记')),
        for (final row in _rows)
          ListTile(
            key: ValueKey(row['itemId']),
            leading: const Icon(Icons.description_outlined),
            title: Text(row['title'] as String),
            subtitle: Text([
              if (_query.isNotEmpty &&
                  row['snippet'] is String &&
                  (row['snippet'] as String).trim().isNotEmpty)
                row['snippet'] as String,
              '版本 ${row['revision']} · '
                  '${row['archived'] == true ? '已归档' : '未归档'}',
            ].join('\n'), maxLines: 3, overflow: TextOverflow.ellipsis),
            trailing: PopupMenuButton<String>(
              tooltip: '笔记操作',
              enabled: !_busy,
              onSelected: (action) {
                final id = row['itemId'] as String;
                if (action == 'edit') _edit(itemId: id);
                if (action == 'external') _openExternalNote(id);
                if (action == 'review') _inspectExternalNote(id);
              },
              itemBuilder: (_) => const [
                PopupMenuItem(value: 'edit', child: Text('应用内编辑')),
                PopupMenuItem(value: 'external', child: Text('用外部编辑器打开工作副本')),
                PopupMenuItem(value: 'review', child: Text('检查并处理外部修改')),
              ],
            ),
            onTap: _busy ? null : () => _edit(itemId: row['itemId'] as String),
          ),
        if (_hasMore && !_needsGrant)
          TextButton(
            onPressed: _busy ? null : () => _load(),
            child: Text(_query.isEmpty
                ? '加载更多文件笔记'
                : '继续搜索下一批文件（最多10条）'),
          ),
      ],
    )),
  );
}
