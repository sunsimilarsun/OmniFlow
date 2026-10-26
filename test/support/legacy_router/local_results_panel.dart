import 'package:flutter/material.dart';
import 'package:omniflow/src/services/local_search.dart';
import 'glass_surface.dart';

/// Inline local results below the input, never another nested search page.
class LocalResultsPanel extends StatelessWidget {
  const LocalResultsPanel({
    super.key,
    required this.response,
    required this.loading,
    required this.onOpen,
    required this.onRequest,
    this.error,
  });

  final LocalSearchResponse? response;
  final bool loading;
  final String? error;
  final ValueChanged<LocalSearchItem> onOpen;
  final ValueChanged<LocalItemKind> onRequest;

  @override
  Widget build(BuildContext context) {
    final groups = <LocalItemKind, List<LocalSearchItem>>{
      for (final type in LocalItemKind.values) type: <LocalSearchItem>[],
    };
    for (final item in response?.items ?? <LocalSearchItem>[]) {
      groups[item.kind]!.add(item);
    }

    final children = <Widget>[];
    for (final type in LocalItemKind.values) {
      final items = groups[type]!;
      if (items.isEmpty) continue;
      children.add(Padding(
        padding: const EdgeInsets.fromLTRB(14, 10, 14, 3),
        child: Text(_label(type), style: Theme.of(context).textTheme.labelMedium),
      ));
      for (final item in items) {
        String subtitle = item.subtitle;
        if (item.kind == LocalItemKind.calendar && item.startMillis != null) {
          final dt = DateTime.fromMillisecondsSinceEpoch(item.startMillis!);
          final stamp = '${dt.year}-${dt.month.toString().padLeft(2, '0')}-'
              '${dt.day.toString().padLeft(2, '0')} '
              '${dt.hour.toString().padLeft(2, '0')}:'
              '${dt.minute.toString().padLeft(2, '0')}';
          subtitle = '$subtitle · $stamp';
        }
        children.add(ListTile(
          dense: true,
          visualDensity: VisualDensity.compact,
          leading: Icon(_icon(item.kind), size: 22),
          title: Text(item.title, maxLines: 1, overflow: TextOverflow.ellipsis),
          subtitle: Text(subtitle, maxLines: 1, overflow: TextOverflow.ellipsis),
          onTap: () => onOpen(item),
        ));
      }
    }

    final unauthorized = <LocalItemKind>[
      if (response != null && !response!.contactsGranted) LocalItemKind.contact,
      if (response != null && !response!.calendarGranted) LocalItemKind.calendar,
    ];
    if (unauthorized.isNotEmpty) {
      children.add(Padding(
        padding: const EdgeInsets.fromLTRB(12, 7, 12, 9),
        child: Wrap(spacing: 8, runSpacing: 4, children: [
          for (final kind in unauthorized)
            ActionChip(
              avatar: Icon(_icon(kind), size: 17),
              label: Text('授权搜索${_label(kind)}'),
              onPressed: () => onRequest(kind),
            ),
        ]),
      ));
    }
    if (loading && children.isEmpty) {
      children.add(const Padding(
        padding: EdgeInsets.all(18),
        child: Center(child: LinearProgressIndicator()),
      ));
    }
    if (error != null) {
      children.add(Padding(
        padding: const EdgeInsets.all(14),
        child: Text('本机搜索失败：$error',
          style: TextStyle(color: Theme.of(context).colorScheme.error)),
      ));
    }
    if (!loading && error == null && response != null &&
        response!.items.isEmpty) {
      children.insert(0, const Padding(
        padding: EdgeInsets.all(14),
        child: Text('未找到匹配的本机内容'),
      ));
    }
    if (children.isEmpty) return const SizedBox.shrink();

    return GlassSurface(
      radius: 18,
      blur: 12,
      child: ListView(
        shrinkWrap: true,
        padding: const EdgeInsets.symmetric(vertical: 4),
        children: children,
      ),
    );
  }

  static String _label(LocalItemKind kind) => switch(kind) {
    LocalItemKind.app => '应用',
    LocalItemKind.contact => '联系人',
    LocalItemKind.calendar => '日历',
  };

  static IconData _icon(LocalItemKind kind) => switch(kind) {
    LocalItemKind.app => Icons.apps,
    LocalItemKind.contact => Icons.person_outline,
    LocalItemKind.calendar => Icons.calendar_month_outlined,
  };
}
