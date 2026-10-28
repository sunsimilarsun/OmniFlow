import 'dart:convert';

import '../storage/backup_digest.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Actual S00 group IO. Receipts describe candidate copies only.
class WorkspaceGroupClient {
  const WorkspaceGroupClient({
    this.channel = const MethodChannel('dev.omniflow/documents.v1'),
  });
  final MethodChannel channel;
  Future<Map<String, Object?>> call(
    String method,
    Map<String, Object?> args,
    String nativeId, {
    String? commit,
  }) async {
    final raw = await channel.invokeMethod<Object?>(method, args);
    if (raw is! Map) throw const FormatException('Missing group receipt');
    final result = Map<String, Object?>.from(raw);
    final generation = result['generation'];
    final scope = result['scope'];
    final scopeMatches =
        (scope == 'single-note-gen1-candidate-copy' && generation == 1) ||
        (scope == 'single-note-versioned-update-candidate' &&
            generation is int &&
            generation >= 2);
    if (result['protocolFormat'] != 'omniflow.workspace-group-executor.v1' ||
        !scopeMatches ||
        result['nativeId'] != nativeId ||
        result['memberCount'] != 2 ||
        result['domainPairDecoded'] != true ||
        !_hash(result['candidateCommitSha256']) ||
        commit != null && result['candidateCommitSha256'] != commit ||
        [
          'authorityActivated',
          'sourceFreshnessChecked',
          'oldWriterFrozen',
          'providerCasGuaranteed',
          'wholeWorkspaceRestored',
          'd2RestoreProof',
          'attachmentBytesIncluded',
        ].any((key) => result[key] != false)) {
      throw const FormatException('Unverified group receipt');
    }
    return result;
  }

  static bool _hash(Object? value) =>
      value is String && RegExp(r'^[0-9a-f]{64}$').hasMatch(value);
}

class WorkspaceGroupPage extends StatefulWidget {
  const WorkspaceGroupPage({
    super.key,
    required this.nativeId,
    required this.title,
    this.client = const WorkspaceGroupClient(),
  });
  final String nativeId, title;
  final WorkspaceGroupClient client;
  @override
  State<WorkspaceGroupPage> createState() => _WorkspaceGroupPageState();
}

class _WorkspaceGroupPageState extends State<WorkspaceGroupPage> {
  static const _locatorKey = 'omniflow_group_copy_locators_v1';
  Map<String, Object?>? _prepared, _backup;
  String? _commit, _pendingCommit, _session, _notice, _error;
  bool _busy = true, _published = false, _restored = false, _preparedIsUpdate = false;
  @override
  void initState() {
    super.initState();
    _run(_recoverLocator);
  }

