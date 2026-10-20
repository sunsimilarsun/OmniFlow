import 'package:flutter/material.dart';
import 'src/pages/home_page.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const OmniFlowApp());
}

class OmniFlowApp extends StatelessWidget {
  const OmniFlowApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'OmniFlow',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), useMaterial3: true),
      darkTheme: ThemeData(colorSchemeSeed: const Color(0xFF186A65), brightness: Brightness.dark, useMaterial3: true),
      home: const HomePage(),
    );
  }
}
