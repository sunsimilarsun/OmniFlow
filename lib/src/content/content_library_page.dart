import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../actions/action_context_adapter.dart';
import '../pages/action_hub_page.dart';
import '../pages/ai_content_process_page.dart';
import '../ai/ai_trace_privacy.dart';
import '../excerpts/excerpts_page.dart';
import '../security/ai_credential_adapter.dart';
import 'content_client.dart';
import 'content_editor_page.dart';
import 'documents_workspace_page.dart';
import 'markdown_preview_page.dart';
import 'content_write.dart';

/// The library is created only by an explicit workspace navigation.
/// Router/Home never constructs the ContentClient or opens the Room database.
class ContentLibraryPage extends StatefulWidget {
  const ContentLibraryPage({super.key, this.client});
  final ContentClient? client;

  @override
  State<ContentLibraryPage> createState() => _ContentLibraryPageState();
}

class _ContentLibraryPageState extends State<ContentLibraryPage> {
  late final ContentClient _client;
  late final bool _ownsClient;
  final _search = TextEditingController();
  final _tag = TextEditingController();
  final List<Map<String, Object?>> _rows = [];
  String _filter = 'all';
  String _appliedSearch = '';
  String _appliedTag = '';
  String? _cursor;
  String? _error;
  bool _loading = false;
  bool _hasMore = true;
  bool _partial = false;
  String _indexStatus = 'ready';
  int _autoBuildRounds = 12;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    _ownsClient = widget.client == null;
    _client = widget.client ?? ContentClient();
    scheduleMicrotask(_refresh);
  }

  @override
  void dispose() {
    ++_generation;
    _search.dispose();
    _tag.dispose();
    if (_ownsClient) _client.dispose();
    super.dispose();
  }

  void _refresh() {
    if (!mounted) return;
    ++_generation; // Discard pages belonging to the previous query/filter.
    setState(() {
      // Pin the query for all cursor pages. Typing before Submit must not mix
      // results from two different searches under one native cursor.
      _appliedSearch = _search.text.trim();
      _appliedTag = _tag.text.trim();
      _rows.clear();
      _cursor = null;
      _hasMore = true;
      _partial = false;
      _indexStatus = 'ready';
      _autoBuildRounds = 12;
      _error = null;
      _loading = false;
    });
    unawaited(_loadNext());
  }

  Future<void> _loadNext() async {
    if (_loading || !_hasMore) return;
    final generation = _generation;
    if (_filter == 'tag' && _appliedTag.isEmpty) {
      setState(() { _error = '请输入需要筛选的标签'; });
      return;
    }
    setState(() { _loading = true; _error = null; });
    try {
      if (_appliedSearch.isNotEmpty) {
        final page = await _client.search(
          query: _appliedSearch,
          limit: 30,
          cursor: _cursor,
          kind: _filter == 'note' ? 'note' : null,
          tag: _filter == 'tag' ? _appliedTag : null,
          favoriteOnly: _filter == 'favorite',
          unreadOnly: _filter == 'unread',
          inboxOnly: _filter == 'inbox',
        );
        if (!mounted || generation != _generation) return;
        if (page.hasMore && (page.nextCursor == null || page.nextCursor == _cursor)) {
          throw const ContentProtocolException();
        }
        setState(() {
          _rows.addAll(page.items);
          _hasMore = page.hasMore;
          _cursor = page.nextCursor;
          _partial = page.partial;
          _indexStatus = page.indexStatus;
        });
        if (page.indexStatus == 'building' && _autoBuildRounds > 0) {
          --_autoBuildRounds;
          // The current request completes before starting another bounded
          // native batch. Stop automatically when the page changes/disposes.
          scheduleMicrotask(() {
            if (mounted && generation == _generation) unawaited(_loadNext());
          });
        }
      } else {
        final page = await _client.list(
          limit: 30,
          cursor: _cursor,
          kind: _filter == 'note' ? 'note' : null,
          tag: _filter == 'tag' ? _appliedTag : null,
          favoriteOnly: _filter == 'favorite',
          unreadOnly: _filter == 'unread',
          inboxOnly: _filter == 'inbox',
        );
        if (!mounted || generation != _generation) return;
        if (page.hasMore && (page.nextCursor == null || page.nextCursor == _cursor)) {
          throw const ContentProtocolException();
        }
        setState(() {
          _rows.addAll(page.items);
          _hasMore = page.hasMore;
          _cursor = page.nextCursor;
        });
      }
    } catch (error) {
      if (mounted && generation == _generation) {
        setState(() => _error = _errorLabel(error));
      }
    } finally {
      if (mounted && generation == _generation) setState(() => _loading = false);
    }
  }

  String _errorLabel(Object error) => switch (error) {
    PlatformException(:final code) => '内容数据库请求失败（$code）',
    ContentProtocolException() => '返回的内容协议不兼容',
    _ => '读取失败（${error.runtimeType}）',
  };

  Future<void> _showDocuments() async {
    await Navigator.of(context).push<void>(MaterialPageRoute(
      builder: (_) => DocumentsWorkspacePage(client: _client)));
    if (mounted) _refresh();
  }

  Future<void> _create() async {
    final result = await Navigator.of(context).push<ContentMutation>(
      MaterialPageRoute(builder: (_) => ContentEditorPage(client: _client)),
    );
    if (!mounted || result == null) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:
        Text(result.sourceDuplicate ? '已定位已有内容' : '内容已写入数据库')));
    _refresh();
  }

  Future<void> _openExcerptSource(BuildContext from, String itemId,
      Map<String, Object?>? anchor) async {
    await Navigator.of(from).push<void>(MaterialPageRoute(builder: (_) =>
        ContentDetailPage(itemId: itemId, client: _client, anchor: anchor)));
  }

  Future<void> _showExcerpts() async {
    await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) =>
        ContentExcerptsPage(client: _client, onOpenSource: _openExcerptSource)));
    if (mounted) _refresh();
  }

  Future<void> _open(String itemId, {Map<String, Object?>? anchor}) async {
    await Navigator.of(context).push<void>(
      MaterialPageRoute(builder: (_) =>
          ContentDetailPage(itemId: itemId, client: _client, anchor: anchor)),
    );
    if (mounted) _refresh();
  }

  @override
  Widget build(BuildContext context) {
    final filters = <(String, String)>[
      ('all', '全部'), ('inbox', '待整理'),
      ('unread', '稍后阅读'), ('favorite', '收藏'),
      ('note', '笔记'), ('tag', '标签'),
    ];
    return Scaffold(
      appBar: AppBar(
        title: const Text('内容库'),
        actions: [
          IconButton(tooltip: '刷新', icon: const Icon(Icons.refresh),
              onPressed: _refresh),
          IconButton(tooltip: '我的摘录', icon: const Icon(Icons.bookmarks_outlined),
              onPressed: _showExcerpts),
          IconButton(tooltip: '用户文件', icon: const Icon(Icons.folder_open_outlined),
              onPressed: _showDocuments),
          IconButton(tooltip: '新建内容', icon: const Icon(Icons.add),
              onPressed: _create),
        ],
      ),
      floatingActionButton: FloatingActionButton.extended(
        onPressed: _create, icon: const Icon(Icons.edit_note), label: const Text('新建')),
      body: SafeArea(child: Column(children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
          child: TextField(
            controller: _search, maxLength: 128,
            decoration: InputDecoration(
              labelText: '搜索标题、正文、标签和来源',
              prefixIcon: const Icon(Icons.search),
              border: const OutlineInputBorder(),
              suffixIcon: IconButton(tooltip: '搜索', icon: const Icon(Icons.arrow_forward),
                  onPressed: _refresh),
            ),
            onSubmitted: (_) => _refresh(),
          ),
        ),
        SizedBox(
          height: 48,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 12),
            children: [
              for (final (value, label) in filters)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 4),
                  child: ChoiceChip(
                    selected: _filter == value, label: Text(label),
                    onSelected: (_) {
                      _filter = value;
                      _refresh();
                    },
                  ),
                ),
            ],
          ),
        ),
        if (_filter == 'tag')
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
            child: TextField(
              controller: _tag,
              decoration: InputDecoration(
                labelText: '按标签精确筛选',
                suffixIcon: IconButton(onPressed: _refresh,
                    icon: const Icon(Icons.arrow_forward), tooltip: '应用'),
              ),
              onSubmitted: (_) => _refresh(),
            ),
          ),
        if (_partial || _indexStatus != 'ready')
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
            child: Text(
              _indexStatus == 'building'
                  ? '正在分批建立旧内容的全文索引。完成前不报告无匹配结果。'
                  : _indexStatus == 'degraded'
                      ? '部分内容索引失败；正文仍保留，当前结果可能不完整。'
                      : '本页已达到候选复核预算，可继续加载后续结果。',
              style: Theme.of(context).textTheme.bodySmall,
            ),
          ),
        Expanded(child: _rows.isEmpty
            ? Center(child: _loading
                ? const CircularProgressIndicator()
                : _error != null
                    ? Column(mainAxisSize: MainAxisSize.min, children: [
                        Text(_error!, textAlign: TextAlign.center),
                        const SizedBox(height: 8),
                        TextButton(onPressed: _loadNext, child: const Text('重试')),
                      ])
                    : _indexStatus == 'building'
                        ? Column(mainAxisSize: MainAxisSize.min, children: [
                            const Text('正在建立正文索引，尚不能判断是否有命中'),
                            const SizedBox(height: 8),
                            TextButton(onPressed: _loadNext,
                                child: const Text('继续建立索引')),
                          ])
                        : _hasMore
                            ? Column(mainAxisSize: MainAxisSize.min, children: [
                                const Text('本批候选尚未匹配，仍有结果待核查'),
                                TextButton(onPressed: _loadNext,
                                    child: const Text('继续搜索')),
                              ])
                            : Text(_indexStatus == 'degraded'
                                ? '已索引内容中没有命中；部分记录尚未成功索引'
                                : '没有符合条件的内容'))
            : ListView.builder(
                itemCount: _rows.length + 1,
                itemBuilder: (context, index) {
                  if (index == _rows.length) {
                    if (_error != null) {
                      return ListTile(
                        title: Text(_error!), trailing: TextButton(
                            onPressed: _loadNext, child: const Text('重试')),
                      );
                    }
                    if (!_hasMore) {
                      return Padding(padding: const EdgeInsets.all(24),
                          child: Center(child: Text(_indexStatus == 'degraded'
                              ? '已加载已索引范围内的结果，部分内容索引失败'
                              : '已加载全部结果')));
                    }
                    if (!_loading) {
                      // Loads only the next native cursor page.
                      WidgetsBinding.instance.addPostFrameCallback((_) {
                        if (mounted && !_loading) unawaited(_loadNext());
                      });
                    }
                    return const Padding(padding: EdgeInsets.all(20),
                        child: Center(child: CircularProgressIndicator()));
                  }
                  final item = _rows[index];
                  final id = item['itemId'] as String?;
                  final favorite = item['favorite'] == true;
                  final unread = item['readAt'] == null;
                  return ListTile(
                    leading: Icon(item['kind'] == 'note' ? Icons.edit_note_outlined :
                        Icons.article_outlined),
                    title: Text(item['title'] as String? ?? '', maxLines: 2,
                        overflow: TextOverflow.ellipsis),
                    subtitle: Text(
                      (item['snippet'] as String?)?.trim().isNotEmpty == true
                          ? item['snippet'] as String
                          : [
                              (item['sourceLabel'] as String? ?? '').trim(),
                              item['bodyState'] == 'link_only' ? '仅链接' :
                                  item['bodyState'] == 'unavailable' ? '正文提取失败' :
                                  item['bodyCoverage'] == 'excerpt' ? '已保存摘录' :
                                  item['bodyCoverage'] == 'full' ? '已保存正文' : '正文状态未知',
                              if (item['inboxPending'] == true) '待整理',
                              if (unread) '未读',
                            ].where((part) => part.isNotEmpty).join(' · '),
                      maxLines: 3, overflow: TextOverflow.ellipsis,
                    ),
                    trailing: favorite ? const Icon(Icons.star, size: 19) : null,
                    onTap: id == null ? null : () => _open(
                      id,
                      anchor: item['anchor'] is Map
                          ? Map<String, Object?>.from(item['anchor'] as Map)
                          : null,
                    ),
                  );
                },
              )),
      ])),
    );
  }
}

