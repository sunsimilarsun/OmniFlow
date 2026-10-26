import 'package:flutter/material.dart';

import '../services/android_router.dart';
import '../services/info_cards_repository.dart';

/// Optional workspace. Nothing here is initialized by the native Router.
class InfoCardsPage extends StatefulWidget {
  const InfoCardsPage({super.key});

  @override
  State<InfoCardsPage> createState() => _InfoCardsPageState();
}

class _InfoCardsPageState extends State<InfoCardsPage> {
  final _repository = InfoCardRepository();
  List<InfoCardConfig> _cards = [];
  Map<String, InfoCardSnapshot> _cache = {};
  final Set<String> _refreshing = {};
  final Map<String, String> _errors = {};
  bool _loading = true;
  String? _loadError;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final cards = await _repository.load();
      final cache = await _repository.loadCache();
      if (!mounted) return;
      setState(() {
        _cards = cards;
        _cache = cache;
        _loading = false;
        _loadError = null;
      });
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refreshStale();
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _loadError = error.toString();
        _loading = false;
      });
    }
  }

  Future<void> _refreshStale() async {
    // Limit concurrent remote requests and do not fetch during Router startup.
    for (final card in List<InfoCardConfig>.of(_cards)) {
      if (!mounted) return;
      if (!card.isRemote || card.refreshMinutes == 0) continue;
      final latest = _cache[card.id]?.fetchedAt;
      if (latest != null &&
          DateTime.now().difference(latest).inMinutes < card.refreshMinutes) {
        continue;
      }
      await _refresh(card);
    }
  }

  Future<void> _refresh(InfoCardConfig card) async {
    if (!card.isRemote || _refreshing.contains(card.id)) return;
    if (!_cards.any((entry) => identical(entry, card))) return;
    setState(() {
      _refreshing.add(card.id);
      _errors.remove(card.id);
    });
    try {
      final snapshot = await fetchInfoCard(card);
      if (!mounted || !_cards.any((entry) =>
          identical(entry, card))) return;
      final updated = Map<String, InfoCardSnapshot>.of(_cache)
        ..[card.id] = snapshot;
      await _repository.saveCache(updated);
      if (!mounted) return;
      setState(() => _cache = updated);
    } catch (error) {
      if (mounted) setState(() => _errors[card.id] = _readableError(error));
    } finally {
      if (mounted) setState(() => _refreshing.remove(card.id));
    }
  }

  String _readableError(Object error) {
    // jsonDecode can embed part of a remote response in FormatException.
    // Do not echo that response (or configured URLs) into UI or logs.
    if (error is FormatException) {
      return '订阅源或接口格式错误，或字段路径不匹配';
    }
    return '刷新失败，请检查 HTTPS 数据源、网络和字段路径';
  }

  Future<void> _saveCards(List<InfoCardConfig> next) async {
    try {
      await _repository.save(next);
      if (!mounted) return;
      final activeIds = next.map((card) => card.id).toSet();
      final updatedCache = Map<String, InfoCardSnapshot>.of(_cache)
        ..removeWhere((id, _) => !activeIds.contains(id));
      // Discard snapshots after changing a source or its field mapping.
      for (final card in next) {
        InfoCardConfig? old;
        for (final item in _cards) {
          if (item.id == card.id) {
            old = item;
            break;
          }
        }
        if (old != null &&
            (old.endpoint != card.endpoint ||
             old.kind != card.kind ||
             old.listPath != card.listPath ||
             old.itemTitlePath != card.itemTitlePath ||
             old.itemUrlPath != card.itemUrlPath ||
             old.remainingPath != card.remainingPath ||
             old.totalPath != card.totalPath)) {
          updatedCache.remove(card.id);
        }
      }
      // Configuration has already been committed. Cache persistence is
      // best-effort: do not leave the UI showing an old configuration after
      // a cache-write error (which would reappear on the next launch).
      var cacheSaved = true;
      try {
        await _repository.saveCache(updatedCache);
      } catch (_) {
        cacheSaved = false;
      }
      if (!mounted) return;
      setState(() {
        _cards = next;
        _cache = updatedCache;
      });
      if (!cacheSaved) _message('卡片配置已保存，但显示缓存未能持久化');
    } catch (error) {
      if (mounted) _message('保存失败：' + error.toString());
    }
  }

  void _message(String message) {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _add() async {
    if (_cards.length >= InfoCardRepository.maxCards) {
      _message('最多添加 12 张卡片');
      return;
    }
    final card = await _showEditor();
    if (card == null || !mounted) return;
    await _saveCards([..._cards, card]);
    if (card.isRemote) await _refresh(card);
  }

  Future<void> _edit(InfoCardConfig old) async {
    final updated = await _showEditor(old);
    if (updated == null || !mounted) return;
    final next = [
      for (final card in _cards) if (card.id == old.id) updated else card,
    ];
    await _saveCards(next);
    if (updated.isRemote) await _refresh(updated);
  }

  Future<void> _delete(InfoCardConfig card) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('删除卡片？'),
        content: Text('删除「' + card.title + '」及其显示缓存，不影响其它配置。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    await _saveCards(_cards.where((item) => item.id != card.id).toList());
  }

  Future<void> _move(InfoCardConfig card, int offset) async {
    final index = _cards.indexWhere((item) => item.id == card.id);
    final target = index + offset;
    if (index < 0 || target < 0 || target >= _cards.length) return;
    final changed = List<InfoCardConfig>.of(_cards);
    final item = changed.removeAt(index);
    changed.insert(target, item);
    await _saveCards(changed);
  }

  Future<InfoCardConfig?> _showEditor([InfoCardConfig? existing]) async {
    final name = TextEditingController(text: existing?.title ?? '');
    final endpoint = TextEditingController(text: existing?.endpoint ?? '');
    final listPath = TextEditingController(text: existing?.listPath ?? 'data');
    final itemTitlePath =
        TextEditingController(text: existing?.itemTitlePath ?? 'title');
    final itemUrlPath =
        TextEditingController(text: existing?.itemUrlPath ?? 'url');
    final remainingPath =
        TextEditingController(text: existing?.remainingPath ?? 'data.remaining');
    final totalPath =
        TextEditingController(text: existing?.totalPath ?? 'data.total');
    final unit = TextEditingController(text: existing?.unit ?? '');
    final manualRemaining =
        TextEditingController(text: existing?.manualRemaining ?? '');
    final manualTotal =
        TextEditingController(text: existing?.manualTotal ?? '');
    final note = TextEditingController(text: existing?.note ?? '');
    final controllers = [
      name, endpoint, listPath, itemTitlePath, itemUrlPath, remainingPath,
      totalPath, unit, manualRemaining, manualTotal, note,
    ];
    var kind = existing?.kind ?? InfoCardKind.hotlist;
    var refresh = existing?.refreshMinutes ?? 30;
    String? validation;
    final saved = await showDialog<InfoCardConfig>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (dialogContext, update) {
          Widget field(String label, TextEditingController controller,
              {int lines = 1}) => Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: TextField(
              controller: controller,
              maxLines: lines,
              decoration: InputDecoration(
                labelText: label,
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
          );
          return AlertDialog(
            title: Text(existing == null ? '添加信息卡片' : '编辑信息卡片'),
            content: SizedBox(
              width: 460,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    DropdownButtonFormField<InfoCardKind>(
                      initialValue: kind,
                      decoration: const InputDecoration(labelText: '卡片类型'),
                      items: const [
                        DropdownMenuItem(value: InfoCardKind.hotlist,
                            child: Text('热榜')),
                        DropdownMenuItem(value: InfoCardKind.quota,
                            child: Text('套餐 / 额度余量')),
                        DropdownMenuItem(value: InfoCardKind.feed,
                            child: Text('RSS / Atom 订阅')),
                        DropdownMenuItem(value: InfoCardKind.note,
                            child: Text('自定义文字')),
                      ],
                      onChanged: (value) {
                        if (value != null) update(() => kind = value);
                      },
                    ),
                    const SizedBox(height: 12),
                    field('卡片名称', name),
                    if (kind == InfoCardKind.note)
                      field('展示内容', note, lines: 4),
                    if (kind != InfoCardKind.note) ...[
                      field(kind == InfoCardKind.feed
                          ? 'RSS / Atom HTTPS 订阅地址'
                          : '公开 HTTPS JSON 接口（余量卡可留空）', endpoint),
                      if (kind == InfoCardKind.hotlist) ...[
                        field('榜单数组路径', listPath),
                        field('每条标题字段', itemTitlePath),
                        field('每条链接字段（可留空）', itemUrlPath),
                      ] else if (kind == InfoCardKind.quota) ...[
                        field('剩余额度字段路径', remainingPath),
                        field('总额度字段路径（可留空）', totalPath),
                        field('单位（GB / 元 / 次等）', unit),
                        field('手动剩余额度（没有接口时使用）', manualRemaining),
                        field('手动总额度（可留空）', manualTotal),
                      ],
                      DropdownButtonFormField<int>(
                        initialValue: refresh,
                        decoration: const InputDecoration(labelText: '自动刷新'),
                        items: const [
                          DropdownMenuItem(value: 0, child: Text('仅手动刷新')),
                          DropdownMenuItem(value: 15, child: Text('15 分钟')),
                          DropdownMenuItem(value: 30, child: Text('30 分钟')),
                          DropdownMenuItem(value: 60, child: Text('60 分钟')),
                        ],
                        onChanged: (value) {
                          if (value != null) update(() => refresh = value);
                        },
                      ),
                    ],
                    if (validation != null)
                      Padding(
                        padding: const EdgeInsets.only(top: 8),
                        child: Text(validation!,
                            style: TextStyle(color: Theme.of(dialogContext)
                                .colorScheme.error)),
                      ),
                    const SizedBox(height: 10),
                    Text(
                      kind == InfoCardKind.feed
                          ? '支持 RSS 2.0 和 Atom（兼容部分 RSS 1.0）。'
                            '只显示标题、时间与 HTTPS 原文链接，不加载正文、媒体或脚本。'
                          : 'JSON 路径示例：data.items、data.remaining。'
                            '不执行脚本，也不会读取其它 App 的套餐数据。'
                            '不要在接口 URL 中填写 API 密钥或个人令牌。',
                      style: TextStyle(fontSize: 12),
                    ),
                  ],
                ),
              ),
            ),
            actions: [
              TextButton(onPressed: () => Navigator.pop(dialogContext),
                  child: const Text('取消')),
              FilledButton(
                onPressed: () {
                  final title = name.text.trim();
                  final url = endpoint.text.trim();
                  String? problem;
                  if (title.isEmpty) {
                    problem = '请输入卡片名称';
                  } else if ((kind == InfoCardKind.hotlist ||
                      kind == InfoCardKind.feed) && url.isEmpty) {
                    problem = '请输入公开 HTTPS 订阅或接口地址';
                  } else if (kind == InfoCardKind.quota &&
                      url.isEmpty && manualRemaining.text.trim().isEmpty) {
                    problem = '请填写公开接口或手动剩余额度';
                  } else if (url.isNotEmpty) {
                    final uri = Uri.tryParse(url);
                    if (uri == null || uri.scheme != 'https' ||
                        uri.host.isEmpty || uri.userInfo.isNotEmpty ||
                        uri.fragment.isNotEmpty || (uri.hasPort && uri.port != 443)) {
                      problem = '仅支持无内嵌账户信息的 HTTPS 接口（443 端口）';
                    }
                  }
                  if (problem != null) {
                    update(() => validation = problem);
                    return;
                  }
                  Navigator.pop(dialogContext, InfoCardConfig(
                    id: existing?.id ??
                        DateTime.now().microsecondsSinceEpoch.toString(),
                    kind: kind,
                    title: title,
                    endpoint: url,
                    listPath: listPath.text.trim(),
                    itemTitlePath: itemTitlePath.text.trim(),
                    itemUrlPath: itemUrlPath.text.trim(),
                    remainingPath: remainingPath.text.trim(),
                    totalPath: totalPath.text.trim(),
                    unit: unit.text.trim(),
                    manualRemaining: manualRemaining.text.trim(),
                    manualTotal: manualTotal.text.trim(),
                    note: note.text,
                    refreshMinutes: refresh,
                  ));
                },
                child: const Text('保存'),
              ),
            ],
          );
        },
      ),
    );
    for (final controller in controllers) {
      controller.dispose();
    }
    return saved;
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('信息面板'),
      actions: [
        IconButton(
          tooltip: '添加卡片',
          icon: const Icon(Icons.add),
          onPressed: _loading || _loadError != null ? null : _add,
        ),
      ],
    ),
    body: _loading
        ? const Center(child: CircularProgressIndicator())
        : _loadError != null
            ? Center(child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text('无法读取本地卡片：' + _loadError!),
                  TextButton(onPressed: _load, child: const Text('重试')),
                ],
              ))
            : _cards.isEmpty
                ? Center(child: Padding(
                    padding: const EdgeInsets.all(30),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const Icon(Icons.dashboard_customize_outlined, size: 56),
                        const SizedBox(height: 16),
                        const Text('还没有信息卡片'),
                        const SizedBox(height: 8),
                        const Text(
                          '支持 RSS/Atom、热榜、套餐余量和自定义文字。'
                          '仅打开面板时按需获取公开 HTTPS 数据；'
                          '无接口时也可以手动填写套餐数据。',
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 16),
                        FilledButton(onPressed: _add,
                            child: const Text('添加第一张卡片')),
                      ],
                    ),
                  ))
                : ListView.builder(
                    padding: const EdgeInsets.all(12),
                    itemCount: _cards.length,
                    itemBuilder: (context, index) =>
                        _buildCard(_cards[index], index),
                  ),
  );

  Widget _buildCard(InfoCardConfig card, int index) {
    final snapshot = _cache[card.id];
    final refreshing = _refreshing.contains(card.id);
    final error = _errors[card.id];
    final theme = Theme.of(context);
    IconData icon;
    switch (card.kind) {
      case InfoCardKind.hotlist:
        icon = Icons.trending_up;
      case InfoCardKind.feed:
        icon = Icons.rss_feed;
      case InfoCardKind.quota:
        icon = Icons.data_usage;
      case InfoCardKind.note:
        icon = Icons.notes;
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 8, 8, 14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Icon(icon, color: theme.colorScheme.primary),
              const SizedBox(width: 8),
              Expanded(child: Text(card.title,
                  style: theme.textTheme.titleMedium)),
              if (card.isRemote)
                IconButton(
                  tooltip: '刷新',
                  onPressed: refreshing ? null : () => _refresh(card),
                  icon: refreshing
                      ? const SizedBox(width: 18, height: 18,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.refresh),
                ),
              PopupMenuButton<String>(
                tooltip: '管理卡片',
                onSelected: (value) {
                  switch (value) {
                    case 'up':
                      _move(card, -1);
                    case 'down':
                      _move(card, 1);
                    case 'edit':
                      _edit(card);
                    case 'delete':
                      _delete(card);
                  }
                },
                itemBuilder: (_) => [
                  if (index > 0)
                    const PopupMenuItem(value: 'up', child: Text('上移')),
                  if (index < _cards.length - 1)
                    const PopupMenuItem(value: 'down', child: Text('下移')),
                  const PopupMenuItem(value: 'edit', child: Text('编辑')),
                  const PopupMenuItem(value: 'delete', child: Text('删除')),
                ],
              ),
            ]),
            if (card.kind == InfoCardKind.note)
              Text(card.note.isEmpty ? '无内容' : card.note),
            if (card.kind == InfoCardKind.quota)
              _quotaBody(card, snapshot),
            if (card.kind == InfoCardKind.hotlist ||
                card.kind == InfoCardKind.feed)
              _hotlistBody(snapshot),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(error, style: TextStyle(
                    color: theme.colorScheme.error, fontSize: 12)),
              ),
            if (card.isRemote && snapshot != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  '上次更新：' + _formatTime(snapshot.fetchedAt),
                  style: theme.textTheme.bodySmall,
                ),
              ),
            if (card.isRemote && snapshot == null && error == null)
              const Text('尚未获得数据', style: TextStyle(fontSize: 12)),
          ],
        ),
      ),
    );
  }

  Widget _quotaBody(InfoCardConfig card, InfoCardSnapshot? snapshot) {
    final remaining = card.isRemote
        ? snapshot?.remaining : card.manualRemaining;
    final total = card.isRemote ? snapshot?.total : card.manualTotal;
    final rem = double.tryParse(remaining ?? '');
    final max = double.tryParse(total ?? '');
    final progress = (rem != null && max != null && max > 0)
        ? (rem / max).clamp(0.0, 1.0).toDouble()
        : null;
    return Padding(
      padding: const EdgeInsets.only(top: 10, right: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text((remaining == null || remaining.isEmpty ? '—' : remaining) +
              (card.unit.isEmpty ? '' : ' ' + card.unit) + ' 剩余',
              style: Theme.of(context).textTheme.headlineSmall),
          if (progress != null) ...[
            const SizedBox(height: 8),
            LinearProgressIndicator(value: progress, minHeight: 7),
          ],
          if (total != null && total.isNotEmpty) ...[
            const SizedBox(height: 5),
            Text('总额度：' + total +
                (card.unit.isEmpty ? '' : ' ' + card.unit)),
          ],
        ],
      ),
    );
  }

  Widget _hotlistBody(InfoCardSnapshot? snapshot) {
    final items = snapshot?.items ?? const <HotItem>[];
    if (items.isEmpty) return const Padding(
      padding: EdgeInsets.only(top: 8),
      child: Text('尚无榜单条目'),
    );
    return Column(children: [
      for (var i = 0; i < items.length; i++)
        ListTile(
          dense: true,
          contentPadding: const EdgeInsets.only(right: 8),
          leading: SizedBox(width: 22, child: Text((i + 1).toString())),
          title: Text(items[i].title, maxLines: 2,
              overflow: TextOverflow.ellipsis),
          subtitle: items[i].published == null
              ? null
              : Text(items[i].published!, maxLines: 1,
                  overflow: TextOverflow.ellipsis),
          trailing: items[i].url == null
              ? null : const Icon(Icons.open_in_new, size: 16),
          onTap: items[i].url == null
              ? null : () async {
                  try {
                    await AndroidRouter().openUrl(items[i].url!);
                  } catch (_) {
                    if (mounted) _message('链接无法打开，不会自动切换目标应用');
                  }
                },
        ),
    ]);
  }

  String _formatTime(DateTime value) {
    String two(int n) => n.toString().padLeft(2, '0');
    return value.year.toString() + '-' + two(value.month) + '-' +
        two(value.day) + ' ' + two(value.hour) + ':' + two(value.minute);
  }
}
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/android_router.dart';
import '../services/feed_reader_repository.dart';
import '../services/info_cards_repository.dart';

