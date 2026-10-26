import 'dart:convert';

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
import 'package:omniflow/src/services/info_cards_repository.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

void main() {
  setUp(() {
    const channel = MethodChannel('dev.omniflow/router');
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'getSearchUiPreferences') {
        return const SearchUiPreferences().toWire();
      }
      return null;
    });
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null));
    SharedPreferences.setMockInitialValues({});
    final previousAsyncStore = SharedPreferencesAsyncPlatform.instance;
    SharedPreferencesAsyncPlatform.instance =
        InMemorySharedPreferencesAsync.empty();
    addTearDown(() {
      SharedPreferencesAsyncPlatform.instance = previousAsyncStore;
    });
  });

  testWidgets('retired Mail cold start mounts only the removal notice',
      (tester) async {
    await tester.pumpWidget(const OmniFlowApp(initialRetiredMail: true));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byType(RetiredMailPage), findsOneWidget);
    expect(find.byType(RouterSettingsPage, skipOffstage: false), findsNothing);
    expect(find.byType(InfoCardsPage, skipOffstage: false), findsNothing);
  });

  testWidgets('default workspace cold start mounts only Settings',
      (tester) async {
    await tester.pumpWidget(const OmniFlowApp());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byType(RouterSettingsPage), findsOneWidget);
    expect(find.byType(RetiredMailPage, skipOffstage: false), findsNothing);
    expect(find.byType(InfoCardsPage, skipOffstage: false), findsNothing);
  });

  testWidgets('direct RSS cold start mounts only RSS, not hidden Settings',
      (tester) async {
    final card = const InfoCardConfig(
      id: 'feed-1',
      kind: InfoCardKind.feed,
      title: '科研动态',
      folder: '学习',
      endpoint: 'https://example.org/feed.xml',
      refreshMinutes: 0, // Do not access the network in a widget test.
    );
    final snapshot = InfoCardSnapshot(
      fetchedAt: DateTime.now(),
      items: const [
        HotItem('第一篇文章', 'https://example.org/one',
            published: '2026-10-26'),
      ],
    );
    SharedPreferences.setMockInitialValues({
      'omniflow_info_cards_v1': jsonEncode([card.toJson()]),
      'omniflow_info_cards_cache_v1':
          jsonEncode({'feed-1': snapshot.toJson()}),
    });

    await tester.pumpWidget(const OmniFlowApp(initialInfoHub: true));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byType(InfoCardsPage), findsOneWidget);
    expect(find.byType(RouterSettingsPage, skipOffstage: false), findsNothing);
    expect(find.text('第一篇文章'), findsOneWidget);

    // Cached content and read-state updates must not break inherited widgets.
    await tester.tap(find.byTooltip('标记已读'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byTooltip('标记未读'), findsOneWidget);

    // Tear down and recreate the page, as when reopening RSS.
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const OmniFlowApp(initialInfoHub: true));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byTooltip('标记未读'), findsOneWidget);

    // Settings is a separate route, not an invisible cold-start ancestor.
    final navigator = Navigator.of(tester.element(find.byType(InfoCardsPage)));
    navigator.pushNamedAndRemoveUntil('/settings', (route) => false);
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byType(RouterSettingsPage), findsOneWidget);
    expect(find.byType(InfoCardsPage), findsNothing);
  });

  testWidgets('folder selection stays valid through rebuilt feed cards',
      (tester) async {
    final feeds = [
      const InfoCardConfig(
        id: 'feed-a', kind: InfoCardKind.feed, title: '数学',
        endpoint: 'https://example.org/a', folder: '学习', refreshMinutes: 0),
      const InfoCardConfig(
        id: 'feed-b', kind: InfoCardKind.feed, title: '科学',
        endpoint: 'https://example.org/b', folder: '科研', refreshMinutes: 0),
    ];
    SharedPreferences.setMockInitialValues({
      'omniflow_info_cards_v1':
          jsonEncode(feeds.map((feed) => feed.toJson()).toList()),
    });
    await tester.pumpWidget(const MaterialApp(home: InfoCardsPage()));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);

    await tester.tap(find.byType(DropdownButtonFormField<String>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('学习').last);
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.text('数学'), findsOneWidget);
    expect(find.text('科学'), findsNothing);

    await tester.tap(find.byType(DropdownButtonFormField<String>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('全部').last);
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.text('科学'), findsOneWidget);
  });
}
