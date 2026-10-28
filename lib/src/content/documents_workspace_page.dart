import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'content_client.dart';
import 'documents_workspace_client.dart';
import 'workspace_recovery_page.dart';
import 'primary_markdown_notes_page.dart';
import 'portable_notes_catalog_page.dart';
import 'workspace_group_page.dart';

/// Explicit grant -> select existing B05 note -> SAF Markdown/TXT write.
class DocumentsWorkspacePage extends StatefulWidget {
  const DocumentsWorkspacePage({super.key, required this.client,
    this.documents = const DocumentsWorkspaceClient()});
  final ContentClient client;
  final DocumentsWorkspaceClient documents;

  @override
  State<DocumentsWorkspacePage> createState() => _DocumentsWorkspacePageState();
}

class _DocumentsWorkspacePageState extends State<DocumentsWorkspacePage>
    with WidgetsBindingObserver {
  Map<String, Object?> _status = const {'state': 'unconfigured'};
  final List<Map<String, Object?>> _notes = [];
  String? _nextCursor;
  bool _hasMore = false, _busy = false, _loadingMore = false;
  String? _error;
  String? _batchCursor;
  bool _batchArchived = false, _batchFinished = false;
  int _batchVisited = 0, _batchStaged = 0, _batchFailures = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      final status = await widget.documents.status();
      final page = await widget.client.list(kind: 'note', limit: 30);
      if (!mounted) return;
      setState(() {
        _status = status;
        _notes..clear()..addAll(page.items);
        _nextCursor = page.nextCursor;
        _hasMore = page.hasMore;
      });
    } catch (error) {
      if (mounted) setState(() => _error = _message(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _more() async {
    if (_loadingMore || !_hasMore || _nextCursor == null) return;
    setState(() => _loadingMore = true);
    try {
      final page = await widget.client.list(
        kind: 'note', limit: 30, cursor: _nextCursor);
      if (!mounted) return;
      setState(() {
        _notes.addAll(page.items);
        _nextCursor = page.nextCursor;
        _hasMore = page.hasMore;
      });
    } catch (error) {
      if (mounted) setState(() => _error = _message(error));
    } finally {
      if (mounted) setState(() => _loadingMore = false);
    }
  }

  String _message(Object error) {
    if (error is PlatformException) {
      return switch (error.code) {
        'UNCONFIGURED' => '尚未授权用户文件夹',
        'PERMISSION_REVOKED' => '目录授权已撤销，请重新授权',
        'READ_ONLY' => '目录不可写',
        'WORKSPACE_MISSING' || 'FILE_MISSING' => '目录或文件被移动/删除，内容库未删除',
        'EXTERNAL_EDIT_CONFLICT' => '外部文件内容已修改，拒绝自动覆盖',
        'FILE_CONFLICT' => '同名文件已存在，拒绝覆盖',
        'FORMAT_CHANGE_REQUIRED' => '格式已变化，不能靠重命名进行 .md/.txt 转换',
        'STALE_REVISION' || 'REVISION_PAYLOAD_CONFLICT' =>
          '数据库版本不一致，请刷新再操作',
        'SOURCE_BODY_CHANGED' => '源正文哈希与当前内容不一致，拒绝生成候选',
        'MIGRATION_PENDING_RECOVERY' => '前次迁移仍待恢复，请先核对候选文件',
        'MIGRATION_SOURCE_STALE' => '源笔记已修改或无法核对，禁止恢复旧候选',
        'MIGRATION_PENDING_CONFLICT' => '待恢复的候选文件内容已变化，拒绝自动认领',
        'MIGRATION_BASE_MISSING' => '先前候选文件不见了，旧数据库未变更',
        'MIGRATION_BASE_CONFLICT' => '先前候选已被外部修改，拒绝覆盖迁移记录',
        'INVALID_PROJECTION' => '本地迁移状态损坏，已停止写入；请保留原文件',
        'INVALID_METADATA' => '笔记元数据缺失或格式不受支持；拒绝生成不完整候选',
        'INVALID_PORTABLE_NOTE' => 'Markdown 文件格式或正文校验异常，不能恢复',
        'PORTABLE_FILE_CHANGED' => '文件内容与名称哈希不一致，拒绝自动读取',
        'PORTABLE_REVISION_CONFLICT' => '同一修订存在多个文件版本，需要人工处理',
        'PORTABLE_SCHEMA_INCOMPLETE' => '当前最高修订只有旧版不完整候选，不能恢复全部元数据',
        'PORTABLE_IDENTITY_CONFLICT' => 'Markdown 内部身份与文件名不一致',
        'MIGRATION_NOT_STAGED' => '还没有完成迁移候选登记',
        'ATTESTATION_REVISION_CONFLICT' => '同一修订存在不同的校验凭据，需人工检查',
        'ATTESTATION_CONFLICT' => '文件校验凭据被修改或损坏，不能自动认定为有效',
        'ATTESTATION_REQUIRED' => '请先生成并核对 Markdown 文件的校验凭据',
        'COMMIT_CHAIN_CONFLICT' => '候选版本链断裂或出现分叉，已停止自动选取版本',
        'COMMIT_HISTORY_LIMIT' => '候选历史已达到单篇版本上限，请使用专门的历史归档流程',
        'COMMIT_CANDIDATE_MISSING' => '已登记的候选版本文件不存在',
        'COMMIT_CANDIDATE_CHANGED' => '候选版本文件哈希或正文已发生变化',
        'COMMIT_REVISION_CONFLICT' => '新版本修订号没有向前推进，无法追加',
        'COMMIT_MARKER_CONFLICT' => '已存在不同的版本提交标记，不允许覆盖',
        'COMMIT_PENDING_CONFLICT' => '有未恢复且不一致的版本提交意图',
        'COMMIT_CHANGED_DURING_WRITE' => '写入期间版本链发生变化，需人工核对',
        'MIGRATION_REQUIRED' => '已有文件尚未迁移，不能直接更换存储位置',
        'WRITE_UNCERTAIN' => '写入未确认，先检查文件管理器中的版本',
        _ => '文件操作失败：' + error.code,
      };
    }
    return '操作未完成：' + error.runtimeType.toString();
  }

  void _notice(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _choose() async {
    try { await widget.documents.chooseTree(); }
    catch (error) { _notice(_message(error)); }
  }

  Future<void> _publish(String itemId) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    ContentEntry? note;
    try {
      note = await widget.client.get(itemId);
      if (note.kind != 'note') throw const FormatException('Expected note');
      if (_status['state'] != 'available') {
        _notice('请先授权可写目录');
        return;
      }
      final saved = await widget.documents.publishNote(
        itemId: note.itemId, revision: note.revision,
        format: note.bodyFormat, body: note.body);
      _notice('已保存：Notes/' + (saved['name'] as String? ?? ''));
    } on PlatformException catch (error) {
      if (note != null && error.code == 'EXTERNAL_EDIT_CONFLICT') {
        await _reviewConflict(note);
      } else if (note != null && const [
        'FILE_CONFLICT', 'FORMAT_CHANGE_REQUIRED', 'FILE_MISSING'
      ].contains(error.code)) {
        await _offerCopy(note, _message(error));
      } else {
        _notice(_message(error));
      }
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) {
        try { _status = await widget.documents.status(); } catch (_) {}
        if (mounted) setState(() => _busy = false);
      }
    }
  }

  /// The source is read afresh for every candidate; only allow note snapshots
  /// with complete B05 metadata. No Room write or authoritative cutover.
  Map<String, Object?> _migrationMetadata(ContentEntry note) {
    final f = note.fields;
    return <String, Object?>{
      'kind': note.kind,
      'bodyFormat': note.bodyFormat,
      'createdAt': f['createdAt'],
      'updatedAt': f['updatedAt'],
      'archivedAt': f['archivedAt'],
      'readAt': f['readAt'],
      'favorite': note.favorite,
      'inboxPending': note.inboxPending,
      'sourceLabel': f['sourceLabel'] ?? '',
      'originUrl': f['originUrl'],
      'tags': note.tags,
      'sources': f['sources'],
      'relations': f['relations'],
    };
  }

  Future<Map<String, Object?>> _stageSnapshot(String itemId) async {
    final note = await widget.client.get(itemId);
    if (note.kind != 'note') throw const FormatException('Expected B05 note');
    return widget.documents.stageNoteMigration(
      itemId: note.itemId, revision: note.revision,
      title: note.title, body: note.body,
      expectedBodyHash: note.fields['bodyHash'] as String?,
      metadata: _migrationMetadata(note),
    );
  }

  /// Explicit individual staging; the original Room content remains primary.
  Future<void> _stage(String itemId) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      if (_status['state'] != 'available') {
        _notice('请先授权可写目录');
        return;
      }
      final result = await _stageSnapshot(itemId);
      _notice('已生成 Markdown 快照：Notes/' +
          (result['name'] as String? ?? '') + '；Room 尚未切换主存储');
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) {
        try { _status = await widget.documents.status(); } catch (_) {}
        if (mounted) setState(() => _busy = false);
      }
    }
  }

  /// Work on a bounded page, not an unbounded SAF scan or background job.
  /// Archived notes are a separate second pass. Re-running is idempotent for
  /// identical snapshots; failures are reported rather than silently skipped.
  Future<void> _stageBatch() async {
    if (_busy || _batchFinished) return;
    if (_status['state'] != 'available') {
      _notice('请先授权可写目录');
      return;
    }
    if (_batchVisited == 0) {
      final approved = await showDialog<bool>(context: context,
        builder: (dialog) => AlertDialog(
          title: const Text('批量生成 Markdown 迁移候选'),
          content: const Text('每次最多处理 20 条，会分别读取当前笔记并保存含来源关系的开放文件。'
              '不会删除或切换旧数据库；文件可能包含私人标签和来源链接。'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dialog, false),
                child: const Text('取消')),
            FilledButton(onPressed: () => Navigator.pop(dialog, true),
                child: const Text('继续')),
          ],
        ),
      ) ?? false;
      if (!approved || !mounted) return;
    }
    setState(() { _busy = true; _error = null; });
    var successful = 0, failed = 0;
    try {
      final page = await widget.client.list(kind: 'note', limit: 20,
          archivedOnly: _batchArchived, cursor: _batchCursor);
      if (page.hasMore && (page.nextCursor == null ||
          page.nextCursor == _batchCursor)) {
        throw const FormatException('Invalid or stalled note migration cursor');
      }
      for (final entry in page.items) {
        final id = entry['itemId'] as String?;
        if (id == null) { failed++; continue; }
        try {
          await _stageSnapshot(id);
          successful++;
        } catch (_) {
          failed++;
        }
      }
      if (page.hasMore) {
        _batchCursor = page.nextCursor;
      } else if (!_batchArchived) {
        _batchArchived = true;
        _batchCursor = null;
      } else {
        _batchFinished = true;
        _batchCursor = null;
      }
      _batchVisited += page.items.length;
      _batchStaged += successful;
      _batchFailures += failed;
      _notice('本批成功 $successful、失败 $failed；累计候选 $_batchStaged、失败 $_batchFailures。'
          + (_batchFinished ? '扫描结束；失败项需逐条检查' : '可继续下一批'));
    } catch (error) {
      _notice('批量迁移暂停：' + _message(error) + '；未清理任何 Room 数据');
    } finally {
      if (mounted) {
        try { _status = await widget.documents.status(); } catch (_) {}
        if (mounted) setState(() => _busy = false);
      }
    }
  }

  Future<void> _inspectMigration(String itemId) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      // Read the current Room source before inspecting the file. A verified
      // staged hash is not proof that the B05 source is still the same version.
      int? revision;
      String? sourceHash;
      try {
        final note = await widget.client.get(itemId);
        if (note.kind == 'note') {
          revision = note.revision;
          sourceHash = note.fields['bodyHash'] as String?;
        }
      } catch (_) {
        // A missing/deleted Room source is explicitly unverified, not current.
      }
      final result = await widget.documents.inspectNoteMigration(
        itemId, currentRevision: revision, currentBodyHash: sourceHash);
      final candidates = await widget.documents.scanNoteMigrationCandidates(itemId);
      if (!mounted) return;
      final state = result['state'] as String? ?? 'unknown';
      final source = result['sourceState'] as String? ?? 'unverified';
      final orphans = candidates['untrackedCount'] as int? ?? 0;
      final base = switch (state) {
        'verified' => '候选文件哈希一致，但仍未切换 Markdown 主存储',
        'pending_verified' => '候选文件已写入但提交记录待恢复；可用原源数据重新生成候选以恢复',
        'pending_missing' => '迁移意图已记录，但未找到候选文件；请核对后重试',
        'pending_conflict' => '中断候选文件哈希不符，拒绝自动覆盖',
        'conflict' => '候选文件被外部修改，请保留两侧版本',
        'missing' => '已记录的迁移文件被移动或删除；Room 未删除',
        'not_staged' => '尚未登记有效候选文件',
        _ => '迁移候选状态：' + state,
      };
      final sourceNotice = source == 'changed'
          ? '；Room 正文或修订已变化，候选已过期'
          : source == 'current' ? '；Room 版本一致' : '；Room 最新版本尚未验证';
      final orphanNotice = orphans > 0
          ? '；另发现 $orphans 个未登记候选文件，请勿手动覆盖' : '';
      _notice(base + sourceNotice + orphanNotice);
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _previewPortable(String itemId) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      // Works without an available Room index or original record.
      final note = await widget.documents.previewPortableNote(itemId);
      if (!mounted) return;
      if (note['state'] == 'not_found') {
        _notice('未发现此笔记的 Markdown 候选文件');
        return;
      }
      final metadata = Map<String, Object?>.from(note['metadata'] as Map);
      final tags = (metadata['tags'] as List?)?.join('、') ?? '';
      final links = (metadata['sources'] as List?)?.length ?? 0;
      final relations = (metadata['relations'] as List?)?.length ?? 0;
      final title = note['title'] as String? ?? '未命名';
      final body = note['body'] as String? ?? '';
      await showDialog<void>(context: context,
        builder: (dialog) => AlertDialog(
          title: Text('文件独立读取：$title'),
          content: SizedBox(width: 520, height: 410,
            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Text(note['candidateHead'] == true
                  ? '已按可携带版本链读取；仅为候选记录，Room 仍为主存储'
                  : note['attested'] == true
                      ? '文件及独立校验凭据一致；仍未切换主存储'
                      : '已从文件读取内容；尚无校验凭据，也未切换主存储'),
              const SizedBox(height: 8),
              Text('版本 ${note['revision']} · 标签：$tags · 来源 $links · 关联 $relations'),
              const Divider(),
              Expanded(child: SingleChildScrollView(
                child: SelectableText(body))),
            ]),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dialog), child: const Text('关闭')),
          ],
        ),
      );
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _attestPortable(String itemId) async {
    if (_busy) return;
    final consent = await showDialog<bool>(context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('生成可携带的文件校验凭据'),
        content: const Text('将读取当前 Room 版本、完整 Markdown 与来源元数据，'
            '在用户目录生成 JSON 校验凭据。仅确认候选完整，不会启用文件主存储。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('校验并生成')),
        ],
      ),
    ) ?? false;
    if (!consent || !mounted) return;
    setState(() { _busy = true; _error = null; });
    try {
      final current = await widget.client.get(itemId);
      if (current.kind != 'note') throw const FormatException('Expected note');
      final hash = current.fields['bodyHash'] as String?;
      if (hash == null) throw const FormatException('Missing B05 hash');
      final receipt = await widget.documents.attestNoteCandidate(
        itemId, currentRevision: current.revision, currentBodyHash: hash);
      _notice('文件校验凭据已保存：' + (receipt['file'] as String? ?? '') +
          '；尚未切换 Markdown 主存储');
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _commitCandidateHead(String itemId) async {
    if (_busy) return;
    final approved = await showDialog<bool>(context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('登记 Markdown 候选版本'),
        content: const Text('仅在候选文件、校验凭据和当前 Room 版本完全一致时，'
            '追加不可覆盖的 JSON 版本记录。出现同代冲突会停止。'
            '这不会切换真正的笔记主存储，也不能代替备份。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('检查并登记')),
        ],
      ),
    ) ?? false;
    if (!approved || !mounted) return;
    setState(() { _busy = true; _error = null; });
    try {
      final current = await widget.client.get(itemId);
      if (current.kind != 'note') throw const FormatException('Expected note');
      final hash = current.fields['bodyHash'] as String?;
      if (hash == null) throw const FormatException('Missing B05 hash');
      final result = await widget.documents.commitNoteCandidate(
        itemId, currentRevision: current.revision, currentBodyHash: hash);
      _notice('已登记候选版本第 ${result['generation']} 代；'
          'Room 仍为实际主存储，不会自动修改笔记');
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) {
        try { _status = await widget.documents.status(); } catch (_) {}
        if (mounted) setState(() => _busy = false);
      }
    }
  }

  Future<void> _inspectCandidateHead(String itemId) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      // Portable verification uses SAF only; no Room call is required.
      final result = await widget.documents.inspectCandidateCommit(itemId);
      final state = result['state'] as String? ?? 'unknown';
      _notice(state == 'candidate_head_only'
          ? '候选链第 ${result['generation']} 代、Room 来源修订 '
              '${result['revision']}：文件完整。尚未切换主存储。'
          : '未发现已登记的候选版本链；原 Room 笔记保持不变');
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _recoverMigration(String itemId) async {
    if (_busy) return;
    final approve = await showDialog<bool>(context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('恢复中断的迁移记录'),
        content: const Text('只会在当前 Room 修订与正文哈希一致、文件完整时补写候选映射；'
            '不会改写 Markdown 或切换笔记主存储。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('核对并恢复')),
        ],
      ),
    ) ?? false;
    if (!approve || !mounted) return;
    setState(() { _busy = true; _error = null; });
    try {
      final source = await widget.client.get(itemId);
      if (source.kind != 'note') throw const FormatException('Expected note');
      final hash = source.fields['bodyHash'] as String?;
      if (hash == null) throw const FormatException('Missing Room body hash');
      final response = await widget.documents.recoverStagedNoteMigration(
        itemId, currentRevision: source.revision, currentBodyHash: hash);
      final state = response['state'];
      _notice(state == 'candidate_only'
          ? '已恢复候选文件映射；旧 Room 笔记仍是主存储'
          : '恢复状态：$state；请核对文件');
    } catch (error) {
      _notice(_message(error));
    } finally {
      if (mounted) {
        try { _status = await widget.documents.status(); } catch (_) {}
        if (mounted) setState(() => _busy = false);
      }
    }
  }

  Future<void> _offerCopy(ContentEntry note, String reason) async {
    if (!mounted) return;
    final choice = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('文件存在冲突'),
        content: Text(reason + '\n原笔记和文件均保留。可以另存副本，不修改原映射。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false),
              child: const Text('保留原文件')),
          TextButton(onPressed: () => Navigator.pop(dialog, true),
              child: const Text('另存副本')),
        ],
      ),
    );
    if (choice == true) await _copy(note);
  }

  Future<void> _copy(ContentEntry note) async {
    try {
      final saved = await widget.documents.publishCopy(
        itemId: note.itemId, format: note.bodyFormat, body: note.body);
      _notice('已另存：Notes/' + (saved['name'] as String? ?? ''));
    } catch (error) { _notice(_message(error)); }
  }

  Future<void> _reviewConflict(ContentEntry note) async {
    late final Map<String, Object?> actual;
    try { actual = await widget.documents.inspectNote(note.itemId); }
    catch (error) { _notice(_message(error)); return; }
    if (!mounted) return;
    final body = actual['text'] as String? ?? '';
    final preview = body.length > 3200
        ? body.substring(0, 3200) + '\n…（预览截断，导入仍使用全文）' : body;
    final choice = await showDialog<String>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('外部文件已更改'),
        content: SizedBox(
          width: 460,
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            Text('文件：' + (actual['name'] as String? ?? '') +
                '\n与上次写入的哈希不一致，以下是外部正文预览：'),
            const SizedBox(height: 12),
            SizedBox(height: 190,
              child: SingleChildScrollView(child: SelectableText(preview))),
          ]),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, 'keep'),
              child: const Text('两端不动')),
          TextButton(onPressed: () => Navigator.pop(dialog, 'import'),
              child: const Text('导入为新笔记')),
          TextButton(onPressed: () => Navigator.pop(dialog, 'copy'),
              child: const Text('另存数据库版')),
        ],
      ),
    );
    if (choice == 'copy') await _copy(note);
    if (choice == 'import') {
      if (body.trim().isEmpty) {
        _notice('外部文件为空，不能导入为有效笔记'); return;
      }
      try {
        final title = note.title.length > 250
            ? note.title.substring(0, 250) : note.title;
        final saved = await widget.client.create(
          content: {
            'kind': 'note', 'title': title + '（外部导入）',
            'body': body, 'bodyFormat': actual['format'] ?? note.bodyFormat,
            'bodyState': 'user_authored', 'bodyCoverage': 'full',
            'tags': note.tags,
          },
          idempotencyKey: ContentClient.newIdempotencyKey(),
        );
        _notice('已导入为新笔记：' + saved.itemId);
      } catch (error) {
        _notice('导入未完成：' + _message(error) + '；外部文件未更改');
      }
    }
  }

  /// On-demand non-destructive recovery for old Notes/ migration candidates.
  Future<void> _reviewOrphanCandidates(String id) async {
    if (_busy) return;
    setState(() { _busy = true; _error = null; });
    try {
      final inventory = await widget.documents.scanNoteMigrationCandidates(id);
      final names = (inventory['untrackedNames'] as List?)
          ?.whereType<String>().toList() ?? <String>[];
      if (!mounted) return;
      if (names.isEmpty) {
        _notice('没有发现未登记的 Markdown 候选');
        return;
      }
      final selected = await showDialog<String>(
        context: context,
        builder: (dialog) => SimpleDialog(
          title: const Text('选择需要保全的候选'),
          children: [
            for (final name in names)
              SimpleDialogOption(
                onPressed: () => Navigator.pop(dialog, name),
                child: Text(name, maxLines: 2, overflow: TextOverflow.ellipsis),
              ),
          ],
        ),
      );
      if (!mounted || selected == null) return;
      final report = await widget.documents.inspectNoteOrphan(id, selected);
      final hash = report['observedSha256'];
      if (hash is! String || hash.length != 64) {
        _notice('不能验证文件的完整 SHA-256，保全未开始');
        return;
      }
      if (!mounted) return;
      final yes = await showDialog<bool>(
        context: context,
        builder: (dialog) => AlertDialog(
          title: const Text('确认保全而非合并'),
          content: Text('候选文件：' + selected + '\nSHA-256：' + hash +
              '\n仅创建经过回读核验的独立副本，不覆盖、移动、'
              '删除原文件，也不修改旧 Room 数据或激活文件权威。' +
              (inventory['truncated'] == true
                  ? '\n仍有未显示的候选，请后续继续核对。' : '')),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(dialog, false),
              child: const Text('取消'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(dialog, true),
              child: const Text('确认保全'),
            ),
          ],
        ),
      );
      if (yes != true || !mounted) return;
      final result = await widget.documents.preserveNoteOrphan(
        id, selected, expectedObservedSha256: hash, confirmed: true,
      );
      _notice(result['state'] == 'evidence_preserved'
          ? '保全副本已回读验证；原件保留，冲突仍未解决。'
          : '未确认保全成功；原件保留。');
    } catch (error) {
      _notice('候选保全未完成：' + _message(error) + '；原件保留。');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final state = _status['state'] as String? ?? 'unconfigured';
    final ready = state == 'available';
    return Scaffold(
      appBar: AppBar(
        title: const Text('用户文件'),
        actions: [
          IconButton(tooltip: '刷新', icon: const Icon(Icons.refresh),
              onPressed: _busy ? null : _refresh),
        ],
      ),
      body: SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          const Text('Markdown 主存储正在迁移：当前候选文件不是权威数据。'
              '文件包含标题、标签、来源链接及引用信息，授权目录中的其他文件应用可能读取。'
              '旧 Room 数据库会保留，不能将候选文件当作已完成备份。'),
          const SizedBox(height: 12),
          ListTile(
            leading: Icon(ready ? Icons.folder_open : Icons.folder_off_outlined),
            title: Text(ready ? '已授权：' +
                (_status['location'] as String? ?? 'OmniFlow/Notes')
                : '当前状态：' + state),
            subtitle: Text('已映射 ' + (_status['exportedCount'] ?? 0).toString() +
                ' 条，待确认 ' + (_status['pendingCount'] ?? 0).toString() +
                ' 条；迁移候选 ' + (_status['migrationCandidates'] ?? 0).toString() +
                 ' 条，迁移待恢复 ' + (_status['migrationPending'] ?? 0).toString() +
                 ' 条，版本提交待恢复 ' +
                 (_status['candidateCommitPending'] ?? 0).toString() +
                 ' 条，孤儿保全待恢复 ' +
                 (_status['noteOrphanPreservePending'] ?? 0).toString() +
                 ' 条。目录以实际授权为准。'),
          ),
          FilledButton.icon(
            onPressed: _busy ? null : _choose,
            icon: const Icon(Icons.create_new_folder_outlined),
            label: Text(ready ? '选择其他文件夹（已有文件需先迁移）' : '授权用户目录'),
          ),
          const SizedBox(height: 10),
          const Text('将创建或复用 OmniFlow/Notes、Tasks、Exports、Attachments、'
              'Backups；更换位置时不会自动移动或删除旧文件。'),
          const SizedBox(height: 16),
          OutlinedButton.icon(
            onPressed: _busy ? null : () => Navigator.of(context).push(
              MaterialPageRoute<void>(builder: (_) =>
                PortableNotesCatalogPage(documents: widget.documents))),
            icon: const Icon(Icons.folder_open),
            label: const Text('从 Markdown 文件独立浏览（只读）'),
          ),
          const SizedBox(height: 8),
          OutlinedButton.icon(
            onPressed: _busy || !ready ? null : () => Navigator.of(context).push(
              MaterialPageRoute<void>(builder: (_) =>
                PrimaryMarkdownNotesPage(documents: widget.documents))),
            icon: const Icon(Icons.edit_note),
            label: const Text('新建和编辑文件优先笔记（独立工作区）'),
          ),
          const SizedBox(height: 8),
          OutlinedButton.icon(
            onPressed: _busy ? null : () => Navigator.of(context).push(
              MaterialPageRoute<void>(builder: (_) => const WorkspaceRecoveryPage())),
            icon: const Icon(Icons.build_circle_outlined),
            label: const Text('高级：冲突证据、孤儿文件与历史恢复'),
          ),
          const Text('恢复候选文件不代表文件主存储已切换。'),
          const SizedBox(height: 20),
          Text('从内容库选择备忘录', style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 8),
          OutlinedButton.icon(
            onPressed: _busy || !ready || _batchFinished ? null : _stageBatch,
            icon: const Icon(Icons.playlist_add_check),
            label: Text(_batchFinished
                ? '候选扫描结束：$_batchStaged 成功，$_batchFailures 失败'
                : '生成下一批候选（最多20条，含归档）'),
          ),
          if (_batchFinished) TextButton(
            onPressed: _busy ? null : () => setState(() {
              _batchCursor = null;
              _batchArchived = false;
              _batchFinished = false;
              _batchVisited = 0;
              _batchStaged = 0;
              _batchFailures = 0;
            }),
            child: const Text('重新扫描未归档与已归档笔记'),
          ),
          if (_error != null) Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Text(_error!, style:
                TextStyle(color: Theme.of(context).colorScheme.error)),
          ),
          if (_busy) const Center(child: CircularProgressIndicator()),
          if (_notes.isEmpty && !_busy) const Padding(
            padding: EdgeInsets.all(16),
            child: Text('内容库没有笔记，请先创建 Markdown 或纯文本备忘录。')),
          for (final note in _notes)
            ListTile(
              leading: const Icon(Icons.description_outlined),
              title: Text(note['title'] as String? ?? '未命名'),
              subtitle: const Text('文件导出不修改数据库'),
              trailing: PopupMenuButton<String>(
                tooltip: '备忘录文件操作',
                enabled: !_busy && note['itemId'] is String,
                onSelected: (action) {
                  final id = note['itemId'] as String;
                  if (action == 'stage') _stage(id);
                  if (action == 'inspect') _inspectMigration(id);
                  if (action == 'preview') _previewPortable(id);
                  if (action == 'attest') _attestPortable(id);
                  if (action == 'commit') _commitCandidateHead(id);
                  if (action == 'history') _inspectCandidateHead(id);
                  if (action == 'recover') _recoverMigration(id);
                  if (action == 'orphan') _reviewOrphanCandidates(id);
                  if (action == 'export') _publish(id);
                  if (action == 'group') Navigator.of(context).push<void>(MaterialPageRoute<void>(
                    builder: (_) => WorkspaceGroupPage(nativeId: id, title: note['title'] as String? ?? '未命名')));
                },
                itemBuilder: (_) => [
                  PopupMenuItem(value: 'group', enabled: ready,
                      child: const Text('成组副本与 ZIP 恢复试点')),
                  PopupMenuItem(value: 'stage', enabled: ready,
                      child: const Text('生成迁移候选')),
                  const PopupMenuItem(value: 'inspect',
                      child: Text('核对候选文件')),
                  const PopupMenuItem(value: 'preview',
                      child: Text('从 Markdown 独立读取')),
                  PopupMenuItem(value: 'attest', enabled: ready,
                      child: const Text('生成校验凭据')),
                  PopupMenuItem(value: 'commit', enabled: ready,
                      child: const Text('登记候选版本链')),
                  const PopupMenuItem(value: 'history',
                      child: Text('核对候选版本链')),
                  PopupMenuItem(value: 'recover', enabled: ready,
                      child: const Text('恢复中断登记')),
                  const PopupMenuItem(value: 'orphan',
                      child: Text('查看并保全孤儿候选')),
                  PopupMenuItem(value: 'export', enabled: ready,
                      child: const Text('另存 Markdown/TXT')),
                ],
              ),
            ),
          if (_hasMore) TextButton(
            onPressed: _busy || _loadingMore ? null : _more,
            child: Text(_loadingMore ? '读取中…' : '加载更多'),
          ),
        ],
      )),
    );
  }
}
