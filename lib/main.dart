import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/pages/router_settings_page.dart';
import 'src/pages/info_cards_page.dart';
import 'src/pages/mail_accounts_page.dart';

// Kotlin Router is the only search UI; native Home never initializes Flutter.
// This Flutter engine is started only for user-requested workspace screens.
final GlobalKey<NavigatorState> _settingsNavigator = GlobalKey<NavigatorState>();
const MethodChannel _workspaceChannel = MethodChannel('dev.omniflow/router');

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  _workspaceChannel.setMethodCallHandler((call) async {
    final navigator = _settingsNavigator.currentState;
    if (call.method == 'openSettingsFromNative') {
      // The cold-start root can be RSS or Mail. Do not assume that
      // popping to the first route always returns to Settings.
      navigator?.pushNamedAndRemoveUntil('/settings', (route) => false);
    } else if (call.method == 'openInfoHubFromNative') {
      navigator?.pushNamed('/info');
    }
    else if (call.method == 'openMailFromNative') {
      navigator?.pushNamed('/mail');
    }
  });
  String? destination;
  try {
    destination = await _workspaceChannel.invokeMethod<String>(
      'getWorkspaceDestination',
    );
  } catch (_) {
    // Normal settings is the safe fallback if the Android host is older.
  }
  runApp(OmniFlowApp(initialInfoHub: destination == 'info_hub',
      initialMail: destination == 'mail'));
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key, this.initialInfoHub = false, this.initialMail = false});
  final bool initialInfoHub;
  final bool initialMail;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OmniFlow 设置',
      navigatorKey: _settingsNavigator,
      debugShowCheckedModeBanner: false,
      // Override any platform route; the explicitly chosen workspace is home.
      initialRoute: '/',
      theme: ThemeData(
        colorSchemeSeed: const Color(0xFF186A65),
        useMaterial3: true,
      ),
      darkTheme: ThemeData(
        colorSchemeSeed: const Color(0xFF186A65),
        brightness: Brightness.dark,
        useMaterial3: true,
      ),
      // MaterialApp's default initial-route expansion for '/info' creates
      // both '/' (Settings) and '/info' (RSS) on cold start. Start only the
      // explicitly requested workspace to avoid mounting unused pages and
      // running their async initialization beneath RSS.
      home: initialMail
          ? const MailAccountsPage()
          : initialInfoHub
              ? const InfoCardsPage()
              : const RouterSettingsPage(),
      routes: {
        '/settings': (_) => const RouterSettingsPage(),
        '/info': (_) => const InfoCardsPage(),
        '/mail': (_) => const MailAccountsPage(),
      },
    );
  }
}
