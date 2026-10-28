import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/pages/rule_manager_page.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _Store implements RuleStore {
  List<RouteRule> rules = List.of(defaultRules);
  int writes = 0;
  bool loadFails = false;
  Completer<List<RouteRule>>? delayed;
  @override
  Future<List<RouteRule>> load() async {
    if (loadFails) throw StateError('fixture load failed');
    if (delayed != null) return delayed!.future;
    return List.of(rules);
  }
  @override
  Future<void> save(List<RouteRule> value) async { writes++; rules = List.of(value); }
}

void main() {
  const channel = MethodChannel('dev.omniflow/router');
  var keyboard = false;
  var ui = <String,Object?>{'schemaVersion':1,'theme':'auto','defaultRuleId':null,
    'scopes':{'apps':true,'contacts':true,'calendar':true},'sourceIcons':<String,String>{}};
  setUp(() {
    keyboard = false;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'getSearchUiPreferences') return ui;
      if (call.method == 'setSearchUiPreferences') {ui=Map<String,Object?>.from(call.arguments as Map);return ui;}
      if (call.method == 'getRouterAutoKeyboard') return keyboard;
      if (call.method == 'setRouterAutoKeyboard') {
        keyboard = (call.arguments as Map)['enabled'] as bool;
      }
      return null;
    });
  });
  tearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(channel, null));

  testWidgets('source configuration is focused and read-only on entry', (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    expect(find.text('快捷搜索设置'), findsOneWidget);
    expect(find.text('编辑来源、URL 与规则备份'), findsOneWidget);
    expect(find.text('预览 OmniFlow Home'), findsNothing);
    expect(find.text('RSS 订阅与信息卡片'), findsNothing);
    expect(find.text('OmniFlow 邮箱'), findsNothing);
    expect(find.text('打开内置浏览器'), findsNothing);
    expect(find.byType(TextField), findsNothing);
    expect(store.writes, 0);
  });

  testWidgets('sources use the existing manager and keep JSON actions nested', (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    expect(find.text('导入规则 JSON'), findsNothing);
    await tester.ensureVisible(find.text('编辑来源、URL 与规则备份'));
    await tester.tap(find.text('编辑来源、URL 与规则备份'));
    await tester.pumpAndSettle();
    expect(find.byType(RuleManagerPage), findsOneWidget);
    expect(find.text('添加来源'), findsOneWidget);
    await tester.tap(find.byTooltip('规则导入导出'));
    await tester.pumpAndSettle();
    expect(find.text('复制规则 JSON'), findsOneWidget);
    expect(find.text('导入规则 JSON'), findsOneWidget);
    expect(find.text('导入 SearchEvo ZIP'), findsNothing);
    expect(store.writes, 0);
  });

  testWidgets('rapid source taps cannot create duplicate manager pages', (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    final tile = tester.widget<ListTile>(find.ancestor(
      of: find.text('编辑来源、URL 与规则备份'), matching: find.byType(ListTile)));
    tile.onTap!();
    tile.onTap!();
    await tester.pumpAndSettle();
    expect(find.byType(RuleManagerPage, skipOffstage: false), findsOneWidget);
    await tester.tap(find.byTooltip('完成'));
    await tester.pumpAndSettle();
    expect(find.text('快捷搜索设置'), findsOneWidget);
  });

  testWidgets('keyboard toggle uses existing native preference only', (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('自动显示输入法'),300);
    await tester.tap(find.text('自动显示输入法'));
    await tester.pumpAndSettle();
    expect(keyboard, isTrue);
    expect(store.writes, 0);
  });

  testWidgets('load failure never writes defaults or enables rule editing', (tester) async {
    final store = _Store()..loadFails = true;
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    expect(find.text('配置读取失败；不会覆盖既有规则。'), findsOneWidget);
    expect(find.text('编辑来源、URL 与规则备份'),findsNothing);
    expect(store.writes, 0);
    store.loadFails = false;
    await tester.tap(find.text('重新读取'));
    await tester.pumpAndSettle();
    expect(find.text('配置读取失败；不会覆盖既有规则。'), findsNothing);
  });

  testWidgets('late rules load after closing configuration does not setState', (tester) async {
    final store = _Store()..delayed = Completer<List<RouteRule>>();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pump();
    await tester.pumpWidget(const SizedBox());
    store.delayed!.complete(List.of(defaultRules));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });

  testWidgets('full settings remain accessible without a second search UI', (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('全部设置'), 300);
    await tester.ensureVisible(find.text('全部设置'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('全部设置'));
    await tester.pumpAndSettle();
    expect(find.text('OmniFlow 设置'), findsOneWidget);
    expect(find.text('预览 OmniFlow Home'), findsOneWidget);
    expect(find.text('OmniFlow 邮箱'), findsNothing);
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.text('快捷搜索设置'), findsOneWidget);
  });
  testWidgets('retired B05 memo/content scope controls are absent',
      (tester) async {
    final store = _Store();
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: store, searchOnly: true)));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(find.text('新文件笔记'), 160);
    expect(find.text('新文件笔记'), findsOneWidget);
    expect(find.textContaining('旧 Room 内容及迁移入口已退出'), findsOneWidget);
    expect(find.text('已保存内容'), findsNothing);
    expect(find.text('备忘录'), findsNothing);
    expect(store.writes, 0);
  });

}
