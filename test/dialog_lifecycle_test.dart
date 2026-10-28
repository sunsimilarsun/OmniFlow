import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/info_cards_page.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _MemoryRules implements RuleStore {
  @override
  Future<List<RouteRule>> load() async => List<RouteRule>.of(defaultRules);

  @override
  Future<void> save(List<RouteRule> rules) async {}
}

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, (call) async {
      if (call.method == 'Clipboard.getData') return <String, dynamic>{'text': ''};
      return null;
    });
  });
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, null);
  });

  testWidgets('Info Card editor survives cancel and reverse transition',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: InfoCardsPage()));
    await tester.pumpAndSettle();

    for (var i = 0; i < 2; i++) {
      await tester.tap(find.byTooltip('添加卡片'));
      await tester.pumpAndSettle();
      expect(find.text('添加信息卡片'), findsOneWidget);

      await tester.tap(find.text('取消').last);
      await tester.pump(const Duration(milliseconds: 40));
      expect(tester.takeException(), isNull);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    }
  });

  testWidgets('OPML import dialog survives cancel and reverse transition',
      (tester) async {
    await tester.pumpWidget(const MaterialApp(home: InfoCardsPage()));
    await tester.pumpAndSettle();

    for (var i = 0; i < 2; i++) {
      await tester.tap(find.byTooltip('订阅导入导出'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('导入 OPML'));
      await tester.pumpAndSettle();
      expect(find.text('导入 OPML 订阅'), findsOneWidget);

      await tester.tap(find.text('取消').last);
      await tester.pump(const Duration(milliseconds: 40));
      expect(tester.takeException(), isNull);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    }
  });

  testWidgets('route rules JSON import survives canceled dialog animation',
      (tester) async {
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: _MemoryRules()),
    ));
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(find.text('搜索来源 · 编辑与排序'), 100);
    await tester.ensureVisible(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    for (var i = 0; i < 2; i++) {
      await tester.tap(find.byTooltip('规则导入导出'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('导入规则 JSON'));
      await tester.pumpAndSettle();
      expect(find.text('导入规则 JSON'), findsOneWidget);

      await tester.tap(find.text('取消').last);
      await tester.pump(const Duration(milliseconds: 40));
      expect(tester.takeException(), isNull);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    }
  });
}
