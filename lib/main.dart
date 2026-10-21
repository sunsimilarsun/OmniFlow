import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'src/pages/router_settings_page.dart';
import 'src/pages/browser_page.dart';

// Flutter is created only when the native RouterEntryActivity requests
// the settings/workspace UI or an internal-browser page. It never hosts
// a second search/router HomePage.
final GlobalKey<NavigatorState> _navKey = GlobalKey<NavigatorState>();
bool _flutterRootIsSettings = true;
bool _settingsOverlayVisible = false;

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  String? startupUrl;
  try {
    startupUrl = await const MethodChannel('dev.omniflow/router')
        .invokeMethod<String>('getStartupBrowserUrl');
  } on PlatformException {
    // Keep the existing Flutter home usable if no native route was supplied.
  }
  _flutterRootIsSettings = startupUrl == null;
  const MethodChannel('dev.omniflow/router').setMethodCallHandler((call) async {
    if (call.method == 'openBrowserFromNative' &&
        call.arguments is String &&
        (call.arguments as String).isNotEmpty) {
      final url = call.arguments as String;
      _navKey.currentState?.push(MaterialPageRoute<void>(
        builder: (_) => BrowserPage(url: url),
      ));
    } else if (call.method == 'openSettingsFromNative') {
      final navigator = _navKey.currentState;
      if (navigator == null) return;
      if (_flutterRootIsSettings) {
        navigator.popUntil((route) => route.isFirst);
      } else if (!_settingsOverlayVisible) {
        _settingsOverlayVisible = true;
        await navigator.push(MaterialPageRoute<void>(
          builder: (_) => const RouterSettingsPage(),
        ));
        _settingsOverlayVisible = false;
      }
    }
  });
  runApp(OmniFlowApp(startupUrl: startupUrl));
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key, this.startupUrl});

  final String? startupUrl;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OmniFlow',
      navigatorKey: _navKey,
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), useMaterial3: true),
      darkTheme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), brightness: Brightness.dark, useMaterial3: true),
      home: startupUrl == null ? const RouterSettingsPage() : BrowserPage(url: startupUrl!),
    );
  }
}
