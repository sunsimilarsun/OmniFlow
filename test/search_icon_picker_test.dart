import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/search_icon_picker.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dev.omniflow/router');
  const rule = RouteRule(
    id: 'web',
    name: '网页',
    alias: '',
    urlTemplate: 'https://example.com?q={query}',
    mode: OpenMode.system,
  );
  late List<MethodCall> requests;
  String? selected;
  var paged = false;

  setUp(() {
    requests = [];
    selected = null;
    paged = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          requests.add(call);
          switch (call.method) {
            case 'getSourceIconSources':
              return {
                'apps': [
                  {
                    'value': 'app:example.reader',
                    'label': '本机阅读器',
                    'packageName': 'example.reader',
                  },
                ],
                'packs': [
                  {
                    'value': 'pack:example.icons',
                    'label': '本机图标包',
                    'packageName': 'example.icons',
                  },
                ],
              };
            case 'getSourceIconPreview':
              return null;
            case 'listSourceIconPack':
              return {
                'items': [
                  {
                    'value': 'pack:example.icons:round_book',
                    'label': 'round_book',
                    'resource': 'round_book',
                  },
                ],
                'total': paged ? 96 : 1,
                'nextOffset': paged ? 48 : null,
              };
            default:
              throw PlatformException(code: 'UNEXPECTED_METHOD');
          }
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null),
  );

  Future<void> mount(WidgetTester tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Builder(
            builder: (context) => TextButton(
              onPressed: () async {
                selected = await showSearchIconPicker(
                  context,
                  rule: rule,
                  selected: 'globe',
                );
              },
              child: const Text('选择图标'),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  testWidgets('package discovery starts only when the picker opens', (
    tester,
  ) async {
    await mount(tester);
    expect(requests, isEmpty);
    await tester.tap(find.text('选择图标'));
    await tester.pumpAndSettle();
    expect(
      requests.where((call) => call.method == 'getSourceIconSources'),
      hasLength(1),
    );
    expect(
      requests.where((call) => call.method == 'getSourceIconPreview'),
      isEmpty,
    );
    await tester.tap(find.text('地球'));
    await tester.pumpAndSettle();
    expect(selected, 'globe');
  });

  testWidgets('an installed application can supply the source icon', (
    tester,
  ) async {
    await mount(tester);
    await tester.tap(find.text('选择图标'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('应用图标'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('本机阅读器'));
    await tester.pumpAndSettle();
    expect(selected, 'app:example.reader');
  });

  testWidgets(
    'pack browsing requests one bounded page and selects its resource',
    (tester) async {
      await mount(tester);
      await tester.tap(find.text('选择图标'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('图标包'));
      await tester.pumpAndSettle();
      await tester.tap(find.byType(DropdownButtonFormField<String>));
      await tester.pumpAndSettle();
      await tester.tap(find.text('本机图标包').last);
      await tester.pumpAndSettle();
      final page = requests.singleWhere(
        (call) => call.method == 'listSourceIconPack',
      );
      expect(page.arguments, containsPair('limit', 48));
      expect(page.arguments, containsPair('offset', 0));
      await tester.tap(find.text('round_book'));
      await tester.pumpAndSettle();
      expect(selected, 'pack:example.icons:round_book');
    },
  );
  testWidgets('keyboard leaves visible icon rows above the IME', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 640);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    addTearDown(tester.view.resetViewInsets);
    await mount(tester);
    await tester.tap(find.text('选择图标'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('应用图标'));
    await tester.pumpAndSettle();
    tester.view.viewInsets = const FakeViewPadding(bottom: 320);
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(
      tester.getBottomRight(find.text('本机阅读器')).dy,
      lessThanOrEqualTo(320),
    );
    tester.view.resetViewInsets();
    await tester.pumpAndSettle();
  });

  testWidgets(
    'a changed pack query discards the old pagination cursor immediately',
    (tester) async {
      paged = true;
      await mount(tester);
      await tester.tap(find.text('选择图标'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('图标包'));
      await tester.pumpAndSettle();
      await tester.tap(find.byType(DropdownButtonFormField<String>));
      await tester.pumpAndSettle();
      await tester.tap(find.text('本机图标包').last);
      await tester.pumpAndSettle();
      expect(find.text('更多'), findsOneWidget);
      await tester.enterText(find.byType(TextField), 'new');
      await tester.pump();
      expect(find.text('更多'), findsNothing);
      await tester.pump(const Duration(milliseconds: 250));
      await tester.pumpAndSettle();
      final pages = requests.where(
        (call) => call.method == 'listSourceIconPack',
      );
      expect(pages, hasLength(2));
      expect(pages.last.arguments, containsPair('query', 'new'));
      expect(pages.last.arguments, containsPair('offset', 0));
    },
  );

  testWidgets(
    'visible previews use at most four native requests concurrently',
    (tester) async {
      invalidateSearchIconPreviews();
      final waiting = <Completer<Uint8List?>>[];
      var active = 0, maximum = 0, started = 0;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, (call) async {
            expect(call.method, 'getSourceIconPreview');
            final result = Completer<Uint8List?>();
            waiting.add(result);
            started++;
            active++;
            if (active > maximum) maximum = active;
            try {
              return await result.future;
            } finally {
              active--;
            }
          });
      await tester.pumpWidget(
        MaterialApp(
          home: Wrap(
            children: List.generate(
              30,
              (index) => SearchIconPreview(value: 'app:example.app$index'),
            ),
          ),
        ),
      );
      await tester.pump();
      expect(started, 4);
      while (started < 30 || active > 0) {
        final batch = List.of(waiting);
        waiting.clear();
        for (final item in batch) {
          item.complete(null);
        }
        await tester.pump();
      }
      await tester.pumpAndSettle();
      expect(maximum, 4);
      expect(started, 30);
      expect(tester.takeException(), isNull);
    },
  );
}
