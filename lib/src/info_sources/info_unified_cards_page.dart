import 'package:flutter/material.dart';

import '../services/info_cards_repository.dart';
import 'info_hub_repository.dart';
import 'info_models.dart';
import 'info_sources_page.dart';

/// Read-only, unified presentation of existing V1 and V2 cards. Only the
/// ordered list of stable V2 card IDs is editable here: V1 RSS/OPML/read-state,
/// V1 snapshots and V2 transport/credential settings keep their owners.
class InfoUnifiedCardsPage extends StatefulWidget {
  const InfoUnifiedCardsPage({super.key});

  @override
  State<InfoUnifiedCardsPage> createState() => _InfoUnifiedCardsPageState();
}

class _InfoUnifiedCardsPageState extends State<InfoUnifiedCardsPage> {
  final InfoHubRepository _hubRepository = InfoHubRepository();
  final InfoCardRepository _legacyRepository = InfoCardRepository();

  InfoHubData? _hub;
  Map<String, InfoCardConfig> _legacyCards = {};
  Map<String, InfoCardSnapshot> _legacySnapshots = {};
  Map<String, InfoSourceSnapshot> _apiSnapshots = {};
  bool _saving = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final legacy = await _legacyRepository.load();
      final hub = await _hubRepository.load();
      final v1Snapshots = await _legacyRepository.loadCache();
      final v2Snapshots = await _hubRepository.loadSnapshots();
      if (!mounted) return;
      setState(() {
        _hub = hub;
        _legacyCards = {
          for (var index = 0; index < legacy.length; index++)
            InfoHubRepository.legacyCardId(legacy[index].id, index):
                legacy[index],
        };
        _legacySnapshots = v1Snapshots;
        _apiSnapshots = v2Snapshots;
        _error = null;
      });
    } catch (_) {
      if (mounted) {
        setState(() => _error =
            '无法读取统一卡片清单；现有 RSS、已读和 API 配置未被清除');
      }
    }
  }

  void _message(String message) {
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _move(int index, int delta) async {
    final hub = _hub;
    if (hub == null || _saving) return;
    final target = index + delta;
    if (target < 0 || target >= hub.cards.length) return;
    final ordered = List<InfoCardLink>.of(hub.cards);
    final moved = ordered.removeAt(index);
    ordered.insert(target, moved);
    setState(() => _saving = true);
    try {
      // The repository reloads the latest generation and rejects a stale
      // permutation rather than silently dropping newly edited cards.
      await _hubRepository.reorderCards(
        ordered.map((card) => card.id).toList(),
      );
      if (!mounted) return;
      setState(() => _hub = InfoHubData(
            sources: hub.sources,
            cards: ordered,
            legacyFingerprint: hub.legacyFingerprint,
          ));
    } catch (_) {
      if (mounted) {
        _message('排序未保存：卡片可能已经变化，请重新加载');
        await _load();
      }
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  String _short(String value) =>
      value.length > 110 ? value.substring(0, 110) + '…' : value;

  String _legacyPreview(InfoCardLink link) {
    final config = _legacyCards[link.id];
    if (config == null) return '旧卡片配置正在变化，请重新加载';
    final snapshot = _legacySnapshots[config.id];
    switch (config.kind) {
      case InfoCardKind.note:
        return _short(config.note.isEmpty ? '无文字内容' : config.note);
      case InfoCardKind.quota:
        final remaining = config.isRemote
            ? snapshot?.remaining : config.manualRemaining;
        final total = config.isRemote
            ? snapshot?.total : config.manualTotal;
        if (remaining == null || remaining.isEmpty) return '尚无额度数据';
        return '剩余 ' + _short(remaining) +
            (total == null || total.isEmpty ? '' : ' / ' + _short(total)) +
            (config.unit.isEmpty ? '' : ' ' + config.unit);
      case InfoCardKind.feed:
      case InfoCardKind.hotlist:
        if (snapshot == null) return '尚无已缓存条目';
        final item = snapshot.items.firstOrNull;
        return snapshot.items.length.toString() + ' 条' +
            (item == null ? '' : ' · ' + _short(item.title));
    }
  }

  String _displayValue(Object? value) {
    if (value == null) return '暂无数据';
    if (value is List) {
      final first = value.whereType<Map>().firstOrNull;
      final title = first?['title']?.toString();
      return value.length.toString() + ' 条' +
          (title == null || title.isEmpty ? '' : ' · ' + _short(title));
    }
    return _short(value.toString());
  }

  String _apiPreview(InfoCardLink link) {
    final hub = _hub;
    if (hub == null) return '尚未加载';
    final source = hub.sources
        .where((s) => s.id == link.sourceId).firstOrNull;
    if (source == null) return '数据源不存在，请重新加载';
    final snapshot = _apiSnapshots[source.id];
    if (snapshot == null || snapshot.sourceVersion != source.version ||
        snapshot.fetchedAt.millisecondsSinceEpoch == 0) {
      return source.name + ' · 尚无当前配置的成功数据';
    }
    final raw = link.metricIds.isEmpty
        ? null : snapshot.values[link.metricIds.first];
    var display = _displayValue(raw);
    if (link.kind == InfoCardView.progress &&
        link.metricIds.length == 2) {
      display += ' / ' + _displayValue(snapshot.values[link.metricIds[1]]);
    }
    if (link.unit.isNotEmpty) display += ' ' + link.unit;
    final expired = source.refreshMinutes != 0 &&
        DateTime.now().difference(snapshot.fetchedAt) >=
            Duration(minutes: source.refreshMinutes);
    final status = snapshot.status != 'ready' || expired
        ? '数据已过期 · ' : '';
    return status + source.name + ' · ' + display;
  }

  IconData _iconFor(InfoCardLink link) {
    if (link.kind != InfoCardView.legacy) return Icons.api_outlined;
    switch (_legacyCards[link.id]?.kind) {
      case InfoCardKind.feed:
        return Icons.rss_feed;
      case InfoCardKind.hotlist:
        return Icons.trending_up;
      case InfoCardKind.quota:
        return Icons.data_usage;
      case InfoCardKind.note:
        return Icons.notes;
      case null:
        return Icons.layers_outlined;
    }
  }

  Future<void> _manageApi() async {
    await Navigator.of(context).push<void>(
      MaterialPageRoute(builder: (_) => const InfoSourcesPage()),
    );
    if (mounted) await _load();
  }

  Future<void> _open(InfoCardLink link) async {
    if (link.kind == InfoCardView.legacy) {
      // Caller is the existing V1 card panel; no second editor or RSS reader.
      Navigator.of(context).pop();
    } else {
      await _manageApi();
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
        appBar: AppBar(
          title: const Text('统一卡片清单'),
          actions: [
            IconButton(
              tooltip: '重新读取卡片',
              onPressed: _saving ? null : _load,
              icon: const Icon(Icons.refresh),
            ),
          ],
        ),
        body: _error != null
            ? Center(child: Column(mainAxisSize: MainAxisSize.min, children: [
                Text(_error!, textAlign: TextAlign.center),
                TextButton(onPressed: _load, child: const Text('重试')),
              ]))
            : _hub == null
                ? const Center(child: CircularProgressIndicator())
                : Column(children: [
                    if (_saving) const LinearProgressIndicator(),
                    Padding(
                      padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
                      child: Column(children: [
                        const Text(
                          '使用上下箭头跨类型排序。排序只改变展示顺序，'
                          '不会修改订阅、已读状态或 API 凭据。'
                          '点击旧卡片返回信息面板；点击 API 卡片管理其来源。',
                        ),
                        Align(
                          alignment: Alignment.centerRight,
                          child: TextButton.icon(
                            onPressed: _saving ? null : _manageApi,
                            icon: const Icon(Icons.api_outlined),
                            label: const Text('管理 API 卡片与来源'),
                          ),
                        ),
                      ]),
                    ),
                    Expanded(
                      child: _hub!.cards.isEmpty
                          ? const Center(child: Text('暂无卡片，请先在信息面板添加'))
                          : ListView.builder(
                              padding: const EdgeInsets.fromLTRB(12, 4, 12, 24),
                              itemCount: _hub!.cards.length,
                              itemBuilder: (context, index) {
                                final link = _hub!.cards[index];
                                return Card(
                                  key: ValueKey(link.id),
                                  child: ListTile(
                                    leading: Icon(_iconFor(link)),
                                    title: Text(link.title),
                                    subtitle: Text(
                                      link.kind == InfoCardView.legacy
                                          ? _legacyPreview(link)
                                          : _apiPreview(link),
                                      maxLines: 3,
                                      overflow: TextOverflow.ellipsis,
                                    ),
                                    onTap: () => _open(link),
                                    trailing: Row(
                                      mainAxisSize: MainAxisSize.min,
                                      children: [
                                        IconButton(
                                          tooltip: link.title + ' 上移',
                                          onPressed: _saving || index == 0
                                              ? null : () => _move(index, -1),
                                          icon: const Icon(Icons.arrow_upward),
                                        ),
                                        IconButton(
                                          tooltip: link.title + ' 下移',
                                          onPressed: _saving ||
                                                  index == _hub!.cards.length - 1
                                              ? null : () => _move(index, 1),
                                          icon: const Icon(Icons.arrow_downward),
                                        ),
                                      ],
                                    ),
                                  ),
                                );
                              },
                            ),
                    ),
                  ]),
      );
}