class ContentDetailPage extends StatefulWidget {
  const ContentDetailPage({super.key, required this.itemId, required this.client,
      this.anchor, this.aiTracePrivacy});
  final String itemId;
  final ContentClient client;
  final Map<String, Object?>? anchor;
  final AiTracePrivacyService? aiTracePrivacy;
  @override
  State<ContentDetailPage> createState() => _ContentDetailPageState();
}

class _ContentDetailPageState extends State<ContentDetailPage> {
  ContentEntry? _entry;
  String? _error;
  bool _loading = true;
  bool _writing = false;
  bool _openingAction = false;
  int _sourceGeneration = 0;
  Future<void> Function()? _retryPending;
  late final AiTracePrivacyService _aiTracePrivacy;

  @override
  void initState() {
    super.initState();
    _aiTracePrivacy = widget.aiTracePrivacy ?? AiTracePrivacyService();
    unawaited(_load());
  }

  Future<void> _load() async {
    if (!mounted) return;
    final generation = ++_sourceGeneration;
    setState(() { _loading = true; _error = null; });
    try {
      final result = await widget.client.get(widget.itemId);
      if (!mounted || generation != _sourceGeneration) return;
      setState(() => _entry = result);
    } catch (error) {
      if (mounted && generation == _sourceGeneration) setState(() =>
          _error = error is PlatformException ? '读取失败（${error.code}）' : '读取详情失败');
    } finally {
      if (mounted && generation == _sourceGeneration) setState(() => _loading = false);
    }
  }

