import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/pages/router_settings_page.dart';

// Kotlin RouterEntryActivity is the only search UI; Kotlin BrowserActivity is
// the only WebView UI. Flutter starts only for existing settings management.
final GlobalKey<NavigatorState> _settingsNavigator = GlobalKey<NavigatorState>();

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  const MethodChannel('dev.omniflow/router').setMethodCallHandler((call) async {
    if (call.method == 'openSettingsFromNative') {
      _settingsNavigator.currentState?.popUntil((route) => route.isFirst);
    }
  });
  runApp(const OmniFlowApp());
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OmniFlow 设置',
      navigatorKey: _settingsNavigator,
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorSchemeSeed: const Color(0xFF186A65),
        useMaterial3: true,
      ),
      darkTheme: ThemeData(
        colorSchemeSeed: const Color(0xFF186A65),
        brightness: Brightness.dark,
        useMaterial3: true,
      ),
      home: const RouterSettingsPage(),
    );
  }
}
