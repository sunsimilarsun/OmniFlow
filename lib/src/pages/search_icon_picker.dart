import 'dart:async';
import 'dart:collection';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/route_rule.dart';
import '../widgets/rule_icon.dart';

const searchGlyphs = <String, (IconData, String)>{
  'app': (Icons.apps, '跟随应用'),
  'globe': (Icons.language, '地球'),
  'search': (Icons.search, '搜索'),
  'compass': (Icons.explore_outlined, '探索'),
  'bookmark': (Icons.bookmark_border, '收藏'),
  'chat': (Icons.chat_bubble_outline, '问答'),
  'grid': (Icons.grid_view, '应用'),
  'rss': (Icons.rss_feed, '订阅'),
  'zap': (Icons.bolt_outlined, '快捷'),
};

/// Configuration-only previews. Visible list cells request small native PNGs;
/// this cache never loads all application or pack bitmaps in advance.
class SearchIconPreview extends StatefulWidget {
  const SearchIconPreview({
    super.key,
    required this.value,
    this.rule,
    this.size = 28,
  });
  final String value;
  final RouteRule? rule;
  final double size;
  @override
  State<SearchIconPreview> createState() => _SearchIconPreviewState();
}

typedef _IconRequest = ({
  Map<String, Object?> arguments,
  Completer<Uint8List?> result,
});

void invalidateSearchIconPreviews() {
  _SearchIconPreviewState._epoch++;
  _SearchIconPreviewState._cache.clear();
  while (_SearchIconPreviewState._requests.isNotEmpty) {
    _SearchIconPreviewState._requests.removeFirst().result.complete(null);
  }
}

class _SearchIconPreviewState extends State<SearchIconPreview> {
  static const channel = MethodChannel('dev.omniflow/router');
  static final _cache = LinkedHashMap<String, Future<Uint8List?>>();
  static int _epoch = 0;
  static int _active = 0;
  static final _requests = Queue<_IconRequest>();
  static Future<Uint8List?> _request(Map<String, Object?> arguments) {
    final result = Completer<Uint8List?>();
    if (_requests.length >= 32) _requests.removeFirst().result.complete(null);
    _requests.add((arguments: arguments, result: result));
    _drain();
    return result.future;
  }

  static void _drain() {
    while (_active < 4 && _requests.isNotEmpty) {
      final request = _requests.removeFirst();
      _active++;
      unawaited(
        channel
            .invokeMethod<Uint8List>('getSourceIconPreview', request.arguments)
            .timeout(const Duration(seconds: 6))
            .then<void>(
              request.result.complete,
              onError: (Object _) => request.result.complete(null),
            )
            .whenComplete(() {
              _active--;
              _drain();
            }),
      );
    }
  }

  late String _key;
  Future<Uint8List?>? _image;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    _load();
  }

  @override
  void didUpdateWidget(SearchIconPreview oldWidget) {
    super.didUpdateWidget(oldWidget);
    _load();
  }

  void _load() {
    final tint = Theme.of(context).colorScheme.primary.toARGB32();
    final key =
        '$_epoch|${widget.value}|${widget.rule?.packageName}|${widget.rule?.targetClass}|$tint';
    if (!widget.value.startsWith('app:') &&
        !widget.value.startsWith('pack:') &&
        widget.value != 'app') {
      _image = null;
      return;
    }
    if (_image != null && _key == key && _cache.containsKey(key)) return;
    _key = key;
    final existing = _cache.remove(key);
    _image =
        existing ??
        _request({
          'value': widget.value == 'app' && widget.rule?.packageName != null
              ? 'app:${widget.rule!.packageName}'
              : widget.value,
          'targetPackage': widget.rule?.packageName,
          'targetActivity': widget.rule?.targetClass,
          'sizePx': 64,
          'tint': tint,
        });
    final requested = _image!;
    _cache[key] = requested;
    unawaited(
      requested.then((bytes) {
        if (bytes == null && identical(_cache[key], requested))
          _cache.remove(key);
      }),
    );
    while (_cache.length > 96) {
      _cache.remove(_cache.keys.first);
    }
  }

  @override
  Widget build(BuildContext context) {
    final fallback = Icon(
      searchGlyphs[widget.value]?.$1 ??
          (widget.value.contains(':')
              ? Icons.image_outlined
              : iconForKey(widget.value)),
      size: widget.size,
      color: Theme.of(context).colorScheme.primary,
    );
    return SizedBox.square(
      dimension: widget.size,
      child: _image == null
          ? fallback
          : FutureBuilder<Uint8List?>(
              future: _image,
              builder: (_, result) => result.data == null
                  ? fallback
                  : Image.memory(
                      result.data!,
                      fit: BoxFit.contain,
                      gaplessPlayback: true,
                      cacheWidth: 64,
                      cacheHeight: 64,
                    ),
            ),
    );
  }
}