/// Optional workspace. Nothing here is initialized by the native Router.
class InfoCardsPage extends StatefulWidget {
  const InfoCardsPage({super.key});

  @override
  State<InfoCardsPage> createState() => _InfoCardsPageState();
}

class _InfoCardsPageState extends State<InfoCardsPage> {
  final _repository = InfoCardRepository();
  final _readRepository = FeedReadRepository();
  Map<String, Set<String>> _readState = {};
  bool _unreadOnly = false;
  String _selectedFolder = '全部';
  String _keyword = '';
  final _searchController = TextEditingController();
  Future<void> _readWriteTail = Future<void>.value();
  List<InfoCardConfig> _cards = [];
  Map<String, InfoCardSnapshot> _cache = {};
  final Set<String> _refreshing = {};
  final Map<String, String> _errors = {};
  bool _loading = true;
  String? _loadError;

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final cards = await _repository.load();
      final cache = await _repository.loadCache();
      final readState = await _readRepository.load();
      if (!mounted) return;
      setState(() {
        _cards = cards;
        _cache = cache;
        _readState = readState;
        _loading = false;
        _loadError = null;
      });
      _publishRssSummary();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refreshStale();
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _loadError = error.toString();
        _loading = false;
      });
    }
  }

  Future<void> _refreshStale() async {
    // Limit concurrent remote requests and do not fetch during Router startup.
    for (final card in List<InfoCardConfig>.of(_cards)) {
      if (!mounted) return;
      if (!card.isRemote || card.refreshMinutes == 0) continue;
      final latest = _cache[card.id]?.fetchedAt;
      if (latest != null &&
          DateTime.now().difference(latest).inMinutes < card.refreshMinutes) {
        continue;
      }
      await _refresh(card);
    }
  }

  Future<void> _refresh(InfoCardConfig card) async {
    if (!card.isRemote || _refreshing.contains(card.id)) return;
    if (!_cards.any((entry) => identical(entry, card))) return;
    setState(() {
      _refreshing.add(card.id);
      _errors.remove(card.id);
    });
    try {
      final snapshot = await fetchInfoCard(card);
      if (!mounted || !_cards.any((entry) =>
          identical(entry, card))) return;
      final updated = Map<String, InfoCardSnapshot>.of(_cache)
        ..[card.id] = snapshot;
      await _repository.saveCache(updated);
      if (!mounted) return;
      setState(() => _cache = updated);
      _publishRssSummary();
    } catch (error) {
      if (mounted) setState(() => _errors[card.id] = _readableError(error));
    } finally {
      if (mounted) setState(() => _refreshing.remove(card.id));
    }
  }

  Future<void> _publishRssSummary() async {
    final titles = <String>[];
    DateTime? newest;
    for (final card in _cards.where((c) => c.kind == InfoCardKind.feed)) {
      final snapshot = _cache[card.id];
      if (snapshot == null) continue;
      titles.addAll(snapshot.items.take(2).map((item) => item.title));
      if (newest == null || newest.isBefore(snapshot.fetchedAt)) {
        newest = snapshot.fetchedAt;
      }
    }
    try {
      await AndroidRouter().updateHomeRss(
        titles.take(2).toList(),
        newest ?? DateTime.fromMillisecondsSinceEpoch(0));
    } catch (_) { /* optional Home snapshot */ }
  }

  String _readableError(Object error) {
    // jsonDecode can embed part of a remote response in FormatException.
    // Do not echo that response (or configured URLs) into UI or logs.
    if (error is FormatException) {
      return '订阅源或接口格式错误，或字段路径不匹配';
    }
    return '刷新失败，请检查 HTTPS 数据源、网络和字段路径';
  }

  Future<bool> _saveCards(List<InfoCardConfig> next) async {
    try {
      await _repository.save(next);
      if (!mounted) return false;
      final activeIds = next.map((card) => card.id).toSet();
      final updatedCache = Map<String, InfoCardSnapshot>.of(_cache)
        ..removeWhere((id, _) => !activeIds.contains(id));
      // Discard snapshots after changing a source or its field mapping.
      for (final card in next) {
        InfoCardConfig? old;
        for (final item in _cards) {
          if (item.id == card.id) {
            old = item;
            break;
          }
        }
        if (old != null &&
            (old.endpoint != card.endpoint ||
             old.kind != card.kind ||
             old.listPath != card.listPath ||
             old.itemTitlePath != card.itemTitlePath ||
             old.itemUrlPath != card.itemUrlPath ||
             old.remainingPath != card.remainingPath ||
             old.totalPath != card.totalPath)) {
          updatedCache.remove(card.id);
        }
      }
      // Configuration has already been committed. Cache persistence is
      // best-effort: do not leave the UI showing an old configuration after
      // a cache-write error (which would reappear on the next launch).
      var cacheSaved = true;
      try {
        await _repository.saveCache(updatedCache);
      } catch (_) {
        cacheSaved = false;
      }
      if (!mounted) return false;
      setState(() {
        _cards = next;
        _cache = updatedCache;
      });
      if (_selectedFolder != '全部' &&
          !next.any((card) => card.kind == InfoCardKind.feed &&
              card.folder == _selectedFolder)) {
        setState(() => _selectedFolder = '全部');
      }
      _publishRssSummary();
      if (!cacheSaved) _message('卡片配置已保存，但显示缓存未能持久化');
      // Read markers are independent from card cache and never contain URLs.
      final retained = next.where((card) => card.kind == InfoCardKind.feed)
          .map((card) => card.id).toSet();
      final readState = Map<String, Set<String>>.of(_readState)
        ..removeWhere((id, _) => !retained.contains(id));
      if (readState.length != _readState.length) {
        try {
          await _readRepository.save(readState);
          if (mounted) setState(() => _readState = readState);
        } catch (_) {
          if (mounted) _message('卡片已保存，但旧已读记录清理失败');
        }
      }
      return true;
    } catch (_) {
      if (mounted) _message('卡片保存失败，请检查存储空间');
      return false;
    }
  }

  Future<void> _setRead(InfoCardConfig card, HotItem item, bool read) async {
    // The UI updates immediately; writes are serialized so a rapid double-tap
    // cannot complete an older SharedPreferences write after the newer state.
    final next = {
      for (final entry in _readState.entries)
        entry.key: Set<String>.of(entry.value),
    };
    final current = next.putIfAbsent(card.id, () => <String>{});
    final key = feedReadKey(item);
    if (read) {
      current.add(key);
    } else {
      current.remove(key);
    }
    if (mounted) setState(() => _readState = next);
    final write = _readWriteTail.then((_) => _readRepository.save(next));
    _readWriteTail = write.catchError((Object _) {});
    try {
      await write;
    } catch (_) {
      if (mounted) _message('已读状态未保存，请检查存储空间后重试');
    }
  }

  List<HotItem> _filteredFeedItems(InfoCardConfig card, List<HotItem> items) {
    final query = _keyword.trim().toLowerCase();
    final read = _readState[card.id] ?? const <String>{};
    return items.where((item) =>
      (query.isEmpty || item.title.toLowerCase().contains(query) ||
        (item.published ?? '').toLowerCase().contains(query)) &&
      (!_unreadOnly || !read.contains(feedReadKey(item)))).toList();
  }

  Future<void> _markAllVisibleRead(InfoCardConfig card) async {
    final items = _filteredFeedItems(card, _cache[card.id]?.items ?? const []);
    if (items.isEmpty) return;
    final next = {
      for (final entry in _readState.entries)
        entry.key: Set<String>.of(entry.value),
    };
    final keys = next.putIfAbsent(card.id, () => <String>{});
    for (final item in items) { keys.add(feedReadKey(item)); }
    if (mounted) setState(() => _readState = next);
    final write = _readWriteTail.then((_) => _readRepository.save(next));
    _readWriteTail = write.catchError((Object _) {});
    try { await write; } catch (_) {
      if (mounted) _message('批量已读未能保存');
    }
  }

  Future<void> _exportOpml() async {
    final feeds = _cards.where((card) => card.kind == InfoCardKind.feed);
    if (feeds.isEmpty) { _message('还没有 RSS 订阅'); return; }
    try {
      await Clipboard.setData(ClipboardData(text: exportOpmlFeeds(feeds)));
      if (mounted) _message('已复制 OPML 订阅清单');
    } catch (_) {
      if (mounted) _message('无法复制 OPML 到剪贴板');
    }
  }

  Future<void> _importOpml() async {
    final input = TextEditingController();
    try {
      final text = await Clipboard.getData('text/plain');
      if (text?.text?.trimLeft().startsWith('<') ?? false) {
        input.text = text!.text!;
      }
    } catch (_) {
      // Clipboard can be unavailable. Manual paste remains possible.
    }
    if (!mounted) { input.dispose(); return; }
    // showDialog completes on pop, while its TextField can remain in
    // the overlay until the reverse transition ends. Own the route so the
    // controller is disposed only after its widgets have unmounted.
    final dialogRoute = DialogRoute<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('导入 OPML 订阅'),
        content: SizedBox(width: 480, child: TextField(
          controller: input, minLines: 5, maxLines: 8,
          decoration: const InputDecoration(
            hintText: '粘贴 OPML XML（仅支持公开 HTTPS 订阅源）',
            border: OutlineInputBorder(),
          ),
        )),
        actions: [
          TextButton(onPressed: () => Navigator.pop(dialogContext),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(dialogContext, input.text),
              child: const Text('校验')),
        ],
      ),
    );
    final content = await Navigator.of(context, rootNavigator: true)
        .push<String>(dialogRoute);
    await dialogRoute.completed;
    input.dispose();
    if (content == null || !mounted) return;
    try {
      final parsed = parseOpmlFeeds(content);
      final existing = _cards.where((card) => card.kind == InfoCardKind.feed)
          .map((card) => card.endpoint).toSet();
      final additions = <OpmlFeed>[];
      for (final candidate in parsed) {
        if (existing.add(candidate.endpoint)) additions.add(candidate);
      }
      final slots = InfoCardRepository.maxCards - _cards.length;
      final selected = additions.take(slots).toList();
      if (selected.isEmpty) {
        _message('没有可添加的 HTTPS 订阅（可能已存在或达到 12 张卡片上限）');
        return;
      }
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (dialogContext) => AlertDialog(
          title: const Text('确认导入订阅'),
          content: Text('发现 ${parsed.length} 个有效 HTTPS 订阅，'
              '其中 ${additions.length} 个尚未添加。'
              '本次可导入 ${selected.length} 个，其余跳过。'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(dialogContext, false),
                child: const Text('取消')),
            FilledButton(onPressed: () => Navigator.pop(dialogContext, true),
                child: const Text('导入')),
          ],
        ),
      );
      if (confirmed != true || !mounted) return;
      final epoch = DateTime.now().microsecondsSinceEpoch;
      final next = [
        ..._cards,
        for (var i = 0; i < selected.length; i++)
          InfoCardConfig(
            id: 'opml-$epoch-$i',
            kind: InfoCardKind.feed,
            title: selected[i].title,
            endpoint: selected[i].endpoint,
            folder: selected[i].folder,
          ),
      ];
      if (await _saveCards(next) && mounted) {
        _message('已导入 ${selected.length} 个订阅；打开面板时按需刷新');
        _refreshStale();
      }
    } on FormatException {
      if (mounted) _message('OPML 格式不正确，或包含不安全/过多的条目');
    }
  }

  void _message(String message) {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _add() async {
    if (_cards.length >= InfoCardRepository.maxCards) {
      _message('最多添加 12 张卡片');
      return;
    }
    final card = await _showEditor();
    if (card == null || !mounted) return;
    final saved = await _saveCards([..._cards, card]);
    if (saved && card.isRemote) await _refresh(card);
  }

  Future<void> _edit(InfoCardConfig old) async {
    final updated = await _showEditor(old);
    if (updated == null || !mounted) return;
    final next = [
      for (final card in _cards) if (card.id == old.id) updated else card,
    ];
    final saved = await _saveCards(next);
    if (saved && updated.isRemote) await _refresh(updated);
  }

  Future<void> _delete(InfoCardConfig card) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('删除卡片？'),
        content: Text('删除「' + card.title + '」及其显示缓存，不影响其它配置。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('删除'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    await _saveCards(_cards.where((item) => item.id != card.id).toList());
  }

  Future<void> _move(InfoCardConfig card, int offset) async {
    final index = _cards.indexWhere((item) => item.id == card.id);
    final target = index + offset;
    if (index < 0 || target < 0 || target >= _cards.length) return;
    final changed = List<InfoCardConfig>.of(_cards);
    final item = changed.removeAt(index);
    changed.insert(target, item);
    await _saveCards(changed);
  }

  Future<InfoCardConfig?> _showEditor([InfoCardConfig? existing]) async {
    final name = TextEditingController(text: existing?.title ?? '');
    final folder = TextEditingController(text: existing?.folder ?? '未分类');
    final endpoint = TextEditingController(text: existing?.endpoint ?? '');
    final listPath = TextEditingController(text: existing?.listPath ?? 'data');
    final itemTitlePath =
        TextEditingController(text: existing?.itemTitlePath ?? 'title');
    final itemUrlPath =
        TextEditingController(text: existing?.itemUrlPath ?? 'url');
    final remainingPath =
        TextEditingController(text: existing?.remainingPath ?? 'data.remaining');
    final totalPath =
        TextEditingController(text: existing?.totalPath ?? 'data.total');
    final unit = TextEditingController(text: existing?.unit ?? '');
    final manualRemaining =
        TextEditingController(text: existing?.manualRemaining ?? '');
    final manualTotal =
        TextEditingController(text: existing?.manualTotal ?? '');
    final note = TextEditingController(text: existing?.note ?? '');
    final controllers = [
      name, folder, endpoint, listPath, itemTitlePath, itemUrlPath, remainingPath,
      totalPath, unit, manualRemaining, manualTotal, note,
    ];
    var kind = existing?.kind ?? InfoCardKind.hotlist;
    var refresh = existing?.refreshMinutes ?? 30;
    String? validation;
    final dialogRoute = DialogRoute<InfoCardConfig>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (dialogContext, update) {
          Widget field(String label, TextEditingController controller,
              {int lines = 1}) => Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: TextField(
              controller: controller,
              maxLines: lines,
              decoration: InputDecoration(
                labelText: label,
                border: const OutlineInputBorder(),
                isDense: true,
              ),
            ),
          );
          return AlertDialog(
            title: Text(existing == null ? '添加信息卡片' : '编辑信息卡片'),
            content: SizedBox(
              width: 460,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    DropdownButtonFormField<InfoCardKind>(
                      initialValue: kind,
                      decoration: const InputDecoration(labelText: '卡片类型'),
                      items: const [
                        DropdownMenuItem(value: InfoCardKind.hotlist,
                            child: Text('热榜')),
                        DropdownMenuItem(value: InfoCardKind.quota,
                            child: Text('套餐 / 额度余量')),
                        DropdownMenuItem(value: InfoCardKind.feed,
                            child: Text('RSS / Atom 订阅')),
                        DropdownMenuItem(value: InfoCardKind.note,
                            child: Text('自定义文字')),
                      ],
                      onChanged: (value) {
                        if (value != null) update(() => kind = value);
                      },
                    ),
                    const SizedBox(height: 12),
                    field('卡片名称', name),
                    if (kind == InfoCardKind.feed)
                      field('订阅文件夹', folder),
                    if (kind == InfoCardKind.note)
                      field('展示内容', note, lines: 4),
                    if (kind != InfoCardKind.note) ...[
                      field(kind == InfoCardKind.feed
                          ? 'RSS / Atom HTTPS 订阅地址'
                          : '公开 HTTPS JSON 接口（余量卡可留空）', endpoint),
                      if (kind == InfoCardKind.hotlist) ...[
                        field('榜单数组路径', listPath),
                        field('每条标题字段', itemTitlePath),
                        field('每条链接字段（可留空）', itemUrlPath),
                      ] else if (kind == InfoCardKind.quota) ...[
                        field('剩余额度字段路径', remainingPath),
                        field('总额度字段路径（可留空）', totalPath),
                        field('单位（GB / 元 / 次等）', unit),
                        field('手动剩余额度（没有接口时使用）', manualRemaining),
                        field('手动总额度（可留空）', manualTotal),
                      ],
                      DropdownButtonFormField<int>(
                        initialValue: refresh,
                        decoration: const InputDecoration(labelText: '自动刷新'),
                        items: const [
                          DropdownMenuItem(value: 0, child: Text('仅手动刷新')),
                          DropdownMenuItem(value: 15, child: Text('15 分钟')),
                          DropdownMenuItem(value: 30, child: Text('30 分钟')),
                          DropdownMenuItem(value: 60, child: Text('60 分钟')),
                        ],
                        onChanged: (value) {
                          if (value != null) update(() => refresh = value);
                        },
                      ),
                    ],
                    if (validation != null)
                      Padding(
                        padding: const EdgeInsets.only(top: 8),
                        child: Text(validation!,
                            style: TextStyle(color: Theme.of(dialogContext)
                                .colorScheme.error)),
                      ),
                    const SizedBox(height: 10),
                    Text(
                      kind == InfoCardKind.feed
                          ? '支持 RSS 2.0 和 Atom（兼容部分 RSS 1.0）。'
                            '只显示标题、时间与 HTTPS 原文链接，不加载正文、媒体或脚本。'
                          : 'JSON 路径示例：data.items、data.remaining。'
                            '不执行脚本，也不会读取其它 App 的套餐数据。'
                            '不要在接口 URL 中填写 API 密钥或个人令牌。',
                      style: TextStyle(fontSize: 12),
                    ),
                  ],
                ),
              ),
            ),
            actions: [
              TextButton(onPressed: () => Navigator.pop(dialogContext),
                  child: const Text('取消')),
              FilledButton(
                onPressed: () {
                  final title = name.text.trim();
                  final url = endpoint.text.trim();
                  String? problem;
                  if (title.isEmpty) {
                    problem = '请输入卡片名称';
                  } else if ((kind == InfoCardKind.hotlist ||
                      kind == InfoCardKind.feed) && url.isEmpty) {
                    problem = '请输入公开 HTTPS 订阅或接口地址';
                  } else if (kind == InfoCardKind.quota &&
                      url.isEmpty && manualRemaining.text.trim().isEmpty) {
                    problem = '请填写公开接口或手动剩余额度';
                  } else if (url.isNotEmpty) {
                    final uri = Uri.tryParse(url);
                    if (uri == null || uri.scheme != 'https' ||
                        uri.host.isEmpty || uri.userInfo.isNotEmpty ||
                        uri.fragment.isNotEmpty || (uri.hasPort && uri.port != 443)) {
                      problem = '仅支持无内嵌账户信息的 HTTPS 接口（443 端口）';
                    }
                  }
                  if (problem != null) {
                    update(() => validation = problem);
                    return;
                  }
                  Navigator.pop(dialogContext, InfoCardConfig(
                    id: existing?.id ??
                        DateTime.now().microsecondsSinceEpoch.toString(),
                    kind: kind,
                    title: title,
                    folder: folder.text.trim().isEmpty ? '未分类'
                      : (folder.text.trim().length > 40
                          ? folder.text.trim().substring(0, 40)
                          : folder.text.trim()),
                    endpoint: url,
                    listPath: listPath.text.trim(),
                    itemTitlePath: itemTitlePath.text.trim(),
                    itemUrlPath: itemUrlPath.text.trim(),
                    remainingPath: remainingPath.text.trim(),
                    totalPath: totalPath.text.trim(),
                    unit: unit.text.trim(),
                    manualRemaining: manualRemaining.text.trim(),
                    manualTotal: manualTotal.text.trim(),
                    note: note.text,
                    refreshMinutes: refresh,
                  ));
                },
                child: const Text('保存'),
              ),
            ],
          );
        },
      ),
    );
    final saved = await Navigator.of(context, rootNavigator: true)
        .push<InfoCardConfig>(dialogRoute);
    // Route.popped/showDialog returns before the reverse transition; the
    // TextFields still depend on controllers while the overlay animates out.
    await dialogRoute.completed;
    for (final controller in controllers) {
      controller.dispose();
    }
    return saved;
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('信息面板'),
      actions: [
        PopupMenuButton<String>(
          tooltip: '订阅导入导出',
          onSelected: (value) {
            if (value == 'import') _importOpml();
            if (value == 'export') _exportOpml();
          },
          itemBuilder: (_) => const [
            PopupMenuItem(value: 'import', child: Text('导入 OPML')),
            PopupMenuItem(value: 'export', child: Text('复制 OPML')),
          ],
        ),
        IconButton(
          tooltip: '添加卡片',
          icon: const Icon(Icons.add),
          onPressed: _loading || _loadError != null ? null : _add,
        ),
      ],
    ),
    body: _loading
        ? const Center(child: CircularProgressIndicator())
        : _loadError != null
            ? Center(child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text('无法读取本地卡片：' + _loadError!),
                  TextButton(onPressed: _load, child: const Text('重试')),
                ],
              ))
            : _cards.isEmpty
                ? Center(child: Padding(
                    padding: const EdgeInsets.all(30),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const Icon(Icons.dashboard_customize_outlined, size: 56),
                        const SizedBox(height: 16),
                        const Text('还没有信息卡片'),
                        const SizedBox(height: 8),
                        const Text(
                          '支持 RSS/Atom、热榜、套餐余量和自定义文字。'
                          '仅打开面板时按需获取公开 HTTPS 数据；'
                          '无接口时也可以手动填写套餐数据。',
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 16),
                        FilledButton(onPressed: _add,
                            child: const Text('添加第一张卡片')),
                      ],
                    ),
                  ))
                : Column(children: [
                    if (_cards.any((c) => c.kind == InfoCardKind.feed))
                      Padding(
                        padding: const EdgeInsets.fromLTRB(12, 8, 12, 0),
                        child: Column(children: [
                          DropdownButtonFormField<String>(
                            // Keep the form field's internal value synchronized with
                            // dynamic folder changes (including deleting a folder).
                            key: ValueKey(_selectedFolder),
                            initialValue: _selectedFolder,
                            isExpanded: true,
                            decoration: const InputDecoration(labelText: '订阅文件夹'),
                            items: <String>{
                              '全部', ..._cards.where((c) =>
                                c.kind == InfoCardKind.feed).map((c) => c.folder)
                            }.map((folder) => DropdownMenuItem(
                              value: folder, child: Text(folder),
                            )).toList(),
                            onChanged: (v) => setState(() =>
                                _selectedFolder = v ?? '全部'),
                          ),
                          TextField(
                            controller: _searchController,
                            decoration: const InputDecoration(
                              prefixIcon: Icon(Icons.search),
                              hintText: '过滤文章标题或发布时间',
                            ),
                            onChanged: (value) => setState(() => _keyword = value),
                          ),
                        ]),
                      ),
                    Expanded(child: ListView(
                      padding: const EdgeInsets.all(12),
                      children: [
                        for (var i = 0; i < _cards.length; i++)
                          if (_cards[i].kind != InfoCardKind.feed ||
                              _selectedFolder == '全部' ||
                              _cards[i].folder == _selectedFolder)
                            _buildCard(_cards[i], i),
                      ],
                    )),
                  ]),
  );

  Widget _buildCard(InfoCardConfig card, int index) {
    final snapshot = _cache[card.id];
    final refreshing = _refreshing.contains(card.id);
    final error = _errors[card.id];
    final theme = Theme.of(context);
    IconData icon;
    switch (card.kind) {
      case InfoCardKind.hotlist:
        icon = Icons.trending_up;
      case InfoCardKind.feed:
        icon = Icons.rss_feed;
      case InfoCardKind.quota:
        icon = Icons.data_usage;
      case InfoCardKind.note:
        icon = Icons.notes;
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 8, 8, 14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Icon(icon, color: theme.colorScheme.primary),
              const SizedBox(width: 8),
              Expanded(child: Text(card.title,
                  style: theme.textTheme.titleMedium)),
              if (card.isRemote)
                IconButton(
                  tooltip: '刷新',
                  onPressed: refreshing ? null : () => _refresh(card),
                  icon: refreshing
                      ? const SizedBox(width: 18, height: 18,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.refresh),
                ),
              PopupMenuButton<String>(
                tooltip: '管理卡片',
                onSelected: (value) {
                  switch (value) {
                    case 'up':
                      _move(card, -1);
                    case 'down':
                      _move(card, 1);
                    case 'edit':
                      _edit(card);
                    case 'delete':
                      _delete(card);
                  }
                },
                itemBuilder: (_) => [
                  if (index > 0)
                    const PopupMenuItem(value: 'up', child: Text('上移')),
                  if (index < _cards.length - 1)
                    const PopupMenuItem(value: 'down', child: Text('下移')),
                  const PopupMenuItem(value: 'edit', child: Text('编辑')),
                  const PopupMenuItem(value: 'delete', child: Text('删除')),
                ],
              ),
            ]),
            if (card.kind == InfoCardKind.note)
              Text(card.note.isEmpty ? '无内容' : card.note),
            if (card.kind == InfoCardKind.quota)
              _quotaBody(card, snapshot),
            if (card.kind == InfoCardKind.hotlist ||
                card.kind == InfoCardKind.feed)
              _hotlistBody(card, snapshot),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(error, style: TextStyle(
                    color: theme.colorScheme.error, fontSize: 12)),
              ),
            if (card.isRemote && snapshot != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  '上次更新：' + _formatTime(snapshot.fetchedAt),
                  style: theme.textTheme.bodySmall,
                ),
              ),
            if (card.isRemote && snapshot == null && error == null)
              const Text('尚未获得数据', style: TextStyle(fontSize: 12)),
          ],
        ),
      ),
    );
  }

  Widget _quotaBody(InfoCardConfig card, InfoCardSnapshot? snapshot) {
    final remaining = card.isRemote
        ? snapshot?.remaining : card.manualRemaining;
    final total = card.isRemote ? snapshot?.total : card.manualTotal;
    final rem = double.tryParse(remaining ?? '');
    final max = double.tryParse(total ?? '');
    final progress = (rem != null && max != null && max > 0)
        ? (rem / max).clamp(0.0, 1.0).toDouble()
        : null;
    return Padding(
      padding: const EdgeInsets.only(top: 10, right: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text((remaining == null || remaining.isEmpty ? '—' : remaining) +
              (card.unit.isEmpty ? '' : ' ' + card.unit) + ' 剩余',
              style: Theme.of(context).textTheme.headlineSmall),
          if (progress != null) ...[
            const SizedBox(height: 8),
            LinearProgressIndicator(value: progress, minHeight: 7),
          ],
          if (total != null && total.isNotEmpty) ...[
            const SizedBox(height: 5),
            Text('总额度：' + total +
                (card.unit.isEmpty ? '' : ' ' + card.unit)),
          ],
        ],
      ),
    );
  }

  Widget _hotlistBody(InfoCardConfig card, InfoCardSnapshot? snapshot) {
    final items = snapshot?.items ?? const <HotItem>[];
    final isFeed = card.kind == InfoCardKind.feed;
    final read = _readState[card.id] ?? const <String>{};
    final unreadCount = isFeed
        ? items.where((item) => !read.contains(feedReadKey(item))).length : 0;
    final visible = isFeed ? _filteredFeedItems(card, items) : items;

    return Column(children: [
      if (isFeed)
        Row(children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 8),
            child: Text('未读 $unreadCount / ${items.length}',
                style: Theme.of(context).textTheme.bodySmall),
          ),
          const Spacer(),
          TextButton(
            onPressed: () => _markAllVisibleRead(card),
            child: const Text('筛选结果全部已读'),
          ),
          TextButton(
            onPressed: () => setState(() => _unreadOnly = !_unreadOnly),
            child: Text(_unreadOnly ? '显示全部' : '只看未读'),
          ),
        ]),
      if (isFeed && items.isNotEmpty)
        const Padding(
          padding: EdgeInsets.only(left: 8, bottom: 4),
          child: Align(alignment: Alignment.centerLeft,
              child: Text('长按文章可进入正文阅读模式',
                  style: TextStyle(fontSize: 11))),
        ),
      if (visible.isEmpty)
        Padding(
          padding: const EdgeInsets.only(top: 8),
          child: Text(isFeed && _unreadOnly ? '当前订阅没有未读条目' : '尚无榜单条目'),
        ),
      for (var i = 0; i < visible.length; i++)
        ListTile(
          dense: true,
          contentPadding: const EdgeInsets.only(right: 8),
          leading: SizedBox(
            width: 24,
            child: Icon(isFeed && read.contains(feedReadKey(visible[i]))
                ? Icons.check_circle_outline : Icons.circle_outlined, size: 16),
          ),
          title: Text(visible[i].title, maxLines: 2,
              overflow: TextOverflow.ellipsis),
          subtitle: visible[i].published == null
              ? null
              : Text(visible[i].published!, maxLines: 1,
                  overflow: TextOverflow.ellipsis),
          trailing: isFeed
              ? IconButton(
                  tooltip: read.contains(feedReadKey(visible[i]))
                      ? '标记未读' : '标记已读',
                  icon: Icon(read.contains(feedReadKey(visible[i]))
                      ? Icons.mark_email_unread_outlined : Icons.done),
                  onPressed: () => _setRead(card, visible[i],
                      !read.contains(feedReadKey(visible[i]))),
                )
              : visible[i].url == null
                  ? null : const Icon(Icons.open_in_new, size: 16),
          onLongPress: isFeed && visible[i].url != null
              ? () async {
                  try {
                    await AndroidRouter().openRssReader(visible[i].url!);
                  } catch (_) {
                    if (mounted) _message('无法提取正文，可尝试打开原文');
                  }
                }
              : null,
          onTap: () async {
            if (isFeed && !read.contains(feedReadKey(visible[i]))) {
              await _setRead(card, visible[i], true);
            }
            final url = visible[i].url;
            if (url != null) {
              try {
                await AndroidRouter().openUrl(url);
              } catch (_) {
                if (mounted) _message('链接无法打开，不会自动切换目标应用');
              }
            }
          },
        ),
    ]);
  }

  String _formatTime(DateTime value) {
    String two(int n) => n.toString().padLeft(2, '0');
    return value.year.toString() + '-' + two(value.month) + '-' +
        two(value.day) + ' ' + two(value.hour) + ':' + two(value.minute);
  }
}
