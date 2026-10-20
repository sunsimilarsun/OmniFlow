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
    this.compact = false,
  });

  final RouteRule rule;
  final bool selected;
  final bool disabled;
  final bool compact;
  final VoidCallback onTap;
  final VoidCallback onLongPress;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return SizedBox(
      width: compact ? 74 : 86,
      height: compact ? 66 : 88,
      child: OutlinedButton(
        onPressed: disabled ? null : onTap,
        onLongPress: disabled ? null : onLongPress,
        style: OutlinedButton.styleFrom(
          padding: EdgeInsets.symmetric(horizontal: 5, vertical: compact ? 4 : 6),
          backgroundColor: selected ? colors.primaryContainer : colors.surface,
          foregroundColor: selected ? colors.onPrimaryContainer : colors.onSurface,
          side: BorderSide(color: selected ? colors.primary : colors.outlineVariant),
          shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(compact ? 14 : 16)),
        ),
        child: Column(mainAxisAlignment: MainAxisAlignment.center, children: [
          Icon(iconForKey(rule.iconKey), size: compact ? 22 : 26),
          SizedBox(height: compact ? 3 : 5),
          Text(rule.name, maxLines: 1, overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: compact ? 11 : 12), textAlign: TextAlign.center),
          if (!compact && rule.alias.isNotEmpty)
            Text(rule.alias, maxLines: 1, overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.labelSmall),
        ]),
      ),
    );
  }
}
