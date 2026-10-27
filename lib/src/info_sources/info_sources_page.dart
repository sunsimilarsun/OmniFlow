import 'dart:convert';

import 'package:flutter/material.dart';

import '../security/credential_store.dart';
import '../services/android_router.dart';
import 'home_info_snapshot.dart';
import 'info_api_card_editor_page.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';
import 'info_source_editor_page.dart';
import 'source_refresh_controller.dart';
import 'restricted_http_client.dart';

/// Separate navigation surface within the existing Info Hub. No work is
/// started by Android Router or app startup; sources load on page open only.
class InfoSourcesPage extends StatefulWidget {
  const InfoSourcesPage({super.key});
  @override
  State<InfoSourcesPage> createState() => _InfoSourcesPageState();
}

class _InfoSourcesPageState extends State<InfoSourcesPage> {
  final InfoHubRepository _repository = InfoHubRepository();
  final CredentialStore _credentials = const SecureCredentialStore();
  late final SourceRefreshController _refresher = SourceRefreshController(
    repository: _repository, credentials: _credentials,
  );
  InfoHubData? _data;
  Map<String, InfoSourceSnapshot> _cache = {};
  final SourceRefreshBusyTracker _refreshing = SourceRefreshBusyTracker();
  String? _error;
  Future<void> _homeWriteTail = Future<void>.value();
  int _homeWriteGeneration = 0;
  String? _lastHomePayload;

