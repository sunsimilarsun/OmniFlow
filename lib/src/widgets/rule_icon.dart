import 'package:flutter/material.dart';

IconData iconForKey(String key) {
  switch (key) {
    case 'play': return Icons.play_circle_outline;
    case 'article': return Icons.article_outlined;
    case 'shopping': return Icons.shopping_bag_outlined;
    case 'globe': return Icons.language;
    case 'robot': return Icons.smart_toy_outlined;
    default: return Icons.search;
  }
}
