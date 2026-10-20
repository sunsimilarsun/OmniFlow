import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'src/pages/home_page.dart';
import 'src/pages/browser_page.dart';

// Flutter is created only when the native RouterEntryActivity requests
// the full settings/workspace UI or an internal-browser page.
Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  String? startupUrl;
  try {
    startupUrl = await const MethodChannel('dev.omniflow/router')
        .invokeMethod<String>('getStartupBrowserUrl');
  } on PlatformException {
    // Keep the existing Flutter home usable if no native route was supplied.
  }
  runApp(OmniFlowApp(startupUrl: startupUrl));
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key, this.startupUrl});

  final String? startupUrl;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OmniFlow',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), useMaterial3: true),
      darkTheme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), brightness: Brightness.dark, useMaterial3: true),
      home: startupUrl == null ? const HomePage() : BrowserPage(url: startupUrl!),
    );
  }
}
