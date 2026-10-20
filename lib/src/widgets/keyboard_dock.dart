import 'dart:math' as math;
import 'package:flutter/material.dart';

/// Keep a fixed-size dock above the IME without resizing the home screen.
/// Place inside a full-height Stack, and set Scaffold.resizeToAvoidBottomInset=false.
class KeyboardDock extends StatelessWidget {
  const KeyboardDock({
    super.key,
    required this.child,
    this.margin = 12,
    this.keyboardGap = 8,
    this.duration = const Duration(milliseconds: 220),
  });

  final Widget child;
  final double margin;
  final double keyboardGap;
  final Duration duration;

  static double bottomOffset(MediaQueryData metrics, {
    double margin = 12,
    double keyboardGap = 8,
  }) {
    final keyboard = metrics.viewInsets.bottom;
    if (keyboard > 0) return keyboard + keyboardGap;
    return math.max(metrics.viewPadding.bottom, metrics.padding.bottom) + margin;
  }

  @override
  Widget build(BuildContext context) {
    final data = MediaQuery.of(context);
    return AnimatedPositioned(
      left: margin,
      right: margin,
      bottom: bottomOffset(data, margin: margin, keyboardGap: keyboardGap),
      duration: duration,
      curve: Curves.easeOutCubic,
      child: child,
    );
  }
}
