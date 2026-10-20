import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/widgets/keyboard_dock.dart';

void main() {
  test('IME position uses viewInsets plus small gap', () {
    const metrics = MediaQueryData(
      viewInsets: EdgeInsets.only(bottom: 310),
      viewPadding: EdgeInsets.only(bottom: 24),
    );
    expect(KeyboardDock.bottomOffset(metrics), 318);
  });

  test('Hidden keyboard keeps dock above navigation bar', () {
    const metrics = MediaQueryData(viewPadding: EdgeInsets.only(bottom: 28));
    expect(KeyboardDock.bottomOffset(metrics), 40);
  });

  testWidgets('Dock rises above IME and returns to bottom', (tester) async {
    const dock = SizedBox(height: 76, child: Text('快捷搜索'));
    Future<void> pump(double inset) async {
      await tester.pumpWidget(MaterialApp(
        home: MediaQuery(
          data: MediaQueryData(
            size: const Size(400, 800),
            viewInsets: EdgeInsets.only(bottom: inset),
            viewPadding: const EdgeInsets.only(bottom: 24),
          ),
          child: Scaffold(
            resizeToAvoidBottomInset: false,
            body: Stack(children: const [
              Positioned.fill(child: ColoredBox(color: Colors.black12)),
              KeyboardDock(child: dock),
            ]),
          ),
        ),
      ));
      await tester.pumpAndSettle();
    }
    await pump(0);
    final off = tester.getBottomRight(find.text('快捷搜索')).dy;
    await pump(300);
    final on = tester.getBottomRight(find.text('快捷搜索')).dy;
    expect(on, lessThan(off - 230));
    await pump(0);
    expect(tester.getBottomRight(find.text('快捷搜索')).dy, closeTo(off, 1));
  });
}