Future<String?> showSearchIconPicker(
  BuildContext context, {
  required RouteRule rule,
  required String selected,
}) => showModalBottomSheet<String>(
  context: context,
  isScrollControlled: true,
  useSafeArea: true,
  showDragHandle: true,
  builder: (_) => _SearchIconPicker(rule: rule, selected: selected),
);

class _SearchIconPicker extends StatefulWidget {
  const _SearchIconPicker({required this.rule, required this.selected});
  final RouteRule rule;
  final String selected;
  @override
  State<_SearchIconPicker> createState() => _SearchIconPickerState();
}

class _SearchIconPickerState extends State<_SearchIconPicker>
    with WidgetsBindingObserver {
  static const channel = MethodChannel('dev.omniflow/router');
  final _query = TextEditingController();
  List<Map<String, dynamic>> _apps = [], _packs = [], _icons = [];
  String? _pack, _error;
  int _tab = 0, _generation = 0;
  int? _next;
  bool _loading = true, _loadingMore = false, _truncated = false;
  Timer? _debounce;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    unawaited(_loadSources());
  }

  List<Map<String, dynamic>> _rows(Object? value) => value is List
      ? value
            .whereType<Map>()
            .map((row) => Map<String, dynamic>.from(row))
            .where((row) => row['value'] is String && row['label'] is String)
            .toList()
      : [];

  Future<void> _loadSources() async {
    _generation++;
    _loadingMore = false;
    _next = null;
    invalidateSearchIconPreviews();
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final result = await channel
          .invokeMapMethod<String, dynamic>('getSourceIconSources')
          .timeout(const Duration(seconds: 10));
      if (!mounted) return;
      setState(() {
        _apps = _rows(result?['apps']);
        _packs = _rows(
          result?['packs'],
        ).where((row) => row['packageName'] is String).toList();
        if (!_packs.any((row) => row['packageName'] == _pack)) {
          _pack = null;
          _icons = [];
          _next = null;
        }
        _truncated =
            result?['appsTruncated'] == true ||
            result?['packsTruncated'] == true;
        _loading = false;
      });
    } catch (_) {
      if (mounted)
        setState(() {
          _loading = false;
          _error = '读取应用与图标包失败，请重试。';
        });
    }
  }

  void _changed(String value) {
    _debounce?.cancel();
    _generation++;
    setState(() {
      if (_tab == 2 && _pack != null) {
        _icons = [];
        _next = null;
        _loading = true;
        _loadingMore = false;
      }
    });
    if (_tab == 2 && _pack != null) {
      _debounce = Timer(const Duration(milliseconds: 220), () => _loadPack());
    }
  }

  Future<void> _loadPack({bool more = false}) async {
    final package = _pack;
    if (package == null || more && (_loadingMore || _next == null)) return;
    final generation = ++_generation;
    setState(() {
      _error = null;
      if (more) {
        _loadingMore = true;
      } else {
        _loading = true;
      }
    });
    try {
      final result = await channel
          .invokeMapMethod<String, dynamic>('listSourceIconPack', {
            'packageName': package,
            'query': _query.text.trim(),
            'offset': more ? _next : 0,
            'limit': 48,
          })
          .timeout(const Duration(seconds: 10));
      if (!mounted || generation != _generation) return;
      setState(() {
        final rows = _rows(result?['items']);
        _icons = more ? [..._icons, ...rows] : rows;
        _next = result?['nextOffset'] as int?;
        _loading = false;
        _loadingMore = false;
      });
    } catch (_) {
      if (mounted && generation == _generation)
        setState(() {
          _loading = false;
          _loadingMore = false;
          _error = '无法读取这个图标包，请重试或选择其他图标包。';
        });
    }
  }

  void _select(String value) => Navigator.of(context).pop(value);

  Widget _tile(Map<String, dynamic> item) {
    final value = item['value'] as String;
    return ListTile(
      leading: SearchIconPreview(value: value, rule: widget.rule),
      title: Text(
        item['label'] as String,
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      ),
      subtitle: item['packageName'] is String
          ? Text(
              item['packageName'] as String,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            )
          : null,
      trailing: widget.selected == value ? const Icon(Icons.check) : null,
      onTap: () => _select(value),
    );
  }

  @override
  Widget build(BuildContext context) {
    final query = _query.text.trim().toLowerCase();
    final apps = _apps
        .where(
          (item) => '${item['label']} ${item['packageName']}'
              .toLowerCase()
              .contains(query),
        )
        .toList();
    final media = MediaQuery.of(context);
    final height = (media.size.height - media.viewInsets.bottom - 56)
        .clamp(0.0, media.size.height * .8)
        .toDouble();
    final compact = height < 400;
    return Padding(
      padding: EdgeInsets.only(bottom: media.viewInsets.bottom),
      child: SizedBox(
        height: height,
        child: SingleChildScrollView(
          physics: height < 260 ? null : const NeverScrollableScrollPhysics(),
          child: SizedBox(
            height: height < 260 ? 260 : height,
            child: Column(
              children: [
                if (!compact)
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: Row(
                      children: [
                        SearchIconPreview(
                          value: widget.selected,
                          rule: widget.rule,
                          size: 36,
                        ),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Text(
                            '${widget.rule.name} · 搜索图标',
                            style: Theme.of(context).textTheme.titleLarge,
                          ),
                        ),
                      ],
                    ),
                  ),
                if (!compact) const SizedBox(height: 12),
                SegmentedButton<int>(
                  segments: const [
                    ButtonSegment(value: 0, label: Text('内置图标')),
                    ButtonSegment(value: 1, label: Text('应用图标')),
                    ButtonSegment(value: 2, label: Text('图标包')),
                  ],
                  selected: {_tab},
                  onSelectionChanged: (values) {
                    _debounce?.cancel();
                    _generation++;
                    setState(() {
                      _tab = values.single;
                      _query.clear();
                      _error = null;
                      _loadingMore = false;
                      _loading = false;
                    });
                    if (_tab == 2 && _pack != null) unawaited(_loadPack());
                  },
                ),
                if (_tab != 0)
                  Padding(
                    padding: EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: compact ? 4 : 16,
                    ),
                    child: TextField(
                      controller: _query,
                      onChanged: _changed,
                      decoration: InputDecoration(
                        prefixIcon: const Icon(Icons.search),
                        hintText: _tab == 1 ? '搜索已安装应用' : '搜索图标名称',
                        border: const OutlineInputBorder(),
                        isDense: true,
                      ),
                    ),
                  ),
                if (_tab == 2)
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    child: DropdownButtonFormField<String>(
                      initialValue: _pack,
                      decoration: const InputDecoration(labelText: '已安装的图标包'),
                      items: _packs
                          .map(
                            (item) => DropdownMenuItem(
                              value: item['packageName'] as String,
                              child: Text(
                                item['label'] as String,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          )
                          .toList(),
                      onChanged: (value) {
                        setState(() {
                          _pack = value;
                          _icons = [];
                          _next = null;
                        });
                        unawaited(_loadPack());
                      },
                    ),
                  ),
                if (!compact &&
                    _tab == 2 &&
                    _pack != null &&
                    widget.rule.packageName != null)
                  TextButton.icon(
                    onPressed: () => _select('pack:$_pack'),
                    icon: const Icon(Icons.auto_fix_high),
                    label: const Text('使用图标包自动匹配当前来源应用'),
                  ),
                if (_error != null && !compact)
                  ListTile(
                    title: Text(_error!),
                    trailing: TextButton(
                      onPressed: () => _pack != null && _tab == 2
                          ? _loadPack()
                          : _loadSources(),
                      child: const Text('重试'),
                    ),
                  ),
                Expanded(
                  child: _error != null && compact
                      ? Center(
                          child: TextButton(
                            onPressed: () => _pack != null && _tab == 2
                                ? _loadPack()
                                : _loadSources(),
                            child: Text('$_error 点击重试'),
                          ),
                        )
                      : _tab == 0
                      ? GridView.count(
                          crossAxisCount: 3,
                          childAspectRatio: 1.2,
                          padding: const EdgeInsets.all(16),
                          children: searchGlyphs.entries
                              .map(
                                (item) => Semantics(
                                  selected: widget.selected == item.key,
                                  child: InkWell(
                                    onTap: () => _select(item.key),
                                    borderRadius: BorderRadius.circular(16),
                                    child: Column(
                                      mainAxisAlignment:
                                          MainAxisAlignment.center,
                                      children: [
                                        Icon(item.value.$1, size: 30),
                                        const SizedBox(height: 8),
                                        Text(item.value.$2),
                                      ],
                                    ),
                                  ),
                                ),
                              )
                              .toList(),
                        )
                      : _loading
                      ? const Center(child: CircularProgressIndicator())
                      : _tab == 1
                      ? apps.isEmpty
                            ? const Center(child: Text('没有找到匹配的应用'))
                            : ListView.builder(
                                itemCount: apps.length,
                                itemBuilder: (_, index) => _tile(apps[index]),
                              )
                      : _pack == null
                      ? const Center(
                          child: Padding(
                            padding: EdgeInsets.all(24),
                            child: Text('选择已安装的图标包后浏览图标。支持常见 appfilter 图标包。'),
                          ),
                        )
                      : _icons.isEmpty
                      ? const Center(child: Text('没有找到匹配图标'))
                      : GridView.builder(
                          padding: const EdgeInsets.all(12),
                          gridDelegate:
                              const SliverGridDelegateWithMaxCrossAxisExtent(
                                maxCrossAxisExtent: 90,
                                mainAxisExtent: 90,
                              ),
                          itemCount: _icons.length + (_next == null ? 0 : 1),
                          itemBuilder: (_, index) {
                            if (index == _icons.length)
                              return TextButton(
                                onPressed: _loadingMore
                                    ? null
                                    : () => _loadPack(more: true),
                                child: Text(_loadingMore ? '加载中' : '更多'),
                              );
                            final item = _icons[index];
                            return InkWell(
                              onTap: () => _select(item['value'] as String),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  SearchIconPreview(
                                    value: item['value'] as String,
                                    size: 36,
                                  ),
                                  const SizedBox(height: 6),
                                  Text(
                                    item['label'] as String,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: Theme.of(
                                      context,
                                    ).textTheme.labelSmall,
                                  ),
                                ],
                              ),
                            );
                          },
                        ),
                ),
                if (_truncated && !compact)
                  const Padding(
                    padding: EdgeInsets.all(8),
                    child: Text('仅列出有限数量的可见应用与图标包。'),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      unawaited(
        _loadSources().then((_) {
          if (mounted && _tab == 2 && _pack != null) unawaited(_loadPack());
        }),
      );
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _generation++;
    _debounce?.cancel();
    _query.dispose();
    super.dispose();
  }
}
