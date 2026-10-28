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
  String? _error, _createdId, _notice;
  bool _busy = true;
  bool _importSafeTitle = false, _importSafeTags = false;
  final Map<int, String> _lineSelections = {};
  final Map<int, String> _hunkSelections = {};
  Map<String, Object?>? _mergePreview, _hunkPreview, _snapshotInventory, _damageInspection;
  final List<Map<String, Object?>> _historyRows = [];
  String? _historyNextCursor, _historyDigest;
  int _historyTotal = 0;
  String? _damageSnapshotName;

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
        'EXTERNAL_BASE_REQUIRES_UNCHANGED_EXPORT' => '外部文件已变化，不能事后伪造历史基准。',
        'EXTERNAL_BASE_ROOM_CHANGED' => '数据库和原导出不一致，不能保存可核验基准。',
        'EXTERNAL_BASE_SOURCE_DRIFT' => '保存基准期间原文件或数据库又变化，原始证据已保留。',
        'EXTERNAL_BASE_INCOMPLETE_OR_AMBIGUOUS' => '基准文件或校验清单不完整/重名，禁止冒充可信基准。',
        'EXTERNAL_BASE_EVIDENCE_MISMATCH' => '基准文件与校验证据不一致，请保留并人工核查。',
        'EXTERNAL_BASE_PENDING_CONFLICT' => '已有其他基准保存意图，先处理待恢复内容。',
        'EXTERNAL_BASE_EMPTY' => '空白原文不作为三方对照基准。',
        'EXTERNAL_BASE_CHANGED' => '候选基准的字节发生变化，未接纳为可信证据。',
        'EXTERNAL_MERGE_CHOICE_COUNT' => '每处变更行都必须选择版本。',
        'EXTERNAL_MERGE_CHOICE_INVALID' => '只能选择基准、数据库或外部文件。',
        'EXTERNAL_MERGE_NOT_REVIEWED' => '合并快照尚未完成审阅。',
        'EXTERNAL_MERGE_LINE_INSERT_OR_DELETE' => '行数不一致，本轮不支持逐行合并；请保留双方。',
        'EXTERNAL_MERGE_CONTENT_INVALID' => '合并正文无效或超出限制。',
        'EXTERNAL_HUNK_NO_TRUSTED_BASE' => '缺少可信的编辑前正文基准，不能审阅整段合并。',
        'EXTERNAL_HUNK_HUNK_TOO_LARGE' => '某段改动过长，无法安全逐段选择，请保留两端。',
        'EXTERNAL_HUNK_TOO_MANY_HUNKS' => '冲突段过多，本轮仅能保全双方并人工另存。',
        'EXTERNAL_HUNK_CHOICE_COUNT' => '必须为每一个冲突段选择完整来源版本。',
        'EXTERNAL_HUNK_CHOICE_INVALID' => '只能选择基准、数据库或外部文件。',
        'EXTERNAL_HUNK_CONTENT_INVALID' => '选出的合并草稿为空或超过限制。',
        'SNAPSHOT_HISTORY_CHANGED' => '文件清单已变化，请从第一页重新读取历史。',
        'SNAPSHOT_CURSOR_INVALID' => '历史游标无效，请从第一页重新读取。',
        'SNAPSHOT_HISTORY_DUPLICATE' => '历史文件名发生冲突，拒绝自动认领。',
        'SNAPSHOT_HISTORY_LIMIT' => '目录达到可管理的文件上限，历史均保留，需选择其他存储目录或扩展分卷。',
        'SNAPSHOT_EVIDENCE_SOURCE_DRIFT' => '损坏快照再次变化，必须重新核验后再隔离。',
        'SNAPSHOT_EVIDENCE_SOURCE_MISSING_OR_AMBIGUOUS' => '损坏文件被删除、改名或有多个同名文件，不能操作。',
        'SNAPSHOT_EVIDENCE_ATTEMPT_LIMIT' => '同一历史版本的隔离尝试过多，旧尝试保留，需人工检查。',
        'SNAPSHOT_EVIDENCE_MEMBER_CONFLICT' => '隔离目录中的证据文件有冲突，停止自动处理。',
        'SNAPSHOT_QUARANTINE_REQUIRED' => '请先独立保全损坏文件当前原始字节。',
        'SNAPSHOT_RECONSTRUCTION_SOURCE_UNAVAILABLE' => '原稳定文件与所需哈希不一致，不能生成完整恢复副本。',
        'SNAPSHOT_RECONSTRUCTION_SOURCE_MISSING' => '原稳定文件不可访问或身份发生变化。',
        'SNAPSHOT_EVIDENCE_READBACK_FAILED' => '隔离副本校验不完整，原始文件与失败记录已保留。',
        'EXTERNAL_SNAPSHOT_NAME_CONFLICT' => '历史外部快照名称异常，须人工检查文件夹。',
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
    r['canAutoMerge'] == false &&
    _validBaselineReview(r) &&
    _validYamlReview(r['yamlReview']) &&
    _validManualPlan(r['manualMergePlan']) &&
    _validHunkPlan(r['manualHunkPlan']) &&
    r['identityAndProtectedMetadataReadOnly'] == true &&
    r['externalContentHandling'] == 'raw_markdown_body';

  bool _validBaselineReview(Map<String, Object?> r) {
    final exists = r['threeWayBaseContentAvailable'];
    if (exists is! bool) return false;
    if (!exists) return r['baselineEvidenceVerified'] == false;
    return r['baselineEvidenceVerified'] == true &&
        _hash(r['baseBodySha256']) &&
        r['basePreview'] is String &&
        _validDiff(r['roomDiffFromBase']) &&
        (r['externalDiffFromBase'] == null ||
            _validDiff(r['externalDiffFromBase']));
  }

  bool _validDiff(Object? object) {
    if (object is! Map || object['complete'] is! bool ||
        object['hunks'] is! List) return false;
    final hunks = object['hunks'] as List;
    return hunks.length <= 24 && hunks.every((row) => row is Map &&
        row['baseStartLine'] is int && (row['baseStartLine'] as int) >= 1 &&
        row['removed'] is List && row['added'] is List &&
        (row['removed'] as List).length <= 8 &&
        (row['added'] as List).length <= 8 &&
        (row['removed'] as List).every((x) => x is String) &&
        (row['added'] as List).every((x) => x is String));
  }

  bool _validYamlReview(Object? input) {
    if (input == null) return true;
    if (input is! Map ||
        !const {'none', 'safe', 'partial', 'unsupported'}.contains(input['state']) ||
        input['rawTextPreserved'] != true ||
        input['protectedFieldsApplied'] != false ||
        input['identityConflict'] is! bool ||
        input['canUseSafeFields'] is! bool ||
        input['protectedKeys'] is! List ||
        input['unknownKeys'] is! List ||
        !(input['protectedKeys'] as List).every((x) => x is String) ||
        !(input['unknownKeys'] as List).every((x) => x is String)) return false;
    final title = input['safeTitle'], tags = input['safeTags'];
    return (title == null || title is String && title.length <= 300) &&
        (tags == null || tags is List && tags.length <= 32 &&
            tags.every((x) => x is String && x.length <= 64)) &&
        (input['identityConflict'] != true || input['canUseSafeFields'] == false);
  }

  bool _validManualPlan(Object? input) {
    if (input == null) return true;
    if (input is! Map ||
        input['format'] != 'omniflow.external-manual-line-merge.v1' ||
        input['eligible'] is! bool ||
        input['reason'] is! String ||
        input['canAutoMerge'] != false ||
        input['requiresEverySelection'] != true ||
        input['lines'] is! List) return false;
    final lines = input['lines'] as List;
    if (lines.length > 40) return false;
    var previous = -1;
    for (final raw in lines) {
      if (raw is! Map ||
          raw['index'] is! int ||
          raw['lineNumber'] != (raw['index'] as int) + 1 ||
          raw['baseline'] is! String ||
          raw['room'] is! String ||
          raw['external'] is! String ||
          (raw['index'] as int) <= previous ||
          (raw['index'] as int) >= 80) return false;
      previous = raw['index'] as int;
    }
    return input['eligible'] == true ? lines.isNotEmpty : lines.isEmpty;
  }

  bool _validHunkPlan(Object? input) {
    if (input == null) return true; // legacy review compatibility
    if (input is! Map || input['format'] != 'omniflow.external-manual-hunk-merge.v1' ||
        input['eligible'] is! bool || input['reason'] is! String ||
        input['commonAnchors'] is! int || (input['commonAnchors'] as int) < 0 ||
        (input['commonAnchors'] as int) > 160 ||
        input['canAutoMerge'] != false ||
        input['canOverwriteOriginal'] != false ||
        input['requiresEverySelection'] != true ||
        input['hunks'] is! List) return false;
    final rows = input['hunks'] as List;
    if (rows.length > 20) return false;
    for (var i = 0; i < rows.length; i++) {
      final row = rows[i];
      if (row is! Map || row['index'] != i ||
          row['baseStartLine'] is! int ||
          (row['baseStartLine'] as int) < 1 ||
          (row['baseStartLine'] as int) > 161) return false;
      for (final name in const ['baseline', 'room', 'external']) {
        final lines = row[name];
        if (lines is! List || lines.length > 36 ||
            !lines.every((line) => line is String)) return false;
      }
    }
    return input['eligible'] == true ? rows.isNotEmpty : rows.isEmpty;
  }

  void _resetReviewSelections() {
    _importSafeTitle = false;
    _importSafeTags = false;
    _lineSelections.clear();
    _hunkSelections.clear();
    _mergePreview = null;
    _hunkPreview = null;
  }

  Map<String, Object?> _copyFields(Map<String, Object?> verified) {
    final yaml = verified['yamlReview'];
    final earlier = _review?['yamlReview'];
    final title = verified['suggestedTitle'];
    if (title is! String) throw const FormatException('Missing suggested title');
    if (!_importSafeTitle && !_importSafeTags) {
      return {'title': title, 'tags': <String>[]};
    }
    if (yaml is! Map || earlier is! Map ||
        jsonEncode(yaml) != jsonEncode(earlier) ||
        yaml['canUseSafeFields'] != true || yaml['identityConflict'] == true) {
      throw const FormatException('External YAML metadata changed or unsafe');
    }
    final safeTitle = yaml['safeTitle'], safeTags = yaml['safeTags'];
    if (_importSafeTitle && (safeTitle is! String || safeTitle.isEmpty)) {
      throw const FormatException('Unsafe external title');
    }
    if (_importSafeTags &&
        (safeTags is! List || !safeTags.every((x) => x is String))) {
      throw const FormatException('Unsafe external tags');
    }
    final newTitle = _importSafeTitle
        ? (safeTitle as String).substring(0,
            safeTitle.length > 275 ? 275 : safeTitle.length) + '（外部副本）'
        : title;
    return {
      'title': newTitle,
      'tags': _importSafeTags ? List<String>.from(safeTags as List) : <String>[],
    };
  }

  String _metadataKey(String prefix, String hash, String title, List<String> tags) {
    final digest = backupSha256(utf8.encode(jsonEncode({
      'source': hash, 'title': title, 'tags': tags,
    }))).substring(0, 32);
    return '$prefix:${widget.itemId}:$digest';
  }

  Future<String> _createNewCopy(
      String body, String title, List<String> tags, String key) async {
    try {
      final response = await widget.client.create(
        content: {
          'kind': 'note', 'title': title, 'body': body,
          'bodyFormat': 'markdown', 'bodyState': 'user_authored',
          'bodyCoverage': 'full', 'tags': tags,
        },
        idempotencyKey: key,
      );
      return response.itemId;
    } catch (_) {
      final receipt = await widget.client.receipt(key);
      if (!receipt.found || receipt.method != 'create' ||
          receipt.result?['itemId'] is! String) rethrow;
      return receipt.result!['itemId'] as String;
    }
  }

  Future<void> _saveBaseline() async {
    final hash = _observation?['expectedSha256'];
    if (_observation?['state'] != 'matching_export' || !_hash(hash)) return;
    if (!await _confirm('在外部编辑前保存对照基准？',
      '原始导出文件与数据库当前内容一致时，创建字节相同的独立基准文件和校验清单。只供以后比对，不修改原笔记、外部文件或存储权威。')) return;
    await _run(() async {
      final result = await widget.documents.captureExternalNoteBaseline(
        widget.itemId, expectedExportSha256: hash as String, confirmed: true);
      if (result['protocolFormat'] != 'omniflow.external-baseline.v1' ||
          result['state'] != 'baseline_saved' ||
          result['itemId'] != widget.itemId ||
          result['baseSha256'] != hash ||
          result['baselineEvidenceVerified'] != true ||
          result['authorityActivated'] != false ||
          result['providerCasGuaranteed'] != false) {
        throw const FormatException('Unverified baseline receipt');
      }
      if (mounted) setState(() =>
          _notice = '基准正文与校验清单已保存。随后可用外部编辑器修改原文件。');
    });
  }

  Future<void> _observe() async {
    final r = await widget.documents.inspectStableExportRecovery(widget.itemId);
    if (r['itemId'] != widget.itemId || r['authority'] != 'legacy_authority' ||
        r['sourceRevisionChecked'] != false) {
      throw const FormatException('Invalid export state');
    }
    if (mounted) setState(() {
      _observation = r;
      _review = null;
      _resetReviewSelections();
    });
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
      if (mounted) setState(() {
        _review = r;
        _resetReviewSelections();
      });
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
    if (mounted) setState(() {
      _review = r;
      _resetReviewSelections();
    });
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
      final fields = _copyFields(verified);
      final title = fields['title'] as String;
      final tags = fields['tags'] as List<String>;
      final selectedKey = (_importSafeTitle || _importSafeTags)
          ? _metadataKey('external-import-opt', hash, title, tags) : key;
      final created = await _createNewCopy(body, title, tags, selectedKey);
      if (mounted) setState(() => _createdId = created);
    });
  }

  List<String>? _currentChoices() {
    final plan = _review?['manualMergePlan'];
    if (plan is! Map || plan['eligible'] != true || plan['lines'] is! List) return null;
    final lines = plan['lines'] as List;
    if (lines.isEmpty || lines.length != _lineSelections.length) return null;
    final choices = <String>[];
    for (final raw in lines) {
      if (raw is! Map || raw['index'] is! int) return null;
      final chosen = _lineSelections[raw['index'] as int];
      if (!const {'BASE', 'ROOM', 'EXTERNAL'}.contains(chosen)) return null;
      choices.add(chosen!);
    }
    return choices;
  }

  bool _validMergedResponse(Map<String, Object?> result, String name,
      String hash, String token, bool confirmed) {
    if (!_valid(result, name, hash) ||
        result['reviewToken'] != token ||
        result['mergeConfirmed'] != confirmed ||
        result['mergeCandidateOnly'] != true ||
        result['mergeBody'] is! String ||
        !_hash(result['mergeBodySha256']) ||
        result['mergeIdempotencyKey'] is! String) return false;
    final body = result['mergeBody'] as String;
    return body.trim().isNotEmpty &&
        utf8.encode(body).length <= 2 * 1024 * 1024 &&
        backupSha256(utf8.encode(body)) == result['mergeBodySha256'];
  }

  Future<void> _previewManualMerge() => _run(() async {
    final review = _review;
    final choices = _currentChoices();
    if (review == null || choices == null) {
      throw const FormatException('Choose every changed line first');
    }
    final name = review['snapshotName'] as String;
    final hash = review['snapshotSha256'] as String;
    final token = review['reviewToken'] as String;
    final candidate = await widget.documents.composeReviewedExternalManualMerge(
      widget.itemId, snapshotName: name, expectedSnapshotSha256: hash,
      expectedReviewToken: token, choices: choices, confirmed: false);
    if (!_validMergedResponse(candidate, name, hash, token, false)) {
      throw const FormatException('Invalid manual merge preview');
    }
    if (mounted) setState(() => _mergePreview = candidate);
  });

  Future<void> _saveManualMerge() async {
    final review = _review;
    final preview = _mergePreview;
    final choices = _currentChoices();
    if (review == null || preview == null || choices == null) return;
    if (!await _confirm('另存为一条独立的合并草稿？',
        '再次核验原文、基准和数据库后，以所选行生成一条全新的 Markdown 笔记。原笔记和外部文件均不会改写。')) return;
    await _run(() async {
      final name = review['snapshotName'] as String;
      final hash = review['snapshotSha256'] as String;
      final token = review['reviewToken'] as String;
      final confirmed = await widget.documents.composeReviewedExternalManualMerge(
        widget.itemId, snapshotName: name, expectedSnapshotSha256: hash,
        expectedReviewToken: token, choices: choices, confirmed: true);
      if (!_validMergedResponse(confirmed, name, hash, token, true) ||
          confirmed['mergeBody'] != preview['mergeBody'] ||
          confirmed['mergeBodySha256'] != preview['mergeBodySha256'] ||
          confirmed['mergeIdempotencyKey'] != preview['mergeIdempotencyKey']) {
        throw const FormatException('Conflict changed after preview');
      }
      final fields = _copyFields(confirmed);
      var title = fields['title'] as String;
      const oldSuffix = '（外部副本）';
      if (title.endsWith(oldSuffix)) {
        title = title.substring(0, title.length - oldSuffix.length) + '（合并草稿）';
      }
      final tags = fields['tags'] as List<String>;
      final digest = confirmed['mergeBodySha256'] as String;
      final key = (_importSafeTitle || _importSafeTags)
          ? _metadataKey('external-merge-opt', digest, title, tags)
          : confirmed['mergeIdempotencyKey'] as String;
      final created = await _createNewCopy(confirmed['mergeBody'] as String, title, tags, key);
      if (mounted) setState(() => _createdId = created);
    });
  }

  Widget _yamlPanel() {
    final yaml = _review?['yamlReview'];
    if (yaml is! Map) return const Text('当前内容没有可安全读取的外部 YAML 字段。');
    final supported = yaml['canUseSafeFields'] == true && yaml['identityConflict'] == false;
    final safeTitle = yaml['safeTitle'];
    final safeTags = yaml['safeTags'];
    final blocked = yaml['protectedKeys'] is List ? yaml['protectedKeys'] as List : const [];
    final unknown = yaml['unknownKeys'] is List ? yaml['unknownKeys'] as List : const [];
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 10),
      Text('外部 YAML：${yaml['state']}',
          style: Theme.of(context).textTheme.titleSmall),
      if (blocked.isNotEmpty)
        Text('身份/来源等保护字段不导入：${blocked.join(', ')}'),
      if (unknown.isNotEmpty)
        Text('未知字段仍按原始正文保留：${unknown.join(', ')}'),
      if (yaml['identityConflict'] == true)
        const Text('检测到与原笔记不一致的外部 ID；禁止使用其元数据。'),
      if (supported && safeTitle is String)
        CheckboxListTile(
          title: Text('新笔记采用外部标题：$safeTitle'),
          value: _importSafeTitle,
          onChanged: _busy || _createdId != null ? null :
              (checked) => setState(() { _importSafeTitle = checked == true; }),
        ),
      if (supported && safeTags is List)
        CheckboxListTile(
          title: Text('新笔记采用外部标签：${safeTags.join(', ')}'),
          value: _importSafeTags,
          onChanged: _busy || _createdId != null ? null :
              (checked) => setState(() { _importSafeTags = checked == true; }),
        ),
      const Text('即使选择标题/标签，外部原文依然完整保存在新笔记正文中；不会采用外部 ID、关系或权限。'),
    ]);
  }

  Widget _manualMergePanel() {
    final plan = _review?['manualMergePlan'];
    if (plan is! Map) return const SizedBox.shrink();
    if (plan['eligible'] != true) {
      final hunk = _review?['manualHunkPlan'];
      if (hunk is Map && hunk['eligible'] == true) {
        return const Text('逐行对应不成立，请使用下方的整段人工选版。');
      }
      return Padding(padding: const EdgeInsets.symmetric(vertical: 8),
        child: Text('人工逐行合并不可用：${plan['reason']}。可继续保全或独立导入。'));
    }
    final lines = plan['lines'] as List;
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 12),
      Text('逐行人工合并（${lines.length} 处变更）',
          style: Theme.of(context).textTheme.titleMedium),
      const Text('选择每处变化要保留的版本；必须全部选择。行数不同、过长或无可信基准时禁用，不做自动合并。'),
      for (final raw in lines) if (raw is Map) ...[
        const SizedBox(height: 8),
        Text('第${raw['lineNumber']}行',
            style: Theme.of(context).textTheme.titleSmall),
        SelectableText('基准：${raw['baseline']}\n数据库：${raw['room']}\n外部：${raw['external']}'),
        SegmentedButton<String>(
          segments: const [
            ButtonSegment(value: 'BASE', label: Text('基准')),
            ButtonSegment(value: 'ROOM', label: Text('数据库')),
            ButtonSegment(value: 'EXTERNAL', label: Text('外部')),
          ],
          emptySelectionAllowed: true,
          selected: _lineSelections[raw['index'] as int] == null
              ? <String>{} : <String>{_lineSelections[raw['index'] as int]!},
          onSelectionChanged: _busy || _createdId != null ? null : (values) {
            setState(() {
              final index = raw['index'] as int;
              if (values.isEmpty) _lineSelections.remove(index);
              else _lineSelections[index] = values.single;
              _mergePreview = null;
            });
          },
        ),
      ],
      const SizedBox(height: 12),
      OutlinedButton(
        onPressed: _busy || _createdId != null ||
            _review?['canImportNewCopy'] != true || _currentChoices() == null
            ? null : _previewManualMerge,
        child: const Text('预览人工合并草稿'),
      ),
      if (_mergePreview != null) ...[
        const Text('合并草稿预览（仅当前确认的行选择）'),
        SelectableText((_mergePreview!['mergeBody'] as String).length > 2500
            ? (_mergePreview!['mergeBody'] as String).substring(0, 2500) + '\n…（仅预览截断）'
            : _mergePreview!['mergeBody'] as String),
        FilledButton(
          onPressed: _busy || _createdId != null ? null : _saveManualMerge,
          child: const Text('另存独立合并草稿'),
        ),
      ],
    ]);
  }

  /// Every page is bound to the actual full filename inventory. Only up to
  /// 16 member byte hashes are read per call; unseen files are not verified.
  Future<void> _inspectSnapshotEvidence({bool nextPage = false}) => _run(() async {
    final cursor = nextPage ? _historyNextCursor : null;
    if (nextPage && cursor == null) return;
    final inventory = await widget.documents.inspectExternalNoteSnapshots(
        widget.itemId, cursor: cursor, limit: 16);
    if (inventory['protocolFormat'] != 'omniflow.external-snapshot-history.v1' ||
        inventory['itemId'] != widget.itemId ||
        inventory['authority'] != 'none' ||
        inventory['state'] is! String ||
        inventory['snapshotCount'] is! int ||
        (inventory['snapshotCount'] as int) < 0 ||
        inventory['truncated'] != false ||
        inventory['pendingRecovery'] is! bool ||
        inventory['verificationScope'] != 'selected_page_only' ||
        inventory['allHistoryVerified'] != false ||
        inventory['historyDigest'] is! String ||
        !_hash(inventory['historyDigest']) ||
        inventory['hasMore'] is! bool ||
        inventory['snapshots'] is! List ||
        inventory['pageEntryCount'] is! int) {
      throw const FormatException('Unverified paged snapshot inventory');
    }
    if (nextPage && (_historyDigest != inventory['historyDigest'] ||
        _historyTotal != inventory['snapshotCount'])) {
      throw const FormatException('History changed; restart from first page');
    }
    final hasMore = inventory['hasMore'] == true;
    final nextCursor = inventory['nextCursor'];
    if (hasMore && (nextCursor is! String ||
          !RegExp(r'^[a-f0-9]{64}:[1-9][0-9]{0,3}$').hasMatch(nextCursor)) ||
        !hasMore && nextCursor != null) {
      throw const FormatException('Invalid history cursor');
    }
    final values = inventory['snapshots'] as List;
    if (values.length > 16 || inventory['pageEntryCount'] != values.length) {
      throw const FormatException('History page exceeds bounded read quota');
    }
    final names = nextPage
        ? _historyRows.map((row) => row['name']).whereType<String>().toSet()
        : <String>{};
    final pageRows = <Map<String, Object?>>[];
    for (final entry in values) {
      if (entry is! Map || entry['name'] is! String ||
          entry['state'] is! String ||
          entry['expectedSha256'] is! String ||
          entry['observedSha256'] is! String ||
          !names.add(entry['name'] as String) ||
          !(entry['name'] as String).startsWith(
              'note-${widget.itemId}-external-')) {
        throw const FormatException('Invalid or duplicated history entry');
      }
      final row = Map<String, Object?>.from(entry);
      final expected = row['expectedSha256'];
      final actual = row['observedSha256'];
      final status = row['state'];
      if (status == 'verified_snapshot' || status == 'conflict') {
        if (!_hash(expected) || !_hash(actual) ||
            !(row['name'] as String).contains(expected as String)) {
          throw const FormatException('Invalid snapshot hash binding');
        }
        if (status == 'verified_snapshot' && expected != actual ||
            status == 'conflict' && expected == actual) {
          throw const FormatException('Incorrect snapshot integrity status');
        }
      } else if (status != 'invalid_name' || expected != '' || actual != '') {
        throw const FormatException('Unknown snapshot history state');
      }
      pageRows.add(row);
    }
    if (mounted) setState(() {
      if (!nextPage) {
        _historyRows.clear();
        _damageInspection = null;
        _damageSnapshotName = null;
      }
      _historyRows.addAll(pageRows);
      _historyNextCursor = nextCursor as String?;
      _historyDigest = inventory['historyDigest'] as String;
      _historyTotal = inventory['snapshotCount'] as int;
      _snapshotInventory = inventory;
    });
  });

  Future<void> _reviewExistingEvidence(Map<dynamic, dynamic> row) => _run(() async {
    final name = row['name'];
    final sha = row['observedSha256'];
    if (row['state'] != 'verified_snapshot' || name is! String ||
        sha is! String || !_hash(sha) ||
        row['expectedSha256'] != sha ||
        !name.startsWith('note-${widget.itemId}-external-') ||
        name != 'note-${widget.itemId}-external-$sha.md') {
      throw const FormatException('Incomplete or unauthorised snapshot');
    }
    // The earlier saved bytes can be reviewed only when the live stable file
    // still has that exact hash. An unrelated external edit yields a visible
    // source-drift error; no automatic write/restore is attempted.
    final result = await widget.documents.inspectExternalNoteImport(widget.itemId,
        snapshotName: name, expectedSnapshotSha256: sha);
    if (!_valid(result, name, sha)) {
      throw const FormatException('Snapshot source review mismatch');
    }
    if (mounted) setState(() {
      _review = result;
      _resetReviewSelections();
      _notice = '已从已保全的文件回读候选；原笔记和稳定 Markdown 未修改。';
    });
  });

  bool _validDamage(Map<String, Object?> info, String name,
      String expected, String observed) =>
      info['protocolFormat'] == 'omniflow.external-snapshot-evidence.v1' &&
      info['itemId'] == widget.itemId &&
      info['snapshotName'] == name &&
      info['expectedSha256'] == expected &&
      info['observedSha256'] == observed &&
      info['quarantineVerified'] is bool &&
      info['reconstructedVerified'] is bool &&
      info['canReconstructFromStable'] is bool &&
      info['canReconstructFromReplica'] is bool &&
      info['replicaVerified'] is bool &&
      info['availableReconstructionSources'] is List &&
      (info['availableReconstructionSources'] as List).every(
          (v) => v == 'stable' || v == 'replica') &&
      (info['availableReconstructionSources'] as List).toSet().length ==
          (info['availableReconstructionSources'] as List).length &&
      (info['availableReconstructionSources'] as List).contains('stable') ==
          info['canReconstructFromStable'] &&
      (info['availableReconstructionSources'] as List).contains('replica') ==
          info['canReconstructFromReplica'] &&
      (info['canReconstructFromReplica'] != true ||
          info['replicaVerified'] == true) &&
      info['damagedByteLength'] is int &&
      info['attemptCount'] is int &&
      info['attempts'] is List &&
      (info['attempts'] as List).length <= 64 &&
      info['authorityActivated'] == false &&
      info['originalsModified'] == false &&
      info['providerCasGuaranteed'] == false &&
      info['isolatedOnly'] == true;

  bool _validEvidenceWrite(Map<String, Object?> report, String expected,
      String observed, String kind, {String? sourceKind}) =>
      report['protocolFormat'] == 'omniflow.external-snapshot-evidence.v1' &&
      report['state'] == 'isolated_verified' &&
      report['itemId'] == widget.itemId &&
      report['expectedSha256'] == expected &&
      report['observedSha256'] == observed &&
      report['kind'] == kind &&
      report['unchanged'] is bool &&
      (sourceKind == null || (report['sourceKind'] == sourceKind &&
          report['sourceReadbackVerified'] == true)) &&
      report['originalsModified'] == false &&
      report['authorityActivated'] == false &&
      report['providerCasGuaranteed'] == false &&
      report['isolatedOnly'] == true;

  Future<void> _inspectDamagedEvidence(Map<String, Object?> row) => _run(() async {
    final name = row['name'], expected = row['expectedSha256'];
    final observed = row['observedSha256'];
    if (row['state'] != 'conflict' || name is! String ||
        !_hash(expected) || !_hash(observed) ||
        expected == observed ||
        name != 'note-${widget.itemId}-external-$expected.md') {
      throw const FormatException('Invalid damaged snapshot reference');
    }
    final inspect = await widget.documents.inspectExternalSnapshotRecovery(
        widget.itemId, name);
    if (!_validDamage(inspect, name, expected as String, observed as String)) {
      throw const FormatException('Unverified damage observation');
    }
    if (mounted) setState(() {
      _damageSnapshotName = name;
      _damageInspection = inspect;
    });
  });

  Future<void> _preserveDamage() async {
    final info = _damageInspection;
    final name = _damageSnapshotName;
    if (info == null || name == null || info['quarantineVerified'] == true) return;
    if (!await _confirm('隔离保全损坏快照？',
        '将损坏快照的当前原始字节复制至 Notes/ExternalRecovery 独立目录，完整校验后再写证明。原损坏文件、数据库、已存历史均保留。')) return;
    await _run(() async {
      final observed = info['observedSha256'] as String;
      final result = await widget.documents.preserveDamagedExternalSnapshot(
          widget.itemId, name, expectedObservedSha256: observed,
          confirmed: true);
      if (!_validEvidenceWrite(result, info['expectedSha256'] as String,
          observed, 'damaged')) {
        throw const FormatException('Incomplete isolated copy receipt');
      }
      final inspected = await widget.documents.inspectExternalSnapshotRecovery(
          widget.itemId, name);
      if (!_validDamage(inspected, name, info['expectedSha256'] as String, observed) ||
          inspected['quarantineVerified'] != true) {
        throw const FormatException('Damaged evidence not independently verified');
      }
      if (mounted) setState(() {
        _damageInspection = inspected;
        _notice = '损坏快照的原始字节已另存并校验，原文件没有被修改。';
      });
    });
  }

  Future<void> _reconstructDamage({String sourceKind = 'stable'}) async {
    final info = _damageInspection;
    final name = _damageSnapshotName;
    if (!const {'stable', 'replica'}.contains(sourceKind) ||
        info == null || name == null || info['quarantineVerified'] != true ||
        info[sourceKind == 'stable' ? 'canReconstructFromStable'
            : 'canReconstructFromReplica'] != true ||
        info['reconstructedVerified'] == true) return;
    final replica = sourceKind == 'replica';
    if (!await _confirm(replica
            ? '从已核验的同SHA副本生成隔离恢复文件？'
            : '从仍然完整的原文件生成隔离恢复副本？',
        replica
            ? '必须已经在文件完好时单独保全同 SHA 的完整副本及证明；会再核验实际字节，另存恢复文件。不以较旧的导出基准冒充该版本，不改写原文件。'
            : '仅当原稳定 Markdown 当前字节与损坏快照预期 SHA 完全一致时才生成隔离副本，旧 Room 和原文件不改写。')) return;
    await _run(() async {
      final observed = info['observedSha256'] as String;
      final result = await widget.documents.reconstructExternalSnapshotCopy(
          widget.itemId, name, expectedObservedSha256: observed,
          confirmed: true, sourceKind: sourceKind);
      if (!_validEvidenceWrite(result, info['expectedSha256'] as String,
          info['expectedSha256'] as String, 'reconstructed',
          sourceKind: sourceKind)) {
        throw const FormatException('Unverified isolated recovery source');
      }
      final inspected = await widget.documents.inspectExternalSnapshotRecovery(
          widget.itemId, name);
      if (!_validDamage(inspected, name, info['expectedSha256'] as String, observed) ||
          inspected['reconstructedVerified'] != true) {
        throw const FormatException('Reconstructed evidence readback failed');
      }
      if (mounted) setState(() {
        _damageInspection = inspected;
        _notice = replica
            ? '已从同 SHA 应急副本生成完整隔离文件，原 stable、损坏快照及旧 Room 均未改动。'
            : '已从当前稳定文件建立隔离副本，旧笔记存储权威未切换。';
      });
    });
  }

  /// Manual redundancy is created while the snapshot is STILL intact.
  /// Older export base notes are different versions and cannot be substituted
  /// for a later edited snapshot. The content SHA must match the exact row.
  Future<void> _preserveHealthySnapshotReplica(Map<String, Object?> row) async {
    final name = row['name'], hash = row['expectedSha256'];
    if (row['state'] != 'verified_snapshot' || name is! String ||
        !_hash(hash) || hash != row['observedSha256'] ||
        name != 'note-${widget.itemId}-external-$hash.md') return;
    if (!await _confirm('提前保全完整外部版本副本？',
        '将目前仍完好的快照字节，以相同完整 SHA 另存到独立的恢复目录，回读正文并最后写校验证明。未来原快照损坏时可使用这份副本；原文件和 Room 不改写。')) return;
    await _run(() async {
      final result = await widget.documents.preserveVerifiedExternalSnapshotReplica(
        widget.itemId, name, expectedSha256: hash, confirmed: true);
      if (!_validEvidenceWrite(result, hash, hash, 'replica',
            sourceKind: 'verified_snapshot') ||
          result['replicaVerified'] != true) {
        throw const FormatException('Unverified exact-SHA replica');
      }
      if (mounted) setState(() => _notice =
          '同 SHA 原始快照的独立应急副本已核验。原笔记、快照和所有历史未改写。');
    });
  }

  Widget _evidencePanel() {
    final inv = _snapshotInventory;
    final damaged = _damageInspection;
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 12),
      OutlinedButton(
        onPressed: _busy ? null : () => _inspectSnapshotEvidence(),
        child: const Text('检查已保全的外部快照与中断记录'),
      ),
      if (inv != null) ...[
        Text('历史状态：${inv['state']}；全部记录：$_historyTotal，已按页核对：${_historyRows.length}'),
        const Text('列表按内容哈希排序，每页最多读取16份；未加载的历史不代表已验证。不会清理或覆盖旧版本。'),
        if (inv['pendingRecovery'] == true)
          const Text('存在未完成的旧快照保存意图。保留原始文件和失败记录；不会自动恢复或清除。'),
        if (_historyRows.isEmpty)
          const Text('目前未找到已登记的原始快照。'),
        for (final row in _historyRows)
          ListTile(
            contentPadding: EdgeInsets.zero,
            title: Text(row['name'] as String,
                maxLines: 2, overflow: TextOverflow.ellipsis),
            subtitle: Text('文件校验状态：${row['state']}'),
            trailing: Wrap(spacing: 0, crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                TextButton(
                  onPressed: _busy ? null :
                    row['state'] == 'verified_snapshot' &&
                        (row['name'] as String).endsWith('.md') &&
                        row['expectedSha256'] == row['observedSha256']
                        ? () => _reviewExistingEvidence(row)
                        : row['state'] == 'conflict' &&
                            (row['name'] as String).endsWith('.md') &&
                            _hash(row['expectedSha256']) &&
                            _hash(row['observedSha256'])
                            ? () => _inspectDamagedEvidence(row)
                            : null,
                  child: Text(row['state'] == 'conflict'
                      ? '隔离处理' : '核对并审阅'),
                ),
                if (row['state'] == 'verified_snapshot' &&
                    (row['name'] as String).endsWith('.md') &&
                    row['expectedSha256'] == row['observedSha256'])
                  IconButton(
                    tooltip: '保全同SHA应急副本',
                    onPressed: _busy ? null : () => _preserveHealthySnapshotReplica(row),
                    icon: const Icon(Icons.save_alt_outlined),
                  ),
              ],
            ),
          ),
        if (inv['hasMore'] == true)
          OutlinedButton(
            onPressed: _busy || _historyNextCursor == null
                ? null : () => _inspectSnapshotEvidence(nextPage: true),
            child: const Text('继续读取下一页历史（最多16份）'),
          ),
        const Text('每页按实际文件回读校验；目录成员变化会使分页游标失效，须从第一页重新读取。'),
      ],
      if (damaged != null && _damageSnapshotName != null) ...[
        const Divider(),
        Text('损坏快照隔离处理',
            style: Theme.of(context).textTheme.titleMedium),
        Text('文件：$_damageSnapshotName',
            maxLines: 3, overflow: TextOverflow.ellipsis),
        Text('预期 SHA：${damaged['expectedSha256']}'),
        Text('损坏文件当前 SHA：${damaged['observedSha256']}'),
        Text('已保全损坏字节：${damaged['quarantineVerified'] == true ? '是' : '否'}；'
            '隔离恢复副本：${damaged['reconstructedVerified'] == true ? '已核验' : '尚未形成'}；'
            '同SHA应急副本：${damaged['replicaVerified'] == true ? '已核验' : '不存在'}；'
            '历次尝试数：${damaged['attemptCount']}'),
        const Text('隔离目录：Notes/ExternalRecovery/<笔记ID>/<预期SHA>/。原快照仍保持损坏状态，所有尝试均不删除。'),
        if (damaged['attempts'] is List)
          for (final trial in (damaged['attempts'] as List).take(5))
            if (trial is Map)
              Text('尝试 ${trial['attempt']}：${trial['kind']} · ${trial['state']}'),
        OutlinedButton(
          onPressed: _busy || damaged['quarantineVerified'] == true
              ? null : _preserveDamage,
          child: const Text('1. 隔离保全损坏原字节'),
        ),
        FilledButton(
          onPressed: _busy || damaged['quarantineVerified'] != true ||
              damaged['canReconstructFromStable'] != true ||
              damaged['reconstructedVerified'] == true
              ? null : _reconstructDamage,
          child: const Text('2. 从完整稳定文件另建隔离恢复副本'),
        ),
        FilledButton(
          onPressed: _busy || damaged['quarantineVerified'] != true ||
              damaged['canReconstructFromReplica'] != true ||
              damaged['reconstructedVerified'] == true
              ? null : () => _reconstructDamage(sourceKind: 'replica'),
          child: const Text('3. 从同SHA应急副本另建隔离恢复副本'),
        ),
        if (damaged['canReconstructFromStable'] != true &&
            damaged['canReconstructFromReplica'] != true)
          const Text('原稳定文件及同SHA应急副本均无法提供完整来源。只能保全损坏字节，不能仅凭哈希重生正文。'),
        if (damaged['canReconstructFromStable'] != true &&
            damaged['canReconstructFromReplica'] == true)
          const Text('稳定文件已变化或丢失，但提前保全的同SHA副本仍完整，可以选择第三项恢复隔离文件。'),
        const Text('隔离副本不会自动写回原 Markdown，不会导入 Room，也不构成恢复整个工作区的证明。'),
      ],
    ]);
  }

  List<String>? _currentHunkChoices() {
    // Prefer the older per-line review when all three versions have equal
    // structure. A hunk choice is only offered for unsupported line changes.
    final oldPlan = _review?['manualMergePlan'];
    if (oldPlan is Map && oldPlan['eligible'] == true) return null;
    final plan = _review?['manualHunkPlan'];
    if (plan is! Map || plan['eligible'] != true ||
        !_validHunkPlan(plan)) return null;
    final hunks = plan['hunks'] as List;
    if (hunks.isEmpty || hunks.length != _hunkSelections.length) return null;
    final choices = <String>[];
    for (final raw in hunks) {
      final row = raw as Map;
      final choice = _hunkSelections[row['index'] as int];
      if (!const {'BASE', 'ROOM', 'EXTERNAL'}.contains(choice)) return null;
      choices.add(choice!);
    }
    return choices;
  }

  Future<void> _previewHunks() => _run(() async {
    final review = _review;
    final choices = _currentHunkChoices();
    if (review == null || choices == null) {
      throw const FormatException('Select every insert/delete hunk');
    }
    final name = review['snapshotName'] as String;
    final hash = review['snapshotSha256'] as String;
    final token = review['reviewToken'] as String;
    final response = await widget.documents.composeReviewedExternalHunkMerge(
      widget.itemId, snapshotName: name, expectedSnapshotSha256: hash,
      expectedReviewToken: token, choices: choices, confirmed: false);
    if (!_validMergedResponse(response, name, hash, token, false)) {
      throw const FormatException('Unverified hunk preview');
    }
    if (mounted) setState(() => _hunkPreview = response);
  });

  Future<void> _saveHunks() async {
    final review = _review;
    final preview = _hunkPreview;
    final choices = _currentHunkChoices();
    if (review == null || preview == null || choices == null) return;
    if (!await _confirm('另存为独立的整段合并草稿？',
      '每个增删块都已明确选版。再次完整核验源文件、基准和数据库，仅创建一条新笔记；原文件、原笔记及历史快照均保留。')) return;
    await _run(() async {
      final name = review['snapshotName'] as String;
      final hash = review['snapshotSha256'] as String;
      final token = review['reviewToken'] as String;
      final verified = await widget.documents.composeReviewedExternalHunkMerge(
        widget.itemId, snapshotName: name, expectedSnapshotSha256: hash,
        expectedReviewToken: token, choices: choices, confirmed: true);
      if (!_validMergedResponse(verified, name, hash, token, true) ||
          verified['mergeBody'] != preview['mergeBody'] ||
          verified['mergeBodySha256'] != preview['mergeBodySha256'] ||
          verified['mergeIdempotencyKey'] != preview['mergeIdempotencyKey']) {
        throw const FormatException('Hunk result changed since review');
      }
      final fields = _copyFields(verified);
      var title = fields['title'] as String;
      const suffix = '（外部副本）';
      if (title.endsWith(suffix)) {
        title = title.substring(0, title.length - suffix.length) + '（合并草稿）';
      }
      final tags = fields['tags'] as List<String>;
      final digest = verified['mergeBodySha256'] as String;
      final key = _importSafeTitle || _importSafeTags
          ? _metadataKey('external-hunk-opt', digest, title, tags)
          : verified['mergeIdempotencyKey'] as String;
      final created = await _createNewCopy(verified['mergeBody'] as String, title, tags, key);
      if (mounted) setState(() => _createdId = created);
    });
  }

  Widget _hunkPanel() {
    final previous = _review?['manualMergePlan'];
    if (previous is Map && previous['eligible'] == true) {
      return const SizedBox.shrink();
    }
    final plan = _review?['manualHunkPlan'];
    if (plan is! Map) return const SizedBox.shrink();
    if (plan['eligible'] != true) {
      return Padding(padding: const EdgeInsets.symmetric(vertical: 6),
        child: Text('整段冲突审阅不可用：${plan['reason']}。没有可靠共同锚点或范围超限时，原始两端仍被保留。'));
    }
    final hunks = plan['hunks'] as List;
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 12),
      Text('增删行整段审阅（${hunks.length} 处）',
          style: Theme.of(context).textTheme.titleMedium),
      const Text('只有三份文本均出现且唯一的共同内容作为边界。每段完整展示基准、数据库、外部版本；选择会替换该整段，不能自动拼接。'),
      for (final raw in hunks) if (raw is Map) ...[
        const SizedBox(height: 10),
        Text('基准第${raw['baseStartLine']}行附近',
            style: Theme.of(context).textTheme.titleSmall),
        SelectableText('基准：\n${(raw['baseline'] as List).join('\n')}\n'
            '数据库：\n${(raw['room'] as List).join('\n')}\n'
            '外部：\n${(raw['external'] as List).join('\n')}'),
        SegmentedButton<String>(
          segments: const [
            ButtonSegment(value: 'BASE', label: Text('基准')),
            ButtonSegment(value: 'ROOM', label: Text('数据库')),
            ButtonSegment(value: 'EXTERNAL', label: Text('外部')),
          ],
          emptySelectionAllowed: true,
          selected: _hunkSelections[raw['index'] as int] == null
              ? <String>{}
              : <String>{_hunkSelections[raw['index'] as int]!},
          onSelectionChanged: _busy || _createdId != null ? null : (values) {
            setState(() {
              final index = raw['index'] as int;
              if (values.isEmpty) _hunkSelections.remove(index);
              else _hunkSelections[index] = values.single;
              _hunkPreview = null;
            });
          },
        ),
      ],
      const SizedBox(height: 10),
      OutlinedButton(
        onPressed: _busy || _createdId != null ||
                _review?['canImportNewCopy'] != true ||
                _currentHunkChoices() == null ? null : _previewHunks,
        child: const Text('预览增删行合并草稿'),
      ),
      if (_hunkPreview != null) ...[
        const Text('以下是经原生重新核验、拼装的独立草稿预览'),
        SelectableText((_hunkPreview!['mergeBody'] as String).length > 2500
            ? (_hunkPreview!['mergeBody'] as String).substring(0, 2500) + '\n…（预览截断）'
            : _hunkPreview!['mergeBody'] as String),
        FilledButton(
          onPressed: _busy || _createdId != null ? null : _saveHunks,
          child: const Text('另存增删行合并草稿'),
        ),
      ],
    ]);
  }

  String get _status => switch (_review?['state']) {
    'external_only_changed' => '外部文件变化，数据库基准正文未改变。',
    'both_changed' => _review?['threeWayBaseContentAvailable'] == true
        ? '两侧都变化：可核对三方正文差异，但仍需人工决定，不自动合并。'
        : '两侧都变化；缺少可信基准全文，不能自动三方合并。',
    'same_content_as_room' => '数据库与外部文件正文一致。',
    'raw_only' => '已保全原始字节；文本不适合直接导入。',
    'room_only_changed' => '只有数据库变化。',
    'unchanged' => '没有新的外部正文。',
    _ => '先保全原始文件，再比较并审阅。',
  };

  Widget _diffPanel(String title, Object? raw) {
    if (raw is! Map) return Text('$title：没有可显示的基准差异。');
    final complete = raw['complete'] == true;
    final hunks = raw['hunks'] is List ? raw['hunks'] as List : const [];
    return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
      const SizedBox(height: 10),
      Text(title, style: Theme.of(context).textTheme.titleSmall),
      Text(complete ? '已比较当前范围的全部行' :
          '文本过长、变更较多或预览已截断；不能据此判断没有其他差异'),
      for (final entry in hunks)
        if (entry is Map) Padding(
          padding: const EdgeInsets.symmetric(vertical: 4),
          child: SelectableText(
            '基准第${entry['baseStartLine']}行附近\n'
            '− ${(entry['removed'] as List).join('\n− ')}\n'
            '+ ${(entry['added'] as List).join('\n+ ')}',
          ),
        ),
    ]);
  }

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
      if (_notice != null) Text(_notice!),
      const SizedBox(height: 12),
      Text(_status),
      if (_observation?['state'] != null) Text('文件状态：${_observation!['state']}'),
      if (_review == null && _observation?['state'] == 'matching_export')
        OutlinedButton(
          onPressed: _busy ? null : _saveBaseline,
          child: const Text('外部编辑前：保存三方对照基准'),
        ),
      if (_review == null) FilledButton(
        onPressed: _busy || _observation?['state'] != 'external_edit_conflict'
          ? null : _capture, child: const Text('1. 保全原文并审阅')),
      if (_review != null) ...[
        const SizedBox(height: 14),
        if (_review!['threeWayBaseContentAvailable'] == true) ...[
          const Text('已核验的上次导出基准正文（预览）'),
          SelectableText(_review!['basePreview'] as String? ?? ''),
          _diffPanel('基准 → 当前数据库的行差异', _review!['roomDiffFromBase']),
          _diffPanel('基准 → 外部文件的行差异', _review!['externalDiffFromBase']),
          const Text('行差异仅供人工审阅；不证明安全合并，也不更改任何原文件。'),
        ],
        _yamlPanel(),
        _manualMergePanel(),
        _hunkPanel(),
        const Text('外部文件预览'), SelectableText(_review!['previewExternal'] as String? ?? ''),
        const SizedBox(height: 12),
        const Text('数据库原文预览'), SelectableText(_review!['previewRoom'] as String? ?? ''),
        const Text('两侧保留，不执行自动合并。'),
        FilledButton(onPressed: _busy || _review!['canImportNewCopy'] != true ||
          _createdId != null ? null : _importCopy,
          child: const Text('2. 导入为全新笔记副本')),
      ],
      _evidencePanel(),
      if (_createdId != null) Text('新笔记已创建：$_createdId；原笔记未修改。'),
      TextButton(onPressed: _busy ? null : _refresh, child: const Text('重新核验')),
    ]),
  );
}
