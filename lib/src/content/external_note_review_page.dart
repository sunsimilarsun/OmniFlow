import 'package:flutter/services.dart';
import 'dart:convert';
import 'package:flutter/material.dart';
import '../storage/backup_digest.dart';
import 'content_client.dart';
import 'documents_workspace_client.dart';

/// D1c: preserve first, compare second, explicitly import a NEW note only.
class ExternalNoteReviewPage extends StatefulWidget {
  const ExternalNoteReviewPage({super.key, required this.itemId, required this.title,
    required this.documents, required this.client});
  final String itemId, title;
  final DocumentsWorkspaceClient documents;
  final ContentClient client;
  @override
  State<ExternalNoteReviewPage> createState() => _ExternalNoteReviewPageState();
}
class _ExternalNoteReviewPageState extends State<ExternalNoteReviewPage> {
  Map<String, Object?>? _observation, _review;
  String? _error, _createdId;
  bool _busy = true;

  @override
  void initState() { super.initState(); _run(_observe); }

  String _explain(Object error) {
    if (error is PlatformException) {
      return switch (error.code) {
        'PERMISSION_REVOKED' => '文件夹权限已经失效，请重新授权后核验。',
        'EXTERNAL_SOURCE_DRIFT' => '原始外部文件再次变化；旧快照已保留，请重新检查并保全新版本。',
        'EXTERNAL_SNAPSHOT_CHANGED' => '保全的文件校验失败，禁止导入。',
        'EXTERNAL_REVIEW_STALE' => '数据库中的原笔记发生变化，请重新审阅后确认。',
        'EXTERNAL_FILE_MOVED' => '原始文件移动、改名或同名冲突，禁止错误导入。',
        'EXTERNAL_SNAPSHOT_MISSING_OR_AMBIGUOUS' => '快照缺失或存在重名冲突，请核对保存目录。',
        'EXTERNAL_COPY_NOT_ALLOWED' => '快照为空、格式不受支持或与数据库相同，不能导入。',
        'SNAPSHOT_PENDING_CONFLICT' => '已有未完成的保全操作，请先检查原始文件和快照。',
        'SOURCE_CHANGED_DURING_SNAPSHOT' => '复制期间外部文件再次变化；已保留可恢复的证据。',
        'NOT_EXPORTED' => '此笔记尚未导出为 Markdown 文件。',
        'EXTERNAL_MARKDOWN_ONLY' => '本入口目前仅处理已导出的 Markdown 文件。',
        _ => '文件操作未完成（${error.code}）。',
      };
    }
    return '操作未完成（${error.runtimeType}）。';
  }

