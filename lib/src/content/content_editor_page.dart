import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_markdown_plus/flutter_markdown_plus.dart';

import 'content_client.dart';
import 'content_write.dart';

/// Explicit local note/link editor and RSS link-save preview. Nothing is saved
/// until the user presses Save. The native Room repository is the only writer.
class ContentEditorPage extends StatefulWidget {
  const ContentEditorPage({
    super.key,
    required this.client,
    this.entry,
    this.suggestedTitle,
    this.suggestedUrl,
    this.sourceLabel,
    this.source,
    this.captureKind,
  });

  final ContentClient client;
  final ContentEntry? entry;
  final String? suggestedTitle;
  final String? suggestedUrl;
  final String? sourceLabel;
  final Map<String, Object?>? source;
  final String? captureKind; // 'rss' for explicit RSS link capture

  @override
  State<ContentEditorPage> createState() => _ContentEditorPageState();
}

class _ContentEditorPageState extends State<ContentEditorPage> {
  late final TextEditingController _title;
  late final TextEditingController _body;
  late final TextEditingController _url;
  late final TextEditingController _tags;
  late String _kind;
  late String _bodyFormat;
  bool _showMarkdownPreview = false;
  ContentEntry? _entry;
  bool _saving = false;
  bool _uncertain = false;
  String? _error;
  String? _pendingKey;
  Map<String, Object?>? _pendingContent;

  @override
  void initState() {
    super.initState();
    _entry = widget.entry;
    _kind = widget.entry?.kind ?? widget.captureKind ??
        (widget.suggestedUrl == null ? 'note' : 'web');
    _bodyFormat = widget.entry?.bodyFormat == 'markdown' ? 'markdown' : 'plain';
    _title = TextEditingController(text: widget.entry?.title ?? widget.suggestedTitle ?? '');
    _body = TextEditingController(text: widget.entry?.body ?? '');
    _url = TextEditingController(text: widget.entry?.fields['originUrl'] as String? ??
        widget.suggestedUrl ?? '');
    _tags = TextEditingController(text: widget.entry?.tags.join('，') ?? '');
  }

  @override
  void dispose() {
    _title.dispose();
    _body.dispose();
    _url.dispose();
    _tags.dispose();
    super.dispose();
  }

  bool get _isNote => _kind == 'note';
  bool get _canChooseKind => _entry == null && widget.captureKind == null &&
      widget.source == null;
  bool get _locked => _saving || _uncertain;

