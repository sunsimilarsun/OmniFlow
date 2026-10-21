import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:omniflow/src/models/route_rule.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/services/route_repository.dart';

class _FakeRouteRepository extends RouteRepository {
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
  TestWidgetsFlutterBinding.ensureInitialized();
  setUp(() => SharedPreferences.setMockInitialValues(<String, Object>{}));

  testWidgets('Flutter host starts in settings, not in a second Router',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();
    expect(find.text('OmniFlow 设置'), findsOneWidget);
    expect(find.text('搜索来源 · 编辑与排序'), findsOneWidget);
    expect(find.textContaining('共 4 条'), findsOneWidget);
    expect(find.byType(TextField), findsNothing);
    expect(find.text('搜索或输入网址'), findsNothing);

    await tester.tap(find.text('搜索来源 · 编辑与排序'));
    await tester.pumpAndSettle();
    expect(find.text('搜索来源'), findsOneWidget);
    expect(find.text('添加来源'), findsOneWidget);
  });

  testWidgets('reset is never implicit and requires explicit confirmation',
      (tester) async {
    final repository = _FakeRouteRepository(List.of(defaultRules));
    await tester.pumpWidget(MaterialApp(
      home: RouterSettingsPage(repository: repository),
    ));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('恢复样例规则'));
    await tester.tap(find.text('恢复样例规则'));
    await tester.pumpAndSettle();
    expect(find.text('恢复样例规则？'), findsOneWidget);
    expect(repository.writes, 0);
    await tester.tap(find.text('取消'));
    await tester.pumpAndSettle();
    expect(repository.writes, 0);
  });
}
