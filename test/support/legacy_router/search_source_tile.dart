import 'package:flutter/material.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/widgets/rule_icon.dart';

/// Compact source shortcut: tap searches the current query, long-press opens editing.
/// Deliberately does not assume that selecting a source should silently fall back.
class SearchSourceTile extends StatelessWidget {
  const SearchSourceTile({
    super.key,
    required this.rule,
    required this.onTap,
    this.disabled = false,
    this.compact = false,
  });

  final RouteRule rule;
  final bool disabled;
  final bool compact;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return SizedBox(
      width: compact ? 74 : 86,
      height: compact ? 66 : 88,
      child: OutlinedButton(
        onPressed: disabled ? null : onTap,
        style: OutlinedButton.styleFrom(
          padding: EdgeInsets.symmetric(horizontal: 5, vertical: compact ? 4 : 6),
          backgroundColor: colors.surface.withValues(alpha: 0.66),
          foregroundColor: colors.onSurface,
          side: BorderSide(color: colors.outlineVariant),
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
