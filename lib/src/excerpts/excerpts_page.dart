import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../content/content_client.dart';
import '../content/content_write.dart';
import 'excerpt_anchor.dart';

/// The host supplies the existing B05 detail route. B10 does not open another
/// content database, own the shared navigation tree, or add a second Reader.
typedef ExcerptSourceOpener = Future<void> Function(
    BuildContext context, String itemId, Map<String, Object?>? anchor);

class ExcerptCapturePage extends StatefulWidget {
  const ExcerptCapturePage({
    super.key, required this.client, required this.sourceItemId,
  });
  final ContentClient client;
  final String sourceItemId;

  @override
  State<ExcerptCapturePage> createState() => _ExcerptCapturePageState();
}

class _ExcerptCapturePageState extends State<ExcerptCapturePage> {
  final _body = TextEditingController();
  final _annotation = TextEditingController();
  ContentEntry? _source;
  TextSelection _selection = const TextSelection.collapsed(offset: -1);
  bool _loading = true;
  bool _saving = false;
  bool _uncertain = false;
  String? _error;
  String? _pendingKey;
  ExcerptAnchor? _pendingAnchor;
  Map<String, Object?>? _pendingDraft;

  @override
  void initState() {
    super.initState();
    _body.addListener(_trackSelection);
    unawaited(_load());
  }

  void _trackSelection() {
    if (_loading || _saving || _uncertain || !mounted) return;
    final selection = _body.selection;
    if (selection != _selection) setState(() => _selection = selection);
  }

