import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/widgets/keyboard_dock.dart';

void main() {
  const hidden = MediaQueryData(viewPadding: EdgeInsets.only(bottom: 32));
  const keyboard = MediaQueryData(
    viewInsets: EdgeInsets.only(bottom: 300),
    viewPadding: EdgeInsets.only(bottom: 32),
  );

  test('Without keyboard, dock is flush with visible bottom', () {
    expect(KeyboardDock.bottomOffset(hidden, availableHeight: 700,
      unobscuredHeight: 700), 0);
  });

  test('Full viewport with keyboard: lift once above IME', () {
    expect(KeyboardDock.bottomOffset(keyboard, availableHeight: 700,
      unobscuredHeight: 700), 300);
  });

  test('Already resized viewport: never count inset a second time', () {
    expect(KeyboardDock.bottomOffset(keyboard, availableHeight: 400,
      unobscuredHeight: 700), 0);
  });

  test('Partially resized viewport: only lift remaining inset', () {
    expect(KeyboardDock.bottomOffset(keyboard, availableHeight: 500,
      unobscuredHeight: 700), 100);
  });

  test('Very large IME height reserves room for search and dock', () {
    final extreme = keyboard.copyWith(
      viewInsets: const EdgeInsets.only(bottom: 700));
    expect(KeyboardDock.bottomOffset(extreme, availableHeight: 700,
      unobscuredHeight: 700), 516);
    expect(KeyboardDock.bottomOffset(extreme, availableHeight: 120,
      unobscuredHeight: 700), 0);
  });

  testWidgets('Input and dock never overlap in keyboard open/closed cases',
      (tester) async {
    tester.view.devicePixelRatio = 1;
    tester.view.physicalSize = const Size(400, 900);
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    Future<(Rect, Rect)> measure(double bodyHeight, double inset) async {
      await tester.pumpWidget(MaterialApp(home: Scaffold(
        resizeToAvoidBottomInset: false,
        body: MediaQuery(
          data: MediaQueryData(
            size: Size(400, bodyHeight),
            viewInsets: EdgeInsets.only(bottom: inset),
            viewPadding: const EdgeInsets.only(bottom: 24),
          ),
          child: Align(
            alignment: Alignment.topLeft,
            child: SizedBox(
              width: 400,
              height: bodyHeight,
              child: Column(children: [
                const SizedBox(
                  key: Key('search-field'),
                  height: 64, width: 300,
                ),
                const Expanded(child: SizedBox.shrink()),
                KeyboardDock(
                  availableHeight: bodyHeight,
                  unobscuredHeight: 700,
                  reservedTopHeight: 88,
                  child: const SizedBox(
                    key: Key('source-strip'),
                    height: 84,
                    child: Text('搜索快捷键'),
                  ),
                ),
              ]),
            ),
          ),
        ),
      )));
      await tester.pumpAndSettle();
      return (
        tester.getRect(find.byKey(const Key('search-field'))),
        tester.getRect(find.byKey(const Key('source-strip'))),
      );
    }

    for (final (body, inset) in [
      (700.0, 0.0),
      (700.0, 300.0),
      (400.0, 300.0),
      (500.0, 300.0),
    ]) {
      final (search, dock) = await measure(body, inset);
      expect(dock.top, greaterThanOrEqualTo(search.bottom),
        reason: 'Dock must never cover the search input');
      expect(dock.bottom, lessThanOrEqualTo(body + 0.1),
        reason: 'Dock must never be pushed offscreen');
      expect(dock.left, greaterThanOrEqualTo(0));
    }
    final (_, closedDock) = await measure(700, 0);
    expect(closedDock.bottom, closeTo(700, 1));
    final (_, openDock) = await measure(700, 300);
    expect(openDock.bottom, closeTo(400, 1));
    final (_, resizedDock) = await measure(400, 300);
    expect(resizedDock.bottom, closeTo(400, 1));
  });
}
