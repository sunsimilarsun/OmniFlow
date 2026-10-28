import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _FakeRouteRepository implements RuleStore {
  _FakeRouteRepository(this.current);
  List<RouteRule> current;
  int writes = 0;

  @override
  Future<List<RouteRule>> load() async => List<RouteRule>.of(current);

  @override
  Future<void> save(List<RouteRule> rules) async {
    RouteRepository.validateAll(rules);
    current = List<RouteRule>.of(rules);
    writes++;
  }
}

void main() {
  testWidgets('Flutter host starts in settings, not in a second Router',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();
    expect(find.text('OmniFlow 设置'), findsOneWidget);
    await tester.scrollUntilVisible(find.text('搜索来源 · 编辑与排序'), 100);
    await tester.ensureVisible(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    expect(find.text('搜索来源 · 编辑与排序'), findsOneWidget);
    expect(find.textContaining('共 4 条'), findsOneWidget);
    expect(find.byType(TextField), findsNothing);
    expect(find.text('搜索或输入网址'), findsNothing);

    await tester.tap(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    expect(find.text('搜索来源'), findsOneWidget);
    expect(find.text('添加来源'), findsOneWidget);
    expect(find.byTooltip('导入 SearchEvo ZIP'), findsNothing);
    expect(find.text('导入 SearchEvo ZIP'), findsNothing);
    await tester.pageBack();
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('打开内置浏览器'), 100);
    expect(find.text('打开内置浏览器'), findsOneWidget);
  });

  testWidgets('JSON actions and reset are nested in rule manager',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();

    expect(find.text('复制规则 JSON'), findsNothing);
    expect(find.text('导入规则 JSON'), findsNothing);
    await tester.scrollUntilVisible(find.text('搜索来源 · 编辑与排序'), 100);
    await tester.ensureVisible(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('规则导入导出'));
    await tester.pumpAndSettle();
    expect(find.text('复制规则 JSON'), findsOneWidget);
    expect(find.text('导入规则 JSON'), findsOneWidget);

    await tester.tap(find.text('恢复样例规则'));
    await tester.pumpAndSettle();
    expect(find.text('恢复样例规则？'), findsOneWidget);
    expect(repository.writes, 0);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(repository.writes, 0);
  });

  testWidgets('permissions are nested and no external mail shortcuts remain',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();

    expect(find.text('打开邮件客户端'), findsNothing);
    expect(find.text('撰写邮件'), findsNothing);
    expect(find.text('OmniFlow 邮箱'), findsNothing);
    expect(find.text('授权搜索联系人'), findsNothing);
    await tester.scrollUntilVisible(find.text('权限与系统交互'), 100);
    await tester.ensureVisible(find.text('权限与系统交互'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('权限与系统交互'));
    await tester.pumpAndSettle();
    expect(find.text('授权搜索联系人'), findsOneWidget);
    expect(find.text('授权搜索日历'), findsOneWidget);
    expect(find.text('无障碍服务'), findsOneWidget);
  });

  testWidgets('keyboard preference is saved using the native settings channel',
      (tester) async {
    const channel = MethodChannel('dev.omniflow/router');
    bool enabled = true;
    final calls = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'getRouterAutoKeyboard') return enabled;
      if (call.method == 'setRouterAutoKeyboard') {
        enabled = (call.arguments as Map)['enabled'] as bool;
        return null;
      }
      return null;
    });
    addTearDown(() {
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null);
    });
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();
    expect(calls, contains('getRouterAutoKeyboard'));

    final option = find.text('打开搜索时自动唤起输入法');
    await tester.scrollUntilVisible(option, 100,
        scrollable: find.byType(Scrollable).first);
    await tester.ensureVisible(option);
    await tester.pumpAndSettle();
    await tester.tap(option);
    await tester.pumpAndSettle();
    expect(enabled, isFalse);
    expect(calls, contains('setRouterAutoKeyboard'));
  });
  testWidgets('legacy content library is removed; Fresh Notes remains available',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();
    expect(find.text('我的内容库'), findsNothing);
    await tester.scrollUntilVisible(find.text('备忘录'), 110);
    expect(find.text('备忘录'), findsOneWidget);
    expect(find.textContaining('只显示全新 Markdown 文件笔记'), findsOneWidget);
    expect(find.text('我的内容库'), findsNothing);
    expect(repository.writes, 0);
  });

}