  @override
  void dispose() {
    _body.removeListener(_trackSelection);
    _body.dispose();
    _annotation.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    if (_saving || _uncertain) return;
    setState(() { _loading = true; _error = null; });
    try {
      final source = await widget.client.get(widget.sourceItemId);
      if (!mounted) return;
      setState(() {
        _source = source;
        _body.text = source.body;
        _selection = const TextSelection.collapsed(offset: -1);
      });
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = '无法读取原文（${error.code}）');
    } catch (_) {
      if (mounted) setState(() => _error = '原文读取失败，请稍后重试');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _save() async {
    if (_saving) return;
    setState(() { _saving = true; _error = null; });
    try {
      final ExcerptAnchor anchor;
      final Map<String, Object?> draft;
      final String key;
      if (_uncertain) {
        anchor = _pendingAnchor!;
        draft = _pendingDraft!;
        key = _pendingKey!;
      } else {
        final source = _source;
        if (source == null) throw const FormatException('原文未加载');
        anchor = ExcerptAnchor.capture(source, _selection);
        // Re-read before submission. B05 create validates the relation target
        // transactionally; body mutation between this read and commit is still
        // possible, and the saved citation then reports stale, never relocates.
        final current = await widget.client.get(source.itemId);
        if (!anchor.matches(current)) {
          throw const FormatException('原文已经变化，请重新加载后重新选择');
        }
        draft = anchor.noteDraft(current.title, _annotation.text);
        key = ContentClient.newIdempotencyKey();
        _pendingAnchor = anchor;
        _pendingDraft = draft;
        _pendingKey = key;
      }
      Future<ContentMutation> send() => widget.client.create(
        content: draft,
        source: anchor.sourceLink,
        relations: anchor.relations,
        idempotencyKey: key,
      );
      final writer = ContentWriteService(widget.client);
      final mutation = _uncertain
          ? await writer.recover(method: 'create', idempotencyKey: key, send: send)
          : await writer.run(method: 'create', idempotencyKey: key, send: send);
      _pendingAnchor = null;
      _pendingDraft = null;
      _pendingKey = null;
      _uncertain = false;
      if (mounted) Navigator.of(context).pop(mutation);
    } on ContentWriteUncertain {
      if (mounted) setState(() {
        _uncertain = true;
        _error = '保存回执尚未确认；已锁定选区和批注。使用原幂等键查询回执并重试。';
      });
    } on FormatException catch (error) {
      if (mounted) setState(() => _error = error.message);
      _clearPendingIfDefinitive();
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error =
          error.code == 'ITEM_DELETED' || error.code == 'ITEM_NOT_FOUND'
          ? '原文已经删除，无法建立新的摘录关联'
          : '摘录保存失败（${error.code}），请核对原文后重试');
      _clearPendingIfDefinitive();
    } catch (error) {
      if (mounted) setState(() => _error = '保存失败（${error.runtimeType}）');
      _clearPendingIfDefinitive();
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  void _clearPendingIfDefinitive() {
    _pendingAnchor = null;
    _pendingDraft = null;
    _pendingKey = null;
    _uncertain = false;
  }

  @override
  Widget build(BuildContext context) {
    final source = _source;
    final canSelect = source != null && source.body.isNotEmpty &&
        source.bodyState != 'link_only' && source.bodyState != 'unavailable';
    final selectedLength = _selection.isValid && !_selection.isCollapsed
        ? _selection.end - _selection.start : 0;
    return Scaffold(
      appBar: AppBar(
        title: const Text('摘录原文'),
        actions: [
          IconButton(tooltip: '重新读取原文',
            onPressed: _saving || _uncertain ? null : _load,
            icon: const Icon(Icons.refresh)),
        ],
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (source != null)
            Text(source.title, style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 10),
          const Text('长按并选择下方正文中的文字。只引用内容库已保存的正文位置，不抓取网页实时文本。'),
          const SizedBox(height: 12),
          if (canSelect)
            TextField(
              key: const Key('b10-source-text'),
              controller: _body, readOnly: true, maxLines: null,
              enableInteractiveSelection: true,
              decoration: const InputDecoration(
                labelText: '已保存原文（可选择）',
                border: OutlineInputBorder(),
              ),
            )
          else
            const Text('当前内容没有已保存的可选正文，不能从仅链接记录建立定位摘录。'),
          const SizedBox(height: 10),
          Text(selectedLength > 0
              ? '已选 $selectedLength 个 UTF-16 单位（上限 2048）'
              : '尚未选择文字'),
          const SizedBox(height: 14),
          TextField(
            key: const Key('b10-annotation'),
            controller: _annotation,
            enabled: !_saving && !_uncertain,
            minLines: 3, maxLines: 6, maxLength: 10000,
            decoration: const InputDecoration(
              labelText: '个人批注（可留空）', border: OutlineInputBorder(),
              alignLabelWithHint: true,
            ),
          ),
          if (_error != null) ...[
            const SizedBox(height: 8),
            Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
          ],
          const SizedBox(height: 12),
          FilledButton.icon(
            key: const Key('b10-save-excerpt'),
            onPressed: _saving || (!_uncertain &&
                (!canSelect || selectedLength <= 0 || selectedLength > 2048))
                ? null : _save,
            icon: const Icon(Icons.bookmark_add_outlined),
            label: Text(_uncertain ? '查询回执并以原命令重试' : '保存摘录和批注'),
          ),
          const SizedBox(height: 8),
          Text('写入 B05 内容库的笔记与引用关系。相同来源、正文版本和选区再次保存时复用已有摘录，不覆盖原批注。',
              style: Theme.of(context).textTheme.bodySmall),
        ],
      )),
    );
  }
}

class ContentExcerptsPage extends StatefulWidget {
  const ContentExcerptsPage({
    super.key, required this.client, required this.onOpenSource,
  });
  final ContentClient client;
  final ExcerptSourceOpener onOpenSource;

  @override
  State<ContentExcerptsPage> createState() => _ContentExcerptsPageState();
}

class _ContentExcerptsPageState extends State<ContentExcerptsPage> {
  final _search = TextEditingController();
  final List<Map<String, Object?>> _items = [];
  String _query = '';
  String? _cursor;
  String? _error;
  String _indexStatus = 'ready';
  bool _loading = false;
  bool _hasMore = true;
  bool _partial = false;
  int _generation = 0;

  @override
  void initState() {
    super.initState();
    scheduleMicrotask(_refresh);
  }

  @override
  void dispose() {
    ++_generation;
    _search.dispose();
    super.dispose();
  }

  void _refresh() {
    if (!mounted) return;
    ++_generation;
    setState(() {
      _query = _search.text.trim();
      _items.clear();
      _cursor = null;
      _error = null;
      _indexStatus = 'ready';
      _partial = false;
      _loading = false;
      _hasMore = true;
    });
    unawaited(_loadNext());
  }

