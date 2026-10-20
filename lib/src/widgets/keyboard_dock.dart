import 'dart:math' as math;
import 'package:flutter/material.dart';

/// Anchors the source strip to the *visible* bottom of the Android window.
///
/// Android/IME combinations may report a keyboard inset AND reduce Flutter's
/// viewport. Applying both in full pushes the dock offscreen. Compare the
/// current Stack height with the last unoccluded height, subtract the resize
/// that has already happened, then clamp the remaining offset into the Stack.
///
/// The parent Stack must have bounded height. Scaffold.resizeToAvoidBottomInset
/// should be false; Android can still resize translucent windows independently.
class KeyboardDock extends StatelessWidget {
  const KeyboardDock({
    super.key,
    required this.child,
    required this.availableHeight,
    this.unobscuredHeight,
    this.dockHeight = 84,
    this.margin = 4,
    this.keyboardGap = 8,
    this.duration = const Duration(milliseconds: 220),
  });

  final Widget child;
  final double availableHeight;
  final double? unobscuredHeight;
  final double dockHeight;
  final double margin;
  final double keyboardGap;
  final Duration duration;

  static double bottomOffset(
    MediaQueryData metrics, {
    required double availableHeight,
    double? unobscuredHeight,
    double dockHeight = 84,
    double margin = 4,
    double keyboardGap = 8,
  }) {
    final keyboard = metrics.viewInsets.bottom;
    final double requested;
    if (keyboard > 0) {
      final alreadyResized = unobscuredHeight == null
          ? 0.0
          : math.max(0.0, unobscuredHeight - availableHeight);
      requested = math.max(0.0, keyboard - alreadyResized) + keyboardGap;
    } else {
      // Do not add both system and Flutter bottom-safe-area padding.
      requested =
          math.max(metrics.viewPadding.bottom, metrics.padding.bottom) + margin;
    }
    // Even unusual split/floating IMEs or small landscape windows cannot push
    // the entire dock beyond the top edge of the visible Stack.
    final maxBottom = math.max(0.0, availableHeight - dockHeight - 4);
    return requested.clamp(0.0, maxBottom).toDouble();
  }

  @override
  Widget build(BuildContext context) {
    final metrics = MediaQuery.of(context);
    return AnimatedPositioned(
      left: 12,
      right: 12,
      bottom: bottomOffset(
        metrics,
        availableHeight: availableHeight,
        unobscuredHeight: unobscuredHeight,
        dockHeight: dockHeight,
        margin: margin,
        keyboardGap: keyboardGap,
      ),
      duration: duration,
      curve: Curves.easeOutCubic,
      child: child,
    );
  }
}
