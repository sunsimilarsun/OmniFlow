import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'content_client.dart';
import 'content_editor_page.dart';
import 'content_library_page.dart';

/// Dedicated notes surface backed by the SAME B05 ContentClient/Room NOTE rows.
/// No note-specific SharedPreferences or second content database is constructed.
class NotesPage extends StatefulWidget {
  const NotesPage({super.key, this.client});
  final ContentClient? client;

  @override
  State<NotesPage> createState() => _NotesPageState();
}

class _NotesPageState extends State<NotesPage> {
  late final ContentClient _client;
  late final bool _ownsClient;
  final _searchController = TextEditingController();
  final List<Map<String, Object?>> _notes = [];
  bool _archived = false;
  bool _loading = false;
  bool _hasMore = true;
  bool _partial = false;
  String _indexStatus = 'ready';
  String _query = '';
  String? _cursor;
  String? _error;
  int _generation = 0;
  int _autoIndexRounds = 12;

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
    _searchController.dispose();
    if (_ownsClient) _client.dispose();
    super.dispose();
  }

  void _refresh() {
    if (!mounted) return;
    ++_generation;
    setState(() {
      _query = _searchController.text.trim();
      _notes.clear();
      _cursor = null;
      _error = null;
      _loading = false;
      _hasMore = true;
      _partial = false;
      _indexStatus = 'ready';
      _autoIndexRounds = 12;
    });
    unawaited(_loadNext());
  }

  Future<void> _loadNext() async {
    if (_loading || !_hasMore) return;
    final generation = _generation;
    setState(() { _loading = true; _error = null; });
    try {
      late final List<Map<String, Object?>> rows;
      late final String? nextCursor;
      late final bool hasMore;
      var partial = false;
      var status = 'ready';
      if (_archived || _query.isEmpty) {
        // The archived content is intentionally not in B05's FTS index.
        // For archived notes, allow title search without claiming body search.
        final page = await _client.list(
          kind: 'note', archivedOnly: _archived,
          titleQuery: _query.isEmpty ? null : _query,
          limit: 30, cursor: _cursor,
        );
        rows = page.items;
        nextCursor = page.nextCursor;
        hasMore = page.hasMore;
      } else {
        final page = await _client.search(
          query: _query, kind: 'note', limit: 30, cursor: _cursor,
        );
        rows = page.items;
        nextCursor = page.nextCursor;
        hasMore = page.hasMore;
        partial = page.partial;
        status = page.indexStatus;
      }
      if (!mounted || generation != _generation) return;
      if (hasMore && (nextCursor == null || nextCursor == _cursor)) {
        throw const ContentProtocolException();
      }
      setState(() {
        _notes.addAll(rows);
        _cursor = nextCursor;
        _hasMore = hasMore;
        _partial = partial;
        _indexStatus = status;
      });
      if (status == 'building' && _autoIndexRounds > 0) {
        --_autoIndexRounds;
        scheduleMicrotask(() {
          if (mounted && generation == _generation) unawaited(_loadNext());
        });
      }
    } catch (error) {
      if (mounted && generation == _generation) {
        setState(() => _error = error is PlatformException
            ? '读取备忘录失败（${error.code}）'
            : error is ContentProtocolException
                ? '备忘录协议不兼容' : '备忘录读取失败');
      }
    } finally {
      if (mounted && generation == _generation) setState(() => _loading = false);
    }
  }

  Future<void> _create() async {
    final result = await Navigator.of(context).push<ContentMutation>(
      MaterialPageRoute(builder: (_) =>
          ContentEditorPage(client: _client, captureKind: 'note')),
    );
    if (!mounted || result == null) return;
    _refresh();
  }

  Future<void> _open(String itemId) async {
    await Navigator.of(context).push<void>(MaterialPageRoute(
      builder: (_) => ContentDetailPage(itemId: itemId, client: _client),
    ));
    if (mounted) _refresh();
  }

  Future<void> _edit(String itemId) async {
    try {
      final entry = await _client.get(itemId);
      if (!mounted) return;
      if (entry.kind != 'note') return;
      final result = await Navigator.of(context).push<ContentMutation>(
        MaterialPageRoute(builder: (_) =>
            ContentEditorPage(client: _client, entry: entry)),
      );
      if (mounted && result != null) _refresh();
    } on PlatformException catch (error) {
      if (mounted) ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('无法编辑备忘录（${error.code}）')),
      );
    }
  }

  String _updatedLabel(Object? raw) {
    if (raw is! int || raw < 0) return '更新时间未知';
    final date = DateTime.fromMillisecondsSinceEpoch(raw);
    String two(int value) => value.toString().padLeft(2, '0');
    return '${date.year}-${two(date.month)}-${two(date.day)} '
        '${two(date.hour)}:${two(date.minute)}';
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('备忘录'),
      actions: [
        IconButton(tooltip: '刷新备忘录', onPressed: _refresh,
          icon: const Icon(Icons.refresh)),
        IconButton(tooltip: '新建备忘录', onPressed: _create,
          icon: const Icon(Icons.note_add_outlined)),
      ],
    ),
    floatingActionButton: FloatingActionButton.extended(
      onPressed: _create,
      icon: const Icon(Icons.add),
      label: const Text('新建备忘录'),
    ),
    body: SafeArea(child: Column(children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
        child: TextField(
          controller: _searchController,
          maxLength: 128,
          onSubmitted: (_) => _refresh(),
          decoration: InputDecoration(
            labelText: _archived ? '搜索归档备忘录标题' : '搜索备忘录标题与正文',
            border: const OutlineInputBorder(),
            prefixIcon: const Icon(Icons.search),
            suffixIcon: IconButton(
              onPressed: _refresh, tooltip: '执行搜索',
              icon: const Icon(Icons.arrow_forward),
            ),
          ),
        ),
      ),
      Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
        child: Row(children: [
          ChoiceChip(
            label: const Text('当前备忘录'),
            selected: !_archived,
            onSelected: (_) { _archived = false; _refresh(); },
          ),
          const SizedBox(width: 8),
          ChoiceChip(
            label: const Text('已归档'),
            selected: _archived,
            onSelected: (_) { _archived = true; _refresh(); },
          ),
        ]),
      ),
      if (_archived && _query.isNotEmpty)
        const Padding(
          padding: EdgeInsets.symmetric(horizontal: 16),
          child: Text('归档内容暂不参与全文索引；此处仅按标题查找。'),
        ),
      if (_partial || _indexStatus != 'ready')
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Text(
            _indexStatus == 'building'
                ? '正在分批建立全文索引，搜索结果尚未完整。'
                : _indexStatus == 'degraded'
                    ? '部分备忘录索引失败，结果可能不完整。'
                    : '本批结果仅覆盖部分候选，可继续加载。',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        ),
      Expanded(child: _notes.isEmpty && !_loading
          ? Center(child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(_error ?? (_hasMore ? '正在获取备忘录'
                    : _archived ? '没有已归档的备忘录' : '没有符合条件的备忘录')),
                if (_error != null || _hasMore)
                  TextButton(onPressed: _loadNext, child: const Text('继续加载')),
              ],
            ))
          : ListView.builder(
              itemCount: _notes.length + 1,
              itemBuilder: (context, index) {
                if (index == _notes.length) {
                  if (_loading) return const Padding(
                    padding: EdgeInsets.all(18),
                    child: Center(child: CircularProgressIndicator()),
                  );
                  if (!_hasMore && _error == null) {
                    return const Padding(
                      padding: EdgeInsets.only(bottom: 96, top: 12),
                      child: Center(child: Text('已加载全部备忘录')),
                    );
                  }
                  return Padding(
                    padding: const EdgeInsets.only(bottom: 96),
                    child: Center(child: TextButton(
                      onPressed: _loadNext,
                      child: Text(_error == null ? '加载更多' : '重试加载'),
                    )),
                  );
                }
                final note = _notes[index];
                final itemId = note['itemId'] as String?;
                return ListTile(
                  leading: const Icon(Icons.description_outlined),
                  title: Text(note['title'] as String? ?? '',
                      maxLines: 2, overflow: TextOverflow.ellipsis),
                  subtitle: Text([
                    if (note['snippet'] case final String snippet
                        when snippet.trim().isNotEmpty) snippet,
                    _updatedLabel(note['updatedAt']),
                    if (note['favorite'] == true) '已收藏',
                  ].join(' · '), maxLines: 3, overflow: TextOverflow.ellipsis),
                  trailing: IconButton(
                    tooltip: '编辑备忘录',
                    icon: const Icon(Icons.edit_outlined),
                    onPressed: itemId == null ? null : () => _edit(itemId),
                  ),
                  onTap: itemId == null ? null : () => _open(itemId),
                );
              },
            )),
    ])),
  );
}