  Future<void> _loadNext() async {
    if (_loading || !_hasMore) return;
    final generation = _generation;
    setState(() { _loading = true; _error = null; });
    try {
      if (_query.isEmpty) {
        final page = await widget.client.list(
          kind: 'note', tag: ExcerptAnchor.tag, cursor: _cursor, limit: 30);
        if (!mounted || generation != _generation) return;
        if (page.hasMore && (page.nextCursor == null || page.nextCursor == _cursor)) {
          throw const ContentProtocolException();
        }
        setState(() {
          _items.addAll(page.items);
          _cursor = page.nextCursor;
          _hasMore = page.hasMore;
        });
      } else {
        final page = await widget.client.search(
          query: _query, kind: 'note', tag: ExcerptAnchor.tag,
          cursor: _cursor, limit: 30);
        if (!mounted || generation != _generation) return;
        if (page.hasMore && (page.nextCursor == null || page.nextCursor == _cursor)) {
          throw const ContentProtocolException();
        }
        setState(() {
          _items.addAll(page.items);
          _cursor = page.nextCursor;
          _hasMore = page.hasMore;
          _partial = page.partial;
          _indexStatus = page.indexStatus;
        });
      }
    } catch (error) {
      if (mounted && generation == _generation) setState(() =>
          _error = error is PlatformException
              ? '内容库请求失败（${error.code}）' : '摘录加载失败（${error.runtimeType}）');
    } finally {
      if (mounted && generation == _generation) setState(() => _loading = false);
    }
  }

  Future<void> _open(String id) async {
    await Navigator.of(context).push<void>(MaterialPageRoute(builder: (_) =>
        ExcerptDetailPage(
          itemId: id, client: widget.client,
          onOpenSource: widget.onOpenSource,
        )));
    if (mounted) _refresh();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('我的摘录'),
      actions: [IconButton(tooltip: '刷新', onPressed: _refresh,
        icon: const Icon(Icons.refresh))]),
    body: SafeArea(child: Column(children: [
      Padding(padding: const EdgeInsets.all(16), child: TextField(
        key: const Key('b10-search'),
        controller: _search,
        maxLength: 128,
        decoration: InputDecoration(
          labelText: '搜索摘录与批注',
          border: const OutlineInputBorder(),
          suffixIcon: IconButton(
            tooltip: '执行搜索', onPressed: _refresh,
            icon: const Icon(Icons.search)),
        ),
        onSubmitted: (_) => _refresh(),
      )),
      if (_partial || _indexStatus != 'ready')
        Padding(padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Text(_indexStatus == 'building'
              ? '正文索引正在建立；请继续搜索，不将本次空结果当成无匹配。'
              : '部分索引或复核尚未完成，结果可能不完整。')),
      Expanded(child: _items.isEmpty && _loading
          ? const Center(child: CircularProgressIndicator())
          : ListView(children: [
              for (final item in _items)
                ListTile(
                  key: ValueKey('b10-excerpt-${item['itemId']}'),
                  title: Text(item['title'] as String? ?? ''),
                  subtitle: Text(item['snippet'] as String? ??
                      item['sourceLabel'] as String? ?? '已保存摘录'),
                  onTap: item['itemId'] is String
                      ? () => _open(item['itemId'] as String) : null,
                ),
              if (_error != null)
                ListTile(title: Text(_error!),
                  trailing: TextButton(onPressed: _loadNext, child: const Text('重试'))),
              if (!_loading && _hasMore)
                TextButton(
                  key: const Key('b10-more'),
                  onPressed: _loadNext,
                  child: Text(_indexStatus == 'building' ? '继续建立索引' : '加载更多'),
                ),
              if (_items.isEmpty && !_loading && !_hasMore && _error == null)
                const ListTile(title: Text('暂无匹配的摘录')),
            ])),
    ])),
  );
}

class ExcerptDetailPage extends StatefulWidget {
  const ExcerptDetailPage({
    super.key, required this.itemId, required this.client,
    required this.onOpenSource,
  });
  final String itemId;
  final ContentClient client;
  final ExcerptSourceOpener onOpenSource;

  @override
  State<ExcerptDetailPage> createState() => _ExcerptDetailPageState();
}

