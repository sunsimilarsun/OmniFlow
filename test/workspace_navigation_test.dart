import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';

import 'package:omniflow/main.dart';
import 'package:omniflow/src/pages/info_cards_page.dart';
import 'package:omniflow/src/pages/retired_mail_page.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/workspace/workspace_bridge.dart';

void main() {
  const channel = MethodChannel('dev.omniflow/router');
  Map<String, Object?>? pending;
  var revision = 0;
  final acknowledged = <String>[];
  void offer(String target) => pending = {
    'schemaVersion': 1, 'requestId': 'widget:${++revision}', 'destination': target,
  };

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    final previous = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    addTearDown(() => SharedPreferencesAsyncPlatform.instance = previous);
    pending = null;
    revision = 0;
    acknowledged.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'getWorkspaceLaunch') return pending;
      if (call.method == 'ackWorkspaceLaunch') {
        final id = (call.arguments as Map)['requestId'] as String;
        acknowledged.add(id);
        if (pending?['requestId'] == id) { pending = null; return true; }
        return false;
      }
      if (call.method == 'getSearchUiPreferences') return {'schemaVersion':1,'theme':'auto','defaultRuleId':null,'scopes':{'apps':true,'contacts':true,'calendar':true},'sourceIcons':<String,String>{}};
      if (call.method == 'getRouterAutoKeyboard') return true;
      if (call.method == 'getWorkspaceDestination') return 'settings';
      return null;
    });
  });
  tearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(channel, null));

  testWidgets('cold source configuration is the only root', (tester) async {
    offer('search_config');
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    expect(acknowledged, isEmpty); // Never consume before Navigator exists.
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.text('快捷搜索设置'), findsOneWidget);
    final roots = tester.widgetList<RouterSettingsPage>(find.byType(RouterSettingsPage, skipOffstage: false));
    expect(roots.length, 1);
    expect(roots.single.searchOnly, isTrue);
    expect(find.byType(InfoCardsPage, skipOffstage: false), findsNothing);
    expect(find.byType(RetiredMailPage, skipOffstage: false), findsNothing);
    expect(acknowledged, ['widget:1']);
    expect(pending, isNull);
  });

  testWidgets('new request before first frame is not lost', (tester) async {
    offer('settings');
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    offer('search_config'); // Simulated onNewIntent while Flutter is starting.
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.text('快捷搜索设置'), findsOneWidget);
    expect(find.text('OmniFlow 设置'), findsNothing);
    expect(pending, isNull);
    expect(tester.takeException(), isNull);
  });

  testWidgets('RSS to config warm navigation removes hidden previous roots', (tester) async {
    offer('info_hub');
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.byType(InfoCardsPage), findsOneWidget);
    offer('search_config');
    final delivery = bridge.retry(); // Same path as a native wakeup/resume.
    await tester.pumpAndSettle();
    await delivery;
    expect(find.text('快捷搜索设置'), findsOneWidget);
    expect(find.byType(InfoCardsPage, skipOffstage: false), findsNothing);
    expect(find.byType(RouterSettingsPage, skipOffstage: false), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('retired mail request remains a notice without hidden configuration', (tester) async {
    offer('mail');
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.byType(RetiredMailPage), findsOneWidget);
    expect(find.byType(RouterSettingsPage, skipOffstage: false), findsNothing);
    expect(pending, isNull);
  });

  testWidgets('unknown destination shows explicit unavailable state', (tester) async {
    offer('external_or_future_module');
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.text('入口不可用'), findsOneWidget);
    expect(find.byType(RouterSettingsPage, skipOffstage: false), findsNothing);
    expect(find.byType(InfoCardsPage, skipOffstage: false), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
