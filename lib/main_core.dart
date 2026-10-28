import 'package:flutter/material.dart';

import 'src/core/core_settings_page.dart';

/// Explicit Core-only Flutter target, deliberately independent from
/// lib/main.dart and its optional full-workspace composition adapter.
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const OmniFlowCoreApp());
}

class OmniFlowCoreApp extends StatelessWidget {
  const OmniFlowCoreApp({super.key});

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'OmniFlow Core',
    debugShowCheckedModeBanner: false,
    theme: ThemeData(
      colorSchemeSeed: const Color(0xff275c66),
      useMaterial3: true,
    ),
    home: const CoreSettingsPage(),
  );
}