  Future<void> _changeFormat(String next) async {
    if (_locked || !_isNote || next == _bodyFormat) return;
    final agreed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('更改备忘录格式？'),
        content: Text(next == 'markdown'
            ? '将把现有正文按 Markdown 解析。原始文本会逐字保留，不会自动改写。'
            : '将按纯文本显示正文，所有 Markdown 标记会保留为普通字符。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: const Text('确认更改'),
          ),
        ],
      ),
    );
    if (!mounted || agreed != true) return;
    setState(() {
      _bodyFormat = next;
      _showMarkdownPreview = false;
    });
  }

  void _insertMarkdown(String prefix, String suffix, String placeholder) {
    if (_locked || !_isNote || _bodyFormat != 'markdown') return;
    final text = _body.text;
    final selection = _body.selection;
    final selected = selection.isValid && selection.start >= 0 &&
        selection.end >= selection.start && selection.end <= text.length;
    final start = selected ? selection.start : text.length;
    final end = selected ? selection.end : text.length;
    final source = start == end ? placeholder : text.substring(start, end);
    final replacement = '${prefix}${source}${suffix}';
    _body.value = TextEditingValue(
      text: text.replaceRange(start, end, replacement),
      selection: TextSelection(
        baseOffset: start + prefix.length,
        extentOffset: start + prefix.length + source.length,
      ),
    );
    setState(() {});
  }

  Map<String, Object?> _draft() {
    final note = _isNote;
    final tags = _tags.text.split(RegExp(r'[,，\n]'))
        .map((part) => part.trim()).where((part) => part.isNotEmpty).toList();
    if (_title.text.trim().isEmpty) throw const FormatException('请输入标题');
    if (note && _body.text.trim().isEmpty) {
      throw const FormatException('笔记正文不能为空');
    }
    final url = _url.text.trim();
    if (!note && (url.isEmpty || !['http', 'https'].contains(Uri.tryParse(url)?.scheme))) {
      throw const FormatException('请输入有效的 HTTP/HTTPS 来源链接');
    }
    final original = _entry;
    return <String, Object?>{
      'kind': _kind,
      'bodyFormat': note ? _bodyFormat : 'plain',
      'title': _title.text.trim(),
      'body': note ? _body.text : (original?.body ?? ''),
      'bodyState': original?.bodyState ?? (note ? 'user_authored' : 'link_only'),
      'bodyCoverage': original?.bodyCoverage ?? (note ? 'full' : 'none'),
      'sourceLabel': original?.fields['sourceLabel'] as String? ?? widget.sourceLabel ?? '',
      if (!note || original?.fields['originUrl'] != null)
        'originUrl': original?.fields['originUrl'] as String? ?? url,
      'tags': tags,
    };
  }

  Future<void> _save() async {
    if (_saving) return;
    Map<String, Object?> draft;
    try {
      draft = _pendingContent ?? _draft();
    } on FormatException catch (error) {
      setState(() => _error = error.message);
      return;
    }
    final key = _pendingKey ?? ContentClient.newIdempotencyKey();
    _pendingKey = key;
    _pendingContent = draft; // A retry must never change a command's payload.
    setState(() { _saving = true; _error = null; });
    try {
      final entry = _entry;
      final writer = ContentWriteService(widget.client);
      final method = entry == null ? 'create' : 'update';
      Future<ContentMutation> send() => entry == null
          ? widget.client.create(content: draft, source: widget.source,
              idempotencyKey: key)
          : widget.client.update(itemId: entry.itemId,
              expectedRevision: entry.revision, content: draft, idempotencyKey: key);
      final result = _uncertain
          ? await writer.recover(method: method, idempotencyKey: key, send: send)
          : await writer.run(method: method, idempotencyKey: key, send: send);
      if (!mounted) return;
      _pendingKey = null;
      _pendingContent = null;
      _uncertain = false;
      Navigator.of(context).pop(result);
    } on ContentWriteUncertain {
      if (mounted) setState(() {
        _uncertain = true;
        _error = '写入结果尚未确认。草稿已保留；点击下方按钮用原命令查询回执并重试。';
      });
    } on PlatformException catch (error) {
      if (mounted) setState(() {
        _error = error.code == 'REVISION_CONFLICT'
            ? '记录已被其他操作修改。当前草稿未丢失；可返回复制内容，或明确选择加载最新版本。'
            : '保存失败（${error.code}），数据库未确认本次写入。';
      });
      // A definitive native error is safe to correct and submit as a new command.
      _pendingKey = null;
      _pendingContent = null;
    } catch (error) {
      if (mounted) setState(() =>
          _error = '保存未完成：${error is ContentProtocolException ? '内容协议错误' : error.runtimeType}');
      _pendingKey = null;
      _pendingContent = null;
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _loadLatest() async {
    final entry = _entry;
    if (entry == null || _saving || _uncertain) return;
    // Explicit choice: only this button discards conflicting local edits.
    final confirmed = await showDialog<bool>(context: context, builder: (context) =>
        AlertDialog(
          title: const Text('放弃当前草稿？'),
          content: const Text('将从数据库重新读取最新内容，当前未保存的修改会丢失。'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(context, false),
                child: const Text('保留草稿')),
            TextButton(onPressed: () => Navigator.pop(context, true),
                child: const Text('加载最新')),
          ],
        ));
    if (confirmed != true || !mounted) return;
    try {
      final latest = await widget.client.get(entry.itemId);
      if (!mounted) return;
      setState(() {
        _entry = latest;
        _bodyFormat = latest.bodyFormat == 'markdown' ? 'markdown' : 'plain';
        _showMarkdownPreview = false;
        _title.text = latest.title;
        _body.text = latest.body;
        _url.text = latest.fields['originUrl'] as String? ?? '';
        _tags.text = latest.tags.join('，');
        _error = null;
        _pendingKey = null;
        _pendingContent = null;
      });
    } on PlatformException catch (error) {
      if (mounted) setState(() => _error = '无法读取最新记录（${error.code}）');
    }
  }

  @override
  Widget build(BuildContext context) {
    final original = _entry;
    final linkOnly = !_isNote && (original?.bodyState ?? 'link_only') == 'link_only';
    return Scaffold(
      appBar: AppBar(title: Text(original != null
          ? '编辑内容' : widget.captureKind == 'rss' ? '保存 RSS 链接' : '新建内容')),
      body: SafeArea(child: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (_canChooseKind)
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'note', label: Text('笔记'), icon: Icon(Icons.edit_note)),
                ButtonSegment(value: 'web', label: Text('网页链接'), icon: Icon(Icons.link)),
              ],
              selected: {_kind},
              onSelectionChanged: _locked ? null :
                  (values) => setState(() { _kind = values.first; _error = null; }),
            ),
          const SizedBox(height: 14),
          TextField(
            controller: _title, enabled: !_locked,
            maxLength: 300,
            decoration: const InputDecoration(labelText: '标题', border: OutlineInputBorder()),
          ),
          if (!_isNote) ...[
            const SizedBox(height: 8),
            TextField(
              controller: _url, enabled: !_locked && original == null && widget.source == null,
              keyboardType: TextInputType.url,
              decoration: const InputDecoration(labelText: '来源 URL',
                  border: OutlineInputBorder()),
            ),
            const SizedBox(height: 8),
            Text(linkOnly ? '仅保存链接，不宣称已离线保存正文。'
                : '正文来自原采集；此处只编辑标题与标签。',
                style: Theme.of(context).textTheme.bodySmall),
          ],
          if (_isNote) ...[
            const SizedBox(height: 8),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'plain', label: Text('纯文本')),
                ButtonSegment(value: 'markdown', label: Text('Markdown')),
              ],
              selected: {_bodyFormat},
              onSelectionChanged: _locked ? null :
                  (values) => _changeFormat(values.first),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _body, enabled: !_locked,
              maxLines: 12, minLines: 5,
              onChanged: (_) {
                if (_showMarkdownPreview) setState(() {});
              },
              decoration: InputDecoration(
                labelText: _bodyFormat == 'markdown'
                    ? 'Markdown 源码' : '笔记正文',
                alignLabelWithHint: true, border: const OutlineInputBorder(),
              ),
            ),
            if (_bodyFormat == 'markdown') ...[
              const SizedBox(height: 9),
              SingleChildScrollView(
                scrollDirection: Axis.horizontal,
                child: Row(children: [
                  ActionChip(
                    avatar: const Icon(Icons.title, size: 18),
                    label: const Text('标题'),
                    onPressed: _locked ? null : () =>
                        _insertMarkdown('# ', '', '标题'),
                  ),
                  const SizedBox(width: 6),
                  ActionChip(
                    avatar: const Icon(Icons.format_bold, size: 18),
                    label: const Text('加粗'),
                    onPressed: _locked ? null : () =>
                        _insertMarkdown('**', '**', '文本'),
                  ),
                  const SizedBox(width: 6),
                  ActionChip(
                    avatar: const Icon(Icons.format_list_bulleted, size: 18),
                    label: const Text('列表'),
                    onPressed: _locked ? null : () =>
                        _insertMarkdown('- ', '', '列表项'),
                  ),
                  const SizedBox(width: 6),
                  ActionChip(
                    avatar: const Icon(Icons.format_quote, size: 18),
                    label: const Text('引用'),
                    onPressed: _locked ? null : () =>
                        _insertMarkdown('> ', '', '引用文本'),
                  ),
                  const SizedBox(width: 6),
                  ActionChip(
                    avatar: const Icon(Icons.code, size: 18),
                    label: const Text('代码块'),
                    onPressed: _locked ? null : () =>
                        _insertMarkdown('```\n', '\n```', '代码'),
                  ),
                ]),
              ),
              const SizedBox(height: 6),
              TextButton.icon(
                onPressed: () => setState(() {
                  _showMarkdownPreview = !_showMarkdownPreview;
                }),
                icon: Icon(_showMarkdownPreview
                    ? Icons.visibility_off_outlined : Icons.preview_outlined),
                label: Text(_showMarkdownPreview ? '隐藏预览' : '预览 Markdown'),
              ),
              if (_showMarkdownPreview)
                Card(child: Padding(
                  padding: const EdgeInsets.all(14),
                  child: MarkdownBody(
                    data: _body.text,
                    selectable: true,
                    imageBuilder: (uri, title, alt) => Text('[图片：${alt ?? uri.toString()}，未自动加载]'),
                    onTapLink: (label, href, title) {},
                  ),
                )),
            ],
          ],
          const SizedBox(height: 14),
          TextField(
            controller: _tags, enabled: !_locked,
            decoration: const InputDecoration(labelText: '标签（逗号分隔）',
                border: OutlineInputBorder(), helperText: '最多 32 个标签'),
          ),
          if (widget.captureKind == 'rss') ...[
            const SizedBox(height: 12),
            Text('订阅源：${widget.sourceLabel ?? 'RSS'}',
                style: Theme.of(context).textTheme.bodyMedium),
            const Text('此信息卡片目前只缓存标题与链接，因此按链接保存；不会伪称 RSS 全文。',
                style: TextStyle(fontSize: 12)),
          ],
          if (_error != null) ...[
            const SizedBox(height: 12),
            Text(_error!, style: TextStyle(color: Theme.of(context).colorScheme.error)),
            if (_entry != null && _error!.contains('记录已被其他操作修改'))
              TextButton(onPressed: _loadLatest, child: const Text('确认后加载最新记录')),
          ],
          const SizedBox(height: 20),
          FilledButton.icon(
            onPressed: _saving ? null : _save,
            icon: _saving ? const SizedBox(width: 16, height: 16,
                child: CircularProgressIndicator(strokeWidth: 2)) :
                const Icon(Icons.save_outlined),
            label: Text(_uncertain ? '查询回执并以原命令重试' :
                _saving ? '正在写入…' : '保存到内容库'),
          ),
          const SizedBox(height: 8),
          if (original == null) const Text('保存成功后将进入待整理；整理状态独立于已读和收藏。',
              textAlign: TextAlign.center),
          Text('取消或返回不会新建记录。成功提示仅以数据库回执为准。',
              textAlign: TextAlign.center,
              style: Theme.of(context).textTheme.bodySmall),
        ],
      )),
    );
  }
}