  Future<void> _run(Future<void> Function() task) async {
    if (mounted) setState(() { _busy = true; _error = null; });
    try { await task(); }
    catch (error) {
      if (mounted) setState(() => _error = _explain(error) +
        '原文件、数据库和证据副本均未主动删除。');
    } finally { if (mounted) setState(() => _busy = false); }
  }
  Future<bool> _confirm(String title, String body) async {
    if (!mounted) return false;
    return await showDialog<bool>(context: context,
      builder: (dialog) => AlertDialog(title: Text(title), content: Text(body),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialog, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialog, true), child: const Text('确认')),
        ],
      )) ?? false;
  }
  bool _hash(Object? v) => v is String && RegExp(r'^[a-f0-9]{64}$').hasMatch(v);
  bool _valid(Map<String, Object?> r, String name, String hash) =>
    r['protocolFormat'] == 'omniflow.external-note-review.v1' &&
    r['itemId'] == widget.itemId && r['snapshotName'] == name &&
    r['snapshotSha256'] == hash && _hash(r['reviewToken']) &&
    r['rawBytesPreserved'] == true &&
    r['sourceFreshnessChecked'] == false && r['providerCasGuaranteed'] == false &&
    r['authorityActivated'] == false && r['canOverwriteOriginal'] == false &&
    r['canAutoMerge'] == false && r['threeWayBaseContentAvailable'] == false &&
    r['identityAndProtectedMetadataReadOnly'] == true &&
    r['externalContentHandling'] == 'raw_markdown_body';

  Future<void> _observe() async {
    final r = await widget.documents.inspectStableExportRecovery(widget.itemId);
    if (r['itemId'] != widget.itemId || r['authority'] != 'legacy_authority' ||
        r['sourceRevisionChecked'] != false) {
      throw const FormatException('Invalid export state');
    }
    if (mounted) setState(() { _observation = r; _review = null; });
  }

  Future<void> _capture() async {
    final hash = _observation?['observedSha256'];
    if (_observation?['state'] != 'external_edit_conflict' || !_hash(hash)) return;
    if (!await _confirm('保全外部 Markdown 原文？',
      '先复制并校验原始字节；不会覆盖原文件、原笔记或历史副本。')) return;
    await _run(() async {
      final result = await widget.documents.captureExternalNoteSnapshot(widget.itemId,
        expectedObservedSha256: hash as String, confirmed: true);
      final name = result['snapshotName'];
      if (result['state'] != 'snapshot_only' || result['sourceSha256'] != hash ||
          result['authority'] != 'legacy_authority' || name is! String) {
        throw const FormatException('Snapshot not preserved');
      }
      final r = await widget.documents.inspectExternalNoteImport(widget.itemId,
        snapshotName: name, expectedSnapshotSha256: hash);
      if (!_valid(r, name, hash)) throw const FormatException('Review mismatch');
      if (mounted) setState(() => _review = r);
    });
  }
  Future<void> _refresh() => _run(() async {
    final old = _review;
    if (old == null) { await _observe(); return; }
    final name = old['snapshotName'] as String;
    final hash = old['snapshotSha256'] as String;
    final r = await widget.documents.inspectExternalNoteImport(widget.itemId,
      snapshotName: name, expectedSnapshotSha256: hash);
    if (!_valid(r, name, hash)) throw const FormatException('Review mismatch');
    if (mounted) setState(() => _review = r);
  });

  Future<void> _importCopy() async {
    final review = _review;
    if (review == null || review['canImportNewCopy'] != true) return;
    if (!await _confirm('只导入为一条全新笔记？',
      '原始外部字节将作为新笔记 Markdown 正文；不自动合并两侧，不修改原笔记 ID、来源、关系或原文件。')) return;
    await _run(() async {
      final name = review['snapshotName'] as String;
      final hash = review['snapshotSha256'] as String;
      final verified = await widget.documents.openReviewedExternalNoteImport(
        widget.itemId, snapshotName: name, expectedSnapshotSha256: hash,
        expectedReviewToken: review['reviewToken'] as String, confirmed: true);
      final key = 'external-import:${widget.itemId}:$hash';
      if (!_valid(verified, name, hash) || verified['reviewToken'] != review['reviewToken'] ||
          verified['canImportNewCopy'] != true || verified['bodyFormat'] != 'markdown' ||
          verified['importBody'] is! String || verified['suggestedTitle'] is! String ||
          verified['idempotencyKey'] != key) throw const FormatException('Import changed');
      final body = verified['importBody'] as String;
      final encoded = utf8.encode(body);
      if (body.trim().isEmpty || encoded.length > 2 * 1024 * 1024 ||
          backupSha256(encoded) != hash) throw const FormatException('Bytes changed');
      String? created;
      try {
        final result = await widget.client.create(
          content: {
            'kind': 'note', 'title': verified['suggestedTitle'],
            'body': body, 'bodyFormat': 'markdown',
            'bodyState': 'user_authored', 'bodyCoverage': 'full', 'tags': <String>[],
          }, idempotencyKey: key);
        created = result.itemId;
      } catch (_) {
        // Unknown transport outcome: query the SAME persisted request key.
        final receipt = await widget.client.receipt(key);
        if (!receipt.found || receipt.method != 'create' ||
            receipt.result?['itemId'] is! String) rethrow;
        created = receipt.result!['itemId'] as String;
      }
      if (mounted) setState(() => _createdId = created);
    });
  }

  String get _status => switch (_review?['state']) {
    'external_only_changed' => '外部文件变化，数据库基准正文未改变。',
    'both_changed' => '两侧都变化；缺少可信基准全文，不能自动三方合并。',
    'same_content_as_room' => '数据库与外部文件正文一致。',
    'raw_only' => '已保全原始字节；文本不适合直接导入。',
    'room_only_changed' => '只有数据库变化。',
    'unchanged' => '没有新的外部正文。',
    _ => '先保全原始文件，再比较并审阅。',
  };

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('外部 Markdown 冲突审阅')),
    body: ListView(padding: const EdgeInsets.all(20), children: [
      Text(widget.title, style: Theme.of(context).textTheme.titleLarge),
      const SizedBox(height: 8),
      const Text('外部 YAML 原样作为正文，不作为旧身份和元数据。仅经确认创建新笔记，不覆盖已有文件。'),
      if (_busy) const LinearProgressIndicator(),
      if (_error != null) Text(_error!, style:
        TextStyle(color: Theme.of(context).colorScheme.error)),
      const SizedBox(height: 12),
      Text(_status),
      if (_observation?['state'] != null) Text('文件状态：${_observation!['state']}'),
      if (_review == null) FilledButton(
        onPressed: _busy || _observation?['state'] != 'external_edit_conflict'
          ? null : _capture, child: const Text('1. 保全原文并审阅')),
      if (_review != null) ...[
        const SizedBox(height: 14),
        const Text('外部文件预览'), SelectableText(_review!['previewExternal'] as String? ?? ''),
        const SizedBox(height: 12),
        const Text('数据库原文预览'), SelectableText(_review!['previewRoom'] as String? ?? ''),
        const Text('两侧保留，不执行自动合并。'),
        FilledButton(onPressed: _busy || _review!['canImportNewCopy'] != true ||
          _createdId != null ? null : _importCopy,
          child: const Text('2. 导入为全新笔记副本')),
      ],
      if (_createdId != null) Text('新笔记已创建：$_createdId；原笔记未修改。'),
      TextButton(onPressed: _busy ? null : _refresh, child: const Text('重新核验')),
    ]),
  );
}