class _ExcerptDetailPageState extends State<ExcerptDetailPage> {
  ContentEntry? _note;
  ExcerptAnchor? _anchor;
  ContentEntry? _source;
  String? _error;
  String _status = 'checking';
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    setState(() { _loading = true; _error = null; _status = 'checking'; });
    try {
      final note = await widget.client.get(widget.itemId);
      final anchor = ExcerptAnchor.fromNote(note);
      if (anchor == null) {
        if (mounted) setState(() { _note = note; _status = 'invalid'; });
        return;
      }
      if (!anchor.linkedFrom(note)) {
        // B05 clears relations when a target is deleted; distinguish missing
        // edge from a verified live source. Never fabricate a reverse edge.
        if (mounted) setState(() {
          _note = note; _anchor = anchor; _status = 'unlinked';
        });
        return;
      }
      ContentEntry? source;
      var status = 'missing';
      try {
        source = await widget.client.get(anchor.itemId);
        status = anchor.matches(source) ? 'valid' : 'stale';
      } on PlatformException catch (error) {
        status = error.code == 'ITEM_DELETED' || error.code == 'ITEM_NOT_FOUND'
            ? 'missing' : 'error';
      }
      if (mounted) setState(() {
        _note = note; _anchor = anchor; _source = source; _status = status;
      });
    } catch (error) {
      if (mounted) setState(() =>
        _error = error is PlatformException
            ? '读取摘录失败（${error.code}）'
            : '读取摘录失败（${error.runtimeType}）');
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  String get _statusText => switch (_status) {
    'valid' => '引用有效：原文内容、UTF-16 位置与上下文均一致。',
    'stale' => '引用已过期：原文内容发生变化，不自动搜索或猜测新位置。',
    'missing' => '原文已删除或不存在：摘录仍保留，但无法跳转。',
    'unlinked' => '原文关系已被删除或损坏：无法验证回跳。',
    'invalid' => '摘录锚点缺失或无效：无法定位。',
    'error' => '暂时无法读取原文：不允许未经验证的定位。',
    _ => '正在核验原文引用…',
  };

  Future<void> _goToSource() async {
    final anchor = _anchor;
    if (anchor == null || _status == 'unlinked' || _status == 'invalid' ||
        _status == 'missing' || _status == 'error') return;
    // Always re-check before navigating; a concurrent source edit must never
    // turn a fresh citation into a guessed substring highlight.
    try {
      final current = await widget.client.get(anchor.itemId);
      final valid = anchor.matches(current);
      if (!mounted) return;
      if (!valid) setState(() { _source = current; _status = 'stale'; });
      await widget.onOpenSource(context, anchor.itemId,
          valid ? anchor.detailAnchor : null);
    } on PlatformException catch (error) {
      if (mounted) setState(() {
        _status = error.code == 'ITEM_DELETED' || error.code == 'ITEM_NOT_FOUND'
            ? 'missing' : 'error';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final note = _note;
    final anchor = _anchor;
    return Scaffold(
      appBar: AppBar(title: const Text('摘录详情'), actions: [
        IconButton(tooltip: '验证引用', onPressed: _loading ? null : _load,
            icon: const Icon(Icons.refresh)),
      ]),
      body: _loading && note == null
          ? const Center(child: CircularProgressIndicator())
          : SafeArea(child: ListView(padding: const EdgeInsets.all(18), children: [
              if (_error != null) Text(_error!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error)),
              if (note != null) ...[
                Text(note.title, style: Theme.of(context).textTheme.titleMedium),
                const SizedBox(height: 14),
                const Text('原文摘录'),
                const SizedBox(height: 6),
                SelectableText(anchor?.quote ?? '引用信息不可恢复'),
                const SizedBox(height: 16),
                const Text('摘录与个人批注（已保存到内容库）'),
                const SizedBox(height: 6),
                SelectableText(note.body),
                const Divider(height: 30),
              ],
              Text(_statusText, key: const Key('b10-citation-status')),
              if (_source != null) ...[
                const SizedBox(height: 6),
                Text('来源：${_source!.title}'),
              ],
              const SizedBox(height: 18),
              if (anchor != null && (_status == 'valid' || _status == 'stale'))
                FilledButton.icon(
                  key: const Key('b10-open-source'),
                  onPressed: _goToSource,
                  icon: const Icon(Icons.menu_book_outlined),
                  label: Text(_status == 'valid'
                      ? '回到原文选区' : '查看当前原文（不自动定位）'),
                ),
            ])),
    );
  }
}