  Future<void> _run(Future<void> Function() work) async {
    if (mounted)
      setState(() {
        _busy = true;
        _error = null;
      });
    try {
      await work();
    } catch (error) {
      if (mounted)
        setState(
          () => _error = switch (error) {
            PlatformException(code: 'GROUP_RELATIONS_NOT_SUPPORTED') =>
              '此笔记含实体关系，本轮仅支持无关系的普通笔记。',
            PlatformException(code: 'GROUP_EXCERPT_NOT_SUPPORTED') =>
              '摘录需要连同来源关系恢复，暂不支持此操作。',
            PlatformException(code: 'GROUP_CANDIDATE_MISSING') =>
              '未找到完整候选副本；可以重新读取原笔记后核对。',
            PlatformException(code: 'GROUP_NO_SOURCE_CHANGE') =>
              '源笔记与最新候选内容一致，无需新建版本。',
            PlatformException(code: 'GROUP_PARENT_NOT_LATEST') =>
              '已有更新版本，请核对完整候选历史后再创建下一版。',
            PlatformException(code: 'GROUP_HISTORY_INCOMPLETE') =>
              '发现未完成的其他候选写入，需先处理，不会覆盖文件。',
            PlatformException(code: 'GROUP_SOURCE_CHANGED') =>
              '确认前源笔记已变化，未写入；请重新读取并确认。',
            PlatformException(code: 'PERMISSION_REVOKED') =>
              '目录授权已失效，请返回文件工作区重新授权。',
            _ =>
              '本步骤未确认完成；请保留文件并重新核对。${error is PlatformException ? '（${error.code}）' : ''}',
          },
        );
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  // A bounded private hint, never a successful-write or migration receipt.
  Future<Map<String, dynamic>> _locators(SharedPreferences prefs) async {
    await prefs.reload();
    final text = prefs.getString(_locatorKey);
    if (text == null) return {};
    if (text.length > 32768)
      throw const FormatException('Invalid locator index');
    final decoded = jsonDecode(text);
    if (decoded is! Map<String, dynamic> || decoded.length > 64)
      throw const FormatException('Invalid locator index');
    return decoded;
  }

  Future<void> _saveLocator() async {
    final prefs = await SharedPreferences.getInstance();
    final values = await _locators(prefs);
    values.remove(widget.nativeId);
    if (values.length >= 64) values.remove(values.keys.first);
    values[widget.nativeId] = {
      'commit': _commit,
      // A pending hash is a crash recovery hint, NEVER a verified active version.
      if (_pendingCommit != null) 'pendingCommit': _pendingCommit,
      if (_session != null) 'session': _session,
    };
    if (!await prefs.setString(_locatorKey, jsonEncode(values)))
      throw StateError('Locator was not saved');
  }

  Future<void> _recoverLocator() async {
    final values = await _locators(await SharedPreferences.getInstance());
    final value = values[widget.nativeId];
    if (value == null) return;
    if (value is! Map ||
        (value['commit'] != null &&
            !WorkspaceGroupClient._hash(value['commit'])) ||
        (value['pendingCommit'] != null &&
            !WorkspaceGroupClient._hash(value['pendingCommit'])) ||
        (value['commit'] == null && value['pendingCommit'] == null) ||
        (value['commit'] == null && value['session'] != null) ||
        value['session'] != null &&
            (value['session'] is! String ||
                !RegExp(
                  r'^r-[0-9a-f]{64}$',
                ).hasMatch(value['session'] as String))) {
      throw const FormatException('Invalid candidate locator');
    }
    // Generation 1 can crash before any completed commit exists. In that case
    // only pendingCommit is present; verify it without inventing a parent.
    _commit = value['commit'] as String?;
    _pendingCommit = value['pendingCommit'] as String?;
    _session = value['session'] as String?;
    if (_commit != null) await _readCandidate();
    final pending = _pendingCommit;
    if (pending != null) {
      var verified = false;
      try {
        // No automatic write/retry. Promote only a full, independently read
        // manifest+pair that matches the durable pending candidate hash.
        await _readCandidate(verifyCommit: pending);
        verified = true;
      } on Exception {
        // Incomplete/permission-lost/corrupt attempts remain preserved. Do not
        // advance the locator, silently discard the hint or retry SAF writes.
        _notice = '发现尚未确认的候选写入；若已有旧候选则仍可读取，原始文件与待恢复记录已保留。';
      }
      if (verified) {
        _commit = pending;
        _pendingCommit = null;
        _session = null;
        _published = true;
        // An actual prefs failure must remain a visible error, not be misreported
        // as an incomplete SAF candidate. Previous persisted pending hint survives.
        await _saveLocator();
        _notice = '已重新核验上次中断的完整候选版本，旧版本仍保留。';
      }
    }
    if (_session != null) await _readRestore();
  }

  Map<String, Object?> get _reference => {
    'nativeId': widget.nativeId,
    'commitSha256': _commit,
  };

  Future<bool> _confirm(String title, String body) async =>
      await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: Text(title),
          content: Text(body),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('返回'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('确认'),
            ),
          ],
        ),
      ) ==
      true;

  Future<void> _prepare() => _run(() async {
    final update = _published && _commit != null;
    final prepared = await widget.client.call(
      update ? 'groupPrepareNoteUpdateFromNote' : 'groupPrepareFromNote',
      {
        'nativeId': widget.nativeId,
        if (update) 'parentCommitSha256': _commit,
      },
      widget.nativeId,
    );
    if (prepared['manifestJson'] is! String ||
        prepared['markdown'] is! Uint8List ||
        prepared['legacyMetadata'] is! Uint8List ||
        prepared['preparedFrom'] != 'room_transaction_snapshot' ||
        (update && prepared['parentCommitSha256'] != _commit)) {
      throw const FormatException('Incomplete source bundle');
    }
    // Keep the previously verified locator until the new candidate is published.
    // A prepared (or interrupted) update is not an active file version.
    _prepared = prepared;
    _preparedIsUpdate = update;
    _session = null;
    _backup = null;
    _restored = false;
    _notice = update
        ? '已读取当前源笔记，准备了下一代候选；尚未写入。请确认后发布新副本。'
        : '已读取笔记正文和元数据，尚未写入文件。请确认后创建候选副本。';
  });
  Future<void> _publish() async {
    if (!await _confirm(
      '创建笔记候选副本？',
      '在已授权目录追加正文、元数据和校验清单，保留已有版本。若源数据或候选链已变化，将拒绝不安全的更新；不自动同步外部编辑。二进制附件不在此备份内。',
    ))
      return;
    if (!mounted) return;
    await _run(() async {
      final source = _prepared!;
      final candidateCommit = source['candidateCommitSha256'] as String;
      if (_pendingCommit != null && _pendingCommit != candidateCommit) {
        // A different candidate must not hide unresolved original evidence.
        // The existing SAF files are preserved; explicit recovery review is needed.
        throw StateError('Unresolved candidate requires review');
      }
      // Persist the *intent* before any SAF mutation. A crash after manifest
      // publication but before locator commit can then be verified on restart.
      _pendingCommit = candidateCommit;
      await _saveLocator();
      final published = await widget.client.call(
        'groupWriteNoteCandidate',
        {
          'manifestJson': source['manifestJson'],
          'markdown': source['markdown'],
          'legacyMetadata': source['legacyMetadata'],
          'confirmed': true,
        },
        widget.nativeId,
        commit: candidateCommit,
      );
      await _readCandidate(verifyCommit: candidateCommit);
      _commit = candidateCommit;
      _pendingCommit = null;
      _published = true;
      await _saveLocator();
      _prepared = null;
      if (_preparedIsUpdate && published['sourceObservationStable'] != true) {
        _notice = '文件候选已核验，但未证明原数据库在写入期间始终不变。请检查最新内容。';
      }
    });
  }

  Future<void> _readCandidate({String? verifyCommit}) async {
    final target = verifyCommit ?? _commit;
    if (target == null) throw const FormatException('Missing candidate hash');
    if (verifyCommit == null) _published = false;
    await widget.client.call(
      'groupReadNoteCandidate',
      {'nativeId': widget.nativeId, 'commitSha256': target},
      widget.nativeId,
      commit: target,
    );
    if (verifyCommit == null) _published = true;
    _notice = '候选副本的两个成员已从目录回读核验。';
  }

  Future<void> _export() async {
    if (!await _confirm(
      '保存笔记 ZIP 备份？',
      '将核验后的候选副本保存到当前工作区的 Backups 目录。仅包含这一版笔记正文与元数据。',
    ))
      return;
    if (!mounted) return;
    await _run(() async {
      _backup = null;
      final backup = await widget.client.call(
        'groupExportNoteBackup',
        {..._reference, 'confirmed': true},
        widget.nativeId,
        commit: _commit,
      );
      final bytes = backup['archive'];
      if (bytes is! Uint8List ||
          backup['archiveByteLength'] != bytes.length ||
          backupSha256(bytes) != backup['archiveSha256'])
        throw const FormatException('Invalid backup bytes');
      _backup = backup;
      _session = 'r-${backup['archiveSha256']}';
      await _saveLocator();
      _notice = 'ZIP 已保存并回读核验：${backup['backupName']}';
    });
  }

  Future<void> _restore() async {
    if (!await _confirm(
      '恢复到独立目录？',
      '在当前授权工作区的 .omniflow/Restores 中建立独立恢复目录，回读并核验正文和元数据。此步骤不会导入内容库，也不代表整个工作区已恢复。',
    ))
      return;
    if (!mounted) return;
    await _run(() async {
      final result = await widget.client.call(
        'groupRestoreNoteBackup',
        {
          'archive': _backup!['archive'],
          'expectedArchiveSha256': _backup!['archiveSha256'],
          'restoreSessionId': _session,
          'confirmed': true,
        },
        widget.nativeId,
        commit: _commit,
      );
      if (result['restoreSessionId'] != _session ||
          result['isolated_empty_restore_scope'] != true) {
        throw const FormatException('Invalid restore scope');
      }
      await _readRestore();
    });
  }

  Future<void> _readRestore() async {
    _restored = false;
    final result = await widget.client.call(
      'groupReadRestoredNoteCandidate',
      {..._reference, 'restoreSessionId': _session},
      widget.nativeId,
      commit: _commit,
    );
    if (result['restoreSessionId'] != _session ||
        result['isolated_empty_restore_scope'] != true ||
        'r-${result['archiveSha256']}' != _session)
      throw const FormatException('Invalid restored receipt');
    _restored = true;
    _notice = '独立恢复目录已重新读取，正文、元数据和 ZIP 哈希一致。';
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('笔记成组副本与恢复')),
    body: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Text(widget.title, style: Theme.of(context).textTheme.titleLarge),
        const SizedBox(height: 12),
        const Text(
          '试点范围：一条无实体关系的普通笔记，支持手动读取当前数据库版本并追加候选历史。不会覆盖稳定 Markdown，也不自动同步外部编辑；暂不包含二进制附件，内容库仍使用原数据库。',
        ),
        const SizedBox(height: 16),
        if (_busy) const LinearProgressIndicator(),
        if (_notice != null)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 12),
            child: Text(_notice!),
          ),
        if (_error != null)
          Text(
            _error!,
            style: TextStyle(color: Theme.of(context).colorScheme.error),
          ),
        FilledButton(
          onPressed: _busy ? null : _prepare,
          child: const Text('1. 读取当前笔记'),
        ),
        OutlinedButton(
          onPressed: _busy || _prepared == null ? null : _publish,
          child: Text(_preparedIsUpdate ? '2. 发布更新候选' : '2. 创建候选副本'),
        ),
        OutlinedButton(
          onPressed: _busy || !_published || _prepared != null || _pendingCommit != null ? null : _export,
          child: const Text('3. 保存 ZIP 备份'),
        ),
        OutlinedButton(
          onPressed: _busy || _backup == null ? null : _restore,
          child: const Text('4. 恢复到独立目录'),
        ),
        if (_pendingCommit != null)
          const Text('存在待恢复的候选副本；将只核验文件，不自动覆盖旧版本。'),
        if (_commit != null)
          TextButton(
            onPressed: _busy ? null : () => _run(_readCandidate),
            child: const Text('重新核对目录中的候选副本'),
          ),
        if (_session != null)
          TextButton(
            onPressed: _busy ? null : () => _run(_readRestore),
            child: const Text('重新核对独立恢复目录'),
          ),
        if (_restored) const Text('此结果仅验证笔记副本的隔离恢复；旧笔记尚未切换到文件写入。'),
      ],
    ),
  );
}
