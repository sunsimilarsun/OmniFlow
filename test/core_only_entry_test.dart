import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/main_core.dart';
import 'package:omniflow/src/core/core_settings_page.dart';

void main() {
  testWidgets('Core-only entry renders without optional feature UI',
      (tester) async {
    final calls = <String>[];
    const channel = MethodChannel('dev.omniflow/router');
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      channel, (call) async {
        calls.add(call.method);
        if (call.method == 'getModuleStates') {
          return [
            <String, dynamic>{
              'id': 'browser',
              'title': '浏览器',
              'summary': '可选网页功能',
              'enabled': false,
              'installed': false,
              'canDisable': true,
              'delivery': 'not_installed',
            },
          ];
        }
        if (call.method == 'openNativeRouter') return null;
        throw PlatformException(code: 'UNKNOWN_METHOD');
      },
    );
    addTearDown(() => tester.binding.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null));

    await tester.pumpWidget(const OmniFlowCoreApp());
    expect(find.byType(CoreSettingsPage), findsOneWidget);
    expect(find.text('打开快速搜索'), findsOneWidget);

    await tester.tap(find.text('打开快速搜索'));
    await tester.pumpAndSettle();
    expect(calls, contains('openNativeRouter'));

    await tester.tap(find.text('模块中心'));
    await tester.pumpAndSettle();
    expect(calls, contains('getModuleStates'));
    expect(find.textContaining('未安装'), findsWidgets);
    expect(find.byType(Switch), findsNothing);
  });
}