  List<InfoSource> get _sources => _data?.sources
      .where((s) => s.type == InfoSourceType.httpJson).toList() ?? [];
  List<InfoCardLink> get _cards => _data?.cards
      .where((c) => c.kind != InfoCardView.legacy).toList() ?? [];

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    ++_homeWriteGeneration;
    super.dispose();
  }

  Future<void> _load() async {
    try {
      final data = await _repository.load();
      final cache = await _repository.loadSnapshots();
      final versions = {
        for (final source in data.sources) source.id: source.version,
      };
      final reconciled = cache.map((id, snapshot) => MapEntry(
        id,
        versions[id] != null && snapshot.sourceVersion != versions[id]
            ? snapshot.invalidateForVersion(versions[id]!) : snapshot,
      ));
      if (!mounted) return;
      setState(() { _data = data; _cache = reconciled; _error = null; });
      await _publishHomeSnapshot();
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _refreshExpired();
      });
    } catch (_) {
      if (mounted) setState(() =>
          _error = '读取信息中心配置失败；旧卡片数据仍保留，请检查存储或恢复配置');
    }
  }

  Future<void> _refreshExpired() async {
    for (final source in List<InfoSource>.of(_sources)) {
      if (!mounted) return;
      if (source.refreshMinutes == 0 ||
          !_cards.any((card) => card.sourceId == source.id)) continue;
      final snapshot = _cache[source.id];
      if (snapshot?.nextRetryAt?.isAfter(DateTime.now()) == true) continue;
      if (snapshot != null && snapshot.status == 'ready' &&
          DateTime.now().difference(snapshot.fetchedAt).inMinutes <
              source.refreshMinutes) continue;
      await _refresh(source);
    }
  }

  Future<void> _refresh(InfoSource source) async {
    if (!mounted || !_refreshing.begin(source)) return;
    setState(() {});
    try {
      final snapshot = await _refresher.refresh(source);
      final signature = jsonEncode(source.toJson());
      if (!mounted || !_sources.any((s) =>
          s.id == source.id && jsonEncode(s.toJson()) == signature)) return;
      setState(() => _cache = {..._cache, source.id: snapshot});
      await _publishHomeSnapshot();
    } catch (_) {
      if (mounted) _showMessage('刷新失败；显示缓存可能未持久化');
    } finally {
      if (mounted && _refreshing.finish(source)) setState(() {});
    }
  }

  Future<void> _test(InfoSource source) async {
    try {
      final values = await _refresher.preview(source);
      if (!mounted) return;
      await showDialog<void>(context: context, builder: (context) => AlertDialog(
        title: const Text('连接成功 · 已提取字段'),
        content: SizedBox(width: 430, child: SingleChildScrollView(
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            for (final entry in values.entries)
              ListTile(
                title: Text(entry.key),
                subtitle: Text(entry.value.toString(), maxLines: 3,
                    overflow: TextOverflow.ellipsis)),
          ]),
        )),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context),
              child: const Text('关闭')),
        ],
      ));
    } on SourceRequestException catch (error) {
      if (mounted) _showMessage('连接失败：${_failureLabel(error.reason.name)}');
    } catch (_) {
      if (mounted) _showMessage('连接失败：凭据不可用或指标映射不正确');
    }
  }

  Future<void> _editSource([InfoSource? old]) async {
    final updated = await Navigator.push<InfoSource>(
      context, MaterialPageRoute(builder: (_) => InfoSourceEditorPage(
        existing: old, credentials: _credentials, refresher: _refresher,
      )),
    );
    if (updated == null || !mounted) return;
    try {
      final next = [
        for (final source in _sources)
          if (source.id == updated.id) updated else source,
        if (!_sources.any((s) => s.id == updated.id)) updated,
      ];
      await _repository.saveCustom(sources: next, cards: _cards);
      if (!mounted) return;
      setState(() {
        _data = InfoHubData(
          legacyFingerprint: _data!.legacyFingerprint,
          sources: [
            ..._data!.sources.where((s) => s.type == InfoSourceType.legacy),
            ...next,
          ],
          cards: _data!.cards,
        );
        if (old != null && old.version != updated.version &&
            _cache[old.id] != null) {
          _cache = {
            ..._cache,
            old.id: _cache[old.id]!.invalidateForVersion(updated.version),
          };
        }
      });
      await _publishHomeSnapshot();
      if (!mounted) return;
      if (old != null && old.authRef.isNotEmpty &&
          old.authRef != updated.authRef &&
          !_sources.any((s) => s.authRef == old.authRef)) {
        try { await _credentials.delete(old.authRef); } catch (_) {
          if (mounted) _showMessage('旧凭据清理失败，请稍后重试');
        }
      }
      await _refresh(updated);
    } catch (_) {
      if (updated.authRef.isNotEmpty && updated.authRef != old?.authRef) {
        try { await _credentials.delete(updated.authRef); } catch (_) { }
      }
      if (mounted) _showMessage('数据源保存失败，旧配置仍保留');
    }
  }

  Future<void> _deleteSource(InfoSource source) async {
    final related = _cards.where((c) => c.sourceId == source.id).length;
    final accepted = await showDialog<bool>(
      context: context, builder: (context) => AlertDialog(
        title: const Text('删除数据源？'),
        content: Text('删除「${source.name}」将同时移除 $related 张关联的 API 卡片，不影响旧 RSS 与手动卡片。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
              child: const Text('删除')),
        ],
      ),
    );
    if (accepted != true || !mounted) return;
    final nextSources = _sources.where((s) => s.id != source.id).toList();
    final nextCards = _cards.where((c) => c.sourceId != source.id).toList();
    if (await _write(sources: nextSources, cards: nextCards)) {
      setState(() => _cache.remove(source.id));
      try { await _repository.saveSnapshots(_cache); } catch (_) {
        if (mounted) _showMessage('删除成功，但缓存清理未持久化');
      }
      if (source.authRef.isNotEmpty &&
          !nextSources.any((s) => s.authRef == source.authRef)) {
        try { await _credentials.delete(source.authRef); } catch (_) {
          if (mounted) _showMessage('旧安全凭据清理失败');
        }
      }
    }
  }

  Future<bool> _write({
    required List<InfoSource> sources,
    required List<InfoCardLink> cards,
  }) async {
    try {
      await _repository.saveCustom(sources: sources, cards: cards);
      final current = await _repository.load();
      if (!mounted) return false;
      setState(() => _data = current);
      await _publishHomeSnapshot();
      if (!mounted) return false;
      return true;
    } catch (_) {
      if (mounted) _showMessage('无法保存信息中心配置，原有数据未修改');
      return false;
    }
  }

  Future<void> _editCard([InfoCardLink? old]) async {
    if (_sources.isEmpty) {
      _showMessage('请先添加至少一个 HTTPS 数据源');
      return;
    }
    final card = await Navigator.push<InfoCardLink>(
      context, MaterialPageRoute(builder: (_) =>
          InfoApiCardEditorPage(sources: _sources, existing: old)),
    );
    if (card == null || !mounted) return;
    final next = [
      for (final item in _cards)
        if (item.id == card.id) card else item,
      if (!_cards.any((c) => c.id == card.id)) card,
    ];
    await _write(sources: _sources, cards: next);
  }

  Future<void> _deleteCard(InfoCardLink card) async {
    final approved = await showDialog<bool>(
      context: context, builder: (context) => AlertDialog(
        title: const Text('删除 API 卡片？'),
        content: Text('仅删除「${card.title}」，共享数据源和其他卡片不受影响。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false),
              child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(context, true),
              child: const Text('删除')),
        ],
      ),
    );
    if (approved == true && mounted) {
      await _write(
        sources: _sources,
        cards: _cards.where((c) => c.id != card.id).toList(),
      );
    }
  }

  Future<void> _publishHomeSnapshot() {
    final data = _data;
    if (data == null) return Future<void>.value();
    final cards = buildHomeInfoCardSnapshots(
      sources: data.sources,
      cards: data.cards,
      snapshots: _cache,
    );
    final encoded = jsonEncode(cards.map((card) => card.toWire()).toList());
    final generation = ++_homeWriteGeneration;
    // Never allow an older platform write to finish after a newer one.
    // Keep at most one in-flight call; superseded queued generations skip.
    final write = _homeWriteTail.then((_) async {
      if (!mounted || generation != _homeWriteGeneration ||
          encoded == _lastHomePayload) return;
      try {
        await AndroidRouter().updateHomeInfoCards(cards);
        _lastHomePayload = encoded;
      } catch (_) {
        // Home is an optional native projection; no fake success or changes
        // to the source/card repository when the Host is unavailable.
      }
    });
    _homeWriteTail = write.catchError((Object _) {});
    return write;
  }

  void _showMessage(String message) {
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(message)),
    );
  }

  String _failureLabel(String? code) {
    switch (code) {
      case 'authentication':
        return '认证缺失或已失效（HTTP 401）';
      case 'forbidden':
        return '接口拒绝访问（HTTP 403）';
      case 'rateLimited':
        return '请求频率受限（HTTP 429）';
      case 'server':
        return '服务端错误（HTTP 5xx）';
      case 'redirect':
        return '接口返回重定向，安全策略已阻止跳转';
      case 'blockedAddress':
        return '目标为内网或保留地址';
      case 'invalidAddress':
        return '必须使用公共 HTTPS 443 地址';
      case 'dns':
        return '域名解析失败';
      case 'timeout':
        return '请求超时';
      case 'tooLarge':
        return '响应超过 128 KiB';
      case 'contentType':
      case 'invalidJson':
        return '响应不是有效 JSON';
      case 'field':
        return 'JSONPath 或指标类型不匹配';
      case 'configChanged':
        return '来源已修改，等待重新同步';
      default:
        return '网络、凭据或接口暂不可用';
    }
  }

  String _time(DateTime date) {
    if (date.millisecondsSinceEpoch == 0) return '尚未成功同步';
    return date.toLocal().toString().substring(0, 16);
  }

  String _value(Object? value) {
    if (value == null) return '—';
    if (value is num) {
      if (!value.isFinite) return '—';
      return value.toStringAsFixed(2)
          .replaceFirst(RegExp(r'\.00$'), '')
          .replaceFirst(RegExp(r'(\.\d)0$'), r'$1');
    }
    if (value is String) {
      final dt = DateTime.tryParse(value);
      if (dt != null && value.contains('T')) return _time(dt);
      return value;
    }
    return '—';
  }

  Widget _cardBody(InfoCardLink card, InfoSource source,
      InfoSourceSnapshot? snapshot) {
    final vals = snapshot?.values ?? const <String, Object?>{};
    final value = card.metricIds.isEmpty ? null : vals[card.metricIds.first];
    switch (card.kind) {
      case InfoCardView.number:
        return Text('${_value(value)} ${card.unit}',
            style: Theme.of(context).textTheme.headlineSmall);
      case InfoCardView.progress:
        final amount = value is num ? value.toDouble() : null;
        final total = card.metricIds.length > 1
            ? vals[card.metricIds[1]] : null;
        final t = total is num ? total.toDouble() : null;
        final fraction = amount == null ? null : t == null
            ? amount / 100 : t > 0 ? amount / t : null;
        final safe = fraction?.isFinite == true
            ? fraction!.clamp(0.0, 1.0).toDouble() : null;
        return Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Text('${_value(value)}${t == null ? '%' : ' / ${_value(total)}'} ${card.unit}'),
          const SizedBox(height: 6),
          if (safe != null) LinearProgressIndicator(value: safe, minHeight: 8)
          else const Text('暂无可用的进度数值'),
        ]);
      case InfoCardView.text:
        return SelectableText(_value(value));
      case InfoCardView.list:
        final items = value is List ? value.take(10) : const [];
        if (items.isEmpty) return const Text('暂无列表条目');
        return Column(children: [
          for (final item in items)
            if (item is Map)
              ListTile(
                dense: true,
                title: Text(item['title']?.toString() ?? '',
                    maxLines: 2, overflow: TextOverflow.ellipsis),
                trailing: item['url'] != null
                    ? const Icon(Icons.open_in_new, size: 18) : null,
                onTap: item['url'] == null ? null : () async {
                  try {
                    await AndroidRouter().openUrl(item['url'].toString());
                  } catch (_) {
                    if (mounted) _showMessage('无法打开条目，不自动切换其他应用');
                  }
                },
              ),
        ]);
      case InfoCardView.legacy:
        return const SizedBox.shrink();
    }
  }

  Widget _buildCard(InfoCardLink card) {
    final source = _sources.where((s) => s.id == card.sourceId).firstOrNull;
    if (source == null) return const SizedBox.shrink();
    final snapshot = _cache[source.id];
    final stale = snapshot?.status == 'stale';
    return Card(child: Padding(
      padding: const EdgeInsets.all(12),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: Text(card.title,
              style: Theme.of(context).textTheme.titleMedium)),
          IconButton(tooltip: '刷新共享数据源',
              onPressed: _refreshing.isBusy(source.id)
                  ? null : () => _refresh(source),
              icon: const Icon(Icons.refresh)),
          PopupMenuButton<String>(
            onSelected: (v) {
              if (v == 'edit') _editCard(card);
              if (v == 'delete') _deleteCard(card);
            },
            itemBuilder: (_) => const [
              PopupMenuItem(value: 'edit', child: Text('编辑卡片')),
              PopupMenuItem(value: 'delete', child: Text('删除卡片')),
            ],
          ),
        ]),
        _cardBody(card, source, snapshot),
        const SizedBox(height: 8),
        if (stale) Text('数据已过期 · 上次成功同步：${_time(snapshot!.fetchedAt)}'
            ' · ${_failureLabel(snapshot.errorCode)}',
            style: TextStyle(color: Theme.of(context).colorScheme.error)),
        if (snapshot != null && !stale)
          Text('更新：${_time(snapshot.fetchedAt)} · ${source.name}',
              style: Theme.of(context).textTheme.bodySmall),
        if (snapshot == null) const Text('尚无数据，点击刷新获取'),
      ]),
    ));
  }

  Widget _buildSource(InfoSource source) {
    final snapshot = _cache[source.id];
    return ListTile(
      leading: const Icon(Icons.cloud_outlined),
      title: Text(source.name),
      subtitle: Text(
        '${source.method} · ${Uri.tryParse(source.url)?.host ?? ''} · '
        '${source.metrics.length} 项指标 · '
        '${source.authRef.isEmpty ? '无认证' : '安全凭据已配置'}\n'
        '${snapshot?.status == 'stale' ? '过期' : '上次同步'}：'
        '${snapshot == null ? '未同步' : _time(snapshot.fetchedAt)}',
      ),
      isThreeLine: true,
      trailing: PopupMenuButton<String>(
        onSelected: (v) {
          switch (v) {
            case 'test':
              _test(source);
            case 'refresh':
              _refresh(source);
            case 'edit':
              _editSource(source);
            case 'delete':
              _deleteSource(source);
          }
        },
        itemBuilder: (_) => const [
          PopupMenuItem(value: 'test', child: Text('测试连接')),
          PopupMenuItem(value: 'refresh', child: Text('刷新')),
          PopupMenuItem(value: 'edit', child: Text('编辑来源')),
          PopupMenuItem(value: 'delete', child: Text('删除来源')),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: const Text('信息中心 · 通用 API'),
      actions: [
        IconButton(tooltip: '全部刷新',
          onPressed: () async {
            for (final source in List<InfoSource>.of(_sources)) {
              if (!mounted) break;
              await _refresh(source);
            }
          }, icon: const Icon(Icons.sync)),
      ],
    ),
    body: _error != null ? Center(
      child: Column(mainAxisSize: MainAxisSize.min, children: [
        Text(_error!, textAlign: TextAlign.center),
        TextButton(onPressed: _load, child: const Text('重新读取')),
      ]),
    ) : _data == null ? const Center(child: CircularProgressIndicator())
      : ListView(padding: const EdgeInsets.all(12), children: [
          Row(children: [
            Expanded(child: Text('我的 API 卡片',
              style: Theme.of(context).textTheme.titleLarge)),
            TextButton.icon(onPressed: () => _editCard(),
                icon: const Icon(Icons.add),
                label: const Text('添加卡片')),
          ]),
          if (_cards.isEmpty) const Padding(
            padding: EdgeInsets.symmetric(vertical: 14),
            child: Text('尚无 API 卡片；请先添加数据源，再选择指标组成卡片。')),
          for (final card in _cards) _buildCard(card),
          const SizedBox(height: 20),
          Row(children: [
            Expanded(child: Text('数据源管理',
              style: Theme.of(context).textTheme.titleLarge)),
            TextButton.icon(onPressed: () => _editSource(),
              icon: const Icon(Icons.add), label: const Text('添加数据源')),
          ]),
          const Text('同一数据源的多张卡片共享请求与缓存；只在打开面板时按需刷新。'),
          for (final source in _sources) _buildSource(source),
          if (_sources.isEmpty) const ListTile(
            title: Text('尚无 HTTPS 数据源'),
            subtitle: Text('支持 GET/POST、JSON Body、Bearer 和 Header API Key。'
                '不允许访问内网、IP 重绑定或自动重定向。'),
          ),
          const SizedBox(height: 30),
        ]),
  );
}
