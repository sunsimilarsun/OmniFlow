import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';

import 'package:omniflow/main.dart';
import 'package:omniflow/src/pages/info_cards_page.dart';
import 'package:omniflow/src/pages/retired_mail_page.dart';
import 'package:omniflow/src/pages/router_settings_page.dart';
import 'package:omniflow/src/pages/ai_chat_page.dart';
import 'package:omniflow/src/security/ai_credential_adapter.dart';
import 'package:omniflow/src/ai/ai_credentials.dart';
import 'package:omniflow/src/ai/ai_models.dart';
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

  testWidgets('cold and warm AI entries reuse the saved secure provider key', (tester) async {
    FlutterSecureStorage.setMockInitialValues({});
    await SecureAiCredentialAdapter().write(
      aiApiCredentialIdFor(const AiModelSettings()), 'fixture-not-a-real-key');
    offer('ai_handoff');
    pending!['aiInput'] = '解释圆锥曲线';
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial,
      initialLaunch: bridge.initialLaunch, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.byType(AiChatPage), findsOneWidget);
    expect(find.text('配置模型与 API Key'), findsNothing);
    expect(find.widgetWithText(TextField, '解释圆锥曲线'), findsOneWidget);
    final prefs = await SharedPreferences.getInstance();
    expect(jsonEncode(prefs.getKeys().map((key) => prefs.get(key)).toList()),
        isNot(contains('fixture-not-a-real-key')));
    offer('ai_handoff');
    pending!['aiInput'] = '第二次提问';
    final delivery = bridge.retry();
    await tester.pumpAndSettle();
    await delivery;
    expect(find.text('配置模型与 API Key'), findsNothing);
    expect(find.widgetWithText(TextField, '第二次提问'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('cold and warm Home todo links fetch the exact requested IDs', (tester) async {
    const todoChannel = MethodChannel('dev.omniflow/todos.v1');
    const first = '123e4567-e89b-12d3-a456-426614174000';
    const second = '123e4567-e89b-12d3-a456-426614174001';
    final fetched = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(todoChannel, (call) async {
      switch (call.method) {
        case 'status': return <String, Object?>{};
        case 'lists': return [{'id': 'inbox', 'title': '收件箱'}];
        case 'list': return {'items': <Object?>[], 'hasMore': false};
        case 'get':
          final id = (call.arguments as Map)['id'] as String;
          fetched.add(id);
          return {'id': id, 'title': id == first ? '第一件事项' : '第二件事项'};
        case 'takeLaunchTarget': throw StateError('Exact envelope must not consume a different mailbox');
      }
      throw StateError('Unexpected mutation: ${call.method}');
    });
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(todoChannel, null));
    offer('todos'); pending!['todoItemId'] = first;
    final bridge = WorkspaceBridge(channel);
    final initial = await bridge.bootstrap();
    await tester.pumpWidget(OmniFlowApp(initialDestination: initial,
        initialLaunch: bridge.initialLaunch, workspaceBridge: bridge));
    await tester.pumpAndSettle();
    expect(find.widgetWithText(AlertDialog, '第一件事项'), findsOneWidget);
    offer('todos'); pending!['todoItemId'] = second;
    final delivery = bridge.retry();
    await tester.pumpAndSettle();
    await delivery;
    expect(fetched, [first, second]);
    expect(find.widgetWithText(AlertDialog, '第二件事项'), findsOneWidget);
    expect(find.text('第一件事项'), findsNothing);
    expect(tester.takeException(), isNull);
  });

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