  Future<void> _mutate(
    String method,
    String idempotencyKey,
    Future<ContentMutation> Function() send,
    {bool delete = false, bool resume = false,
     Future<AiTracePrivacyReceipt> Function()? onDeleted}
  ) async {
    if (_writing) return;
    setState(() { _writing = true; _error = null; });
    try {
      final writer = ContentWriteService(widget.client);
      final result = resume
          ? await writer.recover(
              method: method, idempotencyKey: idempotencyKey, send: send)
          : await writer.run(
              method: method, idempotencyKey: idempotencyKey, send: send);
      _retryPending = null;
      if (!mounted) return;
      if (delete && result.deleted) {
        try {
          final cleared = await onDeleted?.call();
          if (!mounted) return;
          if (cleared != null) {
            ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(
              '已清理 ${cleared.removedRuns} 条 AI 快照、'
              '${cleared.removedConversations} 个关联对话；另存文稿保留。')));
          }
          Navigator.pop(context);
        } catch (_) {
          // B05 already committed. Preserve its original write key/arguments.
          if (mounted) setState(() {
            _retryPending = () => _mutate(method, idempotencyKey, send,
                delete: delete, resume: true, onDeleted: onDeleted);
            _error = '内容库已删除，但关联 AI 快照清理未完成。'
                '请查询原回执并重试；不要将此状态视为彻底清除。';
          });
        }
        return;
      }
      await _load();
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('更改已写入数据库')));
    } on ContentWriteUncertain {
      if (mounted) setState(() {
        _retryPending = () => _mutate(method, idempotencyKey, send,
            delete: delete, resume: true, onDeleted: onDeleted);
        _error = '写入回执未确认；可以使用同一幂等键核对和重试。';
      });
    } on PlatformException catch (error) {
      if (mounted) setState(() {
        _retryPending = null;
        _error = error.code == 'REVISION_CONFLICT'
            ? '版本已变化。请重新加载后操作；原有记录不会被覆盖。'
            : '内容操作失败（${error.code}）';
      });
    } finally {
      if (mounted) setState(() => _writing = false);
    }
  }

  Future<void> _flag({bool? read, bool? favorite, bool? inboxPending}) async {
    final entry = _entry;
    if (entry == null || _writing || _retryPending != null) return;
    final key = ContentClient.newIdempotencyKey();
    await _mutate('setFlags', key, () => widget.client.setFlags(
      itemId: entry.itemId, expectedRevision: entry.revision,
      idempotencyKey: key, read: read, favorite: favorite,
      inboxPending: inboxPending,
    ));
  }

  Future<void> _archiveNote(bool archived) async {
    final entry = _entry;
    if (entry == null || entry.kind != 'note' || _writing ||
        _retryPending != null) return;
    final key = ContentClient.newIdempotencyKey();
    await _mutate('setNoteArchived', key, () => widget.client.setNoteArchived(
      itemId: entry.itemId, expectedRevision: entry.revision,
      idempotencyKey: key, archived: archived,
    ));
  }

  String? _traceRunId(ContentEntry entry) {
    for (final tag in entry.tags) {
      if (tag.startsWith('ai-run-') && tag.length > 'ai-run-'.length) {
        return tag.substring('ai-run-'.length);
      }
    }
    return null;
  }

  Future<void> _processWithAi() async {
    final entry = _entry;
    if (entry == null || entry.body.isEmpty || entry.bodyState == 'link_only' ||
        entry.bodyState == 'unavailable' || _writing || _retryPending != null) return;
    await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) =>
        AiContentProcessPage(
          source: entry,
          contentClient: widget.client,
          credentialStore: SecureAiCredentialAdapter(),
        )));
    if (mounted) await _load();
  }

  /// Re-read the current content before capturing. This does not send a
  /// command or approve any operation; Action Hub still requires confirmation.
  Future<void> _actOnContent() async {
    final entry = _entry;
    if (entry == null || _loading || _writing || _openingAction ||
        _retryPending != null) return;
    final generation = _sourceGeneration;
    setState(() { _openingAction = true; _error = null; });
    try {
      final current = await widget.client.get(entry.itemId);
      if (!mounted || generation != _sourceGeneration) return;
      if (current.revision != entry.revision || current.body != entry.body ||
          current.bodyState != entry.bodyState ||
          current.bodyCoverage != entry.bodyCoverage ||
          current.fields['originUrl'] != entry.fields['originUrl']) {
        setState(() => _error = '内容在打开动作前已发生变化，请重新读取后再选择。');
        return;
      }
      final snapshot = ActionContextAdapter.fromContentDetail(
        itemId: current.itemId,
        revision: current.revision,
        navigationGeneration: generation,
        body: current.body,
        bodyState: current.bodyState,
        bodyCoverage: current.bodyCoverage,
        originUrl: current.fields['originUrl'] as String?,
      );
      if (!ActionContextAdapter.isCurrent(
        snapshot, sourceId: widget.itemId,
        navigationGeneration: _sourceGeneration,
        sourceRevision: current.revision,
      )) return;
      if (!mounted) return;
      await Navigator.of(context).push<void>(MaterialPageRoute(
        builder: (_) => ActionHubPage(initialContext: snapshot),
      ));
    } on FormatException catch (error) {
      if (mounted) setState(() =>
          _error = '无法使用这条内容作为上下文：' + error.message);
    } on PlatformException catch (error) {
      if (mounted) setState(() =>
          _error = '复核内容失败（' + error.code + '），未打开动作');
    } catch (_) {
      if (mounted) setState(() => _error = '复核内容失败，未打开动作');
    } finally {
      if (mounted) setState(() => _openingAction = false);
    }
  }

  Future<void> _openTrace(String runId) async {
    await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) =>
        AiTraceSnapshotPage(runId: runId, contentClient: widget.client)));
  }

  Future<void> _captureExcerpt() async {
    final entry = _entry;
    if (entry == null || entry.body.isEmpty || _writing || _retryPending != null) return;
    final mutation = await Navigator.of(context).push<ContentMutation>(
      MaterialPageRoute(builder: (_) =>
          ExcerptCapturePage(client: widget.client, sourceItemId: entry.itemId)),
    );
    if (!mounted || mutation == null) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(
      content: Text(mutation.sourceDuplicate
          ? '相同原文选区已有摘录；未覆盖原批注'
          : '摘录与引用关系已写入内容库'),
    ));
    await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) =>
        ExcerptDetailPage(
          itemId: mutation.itemId, client: widget.client,
          onOpenSource: (from, itemId, anchor) async {
            await Navigator.of(from).push<void>(MaterialPageRoute(builder: (_) =>
                ContentDetailPage(
                  itemId: itemId, client: widget.client, anchor: anchor)));
          },
        )));
  }

  Future<void> _edit() async {
    final entry = _entry;
    if (entry == null || _writing || _retryPending != null) return;
    final updated = await Navigator.of(context).push<ContentMutation>(
      MaterialPageRoute(builder: (_) =>
          ContentEditorPage(client: widget.client, entry: entry)),
    );
    if (updated != null && mounted) await _load();
  }

  Future<void> _remove() async {
    final entry = _entry;
    if (entry == null || _writing || _retryPending != null) return;
    AiTracePrivacyPreview preview;
    try {
      preview = await _aiTracePrivacy.inspect(entry.itemId);
    } catch (_) {
      if (mounted) setState(() =>
          _error = '无法核对关联 AI 快照或对话，已取消删除，避免遗留正文副本。');
      return;
    }
    if (!mounted) return;
    final confirmed = await showDialog<bool>(context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('删除这条内容？'),
        content: Text('将从内容库移除这条记录，并清理本地 '
            '${preview.runCount} 条 AI 输入快照与 '
            '${preview.chatCount} 个关联 AI 对话（包括其后续消息）。'
            '已另存的 AI 文稿不会删除（其中 ${preview.savedArtifactCount} 条有明确追溯关系）。'
            '不会删除网站、RSS 订阅或更改订阅已读状态。'
            '注意：内容库目前使用软删除，本操作不等于备份或数据库文件的物理擦除。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
              child: const Text('删除')),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    final key = ContentClient.newIdempotencyKey();
    await _mutate('delete', key, () => widget.client.delete(
      itemId: entry.itemId, expectedRevision: entry.revision,
      idempotencyKey: key,
    ), delete: true,
       onDeleted: () => _aiTracePrivacy.purgeAfterConfirmedDelete(entry.itemId));
  }

  ({String before, String quote, String after, bool relocated})?
      _resolveHit(ContentEntry entry) {
    final anchor = widget.anchor;
    if (anchor == null || anchor['quote'] is! String) return null;
    final quote = anchor['quote'] as String;
    if (quote.isEmpty || entry.body.isEmpty) return null;
    final start = anchor['start'];
    final end = anchor['end'];
    var offset = -1;
    var relocated = false;
    if (anchor['bodyHash'] == entry.fields['bodyHash'] &&
        start is int && end is int &&
        start >= 0 && end > start && end <= entry.body.length &&
        entry.body.substring(start, end) == quote) {
      offset = start;
    } else {
      // Durable B10 excerpts may never guess a new location after any source
      // change. B05 transient search anchors retain legacy unique relocation.
      if (anchor['requireExactHash'] == true) return null;
      // Old hash or invalid offsets: relocate only an unambiguous exact quote.
      // Never highlight a guessed occurrence when the quote is duplicated.
      final first = entry.body.indexOf(quote);
      if (first < 0 || entry.body.indexOf(quote, first + quote.length) >= 0) {
        return null;
      }
      offset = first;
      relocated = true;
    }
    final afterStart = offset + quote.length;
    final afterEnd = afterStart + 72 < entry.body.length
        ? afterStart + 72 : entry.body.length;
    return (
      before: entry.body.substring(offset > 48 ? offset - 48 : 0, offset),
      quote: quote,
      after: entry.body.substring(afterStart, afterEnd),
      relocated: relocated,
    );
  }

  @override
  Widget build(BuildContext context) {
    final entry = _entry;
    final hit = entry == null ? null : _resolveHit(entry);
    final traceRunId = entry == null ? null : _traceRunId(entry);
    return Scaffold(
      appBar: AppBar(
        title: const Text('内容详情'),
        actions: [
          IconButton(tooltip: '重新读取', icon: const Icon(Icons.refresh),
              onPressed: _writing ? null : _load),
          IconButton(tooltip: '编辑', icon: const Icon(Icons.edit_outlined),
              onPressed: entry == null || _writing || _retryPending != null ? null : _edit),
          IconButton(tooltip: '删除', icon: const Icon(Icons.delete_outline),
              onPressed: entry == null || _writing || _retryPending != null ? null : _remove),
        ],
      ),
      body: _loading && entry == null
          ? const Center(child: CircularProgressIndicator())
          : entry == null
              ? Center(child: Column(mainAxisSize: MainAxisSize.min, children: [
                  Text(_error ?? '此内容无法打开'),
                  TextButton(onPressed: _load, child: const Text('重试')),
                ]))
              : SafeArea(child: ListView(
                  padding: const EdgeInsets.all(18),
                  children: [
                    Text(entry.title, style: Theme.of(context).textTheme.headlineSmall),
                    const SizedBox(height: 8),
                    Text('类型：${entry.kind} · 版本：${entry.revision}'),
                    Text('正文状态：${entry.bodyState} · 保存范围：${entry.bodyCoverage}'),
                    if ((entry.fields['sourceLabel'] as String? ?? '').isNotEmpty)
                      Text('来源：${entry.fields['sourceLabel']}'),
                    if (entry.fields['originUrl'] case final String url)
                      SelectableText('原始链接：$url'),
                    const SizedBox(height: 10),
                    Wrap(spacing: 6, children: [
                      for (final tag in entry.tags) Chip(label: Text(tag)),
                    ]),
                    const SizedBox(height: 8),
                    Wrap(spacing: 8, runSpacing: 8, children: [
                      if (entry.body.isNotEmpty ||
                          entry.fields['originUrl'] is String)
                        OutlinedButton.icon(
                          key: const Key('content-context-action'),
                          onPressed: _loading || _writing || _openingAction ||
                                  _retryPending != null
                              ? null : _actOnContent,
                          icon: const Icon(Icons.touch_app_outlined),
                          label: const Text('操作这段内容'),
                        ),
                      if (traceRunId != null)
                        OutlinedButton.icon(
                          key: const Key('content-ai-trace'),
                          onPressed: _writing ? null : () => _openTrace(traceRunId),
                          icon: const Icon(Icons.link_outlined),
                          label: const Text('查看 AI 输入引用'),
                        )
                      else if (entry.body.isNotEmpty && entry.bodyState != 'link_only' &&
                          entry.bodyState != 'unavailable')
                        FilledButton.tonalIcon(
                          key: const Key('content-ai-process'),
                          onPressed: _writing || _retryPending != null ? null : _processWithAi,
                          icon: const Icon(Icons.auto_awesome_outlined),
                          label: const Text('用 AI 处理已保存正文'),
                        ),
                    ]),
                    if (entry.body.isNotEmpty && entry.bodyState != 'link_only' &&
                        entry.bodyState != 'unavailable')
                      Align(alignment: Alignment.centerLeft,
                        child: OutlinedButton.icon(
                          key: const Key('b10-excerpt-action'),
                          onPressed: _writing || _retryPending != null
                              ? null : _captureExcerpt,
                          icon: const Icon(Icons.format_quote),
                          label: const Text('摘录原文选区'),
                        )),
                    const SizedBox(height: 8),
                    Wrap(spacing: 12, runSpacing: 8, children: [
                      FilterChip(
                        key: const Key('content-inbox-flag'),
                        label: const Text('待整理'),
                        selected: entry.inboxPending,
                        onSelected: _writing || _retryPending != null ? null :
                            (value) => _flag(inboxPending: value),
                      ),
                      if (entry.kind == 'note')
                        FilterChip(
                          label: const Text('归档'),
                          selected: entry.fields['archivedAt'] != null,
                          onSelected: _writing || _retryPending != null ? null :
                              _archiveNote,
                        ),
                      FilterChip(
                        label: const Text('收藏'),
                        selected: entry.favorite,
                        onSelected: _writing || _retryPending != null ? null :
                            (value) => _flag(favorite: value),
                      ),
                      const SizedBox(width: 12),
                      FilterChip(
                        label: Text(entry.fields['readAt'] == null ? '稍后阅读' : '已读'),
                        selected: entry.fields['readAt'] == null,
                        onSelected: _writing || _retryPending != null ? null :
                            (value) => _flag(read: !value),
                      ),
                    ]),
                    if (_writing) const LinearProgressIndicator(),
                    if (_error != null) ...[
                      const SizedBox(height: 10),
                      Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
                      if (_retryPending != null)
                        TextButton(onPressed: _writing ? null : _retryPending,
                            child: const Text('查询上次回执并重试')),
                      if (_retryPending == null)
                        TextButton(onPressed: _load, child: const Text('重新加载')),
                    ],
                    const Divider(height: 30),
                    if (widget.anchor != null) ...[
                      if (hit != null) ...[
                        Text(hit.relocated ? '命中位置（按引用重新定位）' : '命中位置',
                            style: Theme.of(context).textTheme.titleMedium),
                        const SizedBox(height: 6),
                        SelectableText.rich(TextSpan(
                          style: DefaultTextStyle.of(context).style,
                          children: [
                            TextSpan(text: hit.before),
                            TextSpan(text: hit.quote, style: TextStyle(
                              fontWeight: FontWeight.bold,
                              backgroundColor: Theme.of(context).colorScheme.secondaryContainer,
                            )),
                            TextSpan(text: hit.after),
                          ],
                        )),
                      ] else
                        Text('保存的命中位置已失效，无法可靠地在当前正文中重新定位。',
                            style: Theme.of(context).textTheme.bodySmall),
                      const Divider(height: 30),
                    ],
                    if (entry.kind == 'note' && entry.bodyFormat == 'markdown')
                      Align(alignment: Alignment.centerLeft,
                        child: TextButton.icon(
                          icon: const Icon(Icons.preview_outlined),
                          label: const Text('预览 Markdown'),
                          onPressed: () => Navigator.of(context).push<void>(
                            MaterialPageRoute(builder: (_) =>
                              MarkdownPreviewPage(title: entry.title, source: entry.body)),
                          ),
                        )),
                    if (entry.bodyState == 'link_only')
                      const Text('仅保存了链接，没有离线正文。')
                    else if (entry.bodyState == 'unavailable')
                      const Text('正文提取失败，没有保存离线正文。')
                    else
                      SelectableText(entry.body),
                  ],
                )),
    );
  }
}
