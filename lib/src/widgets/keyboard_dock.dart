import 'dart:math' as math;
import 'package:flutter/material.dart';

/// Insets the shortcut strip *within the normal vertical layout*.
///
/// Unlike AnimatedPositioned in a Stack, this widget never overlaps the search
/// field. On devices that both shrink the Flutter viewport and report the full
/// keyboard inset, compensate for the shrink so the dock is lifted only once.
class KeyboardDock extends StatelessWidget {
  const KeyboardDock({
    super.key,
    required this.child,
    required this.availableHeight,
    this.unobscuredHeight,
    this.dockHeight = 84,
    this.reservedTopHeight = 100,
    this.keyboardGap = 0,
    this.duration = const Duration(milliseconds: 180),
  });

  final Widget child;
  final double availableHeight;
  final double? unobscuredHeight;
  final double dockHeight;
  final double reservedTopHeight;
  final double keyboardGap;
  final Duration duration;

  /// Remaining lift in a viewport that may have *already* been resized.
  /// The guard keeps enough room for the top search field and the shortcut bar.
  static double bottomOffset(
    MediaQueryData metrics, {
    required double availableHeight,
    double? unobscuredHeight,
    double dockHeight = 84,
    double reservedTopHeight = 100,
    double keyboardGap = 0,
  }) {
    final keyboard = metrics.viewInsets.bottom;
    if (keyboard <= 0) return 0;
    final alreadyResized = unobscuredHeight == null
        ? 0.0
        : math.max(0.0, unobscuredHeight - availableHeight);
    final remaining = math.max(0.0, keyboard - alreadyResized) + keyboardGap;
    return remaining.clamp(
      0.0,
      math.max(0.0, availableHeight - dockHeight - reservedTopHeight),
    ).toDouble();
  }

  @override
  Widget build(BuildContext context) {
    final metrics = MediaQuery.of(context);
    final inset = bottomOffset(
      metrics,
      availableHeight: availableHeight,
      unobscuredHeight: unobscuredHeight,
      dockHeight: dockHeight,
      reservedTopHeight: reservedTopHeight,
      keyboardGap: keyboardGap,
    );
    return AnimatedPadding(
      duration: duration,
      curve: Curves.easeOutCubic,
      padding: EdgeInsets.only(bottom: inset),
      child: child,
    );
  }
}
