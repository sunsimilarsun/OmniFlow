import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/widgets/keyboard_dock.dart';

void main() {
  const hidden = MediaQueryData(viewPadding: EdgeInsets.only(bottom: 24));
  const withKeyboard = MediaQueryData(
    viewInsets: EdgeInsets.only(bottom: 300),
    viewPadding: EdgeInsets.only(bottom: 24),
  );

  test('Keyboard hidden: only one safe-area inset and a 4px gap', () {
    expect(
      KeyboardDock.bottomOffset(hidden,
        availableHeight: 700, unobscuredHeight: 700),
      28,
    );
  });

  test('Keyboard visible, unresized viewport: move above keyboard once', () {
    expect(
      KeyboardDock.bottomOffset(withKeyboard,
        availableHeight: 700, unobscuredHeight: 700),
      308,
    );
  });

  test('Android resized viewport: do not subtract keyboard height twice', () {
    expect(
      KeyboardDock.bottomOffset(withKeyboard,
        availableHeight: 400, unobscuredHeight: 700),
      8,
    );
  });

  test('Partially resized viewport: subtract only the already handled part', () {
    expect(
      KeyboardDock.bottomOffset(withKeyboard,
        availableHeight: 500, unobscuredHeight: 700),
      108,
    );
  });

  test('Extreme IME heights cannot position entire dock above viewport', () {
    expect(
      KeyboardDock.bottomOffset(withKeyboard.copyWith(
        viewInsets: const EdgeInsets.only(bottom: 700)),
        availableHeight: 120, unobscuredHeight: 700,
        dockHeight: 84),
      32,
    );
    expect(
      KeyboardDock.bottomOffset(withKeyboard,
        availableHeight: 120, dockHeight: 84),
      32,
    );
  });

  testWidgets('Source strip remains just above keyboard with or without resizing',
      (tester) async {
    // Flutter's test default viewport is 800x600; this geometry test uses a
    // deliberate 400x900 logical window so a 700px simulated body actually fits.
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(400, 900);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    Future<Rect> dockRect({required double viewport,
        required double inset}) async {
      await tester.pumpWidget(MaterialApp(home: Scaffold(
        resizeToAvoidBottomInset: false,
        body: MediaQuery(
          data: MediaQueryData(
            size: Size(400, viewport),
            viewInsets: EdgeInsets.only(bottom: inset),
            viewPadding: const EdgeInsets.only(bottom: 24),
          ),
          child: Align(alignment: Alignment.topLeft, child: SizedBox(
            width: 400,
            height: viewport,
            child: Stack(children: [
              Positioned.fill(child: ColoredBox(color: Colors.black12)),
              KeyboardDock(
                availableHeight: viewport,
                unobscuredHeight: 700,
                child: const SizedBox(
                  key: Key('source-dock'),
                  height: 76,
                  child: Center(child: Text('快捷搜索')),
                ),
              ),
            ]),
          )),
        ),
      )));
      await tester.pumpAndSettle();
      return tester.getRect(find.byKey(const Key('source-dock')));
    }

    final hiddenRect = await dockRect(viewport: 700, inset: 0);
    expect(hiddenRect.bottom, closeTo(672, 1)); // nav safe area + 4

    final noResize = await dockRect(viewport: 700, inset: 300);
    expect(noResize.bottom, closeTo(392, 1)); // keyboard top 400 - 8
    expect(noResize.top, greaterThan(0));

    final resized = await dockRect(viewport: 400, inset: 300);
    expect(resized.bottom, closeTo(392, 1)); // no double subtraction
    expect(resized.top, greaterThanOrEqualTo(0));
    expect(resized.bottom, lessThanOrEqualTo(400));

    final restored = await dockRect(viewport: 700, inset: 0);
    expect(restored.bottom, closeTo(hiddenRect.bottom, 1));
  });
}
