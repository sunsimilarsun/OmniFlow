import 'package:flutter/material.dart';

import 'info_models.dart';

/// Edits a presentation card, not the underlying request or its secret.
class InfoApiCardEditorPage extends StatefulWidget {
  const InfoApiCardEditorPage({
    super.key, required this.sources, this.existing,
  });
  final List<InfoSource> sources;
  final InfoCardLink? existing;

  @override
  State<InfoApiCardEditorPage> createState() => _InfoApiCardEditorPageState();
}

class _InfoApiCardEditorPageState extends State<InfoApiCardEditorPage> {
  late final TextEditingController _title;
  late final TextEditingController _unit;
  late String _sourceId;
  late InfoCardView _kind;
  String? _first;
  String? _second;
  String? _error;

  @override
  void initState() {
    super.initState();
    _title = TextEditingController(text: widget.existing?.title ?? '');
    _unit = TextEditingController(text: widget.existing?.unit ?? '');
    _sourceId = widget.existing?.sourceId ?? widget.sources.first.id;
    _kind = widget.existing?.kind ?? InfoCardView.number;
    _first = widget.existing?.metricIds.firstOrNull;
    _second = widget.existing?.metricIds.length == 2
        ? widget.existing!.metricIds[1] : null;
  }

  @override
  void dispose() {
    _title.dispose();
    _unit.dispose();
    super.dispose();
  }

  InfoSource get _source => widget.sources.firstWhere(
    (s) => s.id == _sourceId,
    orElse: () => widget.sources.first,
  );

  List<InfoMetric> get _choices {
    switch (_kind) {
      case InfoCardView.number:
        return _source.metrics.where((m) =>
            m.type == InfoMetricType.number ||
            m.type == InfoMetricType.percentage).toList();
      case InfoCardView.progress:
        return _source.metrics.where((m) =>
            m.type == InfoMetricType.number ||
            m.type == InfoMetricType.percentage).toList();
      case InfoCardView.text:
        return _source.metrics.where((m) =>
            m.type == InfoMetricType.text ||
            m.type == InfoMetricType.datetime).toList();
      case InfoCardView.list:
        return _source.metrics.where((m) =>
            m.type == InfoMetricType.list).toList();
      case InfoCardView.legacy:
        return const [];
    }
  }

  void _change({String? sourceId, InfoCardView? kind}) {
    setState(() {
      _sourceId = sourceId ?? _sourceId;
      _kind = kind ?? _kind;
      _first = null;
      _second = null;
      _error = null;
    });
  }

  void _save() {
    try {
      final choices = _choices;
      final first = _first != null &&
          choices.any((m) => m.id == _first)
          ? _first : choices.firstOrNull?.id;
      if (first == null) {
        throw const FormatException('当前来源没有适用指标');
      }
      final firstMetric = _source.metrics.firstWhere((m) => m.id == first);
      final second = _kind == InfoCardView.progress &&
          firstMetric.type == InfoMetricType.number ? _second : null;
      if (_kind == InfoCardView.progress &&
          firstMetric.type == InfoMetricType.number &&
          (second == null || second == first ||
           !_source.metrics.any((m) =>
               m.id == second && m.type == InfoMetricType.number))) {
        throw const FormatException('数值进度卡需选择剩余和总量两个不同指标');
      }
      final card = InfoCardLink(
        id: widget.existing?.id ??
            'card-${DateTime.now().microsecondsSinceEpoch}',
        title: _title.text.trim(), kind: _kind,
        sourceId: _sourceId,
        metricIds: [first, if (second != null) second],
        unit: _unit.text.trim(),
      );
      card.validate(_source);
      Navigator.pop(context, card);
    } on FormatException {
      setState(() => _error = '请填写标题并选择与卡片类型匹配的指标');
    }
  }

  @override
  Widget build(BuildContext context) {
    final choices = _choices;
    final first = choices.any((m) => m.id == _first)
        ? _first : choices.firstOrNull?.id;
    final firstMetric = choices.where((m) => m.id == first).firstOrNull;
    final secondChoices = _source.metrics.where((m) =>
      m.type == InfoMetricType.number && m.id != first).toList();
    final showSecond = _kind == InfoCardView.progress &&
        firstMetric?.type == InfoMetricType.number;
    return Scaffold(
      appBar: AppBar(title: Text(widget.existing == null ? '新建 API 卡片' : '编辑 API 卡片')),
      body: ListView(padding: const EdgeInsets.all(16), children: [
        TextField(controller: _title,
          decoration: const InputDecoration(labelText: '卡片标题',
              border: OutlineInputBorder())),
        const SizedBox(height: 12),
        DropdownButtonFormField<String>(
          key: ValueKey('src-$_sourceId'),
          initialValue: _sourceId,
          decoration: const InputDecoration(labelText: '共享数据源'),
          items: [
            for (final s in widget.sources)
              DropdownMenuItem(value: s.id, child: Text(s.name)),
          ],
          onChanged: (v) { if (v != null) _change(sourceId: v); },
        ),
        DropdownButtonFormField<InfoCardView>(
          key: ValueKey('kind-${_kind.name}'),
          initialValue: _kind,
          decoration: const InputDecoration(labelText: '卡片类型'),
          items: const [
            DropdownMenuItem(value: InfoCardView.number, child: Text('数值')),
            DropdownMenuItem(value: InfoCardView.progress, child: Text('进度')),
            DropdownMenuItem(value: InfoCardView.text, child: Text('文本 / 时间')),
            DropdownMenuItem(value: InfoCardView.list, child: Text('列表')),
          ],
          onChanged: (v) { if (v != null) _change(kind: v); },
        ),
        const SizedBox(height: 12),
        if (choices.isEmpty) const Text('该来源没有匹配此卡片类型的指标'),
        if (choices.isNotEmpty)
          DropdownButtonFormField<String>(
            key: ValueKey('metric-$_sourceId-${_kind.name}'),
            initialValue: first,
            decoration: InputDecoration(
                labelText: _kind == InfoCardView.progress
                    ? '剩余值 / 百分比指标' : '显示指标'),
            items: [
              for (final m in choices)
                DropdownMenuItem(value: m.id, child: Text('${m.name} · ${m.id}')),
            ],
            onChanged: (v) => setState(() {
              _first = v; _second = null;
            }),
          ),
        if (showSecond && secondChoices.isNotEmpty)
          DropdownButtonFormField<String>(
            key: ValueKey('total-$_sourceId-$first'),
            initialValue: secondChoices.any((m) => m.id == _second)
                ? _second : null,
            decoration: const InputDecoration(labelText: '总量指标'),
            items: [
              for (final m in secondChoices)
                DropdownMenuItem(value: m.id, child: Text(m.name)),
            ],
            onChanged: (v) => setState(() => _second = v),
          ),
        if (_kind == InfoCardView.number || _kind == InfoCardView.progress) ...[
          const SizedBox(height: 12),
          TextField(controller: _unit,
            decoration: const InputDecoration(labelText: '展示单位（可选）',
                border: OutlineInputBorder())),
        ],
        if (_error != null) Padding(
          padding: const EdgeInsets.only(top: 16),
          child: Text(_error!, style: TextStyle(
              color: Theme.of(context).colorScheme.error)),
        ),
        const SizedBox(height: 24),
        FilledButton(onPressed: choices.isEmpty ? null : _save,
            child: const Text('保存卡片')),
      ]),
    );
  }
}
