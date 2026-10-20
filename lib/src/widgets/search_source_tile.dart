import 'package:flutter/material.dart';
import '../models/route_rule.dart';
import 'rule_icon.dart';

/// Compact source shortcut: tap searches the current query, long-press opens editing.
/// Deliberately does not assume that selecting a source should silently fall back.
class SearchSourceTile extends StatelessWidget {
  const SearchSourceTile({
    super.key,
    required this.rule,
    required this.selected,
    required this.onTap,
    required this.onLongPress,
    this.disabled = false,
  });

  final RouteRule rule;
  final bool selected;
  final bool disabled;
  final VoidCallback onTap;
  final VoidCallback onLongPress;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return SizedBox(
      width: 86,
      height: 88,
      child: OutlinedButton(
        onPressed: disabled ? null : onTap,
        onLongPress: disabled ? null : onLongPress,
        style: OutlinedButton.styleFrom(
          padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 6),
          backgroundColor: selected ? colors.primaryContainer : colors.surface,
          foregroundColor: selected ? colors.onPrimaryContainer : colors.onSurface,
          side: BorderSide(color: selected ? colors.primary : colors.outlineVariant),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
        ),
        child: Column(mainAxisAlignment: MainAxisAlignment.center, children: [
          Icon(iconForKey(rule.iconKey), size: 26),
          const SizedBox(height: 5),
          Text(rule.name, maxLines: 1, overflow: TextOverflow.ellipsis,
            style: const TextStyle(fontSize: 12), textAlign: TextAlign.center),
          if (rule.alias.isNotEmpty)
            Text(rule.alias, maxLines: 1, overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.labelSmall),
        ]),
      ),
    );
  }
}
